package identity

import (
	"context"
	"crypto/rand"
	"crypto/sha256"
	"crypto/subtle"
	"errors"
	"log/slog"
	"net"
	"net/http"
	"strings"
	"sync"
	"time"
	"unicode"

	"dev.agussuhardi.dayora/internal/postgres"
	"dev.agussuhardi.dayora/internal/web"
	"github.com/jackc/pgx/v5"
	"github.com/jackc/pgx/v5/pgtype"
	"github.com/jackc/pgx/v5/pgxpool"
	"golang.org/x/crypto/bcrypt"
	"golang.org/x/text/cases"
	"golang.org/x/text/language"
)

// idle is the inactivity window for login sessions. It is intentionally long
// enough that users who do not open the app every day are not forced to sign in
// again, while still expiring abandoned sessions.
const idle = 30 * 24 * time.Hour
const sessionCookie = "SESSION"
const csrfHeader = "X-XSRF-TOKEN"

type Identity struct {
	db     *pgxpool.Pool
	secure bool
	dummy  []byte
	mu     sync.Mutex
	rates  map[string]rate
}

type rate struct {
	start time.Time
	count int
}

type Session struct {
	ID, Owner pgtype.UUID
	Role      string
}

func New(db *pgxpool.Pool, secure bool) (*Identity, error) {
	dummy, err := bcrypt.GenerateFromPassword([]byte(rand.Text()), bcrypt.DefaultCost)
	if err != nil {
		return nil, err
	}
	return &Identity{db: db, secure: secure, dummy: dummy, rates: make(map[string]rate)}, nil
}

func (i *Identity) Routes(mux *http.ServeMux) {
	i.adminRoutes(mux)
	i.androidQRRoutes(mux)
	mux.HandleFunc("GET /api/auth/csrf", i.csrf)
	mux.HandleFunc("POST /api/auth/register", i.guardAuth(5, i.register))
	mux.HandleFunc("POST /api/auth/login", i.guardAuth(10, i.login))
	mux.HandleFunc("GET /api/auth/me", i.Require(i.me))
	mux.HandleFunc("POST /api/auth/activity", i.Require(i.activity))
	mux.HandleFunc("POST /api/auth/logout", i.Require(i.logout))
	mux.HandleFunc("GET /api/auth/sessions", i.Require(i.sessions))
	mux.HandleFunc("DELETE /api/auth/sessions/{id}", i.Require(i.revoke))
	mux.HandleFunc("DELETE /api/auth/sessions/others", i.Require(i.revokeOthers))
	mux.HandleFunc("GET /api/settings", i.Require(i.getSettings))
	mux.HandleFunc("PUT /api/settings", i.Require(i.putSettings))
}

func (i *Identity) Require(next func(http.ResponseWriter, *http.Request, Session)) http.HandlerFunc {
	return func(w http.ResponseWriter, r *http.Request) {
		cookie, err := r.Cookie(sessionCookie)
		if err != nil {
			web.Error(w, http.StatusUnauthorized)
			return
		}
		hash := sha256.Sum256([]byte(cookie.Value))
		var session Session
		err = i.db.QueryRow(r.Context(), `
			select s.id, s.owner_id, u.role
			from auth_session s join app_user u on u.id=s.owner_id
			where s.token_hash=$1 and s.expires_at > now()
			  and u.status='ACTIVE' and u.updated_at=s.credential_version
		`, hash[:]).Scan(&session.ID, &session.Owner, &session.Role)
		if errors.Is(err, pgx.ErrNoRows) {
			i.setCookie(w, sessionCookie, "", -1)
			web.Error(w, http.StatusUnauthorized)
			return
		}
		if err != nil {
			fail(w, err)
			return
		}
		if r.Method != http.MethodGet && r.Method != http.MethodHead && !i.validCSRF(r) {
			web.Error(w, http.StatusForbidden)
			return
		}
		next(w, r, session)
	}
}

