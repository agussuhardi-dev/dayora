package activity

import (
	"bytes"
	"context"
	"crypto/sha256"
	"encoding/json"
	"errors"
	"log/slog"
	"net/http"
	"regexp"
	"slices"
	"strings"
	"time"
	"unicode"

	"dev.agussuhardi.dayora/internal/identity"
	"dev.agussuhardi.dayora/internal/postgres"
	"dev.agussuhardi.dayora/internal/web"
	"github.com/jackc/pgx/v5"
	"github.com/jackc/pgx/v5/pgtype"
	"github.com/jackc/pgx/v5/pgxpool"
	"golang.org/x/net/idna"
)

type Service struct{ DB *pgxpool.Pool }

var (
	invalid        = errors.New("invalid activity request")
	conflict       = errors.New("activity conflict")
	lowerBound     = time.Date(2000, 1, 1, 0, 0, 0, 0, time.UTC)
	upperBound     = time.Date(2200, 1, 1, 0, 0, 0, 0, time.UTC)
	appPattern      = regexp.MustCompile(`^[a-z0-9][a-z0-9._+-]*$`)
	domainPattern   = regexp.MustCompile(`^[a-z0-9-]+(?:\.[a-z0-9-]+)+$`)
	featurePattern  = regexp.MustCompile(`^[a-z0-9-]+(?:\.[a-z0-9-]+)+/[a-z0-9_-]+$`)
	activityPattern = regexp.MustCompile(`^[a-z0-9][a-z0-9_-]{0,63}$`)
)

func (s Service) Routes(mux *http.ServeMux, auth *identity.Identity) {
	s.agentRoutes(mux, auth)
	for pattern, handler := range map[string]func(http.ResponseWriter, *http.Request, identity.Session){
		"GET /api/activity/device-groups":                      s.deviceGroups,
		"POST /api/activity/device-groups":                     s.saveDeviceGroup,
		"PUT /api/activity/device-groups/{id}":                 s.saveDeviceGroup,
		"DELETE /api/activity/device-groups/{id}":              s.deleteDeviceGroup,
		"GET /api/activity/devices":                            s.devices,
		"PUT /api/activity/devices/{id}":                       s.saveDevice,
		"POST /api/activity/devices/{id}/events":               s.ingest,
		"DELETE /api/activity/history":                         s.purge,
		"GET /api/activity/exclusions":                         s.exclusions,
		"POST /api/activity/exclusions":                        s.exclusions,
		"DELETE /api/activity/exclusions":                      s.exclusions,
		"GET /api/activity/report":                             s.report,
		"GET /api/activity/coverage":                           s.coverage,
		"GET /api/activity/timeline":                           s.timeline,
		"GET /api/activity/contexts":                           s.contexts,
		"GET /api/activity/icons":                              s.icons,
		"GET /api/activity/site-icons/{domain}":                s.siteIcon,
		"GET /api/activity/devices/{id}/icons/missing":         s.missingIcons,
		"PUT /api/activity/devices/{id}/icons":                 s.saveIcons,
		"GET /api/activity/rules":                              s.rules,
		"POST /api/activity/rules":                             s.writeRule,
		"PUT /api/activity/rules/{id}":                         s.writeRule,
		"DELETE /api/activity/rules/{id}":                      s.writeRule,
		"GET /api/activity/devices/{id}/policy":                s.policy,
		"PUT /api/activity/devices/{id}/daily-limits/{app}":    s.dailyLimit,
		"DELETE /api/activity/devices/{id}/daily-limits/{app}": s.dailyLimit,
	} {
		mux.HandleFunc(pattern, auth.Require(handler))
	}
}

type device struct {
	ID          pgtype.UUID `json:"id"`
	Name        string      `json:"name"`
	Platform    string      `json:"platform"`
	SyncEnabled bool        `json:"syncEnabled"`
}

type target struct {
	TargetType string `json:"targetType"`
	Target     string `json:"target"`
}

