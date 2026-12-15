package activity

import (
	"context"
	"errors"
	"net/http"
	"slices"
	"strconv"
	"time"

	"dev.agussuhardi.dayora/internal/focus"
	"dev.agussuhardi.dayora/internal/identity"
	"dev.agussuhardi.dayora/internal/web"
	"github.com/jackc/pgx/v5"
	"github.com/jackc/pgx/v5/pgtype"
)

type schedule struct {
	Timezone string  `json:"timezone"`
	StartsAt string  `json:"startsAt"`
	EndsAt   string  `json:"endsAt"`
	Weekdays []int16 `json:"weekdays"`
}
type rule struct {
	ID            pgtype.UUID `json:"id"`
	DeviceID      pgtype.UUID `json:"deviceId"`
	TargetType    string      `json:"targetType"`
	Target        string      `json:"target"`
	Mode          string      `json:"mode"`
	Enabled       bool        `json:"enabled"`
	Until         *time.Time  `json:"until"`
	Schedule      *schedule   `json:"schedule"`
	LimitSeconds  *int        `json:"limitSeconds"`
	LimitTimezone *string     `json:"limitTimezone"`
	Revision      int64       `json:"revision"`
}
type ruleInput struct {
	rule
	Enabled *bool `json:"enabled"`
}

const ruleColumns = "id,device_id,target_type,target,mode,enabled,until_at,timezone,starts_at,ends_at,weekdays,limit_seconds,revision"
const ruleScope = " where owner_id=$1 and device_id=$2 and target=$3 and target_type='APP' and mode='DAILY_LIMIT'"

type scanRow interface{ Scan(...any) error }

func scanRule(row scanRow) (out rule, err error) {
	var zone *string
	var start, end pgtype.Time
	var weekdays []int16
	err = row.Scan(&out.ID, &out.DeviceID, &out.TargetType, &out.Target, &out.Mode, &out.Enabled, &out.Until,
		&zone, &start, &end, &weekdays, &out.LimitSeconds, &out.Revision)
	if err == nil && out.Mode == "SCHEDULE" && zone != nil {
		out.Schedule = &schedule{*zone, clockString(start), clockString(end), weekdays}
	}
	if out.Mode == "DAILY_LIMIT" {
		out.LimitTimezone = zone
	}
	return
}

func clockString(t pgtype.Time) string {
	return time.UnixMicro(t.Microseconds).UTC().Format("15:04:05")
}
func parseClock(raw string) (pgtype.Time, error) {
	for _, layout := range []string{"15:04:05", "15:04"} {
		t, err := time.Parse(layout, raw)
		if err == nil && t.Nanosecond() == 0 {
			return pgtype.Time{Microseconds: int64(t.Hour()*3600+t.Minute()*60+t.Second()) * 1e6, Valid: true}, nil
		}
	}
	return pgtype.Time{}, invalid
}
func readRules(ctx context.Context, db queryer, sql string, args ...any) ([]rule, error) {
	rows, err := db.Query(ctx, "select "+ruleColumns+" from activity_rule "+sql, args...)
	if err != nil {
		return nil, err
	}
	return pgx.CollectRows(rows, func(row pgx.CollectableRow) (rule, error) { return scanRule(row) })
}
func (s Service) rules(w http.ResponseWriter, r *http.Request, a identity.Session) {
	items, err := readRules(r.Context(), s.DB, "where owner_id=$1 order by id", a.Owner)
	reply(w, 200, items, err)
}

func (s Service) writeRule(w http.ResponseWriter, r *http.Request, a identity.Session) {
	var in ruleInput
	var id pgtype.UUID
	var revision int64
	var err error
	code := 201
	if r.Method != http.MethodPost {
		id, err = pathID(r)
		if err != nil {
			reply(w, 0, nil, err)
			return
		}
		revision, err = strconv.ParseInt(r.URL.Query().Get("baseRevision"), 10, 64)
		if err != nil {
			reply(w, 0, nil, invalid)
			return
		}
		code = 200
	}
	if r.Method == http.MethodDelete {
		code = 204
	} else if web.Decode(w, r, &in, 8192) != nil {
		reply(w, 0, nil, invalid)
		return
	}
	ctx := r.Context()
	var item rule
	err = s.lock(ctx, a.Owner, func(tx pgx.Tx) error {
		if r.Method == http.MethodDelete {
			tag, err := tx.Exec(ctx, "delete from activity_rule where owner_id=$1 and id=$2 and revision=$3", a.Owner, id, revision)
			if err != nil {
				return err
			}
			if tag.RowsAffected() == 0 {
				return ruleMissing(ctx, tx, a.Owner, id)
			}
			return nil
		}
		var err error
		item, err = saveRule(ctx, tx, a.Owner, id, revision, in)
		return err
	})
	reply(w, code, item, err)
}

