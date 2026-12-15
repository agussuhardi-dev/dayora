package activity

import (
	"context"
	"encoding/base64"
	"encoding/json"
	"errors"
	"net/http"
	"sort"
	"strconv"
	"strings"
	"time"

	"dev.agussuhardi.dayora/internal/civil"
	"dev.agussuhardi.dayora/internal/identity"
	"github.com/jackc/pgx/v5"
	"github.com/jackc/pgx/v5/pgtype"
)

type durations struct {
	TotalMillis        int64 `json:"totalMillis"`
	FocusMillis        int64 `json:"focusMillis"`
	HabitMillis        int64 `json:"habitMillis"`
	OutsideTimerMillis int64 `json:"outsideTimerMillis"`
	BlockedAttempts    int64 `json:"blockedAttempts"`
}

func (d *durations) scan() []any {
	return []any{&d.TotalMillis, &d.FocusMillis, &d.HabitMillis, &d.OutsideTimerMillis, &d.BlockedAttempts}
}

type bucket struct {
	Type      string    `json:"type"`
	Key       string    `json:"key"`
	Label     *string   `json:"label,omitempty"`
	PageTitle *string   `json:"pageTitle,omitempty"`
	Time      durations `json:"time"`
}
type item struct {
	event
	DeviceID pgtype.UUID `json:"deviceId"`
	Time     durations   `json:"time"`
}

const reportMax = 93 * 24 * time.Hour

// ReadReportFilter validates the device and category for account activity reports.
func ReadReportFilter(ctx context.Context, db queryer, owner pgtype.UUID, r *http.Request) ([]pgtype.UUID, *string, error) {
	id, err := filterID(r)
	if err != nil {
		return nil, nil, err
	}
	var scope []pgtype.UUID
	if group := r.URL.Query().Get("deviceGroupId"); group != "" {
		var groupID pgtype.UUID
		if id.Valid || groupID.Scan(group) != nil {
			return nil, nil, invalid
		}
		scope, err = groupDeviceIDs(ctx, db, owner, groupID)
		if err != nil {
			return nil, nil, err
		}
	} else if id.Valid {
		if _, err := findDevice(ctx, db, owner, id); err != nil {
			return nil, nil, err
		}
		scope = []pgtype.UUID{id}
	}
	value := r.URL.Query().Get("category")
	if value == "" {
		return scope, nil, nil
	}
	if !categoryValid(value) {
		return nil, nil, invalid
	}
	return scope, &value, nil
}

// InvalidReportFilter reports whether the account cannot use the requested filter.
func InvalidReportFilter(err error) bool {
	return errors.Is(err, invalid) || errors.Is(err, pgx.ErrNoRows)
}

func (s Service) timeline(w http.ResponseWriter, r *http.Request, a identity.Session) {
	from, to, err := parseRange(r, reportMax)
	if err != nil {
		reply(w, 0, nil, err)
		return
	}
	ctx := r.Context()
	scope, category, err := ReadReportFilter(ctx, s.DB, a.Owner, r)
	if err != nil {
		reply(w, 0, nil, err)
		return
	}
	size := 50
	if raw := r.URL.Query().Get("size"); raw != "" {
		size, err = strconv.Atoi(raw)
	}
	if err != nil || size < 1 || size > 200 {
		reply(w, 0, nil, invalid)
		return
	}
	var after *time.Time
	var deviceID, eventID pgtype.UUID
	if raw := r.URL.Query().Get("after"); raw != "" {
		v, err := base64.RawURLEncoding.DecodeString(raw)
		if err != nil {
			v, err = base64.URLEncoding.DecodeString(raw)
		}
		fields := strings.Split(string(v), ",")
		if len(raw) > 220 || err != nil || len(fields) != 3 {
			reply(w, 0, nil, invalid)
			return
		}
		at, err := time.Parse(time.RFC3339Nano, fields[0])
		if err != nil || !validRange(at, at.Add(time.Second), 0) || deviceID.Scan(fields[1]) != nil || eventID.Scan(fields[2]) != nil {
			reply(w, 0, nil, invalid)
			return
		}
		after = &at
	}
	rows, err := s.DB.Query(ctx, timelineSQL, a.Owner, scope, category, from, to, after, deviceID, eventID, size+1, r.URL.Query().Get("respectPrivacy") == "true")
	if err != nil {
		reply(w, 0, nil, err)
		return
	}
	data, err := pgx.CollectRows(rows, func(row pgx.CollectableRow) (out item, err error) {
		err = row.Scan(append([]any{&out.ID, &out.DeviceID, &out.Kind, &out.TargetType, &out.Target, &out.Application, &out.Category, &out.StartedAt, &out.EndedAt, &out.AppName, &out.PageTitle}, out.Time.scan()...)...)
		return
	})
	var next *string
	if len(data) > size {
		last := data[size-1]
		value := base64.RawURLEncoding.EncodeToString([]byte(last.StartedAt.UTC().Format(time.RFC3339Nano) + "," + last.DeviceID.String() + "," + last.ID.String()))
		next = &value
		data = data[:size]
	}
	reply(w, 200, map[string]any{"items": data, "nextCursor": next}, err)
}