type event struct {
	ID          pgtype.UUID `json:"id"`
	Kind        string      `json:"kind"`
	TargetType  string      `json:"targetType"`
	Target      string      `json:"target"`
	Application *string     `json:"application"`
	AppName     *string     `json:"appName,omitempty"`
	PageTitle   *string     `json:"pageTitle,omitempty"`
	Category    string      `json:"category"`
	StartedAt   time.Time   `json:"startedAt"`
	EndedAt     *time.Time  `json:"endedAt"`
}

type queryer interface {
	QueryRow(context.Context, string, ...any) pgx.Row
	Query(context.Context, string, ...any) (pgx.Rows, error)
}

func (s Service) lock(ctx context.Context, owner pgtype.UUID, fn func(pgx.Tx) error) error {
	return pgx.BeginFunc(ctx, s.DB, func(tx pgx.Tx) error {
		if err := postgres.LockAccount(ctx, tx, owner); err != nil {
			return err
		}
		return fn(tx)
	})
}

func scanDevice(row pgx.Row) (d device, err error) {
	err = row.Scan(&d.ID, &d.Name, &d.Platform, &d.SyncEnabled)
	return
}

func findDevice(ctx context.Context, db queryer, owner, id pgtype.UUID) (device, error) {
	return scanDevice(db.QueryRow(ctx, "select id,name,platform,sync_enabled from activity_device where owner_id=$1 and id=$2", owner, id))
}

func (s Service) devices(w http.ResponseWriter, r *http.Request, a identity.Session) {
	rows, err := s.DB.Query(r.Context(), `select d.id,d.name,d.platform,d.sync_enabled, latest.recorded_at
		from activity_device d left join lateral (
			select e.started_at recorded_at from activity_event e
			where e.owner_id=d.owner_id and e.device_id=d.id and e.kind='USAGE' and not `+ExcludedEventSQL+`
			order by e.started_at desc limit 1
		) latest on true where d.owner_id=$1 order by d.created_at,d.id`, a.Owner)
	if err != nil {
		reply(w, 0, nil, err)
		return
	}
	type deviceStatus struct {
		device
		LastRecordedAt *time.Time `json:"lastRecordedAt"`
	}
	items, err := pgx.CollectRows(rows, func(row pgx.CollectableRow) (d deviceStatus, err error) {
		err = row.Scan(&d.ID, &d.Name, &d.Platform, &d.SyncEnabled, &d.LastRecordedAt)
		return
	})
	reply(w, 200, items, err)
}

func (s Service) saveDevice(w http.ResponseWriter, r *http.Request, a identity.Session) {
	id, idErr := pathID(r)
	var in struct {
		Name, Platform string
		SyncEnabled    *bool
	}
	if idErr != nil || web.Decode(w, r, &in, 8192) != nil || strings.TrimSpace(in.Name) == "" || web.TextLength(in.Name) > 100 ||
		in.SyncEnabled == nil || !slices.Contains([]string{"ANDROID", "MACOS", "WINDOWS", "LINUX", "BROWSER", "WEAR_OS"}, in.Platform) {
		reply(w, 0, nil, invalid)
		return
	}
	ctx := r.Context()
	var item device
	err := s.lock(ctx, a.Owner, func(tx pgx.Tx) error {
		var err error
		item, err = scanDevice(tx.QueryRow(ctx, `insert into activity_device(owner_id,id,name,platform,sync_enabled) values($1,$2,$3,$4,$5)
			on conflict(owner_id,id) do update set name=excluded.name,platform=excluded.platform,sync_enabled=excluded.sync_enabled,updated_at=now()
			returning id,name,platform,sync_enabled`, a.Owner, id, strings.TrimSpace(in.Name), in.Platform, in.SyncEnabled))
		return err
	})
	reply(w, 200, item, err)
}

func (s Service) ingest(w http.ResponseWriter, r *http.Request, a identity.Session) {
	s.ingestEvents(w, r, a, false)
}

