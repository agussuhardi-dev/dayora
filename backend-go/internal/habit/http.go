package habit

import (
	"context"
	"errors"
	"log/slog"
	"net/http"
	"strconv"
	"strings"
	"time"

	"dev.agussuhardi.dayora/internal/civil"
	"dev.agussuhardi.dayora/internal/identity"
	"dev.agussuhardi.dayora/internal/postgres"
	"dev.agussuhardi.dayora/internal/web"
	"github.com/jackc/pgx/v5"
	"github.com/jackc/pgx/v5/pgconn"
	"github.com/jackc/pgx/v5/pgtype"
	"github.com/jackc/pgx/v5/pgxpool"
)

type Habits struct{ DB *pgxpool.Pool }

type habitRecord struct {
	ID                 pgtype.UUID `json:"id"`
	Name               string      `json:"name"`
	Color              *string     `json:"color"`
	Frequency          string      `json:"frequency"`
	Weekdays           *string     `json:"weekdays"`
	Archived           bool        `json:"archived"`
	Revision           int64       `json:"revision"`
	CreatedAt          time.Time   `json:"createdAt"`
	UpdatedAt          time.Time   `json:"updatedAt"`
	Emoji              *string     `json:"emoji"`
	DailyTargetMinutes *int        `json:"dailyTargetMinutes"`
	PresetKey          *string     `json:"presetKey"`
}

type logRecord struct {
	HabitID   pgtype.UUID `json:"habitId"`
	Date      pgtype.Date `json:"date"`
	CreatedAt time.Time   `json:"createdAt"`
}

const habitColumns = "id,name,color,frequency,weekdays,archived,revision,created_at,updated_at,emoji,daily_target_minutes,preset_key"

type queryer interface {
	QueryRow(context.Context, string, ...any) pgx.Row
}

func (h Habits) Routes(mux *http.ServeMux, auth *identity.Identity) {
	for _, base := range []string{"/api/habits", "/api/workspaces/{workspaceId}/habits"} {
		mux.HandleFunc("GET "+base, auth.Require(h.list))
		mux.HandleFunc("POST "+base, auth.Require(h.writeHabit))
		mux.HandleFunc("PUT "+base+"/{id}", auth.Require(h.writeHabit))
		mux.HandleFunc("DELETE "+base+"/{id}", auth.Require(h.writeHabit))
		mux.HandleFunc("GET "+base+"/{id}/logs", auth.Require(h.logs))
		mux.HandleFunc("POST "+base+"/{id}/logs/{date}", auth.Require(h.writeLog))
		mux.HandleFunc("DELETE "+base+"/{id}/logs/{date}", auth.Require(h.writeLog))
		mux.HandleFunc("GET "+base+"/{id}/streak", auth.Require(h.streak))
		mux.HandleFunc("GET "+base+"/daily-progress", auth.Require(h.progress))
		for _, method := range []string{"GET", "PUT", "DELETE"} {
			mux.HandleFunc(method+" "+base+"/{id}/reminder", auth.Require(h.reminder))
		}
		mux.HandleFunc("GET "+base+"/{id}/goal", auth.Require(h.goal))
		mux.HandleFunc("PUT "+base+"/{id}/goal", auth.Require(h.goal))
		mux.HandleFunc("DELETE "+base+"/{id}/goal", auth.Require(h.goal))
	}
}

func (h Habits) lock(ctx context.Context, owner pgtype.UUID, fn func(pgx.Tx) error) error {
	return pgx.BeginFunc(ctx, h.DB, func(tx pgx.Tx) error {
		if err := postgres.LockAccount(ctx, tx, owner); err != nil {
			return err
		}
		return fn(tx)
	})
}

func findHabit(ctx context.Context, db queryer, owner, id pgtype.UUID) (item habitRecord, err error) {
	err = db.QueryRow(ctx, "select "+habitColumns+" from habit where owner_id=$1 and id=$2 and deleted_at is null", owner, id).
		Scan(&item.ID, &item.Name, &item.Color, &item.Frequency, &item.Weekdays, &item.Archived, &item.Revision,
			&item.CreatedAt, &item.UpdatedAt, &item.Emoji, &item.DailyTargetMinutes, &item.PresetKey)
	return
}

func (h Habits) list(w http.ResponseWriter, r *http.Request, s identity.Session) {
	if !workspaceAlias(r) {
		writeHabitReply(w, 0, nil, ErrInvalid)
		return
	}
	rows, err := h.DB.Query(r.Context(), "select "+habitColumns+" from habit where owner_id=$1 and deleted_at is null order by created_at,id", s.Owner)
	if err != nil {
		writeHabitReply(w, 0, nil, err)
		return
	}
	items, err := pgx.CollectRows(rows, pgx.RowToStructByPos[habitRecord])
	writeHabitReply(w, http.StatusOK, items, err)
}