func (s Service) report(w http.ResponseWriter, r *http.Request, a identity.Session) {
	q := r.URL.Query()
	from, fromErr := time.Parse(time.DateOnly, q.Get("from"))
	to, toErr := time.Parse(time.DateOnly, q.Get("to"))
	if fromErr != nil || toErr != nil || to.Before(from) || !to.Before(from.AddDate(0, 0, 92)) {
		reply(w, 0, nil, invalid)
		return
	}
	ctx := r.Context()
	scope, category, err := ReadReportFilter(ctx, s.DB, a.Owner, r)
	if err != nil {
		reply(w, 0, nil, err)
		return
	}
	zoneName := q.Get("timezone")
	if zoneName == "" {
		if err := s.DB.QueryRow(ctx, "select timezone from app_user where id=$1", a.Owner).Scan(&zoneName); err != nil {
			reply(w, 0, nil, err)
			return
		}
	}
	zone, err := time.LoadLocation(zoneName)
	if err != nil || zoneName == "Local" {
		reply(w, 0, nil, invalid)
		return
	}
	start, end := civil.StartOfDay(from, zone), civil.StartOfDay(to.AddDate(0, 0, 1), zone)
	if !validRange(start, end, reportMax) {
		reply(w, 0, nil, invalid)
		return
	}
	var days []string
	var starts, ends []time.Time
	for d := from; !d.After(to); d = d.AddDate(0, 0, 1) {
		days = append(days, d.Format(time.DateOnly))
		starts = append(starts, civil.StartOfDay(d, zone))
		ends = append(ends, civil.StartOfDay(d.AddDate(0, 0, 1), zone))
	}
	rows, err := s.DB.Query(ctx, reportSQL, a.Owner, scope, category, start, end, days, starts, ends, q.Get("respectPrivacy") == "true")
	if err != nil {
		reply(w, 0, nil, err)
		return
	}
	buckets, err := pgx.CollectRows(rows, func(row pgx.CollectableRow) (b bucket, err error) {
		err = row.Scan(append([]any{&b.Type, &b.Key, &b.Label, &b.PageTitle}, b.Time.scan()...)...)
		return
	})
	if err != nil {
		reply(w, 0, nil, err)
		return
	}
	groups := map[string][]bucket{"devices": {}, "deviceGroups": {}, "targets": {}, "categories": {}, "days": {}, "states": {}}
	groupByType := map[string]string{"DEVICE": "devices", "DEVICE_GROUP": "deviceGroups", "APP": "targets", "DOMAIN": "targets", "FEATURE": "targets", "ACTIVITY": "targets", "CATEGORY": "categories", "DAY": "days", "STATE": "states"}
	var total durations
	for _, b := range buckets {
		if b.Type == "TOTAL" {
			total = b.Time
			continue
		}
		group := groupByType[b.Type]
		groups[group] = append(groups[group], b)
	}
	sort.Slice(groups["days"], func(i, j int) bool { return groups["days"][i].Key < groups["days"][j].Key })
	reply(w, 200, map[string]any{"from": q.Get("from"), "to": q.Get("to"), "timezone": zoneName, "total": total,
		"devices": groups["devices"], "deviceGroups": groups["deviceGroups"], "targets": groups["targets"], "categories": groups["categories"], "days": groups["days"], "states": groups["states"]}, nil)
}