func (s Service) ingestAgent(w http.ResponseWriter, r *http.Request, a identity.Session) {
	s.ingestEvents(w, r, a, true)
}

func (s Service) ingestEvents(w http.ResponseWriter, r *http.Request, a identity.Session, desktopAgent bool) {
	id, idErr := pathID(r)
	var in struct{ Events []event }
	if idErr != nil || web.Decode(w, r, &in, 2<<20) != nil || len(in.Events) < 1 || len(in.Events) > 500 {
		reply(w, 0, nil, invalid)
		return
	}
	ctx := r.Context()
	now := time.Now().Add(30 * time.Second)
	for i := range in.Events {
		if err := normalize(&in.Events[i], now); err != nil {
			reply(w, 0, nil, err)
			return
		}
	}
	var out struct {
		Stored     int `json:"stored"`
		Duplicates int `json:"duplicates"`
		Ignored    int `json:"ignored"`
	}
	err := s.lock(ctx, a.Owner, func(tx pgx.Tx) error {
		d, err := findDevice(ctx, tx, a.Owner, id)
		if err != nil {
			return err
		}
		if !d.SyncEnabled {
			return conflict
		}
		exclusions, err := listExcluded(ctx, tx, a.Owner)
		if err != nil {
			return err
		}
		excluded := make(map[target]bool, len(exclusions))
		for _, entry := range exclusions {
			excluded[entry] = true
		}
		for _, e := range in.Events {
			if desktopAgent && e.Kind != "STATE" {
				prefix := strings.ToLower(d.Platform) + "."
				app := e.TargetType == "APP" && strings.HasPrefix(e.Target, prefix)
				site := e.TargetType == "DOMAIN" && e.Application != nil && strings.HasPrefix(*e.Application, prefix)
				if e.Kind != "USAGE" || (!app && !site) {
					return invalid
				}
			}
			if excluded[target{e.TargetType, e.Target}] || (e.Application != nil && excluded[target{"APP", *e.Application}]) {
				out.Ignored++
				continue
			}
			var purged bool
			err := tx.QueryRow(ctx, `select exists(select 1 from activity_purge where owner_id=$1 and (device_id is null or device_id=$2)
				and span && tstzrange($3::timestamptz,coalesce($4::timestamptz,$3::timestamptz),case when $4::timestamptz is null then '[]' else '[)' end))`,
				a.Owner, id, e.StartedAt, e.EndedAt).Scan(&purged)
			if err != nil {
				return err
			}
			if purged {
				out.Ignored++
				continue
			}
			if e.Kind == "USAGE" && (desktopAgent || e.TargetType == "APP" || e.TargetType == "ACTIVITY" || (e.TargetType == "DOMAIN" && e.Application != nil)) {
				duplicate, merged, err := compactUsageEvent(ctx, tx, a.Owner, id, e)
				if err != nil {
					return err
				}
				if duplicate {
					out.Duplicates++
					continue
				}
				if merged {
					out.Stored++
					continue
				}
			}
			tag, err := tx.Exec(ctx, `insert into activity_event(owner_id,device_id,id,kind,target_type,target,application,category,started_at,ended_at,app_name,page_title)
				values($1,$2,$3,$4,$5,$6,$7,$8,$9,$10,$11,$12) on conflict(owner_id,device_id,id) do nothing`,
				a.Owner, id, e.ID, e.Kind, e.TargetType, e.Target, e.Application, e.Category, e.StartedAt, e.EndedAt, e.AppName, e.PageTitle)
			if err != nil {
				return err
			}
			if tag.RowsAffected() == 1 {
				out.Stored++
				continue
			}
			var same bool
			err = tx.QueryRow(ctx, `select (kind,target_type,target,application,category,started_at,ended_at) is not distinct from
				($4::text,$5::text,$6::text,$7::text,$8::text,$9::timestamptz,$10::timestamptz)
				from activity_event where owner_id=$1 and device_id=$2 and id=$3`,
				a.Owner, id, e.ID, e.Kind, e.TargetType, e.Target, e.Application, e.Category, e.StartedAt, e.EndedAt).Scan(&same)
			if err != nil {
				return err
			}
			if !same {
				return conflict
			}
			out.Duplicates++
		}
		return nil
	})
	reply(w, 200, out, err)
}