func (i *Identity) csrfName() string {
	if i.secure {
		return "__Host-XSRF-TOKEN"
	}
	return "XSRF-TOKEN"
}

func (i *Identity) csrf(w http.ResponseWriter, r *http.Request) {
	token := rand.Text()
	if cookie, err := r.Cookie(i.csrfName()); err == nil && cookie.Value != "" {
		token = cookie.Value
	} else {
		i.setCookie(w, i.csrfName(), token, 0)
	}
	w.Header().Set("Cache-Control", "no-store")
	web.JSON(w, http.StatusOK, map[string]string{"headerName": csrfHeader, "token": token})
}

func (i *Identity) validCSRF(r *http.Request) bool {
	cookie, err := r.Cookie(i.csrfName())
	return err == nil && cookie.Value != "" &&
		subtle.ConstantTimeCompare([]byte(cookie.Value), []byte(r.Header.Get(csrfHeader))) == 1
}

func (i *Identity) setCookie(w http.ResponseWriter, name, value string, seconds int) {
	http.SetCookie(w, &http.Cookie{Name: name, Value: value, MaxAge: seconds, Path: "/",
		HttpOnly: true, SameSite: http.SameSiteLaxMode, Secure: i.secure})
}

func (i *Identity) guardAuth(limit int, next http.HandlerFunc) http.HandlerFunc {
	return func(w http.ResponseWriter, r *http.Request) {
		host, _, _ := net.SplitHostPort(r.RemoteAddr)
		if !i.allow(r.URL.Path+"|"+host, time.Now(), limit) {
			w.Header().Set("Retry-After", "60")
			w.WriteHeader(http.StatusTooManyRequests)
			return
		}
		if !i.validCSRF(r) {
			web.Error(w, http.StatusForbidden)
			return
		}
		next(w, r)
	}
}

func (i *Identity) allow(key string, now time.Time, limit int) bool {
	i.mu.Lock()
	defer i.mu.Unlock()
	for k, entry := range i.rates {
		if now.Sub(entry.start) >= time.Minute {
			delete(i.rates, k)
		}
	}
	entry, known := i.rates[key]
	if !known {
		if len(i.rates) >= 4096 {
			return false
		}
		entry.start = now
	}
	if entry.count >= limit {
		return false
	}
	entry.count++
	i.rates[key] = entry
	return true
}

func normalize(username string) string {
	return cases.Lower(language.Und).String(strings.TrimSpace(username))
}

func (i *Identity) register(w http.ResponseWriter, r *http.Request) {
	var input struct {
		Username string
		Password string
		Timezone *string
	}
	if err := web.Decode(w, r, &input, 8192); err != nil {
		web.Error(w, http.StatusBadRequest)
		return
	}
	zone := "UTC"
	if input.Timezone != nil {
		zone = *input.Timezone
	}
	user, err := createAccount(r.Context(), i.db, input.Username, input.Password, zone, "USER", false)
	if err != nil {
		accountError(w, err)
		return
	}
	web.JSON(w, http.StatusCreated, map[string]string{"id": user.ID.String(), "username": user.Username, "timezone": user.Timezone})
}

