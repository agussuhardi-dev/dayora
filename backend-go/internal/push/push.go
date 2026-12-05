package push

import (
	"bytes"
	"context"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"log/slog"
	"maps"
	"net/http"
	"os"
	"regexp"
	"strconv"
	"strings"
	"sync"
	"time"

	"dev.agussuhardi.dayora/internal/identity"
	"dev.agussuhardi.dayora/internal/postgres"
	"dev.agussuhardi.dayora/internal/web"
	"github.com/jackc/pgx/v5"
	"github.com/jackc/pgx/v5/pgtype"
	"github.com/jackc/pgx/v5/pgxpool"
	"golang.org/x/oauth2"
	"golang.org/x/oauth2/google"
)

type Service struct {
	DB      *pgxpool.Pool
	project string
	reason  string
	client  *http.Client
}

var firebaseProject = regexp.MustCompile(`^[a-z0-9][a-z0-9-]*$`)

func New(ctx context.Context, db *pgxpool.Pool) *Service {
	s := &Service{DB: db, project: strings.TrimSpace(os.Getenv("FIREBASE_PROJECT_ID")), reason: "project-id-missing"}
	if s.project == "" {
		return s
	}
	s.reason = "credentials-or-initialization-failed"
	if !firebaseProject.MatchString(s.project) {
		return s
	}
	client, err := google.DefaultClient(ctx, "https://www.googleapis.com/auth/firebase.messaging")
	if err != nil {
		return s
	}
	client.Timeout = 10 * time.Second
	s.client = client
	s.reason = "ready"
	return s
}

func (s *Service) Routes(mux *http.ServeMux, auth *identity.Identity) {
	mux.HandleFunc("GET /api/push/status", auth.Require(s.status))
	mux.HandleFunc("GET /api/push/config", auth.Require(s.config))
	mux.HandleFunc("PUT /api/push/token", auth.Require(s.token))
	mux.HandleFunc("DELETE /api/push/token", auth.Require(s.token))
}

func (s *Service) status(w http.ResponseWriter, r *http.Request, a identity.Session) {
	var count int64
	if err := s.DB.QueryRow(r.Context(), "select count(*) from push_device_token where owner_id=$1", a.Owner).Scan(&count); err != nil {
		fail(w, err)
		return
	}
	web.JSON(w, 200, map[string]any{"enabled": s.client != nil, "reason": s.reason, "tokenCount": count})
}
func (s *Service) config(w http.ResponseWriter, _ *http.Request, _ identity.Session) {
	web.JSON(w, 200, map[string]string{"apiKey": os.Getenv("FIREBASE_WEB_API_KEY"), "authDomain": os.Getenv("FIREBASE_WEB_AUTH_DOMAIN"),
		"projectId": s.project, "messagingSenderId": os.Getenv("FIREBASE_WEB_MESSAGING_SENDER_ID"),
		"appId": os.Getenv("FIREBASE_WEB_APP_ID"), "vapidKey": os.Getenv("FIREBASE_WEB_VAPID_KEY")})
}
func (s *Service) token(w http.ResponseWriter, r *http.Request, a identity.Session) {
	var in struct {
		Token    string
		Platform *string
	}
	if web.Decode(w, r, &in, 32768) != nil || strings.TrimSpace(in.Token) == "" || web.TextLength(in.Token) > 4096 {
		web.Error(w, 400)
		return
	}
	platform := "ANDROID"
	if in.Platform != nil {
		platform = *in.Platform
	}
	if platform != "ANDROID" && platform != "ANDROID_FLUTTER" && platform != "IOS" && platform != "WEB" {
		web.Error(w, 400)
		return
	}
	ctx := r.Context()
	hash := sha256.Sum256([]byte(in.Token))
	key := hex.EncodeToString(hash[:])
	err := pgx.BeginFunc(ctx, s.DB, func(tx pgx.Tx) error {
		if err := postgres.LockAccount(ctx, tx, a.Owner); err != nil {
			return err
		}
		if r.Method == http.MethodDelete {
			_, err := tx.Exec(ctx, `delete from push_device_token where token_key=$1 and owner_id=$2
				and (login_session_id=$3 or login_session_id is null)`, key, a.Owner, a.ID)
			return err
		}
		tag, err := tx.Exec(ctx, `insert into push_device_token(token_key,token,owner_id,platform,login_session_id)
			select $1,$2,$3,$4,id from auth_session where id=$5 and owner_id=$3 and expires_at>now()
			on conflict(token_key) do update set token=excluded.token,owner_id=excluded.owner_id,
			platform=excluded.platform,login_session_id=excluded.login_session_id`, key, in.Token, a.Owner, platform, a.ID)
		if err == nil && tag.RowsAffected() != 1 {
			return pgx.ErrNoRows
		}
		return err
	})
	if errors.Is(err, pgx.ErrNoRows) {
		web.Error(w, 401)
		return
	}
	if err != nil {
		fail(w, err)
		return
	}
	w.WriteHeader(204)
}

type job struct {
	Key      string
	Owner    pgtype.UUID
	Data     map[string]string
	Token    *string
	Platform string
}
type target struct{ Key, Token, Platform string }