func compactUsageEvent(ctx context.Context, tx pgx.Tx, owner, device pgtype.UUID, e event) (duplicate, merged bool, err error) {
	// The display name can change between client versions without changing the recorded interval.
	identity := e
	identity.AppName = nil
	payload, err := json.Marshal(identity)
	if err != nil {
		return false, false, err
	}
	fingerprint := sha256.Sum256(payload)
	tag, err := tx.Exec(ctx, `insert into activity_agent_receipt(owner_id,device_id,event_id,fingerprint)
		values($1,$2,$3,$4) on conflict do nothing`, owner, device, e.ID, fingerprint[:])
	if err != nil {
		return false, false, err
	}
	if tag.RowsAffected() == 0 {
		var existing []byte
		err = tx.QueryRow(ctx, `select fingerprint from activity_agent_receipt
			where owner_id=$1 and device_id=$2 and event_id=$3`, owner, device, e.ID).Scan(&existing)
		if err == nil && !bytes.Equal(existing, fingerprint[:]) {
			err = conflict
		}
		return err == nil, false, err
	}
	tag, err = tx.Exec(ctx, `update activity_event e set ended_at=$9,app_name=coalesce($10,app_name)
		where e.owner_id=$1 and e.device_id=$2 and e.id=(
			select p.id from activity_event p join activity_agent_receipt r
			  on r.owner_id=p.owner_id and r.device_id=p.device_id and r.event_id=p.id
			where p.owner_id=$1 and p.device_id=$2 and p.kind='USAGE' and p.ended_at>=($8::timestamptz - interval '30 seconds') and p.ended_at<=$8::timestamptz
			  and p.target_type=$4 and p.target=$5 and p.application is not distinct from $6::text
			  and p.category=$7 and p.page_title is not distinct from $11::text and $9::timestamptz<=p.started_at+interval '24 hours'
			  and not exists (select 1 from activity_event existing where existing.owner_id=$1
			    and existing.device_id=$2 and existing.id=$3)
			order by p.ended_at desc,p.started_at desc,p.id limit 1
		)`, owner, device, e.ID, e.TargetType, e.Target, e.Application, e.Category, e.StartedAt, e.EndedAt, e.AppName, e.PageTitle)
	return false, err == nil && tag.RowsAffected() > 0, err
}

func normalize(e *event, latest time.Time) error {
	var err error
	e.Target, err = cleanTarget(e.TargetType, e.Target)
	if err != nil || !e.ID.Valid || !slices.Contains([]string{"USAGE", "STATE", "BLOCKED"}, e.Kind) ||
		(e.Kind == "STATE") != (e.TargetType == "DEVICE") || (e.Kind != "BLOCKED") != (e.EndedAt != nil) {
		return invalid
	}
	e.StartedAt = e.StartedAt.UTC().Truncate(time.Microsecond)
	if e.StartedAt.Before(lowerBound) || e.StartedAt.After(latest) {
		return invalid
	}
	if e.EndedAt != nil {
		end := e.EndedAt.UTC().Truncate(time.Microsecond)
		if !end.After(e.StartedAt) || end.After(latest) || end.Sub(e.StartedAt) > 24*time.Hour {
			return invalid
		}
		e.EndedAt = &end
	}
	if e.Application != nil {
		if e.TargetType != "DOMAIN" && e.TargetType != "FEATURE" {
			return invalid
		}
		app, err := cleanTarget("APP", *e.Application)
		if err != nil {
			return err
		}
		e.Application = &app
	}
	if e.AppName != nil {
		name := strings.TrimSpace(*e.AppName)
		if name == "" || web.TextLength(name) > 200 || strings.ContainsAny(name, "\x00\r\n") {
			return invalid
		}
		e.AppName = &name
	}
	if e.PageTitle != nil {
		raw := *e.PageTitle
		e.PageTitle = nil
		if e.Kind == "USAGE" && (e.TargetType == "DOMAIN" || e.TargetType == "APP") {
			title := []rune(strings.Join(strings.FieldsFunc(raw, func(r rune) bool {
				return unicode.IsSpace(r) || unicode.IsControl(r)
			}), " "))
			if len(title) != 0 {
				normalized := string(title[:min(len(title), 160)])
				e.PageTitle = &normalized
			}
		}
	}
	if e.Category == "" {
		e.Category = "OTHER"
	}
	if !categoryValid(e.Category) {
		return invalid
	}
	return nil
}