func (h Habits) writeHabit(w http.ResponseWriter, r *http.Request, s identity.Session) {
	status := http.StatusCreated
	var id pgtype.UUID
	var revision int64
	var in Input
	ctx := r.Context()
	if !workspaceAlias(r) {
		writeHabitReply(w, 0, nil, ErrInvalid)
		return
	}
	if r.Method != http.MethodPost {
		var err error
		id, err = habitID(r)
		var revErr error
		revision, revErr = strconv.ParseInt(r.URL.Query().Get("baseRevision"), 10, 64)
		if err != nil || revErr != nil {
			writeHabitReply(w, 0, nil, ErrInvalid)
			return
		}
		if revision <= 0 {
			writeHabitReply(w, 0, nil, ErrConflict)
			return
		}
		status = http.StatusOK
	} else {
		revision = 0
	}
	if r.Method == http.MethodDelete {
		status = http.StatusNoContent
	} else if web.Decode(w, r, &in, 8192) != nil || !in.valid() {
		writeHabitReply(w, 0, nil, ErrInvalid)
		return
	}
	var item habitRecord
	err := h.lock(ctx, s.Owner, func(tx pgx.Tx) error {
		if status != http.StatusCreated {
			if _, err := findHabit(ctx, tx, s.Owner, id); err != nil {
				return err
			}
		}
		if status == http.StatusNoContent {
			return Delete(ctx, tx, s.Owner, id, revision)
		}
		saved, err := Save(ctx, tx, s.Owner, id, revision, in)
		if err != nil {
			return err
		}
		item, err = findHabit(ctx, tx, s.Owner, saved)
		return err
	})
	writeHabitReply(w, status, item, err)
}

func (h Habits) writeLog(w http.ResponseWriter, r *http.Request, s identity.Session) {
	id, idErr := habitID(r)
	date, err := dateValue(r.PathValue("date"))
	if idErr != nil || err != nil {
		writeHabitReply(w, 0, nil, ErrInvalid)
		return
	}
	ctx := r.Context()
	var log logRecord
	err = h.lock(ctx, s.Owner, func(tx pgx.Tx) error {
		if _, err := findHabit(ctx, tx, s.Owner, id); err != nil {
			return err
		}
		if r.Method == http.MethodDelete {
			return RemoveCheckIn(ctx, tx, s.Owner, id, date)
		}
		if err := RecordCheckIn(ctx, tx, s.Owner, id, date); err != nil {
			return err
		}
		return tx.QueryRow(ctx, `select habit_id,completed_date,created_at from habit_log
			where owner_id=$1 and habit_id=$2 and completed_date=$3`, s.Owner, id, date).
			Scan(&log.HabitID, &log.Date, &log.CreatedAt)
	})
	if r.Method == http.MethodDelete {
		writeHabitReply(w, http.StatusNoContent, nil, err)
		return
	}
	writeHabitReply(w, http.StatusOK, log, err)
}

func (h Habits) logs(w http.ResponseWriter, r *http.Request, s identity.Session) {
	id, idErr := habitID(r)
	from, fromErr := dateValue(r.URL.Query().Get("from"))
	to, toErr := dateValue(r.URL.Query().Get("to"))
	if idErr != nil || fromErr != nil || toErr != nil || to.Time.Before(from.Time) || to.Time.After(addCalendarYear(from.Time)) {
		writeHabitReply(w, 0, nil, ErrInvalid)
		return
	}
	ctx := r.Context()
	if _, err := findHabit(ctx, h.DB, s.Owner, id); err != nil {
		writeHabitReply(w, 0, nil, err)
		return
	}
	rows, err := h.DB.Query(ctx, `select habit_id,completed_date,created_at from habit_log where owner_id=$1
		and habit_id=$2 and completed_date between $3 and $4 order by completed_date`, s.Owner, id, from, to)
	if err != nil {
		writeHabitReply(w, 0, nil, err)
		return
	}
	logs, err := pgx.CollectRows(rows, pgx.RowToStructByPos[logRecord])
	writeHabitReply(w, http.StatusOK, logs, err)
}