func (s Service) coverage(w http.ResponseWriter, r *http.Request, a identity.Session) {
	day, dateErr := time.Parse(time.DateOnly, r.URL.Query().Get("date"))
	zoneName := r.URL.Query().Get("timezone")
	zone, zoneErr := time.LoadLocation(zoneName)
	if dateErr != nil || zoneErr != nil || zoneName == "" || zoneName == "Local" {
		reply(w, 0, nil, invalid)
		return
	}
	start, end := civil.StartOfDay(day, zone), civil.StartOfDay(day.AddDate(0, 0, 1), zone)
	if !validRange(start, end, reportMax) {
		reply(w, 0, nil, invalid)
		return
	}

	scope, category, err := ReadReportFilter(r.Context(), s.DB, a.Owner, r)
	if err != nil {
		reply(w, 0, nil, err)
		return
	}

	elapsedEnd := time.Now().UTC().Truncate(time.Microsecond)
	if elapsedEnd.After(end) {
		elapsedEnd = end
	} else if elapsedEnd.Before(start) {
		elapsedEnd = start
	}
	var out struct {
		StartsAt        time.Time       `json:"startsAt"`
		EndsAt          time.Time       `json:"endsAt"`
		ElapsedUntil    time.Time       `json:"elapsedUntil"`
		Details         json.RawMessage `json:"details"`
		DayMillis       int64           `json:"dayMillis"`
		ScreenMillis    int64           `json:"screenMillis"`
		TimerMillis     int64           `json:"timerMillis"`
		ManualMillis    int64           `json:"manualMillis"`
		UnknownMillis   int64           `json:"unknownMillis"`
		RemainingMillis int64           `json:"remainingMillis"`
		Gaps            []struct {
			From time.Time `json:"from"`
			To   time.Time `json:"to"`
		} `json:"gaps"`
	}
	out.StartsAt, out.EndsAt, out.ElapsedUntil = start, end, elapsedEnd
	out.DayMillis = end.Sub(start).Milliseconds()
	out.RemainingMillis = end.Sub(elapsedEnd).Milliseconds()
	err = s.DB.QueryRow(r.Context(), coverageSQL, a.Owner, scope, category, start, elapsedEnd, r.URL.Query().Get("detail") == "true").
		Scan(&out.ScreenMillis, &out.TimerMillis, &out.ManualMillis, &out.Gaps, &out.Details)
	out.UnknownMillis = out.DayMillis - out.RemainingMillis - out.ScreenMillis - out.TimerMillis - out.ManualMillis
	reply(w, 200, out, err)
}

func (s Service) contexts(w http.ResponseWriter, r *http.Request, a identity.Session) {
	from, to, err := parseRange(r, reportMax)
	if err != nil {
		reply(w, 0, nil, err)
		return
	}
	type timer struct {
		Context     string      `json:"context"`
		ID          pgtype.UUID `json:"id"`
		WorkspaceID pgtype.UUID `json:"workspaceId"`
		From        time.Time   `json:"from"`
		To          time.Time   `json:"to"`
	}
	rows, err := s.DB.Query(r.Context(), contextsSQL, a.Owner, from, to)
	if err != nil {
		reply(w, 0, nil, err)
		return
	}
	data, err := pgx.CollectRows(rows, pgx.RowToStructByPos[timer])
	reply(w, 200, data, err)
}