func (s *Service) Run(ctx context.Context) {
	wake := make(chan struct{}, 1)
	var workers sync.WaitGroup
	workers.Go(func() { s.listenForFocus(ctx, wake) })
	workers.Go(func() { s.runQueue(ctx, wake, true) })
	defer workers.Wait()
	s.runQueue(ctx, nil, false)
}

func (s *Service) runQueue(ctx context.Context, wake <-chan struct{}, focus bool) {
	tick := time.NewTicker(2 * time.Second)
	defer tick.Stop()
	for {
		select {
		case <-ctx.Done():
			return
		case <-wake:
			s.drain(ctx, focus)
		case <-tick.C:
			s.drain(ctx, focus)
		}
	}
}

func (s *Service) listenForFocus(ctx context.Context, wake chan<- struct{}) {
	for ctx.Err() == nil {
		// LISTEN owns a connection for its lifetime. Keep it outside the request pool.
		conn, err := pgx.ConnectConfig(ctx, s.DB.Config().ConnConfig.Copy())
		if err == nil {
			_, err = conn.Exec(ctx, "LISTEN dayora_focus_push")
			for err == nil && ctx.Err() == nil {
				_, err = conn.WaitForNotification(ctx)
				if err == nil {
					select {
					case wake <- struct{}{}:
					default:
					}
				}
			}
			_ = conn.Close(context.Background())
		}
		select {
		case <-ctx.Done():
		case <-time.After(2 * time.Second):
		}
	}
}

func (s *Service) drain(ctx context.Context, focus bool) {
	rows, err := s.DB.Query(ctx, `with next as(select job_key from push_job
		where (payload->>'type' is not distinct from 'focus_invalidated') = $1
		order by created_at, job_key limit 20 for update skip locked)
		delete from push_job j using next where j.job_key=next.job_key
	returning j.job_key,j.owner_id,j.payload,j.token,coalesce(j.token_platform,''),(j.created_at>now()-interval '15 minutes')`, focus)
	if err != nil {
		if ctx.Err() == nil {
			slog.Error("claim push jobs", "error", err)
		}
		return
	}
	var jobs []job
	for rows.Next() {
		var item job
		var fresh bool
		if err := rows.Scan(&item.Key, &item.Owner, &item.Data, &item.Token, &item.Platform, &fresh); err != nil {
			rows.Close()
			return
		}
		if fresh && s.client != nil {
			jobs = append(jobs, item)
		}
	}
	rows.Close()
	for _, item := range jobs {
		if ctx.Err() != nil {
			return
		}
		if err := s.deliver(ctx, item); err != nil && ctx.Err() == nil {
			slog.Warn("FCM delivery failed", "type", item.Data["type"], "error", err)
		}
	}
}
func (s *Service) deliver(ctx context.Context, item job) error {
	kind := item.Data["type"]
	if kind == "focus_invalidated" || kind == "sync_invalidated" {
		var seq int64
		err := s.DB.QueryRow(ctx, "select coalesce((select next_sequence-1 from account_event_counter where owner_id=$1),0)", item.Owner).Scan(&seq)
		if err != nil {
			return err
		}
		item.Data["cursor"] = fmt.Sprint(seq)
		if kind == "focus_invalidated" {
			var id, phase string
			var started time.Time
			var duration, count int64
			err = s.DB.QueryRow(ctx, `select id::text,phase,started_at,duration_seconds,completed_focus_count from focus_session
				where owner_id=$1 and state='RUNNING' and mode='POMODORO' and started_at=running_since`, item.Owner).
				Scan(&id, &phase, &started, &duration, &count)
			if err == nil {
				kind = "pomodoro_phase_changed"
				item.Data["type"] = kind
				item.Data["sessionId"] = id
				item.Data["phase"] = phase
				item.Data["startedAt"] = started.UTC().Format(time.RFC3339Nano)
				item.Data["durationSeconds"] = fmt.Sprint(duration)
				item.Data["completedFocusCount"] = fmt.Sprint(count)
			} else if !errors.Is(err, pgx.ErrNoRows) {
				return err
			}
		}
	}
	if item.Token != nil {
		return s.send(ctx, target{Token: *item.Token, Platform: item.Platform}, item.Data)
	}
	rows, err := s.DB.Query(ctx, `select t.token_key,t.token,t.platform from push_device_token t
		join app_user u on u.id=t.owner_id and u.status='ACTIVE'
		left join auth_session a on a.id=t.login_session_id
		where t.owner_id=$1 and (t.login_session_id is null or a.expires_at>now())`, item.Owner)
	if err != nil {
		return err
	}
	tokens, err := pgx.CollectRows(rows, pgx.RowToStructByPos[target])
	if err != nil {
		return err
	}
	var first error
	for _, t := range tokens {
		if kind == "habit_goal_reached" && t.Platform == "WEB" {
			continue
		}
		err := s.send(ctx, t, item.Data)
		if errors.Is(err, errUnregistered) {
			_, err = s.DB.Exec(ctx, "delete from push_device_token where owner_id=$1 and token_key=$2 and token=$3", item.Owner, t.Key, t.Token)
		}
		if err != nil && first == nil {
			first = err
		}
	}
	if kind == "pomodoro_phase_changed" {
		// Keep the visible phase alert separate from Android's data-only command.
		alert := maps.Clone(item.Data)
		alert["type"] = "pomodoro_phase_notice"
		for _, t := range tokens {
			if t.Platform == "ANDROID_FLUTTER" {
				if err := s.send(ctx, t, alert); err != nil && first == nil && !errors.Is(err, errUnregistered) {
					first = err
				}
			}
		}
	}
	return first
}