func categoryValid(value string) bool {
	return slices.Contains([]string{"WORK", "STUDY", "COMMUNICATION", "SOCIAL", "ENTERTAINMENT", "EXERCISE", "REST", "OTHER"}, value)
}

func cleanTarget(kind, value string) (string, error) {
	if web.TextLength(value) > 253 {
		return "", invalid
	}
	value = strings.ToLower(strings.TrimSpace(value))
	var valid bool
	switch kind {
	case "APP":
		valid = appPattern.MatchString(value)
	case "DOMAIN":
		ascii, err := idna.Lookup.ToASCII(strings.TrimSuffix(value, "."))
		if err != nil {
			return "", invalid
		}
		value = ascii
		valid = domainPattern.MatchString(value)
	case "FEATURE":
		valid = featurePattern.MatchString(value)
	case "ACTIVITY":
		valid = activityPattern.MatchString(value)
	case "DEVICE":
		valid = slices.Contains([]string{"idle", "locked", "paused"}, value)
	}
	if !valid || len(value) > 253 {
		return "", invalid
	}
	return value, nil
}

func listExcluded(ctx context.Context, db queryer, owner pgtype.UUID) ([]target, error) {
	rows, err := db.Query(ctx, "select target_type,target from activity_exclusion where owner_id=$1 order by target_type,target", owner)
	if err != nil {
		return nil, err
	}
	return pgx.CollectRows(rows, pgx.RowToStructByPos[target])
}

func (s Service) exclusions(w http.ResponseWriter, r *http.Request, a identity.Session) {
	ctx := r.Context()
	if r.Method == http.MethodGet {
		items, err := listExcluded(ctx, s.DB, a.Owner)
		w.Header().Set("Cache-Control", "no-store")
		reply(w, 200, items, err)
		return
	}
	entry := target{r.URL.Query().Get("targetType"), r.URL.Query().Get("target")}
	if r.Method == http.MethodPost && web.Decode(w, r, &entry, 4096) != nil {
		reply(w, 0, nil, invalid)
		return
	}
	key, err := cleanTarget(entry.TargetType, entry.Target)
	if err != nil {
		reply(w, 0, nil, err)
		return
	}
	entry.Target = key
	err = s.lock(ctx, a.Owner, func(tx pgx.Tx) error {
		if r.Method == http.MethodPost {
			_, err := tx.Exec(ctx, "insert into activity_exclusion(owner_id,target_type,target) values($1,$2,$3) on conflict do nothing", a.Owner, entry.TargetType, key)
			return err
		}
		_, err := tx.Exec(ctx, "delete from activity_exclusion where owner_id=$1 and target_type=$2 and target=$3", a.Owner, entry.TargetType, key)
		return err
	})
	if r.Method == http.MethodPost {
		reply(w, 200, entry, err)
		return
	}
	reply(w, 204, nil, err)
}