func (h Habits) streak(w http.ResponseWriter, r *http.Request, s identity.Session) {
	id, err := habitID(r)
	if err != nil {
		writeHabitReply(w, 0, nil, err)
		return
	}
	date := calendarDate(time.Now())
	if requested := r.URL.Query().Get("date"); requested != "" {
		date, err = dateValue(requested)
		if err != nil {
			writeHabitReply(w, 0, nil, err)
			return
		}
	}
	ctx := r.Context()
	item, err := findHabit(ctx, h.DB, s.Owner, id)
	if err != nil {
		writeHabitReply(w, 0, nil, err)
		return
	}
	rows, err := h.DB.Query(ctx, "select completed_date from habit_log where owner_id=$1 and habit_id=$2 and completed_date<=$3 order by completed_date desc", s.Owner, id, date)
	if err != nil {
		writeHabitReply(w, 0, nil, err)
		return
	}
	defer rows.Close()
	scheduled := make(map[int]bool)
	if item.Weekdays != nil {
		for _, value := range strings.Split(*item.Weekdays, ",") {
			day, _ := strconv.Atoi(value)
			scheduled[day] = true
		}
	}
	count := 0
	for rows.Next() {
		var log time.Time
		if err := rows.Scan(&log); err != nil {
			writeHabitReply(w, 0, nil, err)
			return
		}
		if item.Frequency == "WEEKLY" && !scheduled[dayOfWeek(log)] {
			continue
		}
		for offset := 0; offset < 7 && item.Frequency == "WEEKLY" && !scheduled[dayOfWeek(date.Time)]; offset++ {
			date.Time = date.Time.AddDate(0, 0, -1)
		}
		if !date.Time.Equal(log) {
			break
		}
		count++
		date.Time = date.Time.AddDate(0, 0, -1)
	}
	writeHabitReply(w, http.StatusOK, map[string]int{"current": count}, rows.Err())
}

func (h Habits) progress(w http.ResponseWriter, r *http.Request, s identity.Session) {
	date, err := dateValue(r.URL.Query().Get("date"))
	if err != nil || !workspaceAlias(r) {
		writeHabitReply(w, 0, nil, ErrInvalid)
		return
	}
	ctx := r.Context()
	var timezone string
	if err := h.DB.QueryRow(ctx, "select timezone from app_user where id=$1", s.Owner).Scan(&timezone); err != nil {
		writeHabitReply(w, 0, nil, err)
		return
	}
	zone, err := time.LoadLocation(timezone)
	if err != nil {
		writeHabitReply(w, 0, nil, err)
		return
	}
	rows, err := h.DB.Query(ctx, `select habit_id,sum(floor(extract(epoch from least(ended_at,$3)-started_at))-
		floor(extract(epoch from greatest(started_at,$2)-started_at)))::bigint from habit_timer
		where owner_id=$1 and started_at<$3 and ended_at>$2 and ended_at-started_at>interval '3 minutes'
		group by habit_id order by habit_id`, s.Owner, civil.StartOfDay(date.Time, zone), civil.StartOfDay(date.Time.AddDate(0, 0, 1), zone))
	if err != nil {
		writeHabitReply(w, 0, nil, err)
		return
	}
	type progress struct {
		HabitID        pgtype.UUID `json:"habitId"`
		TrackedSeconds int64       `json:"trackedSeconds"`
	}
	items, err := pgx.CollectRows(rows, pgx.RowToStructByPos[progress])
	writeHabitReply(w, http.StatusOK, items, err)
}

func workspaceAlias(r *http.Request) bool {
	var id pgtype.UUID
	return r.PathValue("workspaceId") == "" || id.Scan(r.PathValue("workspaceId")) == nil
}

func habitID(r *http.Request) (pgtype.UUID, error) {
	var id pgtype.UUID
	if !workspaceAlias(r) || id.Scan(r.PathValue("id")) != nil {
		return id, ErrInvalid
	}
	return id, nil
}

func dateValue(raw string) (pgtype.Date, error) {
	value, err := time.Parse(time.DateOnly, raw)
	if err != nil {
		return pgtype.Date{}, ErrInvalid
	}
	return pgtype.Date{Time: value, Valid: true}, nil
}

func calendarDate(t time.Time) pgtype.Date {
	y, m, d := t.Date()
	return pgtype.Date{Time: time.Date(y, m, d, 0, 0, 0, 0, time.UTC), Valid: true}
}

func addCalendarYear(t time.Time) time.Time {
	next := t.AddDate(1, 0, 0)
	if t.Month() != next.Month() {
		next = next.AddDate(0, 0, -1)
	}
	return next
}

func dayOfWeek(t time.Time) int { return (int(t.Weekday())+6)%7 + 1 }

func writeHabitReply(w http.ResponseWriter, code int, item any, err error) {
	var pgErr *pgconn.PgError
	switch {
	case err == nil && code == http.StatusNoContent:
		w.WriteHeader(code)
	case err == nil:
		web.JSON(w, code, item)
	case errors.Is(err, ErrInvalid):
		web.Error(w, http.StatusBadRequest)
	case errors.Is(err, ErrConflict), errors.As(err, &pgErr) && strings.HasPrefix(pgErr.Code, "23"):
		web.Error(w, http.StatusConflict)
	case errors.Is(err, pgx.ErrNoRows):
		web.Error(w, http.StatusNotFound)
	default:
		slog.Error("habit request failed", "error", err)
		web.Error(w, http.StatusInternalServerError)
	}
}