var errUnregistered = errors.New("unregistered FCM token")

func (s *Service) send(ctx context.Context, t target, data map[string]string) error {
	m := map[string]any{"token": t.Token, "data": data}
	kind := data["type"]
	switch {
	case t.Platform == "IOS":
		m["apns"] = applePushConfig(kind, data, time.Now())
	case (kind == "focus_invalidated" || kind == "pomodoro_phase_changed") &&
		(t.Platform == "ANDROID_FLUTTER" || t.Platform == "ANDROID"):
		m["android"] = map[string]string{"ttl": "60s", "priority": "HIGH", "collapse_key": "dayora-focus"}
	case kind == "session_revoked":
		m["android"] = map[string]string{"ttl": "300s"}
		m["webpush"] = map[string]any{"headers": map[string]string{"TTL": "300"}}
	case kind == "habit_reminder":
		if t.Platform == "WEB" {
			m["webpush"] = map[string]any{"headers": map[string]string{"TTL": "900"}}
			m["notification"] = map[string]string{"title": data["title"], "body": data["body"]}
		} else {
			m["android"] = map[string]string{"ttl": "900s", "priority": "HIGH"}
		}
	case kind == "habit_goal_reached":
		m["android"] = map[string]string{"ttl": "300s", "priority": "HIGH"}
	default:
		if t.Platform == "WEB" {
			m["webpush"] = map[string]any{"data": map[string]string{"title": "Dayora", "body": "Your Dayora data changed. Open to refresh.", "tag": "dayora-sync", "url": "/"}}
		} else if kind != "sync_invalidated" {
			m["android"] = map[string]string{"priority": "HIGH"}
		}
	}
	if t.Platform == "ANDROID_FLUTTER" && kind != "pomodoro_phase_changed" {
		if title, body := mobileNotification(kind, data); title != "" {
			m["notification"] = map[string]string{"title": title, "body": body}
		}
	}
	body, err := json.Marshal(map[string]any{"message": m})
	if err != nil {
		return err
	}
	req, err := http.NewRequestWithContext(ctx, http.MethodPost, "https://fcm.googleapis.com/v1/projects/"+s.project+"/messages:send", bytes.NewReader(body))
	if err != nil {
		return err
	}
	req.Header.Set("Content-Type", "application/json")
	resp, err := s.client.Do(req)
	if err != nil {
		var tokenErr *oauth2.RetrieveError
		if errors.As(err, &tokenErr) {
			return errors.New("Google credential exchange failed")
		}
		return errors.New("FCM connection failed")
	}
	defer resp.Body.Close()
	if resp.StatusCode >= 200 && resp.StatusCode < 300 {
		return nil
	}
	var failure struct {
		Error struct{ Details []struct{ ErrorCode string } }
	}
	if json.NewDecoder(http.MaxBytesReader(nil, resp.Body, 65536)).Decode(&failure) == nil {
		for _, detail := range failure.Error.Details {
			if detail.ErrorCode == "UNREGISTERED" {
				return errUnregistered
			}
		}
	}
	return fmt.Errorf("FCM returned HTTP %d", resp.StatusCode)
}

func applePushConfig(kind string, data map[string]string, now time.Time) map[string]any {
	ttl := 5 * time.Minute
	headers := map[string]string{"apns-push-type": "background", "apns-priority": "5"}
	aps := map[string]any{"content-available": 1}
	if kind == "habit_reminder" {
		ttl = 15 * time.Minute
	}
	if title, body := mobileNotification(kind, data); title != "" {
		headers["apns-push-type"] = "alert"
		headers["apns-priority"] = "10"
		aps["alert"] = map[string]string{"title": title, "body": body}
		aps["sound"] = "default"
	}
	headers["apns-expiration"] = strconv.FormatInt(now.Add(ttl).Unix(), 10)
	return map[string]any{"headers": headers, "payload": map[string]any{"aps": aps}}
}

func mobileNotification(kind string, data map[string]string) (title, body string) {
	switch kind {
	case "habit_reminder":
		return data["title"], data["body"]
	case "habit_goal_reached":
		return "Target kebiasaan tercapai", data["habitName"]
	case "pomodoro_phase_changed", "pomodoro_phase_notice":
		return "Dayora", "The Pomodoro phase changed. Open Dayora to view the timer."
	default:
		return "", ""
	}
}

func fail(w http.ResponseWriter, err error) {
	slog.Error("push request failed", "error", err)
	web.Error(w, 500)
}