func (i *Identity) login(w http.ResponseWriter, r *http.Request) {
	r.Body = http.MaxBytesReader(w, r.Body, 8192)
	if err := r.ParseForm(); err != nil {
		web.Error(w, http.StatusBadRequest)
		return
	}
	var owner pgtype.UUID
	var storedHash, status string
	var version time.Time
	err := i.db.QueryRow(r.Context(), `select id, password_hash, status, updated_at from app_user where normalized_username=$1`,
		normalize(r.PostForm.Get("username"))).Scan(&owner, &storedHash, &status, &version)
	hash := []byte(storedHash)
	if errors.Is(err, pgx.ErrNoRows) {
		hash = i.dummy
	} else if err != nil {
		fail(w, err)
		return
	}
	if bcrypt.CompareHashAndPassword(hash, []byte(r.PostForm.Get("password"))) != nil || status != "ACTIVE" {
		web.Error(w, http.StatusUnauthorized)
		return
	}
	token := rand.Text() + rand.Text()
	tokenHash := sha256.Sum256([]byte(token))
	result, err := i.db.Exec(r.Context(), `insert into auth_session(owner_id, token_hash, device_name, credential_version, expires_at)
		select id, $2, $3, updated_at, now()+interval '30 days'
		from app_user where id=$1 and status='ACTIVE' and updated_at=$4`,
		owner, tokenHash[:], deviceName(r), version)
	if err != nil {
		fail(w, err)
		return
	}
	if result.RowsAffected() != 1 {
		web.Error(w, http.StatusUnauthorized)
		return
	}
	i.setCookie(w, sessionCookie, token, int(idle.Seconds()))
	i.setCookie(w, i.csrfName(), "", -1)
	w.WriteHeader(http.StatusNoContent)
}

func (i *Identity) me(w http.ResponseWriter, _ *http.Request, session Session) {
	w.Header().Set("Cache-Control", "no-store")
	web.JSON(w, http.StatusOK, map[string]string{"id": session.Owner.String(), "sessionKey": session.ID.String()})
}

func (i *Identity) activity(w http.ResponseWriter, r *http.Request, session Session) {
	command, err := i.db.Exec(r.Context(), `update auth_session set last_activity_at=now(), expires_at=now()+interval '30 days'
		where id=$1 and owner_id=$2::uuid and expires_at > now()`, session.ID, session.Owner)
	if err != nil {
		fail(w, err)
		return
	}
	if command.RowsAffected() != 1 {
		web.Error(w, http.StatusUnauthorized)
		return
	}
	cookie, _ := r.Cookie(sessionCookie)
	i.setCookie(w, sessionCookie, cookie.Value, int(idle.Seconds()))
	w.WriteHeader(http.StatusNoContent)
}

func (i *Identity) logout(w http.ResponseWriter, r *http.Request, session Session) {
	if _, err := i.db.Exec(r.Context(), "delete from auth_session where id=$1 and owner_id=$2", session.ID, session.Owner); err != nil {
		fail(w, err)
		return
	}
	i.setCookie(w, sessionCookie, "", -1)
	i.setCookie(w, i.csrfName(), "", -1)
	w.WriteHeader(http.StatusNoContent)
}

type device struct {
	ID             string    `json:"id"`
	Name           string    `json:"name"`
	SignedInAt     time.Time `json:"signedInAt"`
	LastActivityAt time.Time `json:"lastActivityAt"`
	Current        bool      `json:"current"`
}

func (i *Identity) sessions(w http.ResponseWriter, r *http.Request, session Session) {
	rows, err := i.db.Query(r.Context(), `select id, device_name, signed_in_at, last_activity_at, id=$2
		from auth_session where owner_id=$1 and expires_at > now() order by id=$2 desc, last_activity_at desc, id`,
		session.Owner, session.ID)
	if err != nil {
		fail(w, err)
		return
	}
	defer rows.Close()
	devices := make([]device, 0)
	for rows.Next() {
		var id pgtype.UUID
		var item device
		if err := rows.Scan(&id, &item.Name, &item.SignedInAt, &item.LastActivityAt, &item.Current); err != nil {
			fail(w, err)
			return
		}
		item.ID = id.String()
		devices = append(devices, item)
	}
	if err := rows.Err(); err != nil {
		fail(w, err)
		return
	}
	w.Header().Set("Cache-Control", "no-store")
	web.JSON(w, http.StatusOK, devices)
}

func (i *Identity) revoke(w http.ResponseWriter, r *http.Request, session Session) {
	var target pgtype.UUID
	if err := target.Scan(r.PathValue("id")); err != nil {
		web.Error(w, http.StatusNotFound)
		return
	}
	if target == session.ID {
		web.Error(w, http.StatusBadRequest)
		return
	}
	count, err := i.removeSessions(r.Context(), session.Owner, target, session.ID)
	if err != nil {
		fail(w, err)
		return
	}
	if count != 1 {
		web.Error(w, http.StatusNotFound)
		return
	}
	w.WriteHeader(http.StatusNoContent)
}