func (s Service) purge(w http.ResponseWriter, r *http.Request, a identity.Session) {
	id, err := filterID(r)
	from, to := lowerBound, time.Now()
	q := r.URL.Query()
	if q.Get("from") != "" || q.Get("to") != "" {
		var rangeErr error
		from, to, rangeErr = parseRange(r, 0)
		if rangeErr != nil {
			reply(w, 0, nil, rangeErr)
			return
		}
	}
	if err != nil {
		reply(w, 0, nil, err)
		return
	}
	ctx := r.Context()
	var deleted int64
	err = s.lock(ctx, a.Owner, func(tx pgx.Tx) error {
		if id.Valid {
			if _, err := findDevice(ctx, tx, a.Owner, id); err != nil {
				return err
			}
		}
		if _, err := tx.Exec(ctx, `insert into activity_purge(owner_id,device_id,span) values($1,$2,tstzrange($3,$4,'[)'))`, a.Owner, id, from, to); err != nil {
			return err
		}
		err := tx.QueryRow(ctx, `with removed as (
			delete from activity_event where owner_id=$1 and ($2::uuid is null or device_id=$2::uuid)
			  and span && tstzrange($3,$4,'[)') returning *
		), remaining as (
			insert into activity_event(owner_id,device_id,id,kind,target_type,target,application,category,started_at,ended_at,app_name,page_title)
			select e.owner_id,e.device_id,gen_random_uuid(),e.kind,e.target_type,e.target,e.application,e.category,
			  lower(p.span),upper(p.span),e.app_name,e.page_title
			from removed e join activity_agent_receipt r on r.owner_id=e.owner_id and r.device_id=e.device_id and r.event_id=e.id
			cross join lateral unnest(tstzmultirange(e.span)-tstzmultirange(tstzrange($3,$4,'[)'))) p(span)
		) select count(*) from removed`, a.Owner, id, from, to).Scan(&deleted)
		if err != nil {
			return err
		}
		if deleted == 0 {
			return nil
		}
		_, err = tx.Exec(ctx, `delete from activity_app_icon i where owner_id=$1 and not exists(
			select 1 from activity_event e where e.owner_id=i.owner_id and `+appTarget+`=i.target)`, a.Owner)
		if err == nil {
			_, err = tx.Exec(ctx, `delete from activity_site_icon i where owner_id=$1 and not exists(
				select 1 from activity_event e where e.owner_id=i.owner_id and e.target_type='DOMAIN' and e.target=i.domain and e.kind='USAGE')`, a.Owner)
		}
		return err
	})
	reply(w, 200, map[string]int64{"deleted": deleted}, err)
}

func pathID(r *http.Request) (id pgtype.UUID, err error) {
	if id.Scan(r.PathValue("id")) != nil {
		return id, invalid
	}
	return id, nil
}
func filterID(r *http.Request) (id pgtype.UUID, err error) {
	if v := r.URL.Query().Get("deviceId"); v != "" && id.Scan(v) != nil {
		return id, invalid
	}
	return id, nil
}
func parseRange(r *http.Request, max time.Duration) (time.Time, time.Time, error) {
	from, err1 := time.Parse(time.RFC3339Nano, r.URL.Query().Get("from"))
	to, err2 := time.Parse(time.RFC3339Nano, r.URL.Query().Get("to"))
	if err1 != nil || err2 != nil || !validRange(from, to, max) {
		return from, to, invalid
	}
	return from, to, nil
}
func validRange(from, to time.Time, max time.Duration) bool {
	return !from.Before(lowerBound) && !to.After(upperBound) && to.After(from) && (max == 0 || to.Sub(from) <= max)
}
func reply(w http.ResponseWriter, status int, item any, err error) {
	switch {
	case err == nil && status == 204:
		w.WriteHeader(status)
	case err == nil:
		web.JSON(w, status, item)
	case errors.Is(err, invalid):
		web.Error(w, 400)
	case errors.Is(err, conflict):
		web.Error(w, 409)
	case errors.Is(err, pgx.ErrNoRows):
		web.Error(w, 404)
	default:
		slog.Error("activity request failed", "error", err)
		web.Error(w, 500)
	}
}