func ruleMissing(ctx context.Context, db queryer, owner, id pgtype.UUID) error {
	_, err := scanRule(db.QueryRow(ctx, "select "+ruleColumns+" from activity_rule where owner_id=$1 and id=$2", owner, id))
	if err != nil {
		return err
	}
	return conflict
}

func saveRule(ctx context.Context, tx pgx.Tx, owner, id pgtype.UUID, revision int64, in ruleInput) (rule, error) {
	key, err := cleanTarget(in.TargetType, in.Target)
	mode := in.Mode
	if err != nil || in.TargetType == "DEVICE" || in.TargetType == "ACTIVITY" || in.Enabled == nil || !slices.Contains([]string{"BLOCK_NOW", "FOCUS", "DAILY_LIMIT", "SESSION_LIMIT", "SCHEDULE"}, mode) ||
		(mode == "SCHEDULE") != (in.Schedule != nil) || (mode == "DAILY_LIMIT" || mode == "SESSION_LIMIT") != (in.LimitSeconds != nil) ||
		in.LimitSeconds != nil && (*in.LimitSeconds < 1 || *in.LimitSeconds > 86400) || in.LimitTimezone != nil && mode != "DAILY_LIMIT" ||
		in.Until != nil && (mode != "BLOCK_NOW" || !validRange(lowerBound, *in.Until, 0)) {
		return rule{}, invalid
	}
	if in.DeviceID.Valid {
		if _, err := findDevice(ctx, tx, owner, in.DeviceID); err != nil {
			return rule{}, err
		}
	}
	var zone *string
	var start, end pgtype.Time
	var weekdays []int16
	if in.Schedule != nil {
		zone = &in.Schedule.Timezone
		start, err = parseClock(in.Schedule.StartsAt)
		if err != nil {
			return rule{}, err
		}
		end, err = parseClock(in.Schedule.EndsAt)
		if err != nil || start == end || len(in.Schedule.Weekdays) < 1 || len(in.Schedule.Weekdays) > 7 {
			return rule{}, invalid
		}
		weekdays = slices.Clone(in.Schedule.Weekdays)
		slices.Sort(weekdays)
		weekdays = slices.Compact(weekdays)
		if weekdays[0] < 1 || weekdays[len(weekdays)-1] > 7 {
			return rule{}, invalid
		}
	} else if mode == "DAILY_LIMIT" {
		value := "UTC"
		if in.LimitTimezone != nil {
			value = *in.LimitTimezone
		}
		zone = &value
	}
	if zone != nil {
		if _, err := time.LoadLocation(*zone); err != nil || *zone == "" || *zone == "Local" || len(*zone) > 64 {
			return rule{}, invalid
		}
	}
	args := []any{owner, in.DeviceID, in.TargetType, key, mode, *in.Enabled, in.Until, zone, start, end, weekdays, in.LimitSeconds}
	if !id.Valid {
		return scanRule(tx.QueryRow(ctx, `insert into activity_rule(id,owner_id,device_id,target_type,target,mode,enabled,until_at,timezone,starts_at,ends_at,weekdays,limit_seconds)
			values(gen_random_uuid(),$1,$2,$3,$4,$5,$6,$7,$8,$9,$10,$11,$12) returning `+ruleColumns, args...))
	}
	out, err := scanRule(tx.QueryRow(ctx, `update activity_rule set device_id=$2,target_type=$3,target=$4,mode=$5,enabled=$6,until_at=$7,
		timezone=$8,starts_at=$9,ends_at=$10,weekdays=$11,limit_seconds=$12,revision=revision+1
		where owner_id=$1 and id=$13 and revision=$14 returning `+ruleColumns, append(args, id, revision)...))
	if errors.Is(err, pgx.ErrNoRows) {
		err = ruleMissing(ctx, tx, owner, id)
	}
	return out, err
}

