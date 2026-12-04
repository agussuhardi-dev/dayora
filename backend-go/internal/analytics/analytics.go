package analytics

import (
	"context"
	"errors"
	"log/slog"
	"net/http"
	"strings"
	"time"

	"dayora.app/backend/internal/civil"
	"dayora.app/backend/internal/web"
	"github.com/jackc/pgx/v5/pgtype"
	"github.com/jackc/pgx/v5/pgxpool"
)

type metrics struct {
	FocusSeconds      int64 `json:"focusSeconds"`
	CompletedSessions int64 `json:"completedSessions"`
	CompletedTasks    int64 `json:"completedTasks"`
	CompletedHabits   int64 `json:"completedHabits"`
	ManualSeconds     int64 `json:"manualSeconds"`
	HabitSeconds      int64 `json:"habitSeconds"`
}

type reportRow struct {
	Date string `json:"date"`
	metrics
}

type Handler struct {
	DB *pgxpool.Pool
}

var errInvalid = errors.New("invalid analytics filter")

func (h Handler) Serve(w http.ResponseWriter, r *http.Request, owner pgtype.UUID, daily bool) {
	rows, err := h.report(r.Context(), r, owner, daily)
	switch {
	case errors.Is(err, errInvalid):
		web.Error(w, http.StatusBadRequest)
	case err != nil:
		slog.Error("query analytics", "error", err)
		web.Error(w, http.StatusInternalServerError)
	case daily:
		web.JSON(w, http.StatusOK, rows)
	default:
		web.JSON(w, http.StatusOK, rows[0].metrics)
	}
}

func (h Handler) report(ctx context.Context, r *http.Request, owner pgtype.UUID, daily bool) ([]reportRow, error) {
	q := r.URL.Query()
	start, startErr := time.Parse(time.DateOnly, q.Get("from"))
	end, endErr := time.Parse(time.DateOnly, q.Get("to"))
	if startErr != nil || endErr != nil || end.Before(start) || end.After(start.AddDate(0, 0, 365)) {
		return nil, errInvalid
	}
	zone, err := reportZone(q.Get("timezone"))
	if err != nil {
		return nil, errInvalid
	}

	var workspace pgtype.UUID
	if value := q.Get("workspaceId"); value != "" {
		if err := workspace.Scan(value); err != nil {
			return nil, errInvalid
		}
		var available bool
		err := h.DB.QueryRow(ctx, "select exists(select 1 from workspace where owner_id=$1 and id=$2)", owner, workspace).Scan(&available)
		if err != nil {
			return nil, err
		}
		if !available {
			return nil, errInvalid
		}
	}

	startDates, endDates := []time.Time{start}, []time.Time{end}
	if daily {
		startDates, endDates = nil, nil
		for date := start; !date.After(end); date = date.AddDate(0, 0, 1) {
			startDates = append(startDates, date)
			endDates = append(endDates, date)
		}
	}

	from, to := make([]pgtype.Date, 0, len(startDates)), make([]pgtype.Date, 0, len(startDates))
	starts, ends := make([]time.Time, 0, len(startDates)), make([]time.Time, 0, len(startDates))
	for i, date := range startDates {
		from = append(from, pgtype.Date{Time: date, Valid: true})
		to = append(to, pgtype.Date{Time: endDates[i], Valid: true})
		starts = append(starts, civil.StartOfDay(date, zone))
		ends = append(ends, civil.StartOfDay(endDates[i].AddDate(0, 0, 1), zone))
	}
	rows, err := h.DB.Query(ctx, reportSQL, owner, workspace, from, to, starts, ends)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	result := make([]reportRow, 0, len(startDates))
	for rows.Next() {
		var row reportRow
		var date time.Time
		err := rows.Scan(&date, &row.FocusSeconds, &row.CompletedSessions, &row.CompletedTasks,
			&row.CompletedHabits, &row.ManualSeconds, &row.HabitSeconds)
		if err != nil {
			return nil, err
		}
		row.Date = date.Format(time.DateOnly)
		result = append(result, row)
	}
	if err := rows.Err(); err != nil {
		return nil, err
	}
	if len(result) != len(startDates) {
		return nil, errors.New("analytics query produced unexpected number of report periods")
	}
	return result, nil
}

func reportZone(name string) (*time.Location, error) {
	switch name {
	case "", "Z":
		return time.UTC, nil
	case "Local":
		return nil, errInvalid
	}
	for _, prefix := range []string{"UTC", "GMT", "UT", ""} {
		if !strings.HasPrefix(name, prefix+"+") && !strings.HasPrefix(name, prefix+"-") {
			continue
		}
		offset := strings.TrimPrefix(name, prefix)
		for _, layout := range []string{"-07:00:00", "-070000", "-07:00", "-0700", "-07", "-7"} {
			if parsed, err := time.Parse(layout, offset); err == nil {
				_, seconds := parsed.Zone()
				if seconds >= -18*3600 && seconds <= 18*3600 {
					return time.FixedZone(name, seconds), nil
				}
			}
		}
		return nil, errInvalid
	}
	if name == "UT" {
		return time.UTC, nil
	}
	return time.LoadLocation(name)
}

const reportSQL = `
select period.from_date, focus.seconds, focus.sessions, tasks.completed, habits.completed, manual.seconds, habit_time.seconds
from unnest($3::date[], $4::date[], $5::timestamptz[], $6::timestamptz[]) as period(from_date, to_date, start_at, end_at)
cross join lateral (
	select coalesce(sum(duration_seconds), 0) seconds, count(*) sessions
	from time_entry
	where owner_id = $1 and ($2::uuid is null or workspace_id = $2) and deleted_at is null and source = 'FOCUS'
	  and started_at >= period.start_at and started_at < period.end_at
) focus
cross join lateral (
	select count(*) completed
	from task
	where owner_id = $1 and ($2::uuid is null or workspace_id = $2) and deleted_at is null
	  and completed_at >= period.start_at and completed_at < period.end_at
) tasks
cross join lateral (
	select count(*) completed
	from habit_log
	where owner_id = $1 and completed_date between period.from_date and period.to_date
) habits
cross join lateral (
	select coalesce(sum(floor(extract(epoch from least(ended_at, period.end_at) - started_at))
	  - floor(extract(epoch from greatest(started_at, period.start_at) - started_at))), 0) seconds
	from time_entry
	where owner_id = $1 and ($2::uuid is null or workspace_id = $2) and deleted_at is null and source = 'MANUAL'
	  and started_at < period.end_at and ended_at > period.start_at
) manual
cross join lateral (
	select coalesce(sum(floor(extract(epoch from least(ended_at, period.end_at) - started_at))
	  - floor(extract(epoch from greatest(started_at, period.start_at) - started_at))), 0) seconds
	from habit_timer
	where owner_id = $1 and started_at < period.end_at and ended_at > period.start_at
	  and ended_at - started_at > interval '3 minutes'
) habit_time
order by period.from_date`