func (i *Identity) revokeOthers(w http.ResponseWriter, r *http.Request, session Session) {
	count, err := i.removeSessions(r.Context(), session.Owner, pgtype.UUID{}, session.ID)
	if err != nil {
		fail(w, err)
		return
	}
	web.JSON(w, http.StatusOK, map[string]int64{"count": count})
}

func deviceName(r *http.Request) string {
	model := strings.TrimSpace(strings.Map(func(ch rune) rune {
		if unicode.IsControl(ch) || unicode.Is(unicode.Cf, ch) {
			return ' '
		}
		return ch
	}, r.Header.Get("X-Dayora-Android-Model")))
	if chars := []rune(model); len(chars) > 0 {
		return strings.TrimSpace(string(chars[:min(72, len(chars))])) + " · Android"
	}
	agent := r.UserAgent()
	os := firstMatch(agent, [][2]string{{"Android", "Android"}, {"iPhone", "iOS"}, {"iPad", "iOS"}, {"Windows", "Windows"}, {"Macintosh", "macOS"}, {"Linux", "Linux"}})
	browser := firstMatch(agent, [][2]string{{"Edg", "Edge"}, {"OPR/", "Opera"}, {"Firefox/", "Firefox"}, {"FxiOS/", "Firefox"}, {"Chrome/", "Chrome"}, {"CriOS/", "Chrome"}, {"Safari/", "Safari"}})
	switch {
	case os != "" && browser != "":
		return browser + " · " + os
	case browser != "":
		return browser
	case os != "":
		return os
	default:
		return "Unknown device"
	}
}

func firstMatch(value string, choices [][2]string) string {
	for _, choice := range choices {
		if strings.Contains(value, choice[0]) {
			return choice[1]
		}
	}
	return ""
}

func fail(w http.ResponseWriter, err error) {
	slog.Error("identity request failed", "error", err)
	web.Error(w, http.StatusInternalServerError)
}

func (i *Identity) removeSessions(ctx context.Context, owner, target, current pgtype.UUID) (int64, error) {
	var removed int64
	err := pgx.BeginFunc(ctx, i.db, func(tx pgx.Tx) error {
		if err := postgres.LockAccount(ctx, tx, owner); err != nil {
			return err
		}
		if _, err := tx.Exec(ctx, `insert into push_job(job_key,owner_id,payload,token,token_platform)
			select 'revoke:'||a.id::text||':'||t.token_key,a.owner_id,jsonb_build_object('type','session_revoked','sessionKey',a.id::text),t.token,t.platform
			from auth_session a join push_device_token t on t.login_session_id=a.id and t.owner_id=a.owner_id
			where a.owner_id=$1 and a.id<>$3 and ($2::uuid is null or a.id=$2) and a.expires_at>now()
			on conflict do nothing`, owner, target, current); err != nil {
			return err
		}
		tag, err := tx.Exec(ctx, `delete from auth_session where owner_id=$1 and id<>$3 and ($2::uuid is null or id=$2) and expires_at>now()`, owner, target, current)
		removed = tag.RowsAffected()
		return err
	})
	return removed, err
}

func CleanupSessions(ctx context.Context, db *pgxpool.Pool) {
	tick := time.NewTicker(time.Minute)
	defer tick.Stop()
	for {
		select {
		case <-ctx.Done():
			return
		case <-tick.C:
			_, err := db.Exec(ctx, `delete from auth_session where id in (
			select id from auth_session where expires_at<=now() order by expires_at limit 1000 for update skip locked)`)
			if err != nil && ctx.Err() == nil {
				slog.Warn("clean expired sessions", "error", err)
			}
		}
	}
}