func (s Service) dailyLimit(w http.ResponseWriter, r *http.Request, a identity.Session) {
	id, err := pathID(r)
	key, keyErr := cleanTarget("APP", r.PathValue("app"))
	if err != nil || keyErr != nil {
		reply(w, 0, nil, invalid)
		return
	}
	remove := r.Method == http.MethodDelete
	var limit struct {
		LimitSeconds int
		Timezone     string
	}
	if !remove && (web.Decode(w, r, &limit, 8192) != nil || limit.LimitSeconds < 1 || limit.LimitSeconds > 86400 || limit.Timezone == "") {
		reply(w, 0, nil, invalid)
		return
	}
	ctx := r.Context()
	err = s.lock(ctx, a.Owner, func(tx pgx.Tx) error {
		if _, err := findDevice(ctx, tx, a.Owner, id); err != nil {
			return err
		}
		if remove {
			_, err := tx.Exec(ctx, "delete from activity_rule"+ruleScope, a.Owner, id, key)
			return err
		}
		items, err := readRules(ctx, tx, ruleScope+" order by id limit 1", a.Owner, id, key)
		if err != nil {
			return err
		}
		var existing rule
		if len(items) > 0 {
			existing = items[0]
			if _, err := tx.Exec(ctx, "delete from activity_rule"+ruleScope+" and id<>$4", a.Owner, id, key, existing.ID); err != nil {
				return err
			}
			if existing.Enabled && existing.LimitSeconds != nil && *existing.LimitSeconds == limit.LimitSeconds && existing.LimitTimezone != nil && *existing.LimitTimezone == limit.Timezone {
				return nil
			}
		}
		enabled := true
		_, err = saveRule(ctx, tx, a.Owner, existing.ID, existing.Revision, ruleInput{rule: rule{DeviceID: id, TargetType: "APP", Target: key,
			Mode: "DAILY_LIMIT", LimitSeconds: &limit.LimitSeconds, LimitTimezone: &limit.Timezone}, Enabled: &enabled})
		return err
	})
	reply(w, 204, nil, err)
}

func (s Service) policy(w http.ResponseWriter, r *http.Request, a identity.Session) {
	id, err := pathID(r)
	if err != nil {
		reply(w, 0, nil, err)
		return
	}
	w.Header().Set("Cache-Control", "no-store")
	ctx := r.Context()
	now := time.Now().UTC().Truncate(time.Microsecond)
	type effective struct {
		Rule               rule `json:"rule"`
		BlockingNow        bool `json:"blockingNow"`
		RequiresLocalUsage bool `json:"requiresLocalUsage"`
	}
	out := struct {
		DeviceID        pgtype.UUID `json:"deviceId"`
		SyncEnabled     bool        `json:"syncEnabled"`
		DeviceCreatedAt time.Time   `json:"deviceCreatedAt"`
		FirstRecordedAt *time.Time  `json:"firstRecordedAt"`
		EvaluatedAt     time.Time   `json:"evaluatedAt"`
		FocusRunning    bool        `json:"focusRunning"`
		Rules           []effective `json:"rules"`
		Exclusions      []target    `json:"exclusions"`
	}{DeviceID: id, EvaluatedAt: now, Rules: []effective{}, Exclusions: []target{}}
	err = s.lock(ctx, a.Owner, func(tx pgx.Tx) error {
		d, err := findDevice(ctx, tx, a.Owner, id)
		if err != nil {
			return err
		}
		out.SyncEnabled = d.SyncEnabled
		err = tx.QueryRow(ctx, `select d.created_at,
			(select min(e.started_at) from activity_event e where e.owner_id=d.owner_id and e.device_id=d.id
				and e.kind='USAGE' and not `+ExcludedEventSQL+`)
			from activity_device d where d.owner_id=$1 and d.id=$2`, a.Owner, id).Scan(&out.DeviceCreatedAt, &out.FirstRecordedAt)
		if err != nil {
			return err
		}
		out.Exclusions, err = listExcluded(ctx, tx, a.Owner)
		if err != nil {
			return err
		}
		out.FocusRunning, err = focus.FocusRunning(ctx, tx, a.Owner, now)
		if err != nil {
			return err
		}
		rules, err := readRules(ctx, tx, "where owner_id=$1 and (device_id is null or device_id=$2) order by id", a.Owner, id)
		if err != nil {
			return err
		}
		for _, r := range rules {
			out.Rules = append(out.Rules, effective{r, blocking(r, now, out.FocusRunning), r.Enabled && (r.Mode == "DAILY_LIMIT" || r.Mode == "SESSION_LIMIT")})
		}
		return nil
	})
	reply(w, 200, out, err)
}

func blocking(r rule, now time.Time, focusRunning bool) bool {
	if !r.Enabled {
		return false
	}
	switch r.Mode {
	case "BLOCK_NOW":
		return r.Until == nil || now.Before(*r.Until)
	case "FOCUS":
		return focusRunning
	case "SCHEDULE":
		if r.Schedule == nil {
			return false
		}
		loc, err := time.LoadLocation(r.Schedule.Timezone)
		if err != nil {
			return false
		}
		local := now.In(loc)
		clock := local.Format("15:04:05")
		start, end := r.Schedule.StartsAt, r.Schedule.EndsAt
		day := int16((int(local.Weekday())+6)%7 + 1)
		today := slices.Contains(r.Schedule.Weekdays, day)
		if start < end {
			return today && clock >= start && clock < end
		}
		return today && clock >= start || clock < end && slices.Contains(r.Schedule.Weekdays, (day+5)%7+1)
	}
	return false
}
