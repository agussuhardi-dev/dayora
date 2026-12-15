package habit

import (
	"context"
	"errors"
	"net/http"
	"time"

	"dev.agussuhardi.dayora/internal/civil"
	"dev.agussuhardi.dayora/internal/identity"
	"dev.agussuhardi.dayora/internal/web"
	"github.com/jackc/pgx/v5"
	"github.com/jackc/pgx/v5/pgtype"
)

type Counter struct {
	Habits
	PauseFocus func(context.Context, pgx.Tx, pgtype.UUID, time.Time) error
}

type counterEntry struct {
	ID          pgtype.UUID `json:"id"`
	HabitID     pgtype.UUID `json:"habitId"`
	Name        string      `json:"name"`
	StartedAt   time.Time   `json:"startedAt"`
	EndedAt     *time.Time  `json:"endedAt"`
	Date        pgtype.Date `json:"date"`
	CheckedIn   bool        `json:"checkedIn"`
	Source      string      `json:"source"`
	GoalAlarmAt *time.Time  `json:"goalAlarmAt"`
	Counted     bool        `json:"counted"`
}

const counterQuery = `select t.id,t.habit_id,h.name,t.started_at,t.ended_at,(t.ended_at at time zone u.timezone)::date,
	exists(select 1 from habit_log l where l.owner_id=t.owner_id and l.habit_id=t.habit_id and l.completed_date=(t.ended_at at time zone u.timezone)::date),
	t.source,t.goal_alarm_at,coalesce(t.ended_at-t.started_at>interval '3 minutes',false)
	from habit_timer t join habit h on (h.owner_id,h.id)=(t.owner_id,t.habit_id)
	join app_user u on u.id=t.owner_id where t.owner_id=$1`

func (c Counter) Routes(mux *http.ServeMux, auth *identity.Identity) {
	const base = "/api/habit-counter"
	mux.HandleFunc("GET "+base, auth.Require(c.status))
	mux.HandleFunc("POST "+base, auth.Require(c.start))
	mux.HandleFunc("POST "+base+"/detected-sleep", auth.Require(c.sleep))
	mux.HandleFunc("POST "+base+"/{id}/finish", auth.Require(func(w http.ResponseWriter, r *http.Request, a identity.Session) { c.finish(w, r, a, false) }))
	mux.HandleFunc("POST "+base+"/{id}/check-in", auth.Require(func(w http.ResponseWriter, r *http.Request, a identity.Session) { c.finish(w, r, a, true) }))
}

func (c Counter) status(w http.ResponseWriter, r *http.Request, s identity.Session) {
	w.Header().Set("Cache-Control", "no-store")
	var output struct {
		Current     *counterEntry `json:"current"`
		Latest      *counterEntry `json:"latest"`
		EpochMillis int64         `json:"epochMillis"`
	}
	entry, err := scanCounter(c.DB.QueryRow(r.Context(), counterQuery+" order by (t.ended_at is null) desc,t.started_at desc,t.id desc limit 1", s.Owner))
	switch {
	case errors.Is(err, pgx.ErrNoRows):
		err = nil
	case err == nil && entry.EndedAt == nil:
		output.Current = &entry
	case err == nil:
		output.Latest = &entry
	}
	output.EpochMillis = time.Now().UnixMilli()
	writeHabitReply(w, http.StatusOK, output, err)
}

func (c Counter) start(w http.ResponseWriter, r *http.Request, s identity.Session) {
	var in struct{ HabitID pgtype.UUID }
	if web.Decode(w, r, &in, 8192) != nil || !in.HabitID.Valid {
		writeHabitReply(w, 0, nil, ErrInvalid)
		return
	}
	ctx := r.Context()
	var entry counterEntry
	err := c.lock(ctx, s.Owner, func(tx pgx.Tx) error {
		active, err := scanCounter(tx.QueryRow(ctx, counterQuery+" and t.ended_at is null", s.Owner))
		switch {
		case err == nil && active.HabitID == in.HabitID:
			entry = active
			return nil
		case err == nil:
			return ErrConflict
		case !errors.Is(err, pgx.ErrNoRows):
			return err
		}
		h, err := findHabit(ctx, tx, s.Owner, in.HabitID)
		if err != nil {
			return err
		}
		if h.Archived {
			return pgx.ErrNoRows
		}
		now := time.Now().UTC().Truncate(time.Microsecond)
		if err := c.PauseFocus(ctx, tx, s.Owner, now); err != nil {
			return err
		}
		var alarm *time.Time
		if h.DailyTargetMinutes != nil {
			at := now.Add(time.Duration(*h.DailyTargetMinutes) * time.Minute)
			alarm = &at
		}
		var id pgtype.UUID
		err = tx.QueryRow(ctx, `insert into habit_timer(id,owner_id,habit_id,started_at,goal_alarm_at)
			values(gen_random_uuid(),$1,$2,$3,$4) returning id`, s.Owner, in.HabitID, now, alarm).Scan(&id)
		if err != nil {
			return err
		}
		entry, err = scanCounter(tx.QueryRow(ctx, counterQuery+" and t.id=$2", s.Owner, id))
		return err
	})
	writeHabitReply(w, http.StatusOK, entry, err)
}

func (c Counter) finish(w http.ResponseWriter, r *http.Request, s identity.Session, explicitCheckIn bool) {
	id, err := habitID(r)
	if err != nil {
		writeHabitReply(w, 0, nil, err)
		return
	}
	ctx := r.Context()
	var entry counterEntry
	err = c.lock(ctx, s.Owner, func(tx pgx.Tx) error {
		var err error
		entry, err = scanCounter(tx.QueryRow(ctx, counterQuery+" and t.id=$2", s.Owner, id))
		if err != nil {
			return err
		}
		if explicitCheckIn {
			if !entry.Counted {
				return ErrConflict
			}
			h, err := findHabit(ctx, tx, s.Owner, entry.HabitID)
			if err != nil {
				return err
			}
			if h.Archived {
				return pgx.ErrNoRows
			}
		} else {
			if entry.EndedAt != nil {
				return nil
			}
			if _, err := tx.Exec(ctx, "update habit_timer set ended_at=greatest(started_at,clock_timestamp()) where owner_id=$1 and id=$2", s.Owner, id); err != nil {
				return err
			}
			entry, err = scanCounter(tx.QueryRow(ctx, counterQuery+" and t.id=$2", s.Owner, id))
			if err != nil || !entry.Counted {
				return err
			}
		}
		if err := RecordCheckIn(ctx, tx, s.Owner, entry.HabitID, entry.Date); err != nil {
			return err
		}
		entry.CheckedIn = true
		return nil
	})
	writeHabitReply(w, http.StatusOK, entry, err)
}

func (c Counter) sleep(w http.ResponseWriter, r *http.Request, s identity.Session) {
	var in struct {
		StartedAt, EndedAt time.Time
		Source             string
	}
	now := time.Now()
	if web.Decode(w, r, &in, 8192) != nil || in.StartedAt.Before(now.Add(-72*time.Hour)) || in.EndedAt.After(now) ||
		in.EndedAt.Sub(in.StartedAt) < 3*time.Hour || in.EndedAt.Sub(in.StartedAt) > 12*time.Hour {
		writeHabitReply(w, 0, nil, ErrInvalid)
		return
	}
	if in.Source == "" {
		in.Source = "ANDROID_SLEEP_ESTIMATE"
	}
	if in.Source != "ANDROID_SLEEP_ESTIMATE" && in.Source != "IOS_HEALTHKIT" && in.Source != "WATCH_HEALTH_SERVICES" {
		writeHabitReply(w, 0, nil, ErrInvalid)
		return
	}
	ctx := r.Context()
	err := c.lock(ctx, s.Owner, func(tx pgx.Tx) error {
		var id pgtype.UUID
		var timezone string
		err := tx.QueryRow(ctx, `select h.id,u.timezone from habit h join app_user u on u.id=h.owner_id
			where h.owner_id=$1 and h.preset_key='SLEEP' and h.deleted_at is null and not h.archived`, s.Owner).Scan(&id, &timezone)
		if errors.Is(err, pgx.ErrNoRows) {
			return nil
		}
		if err != nil {
			return err
		}
		zone, err := time.LoadLocation(timezone)
		if err != nil {
			return err
		}
		date := calendarDate(in.EndedAt.In(zone))
		from, to := civil.StartOfDay(date.Time, zone), civil.StartOfDay(date.Time.AddDate(0, 0, 1), zone)
		var existing bool
		err = tx.QueryRow(ctx, `select exists(select 1 from habit_timer where owner_id=$1 and habit_id=$2 and
			((started_at<$4 and (ended_at is null or (ended_at>$3 and ended_at-started_at>interval '3 minutes')))
			 or (source in ('ANDROID_SLEEP_ESTIMATE','IOS_HEALTHKIT','WATCH_HEALTH_SERVICES') and ended_at>=$5 and ended_at<$6)))`,
			s.Owner, id, in.StartedAt, in.EndedAt, from, to).Scan(&existing)
		if err != nil || existing {
			return err
		}
		if _, err := tx.Exec(ctx, `insert into habit_timer(id,owner_id,habit_id,started_at,ended_at,source)
			values(gen_random_uuid(),$1,$2,$3,$4,$5)`, s.Owner, id, in.StartedAt, in.EndedAt, in.Source); err != nil {
			return err
		}
		return RecordCheckIn(ctx, tx, s.Owner, id, date)
	})
	writeHabitReply(w, http.StatusNoContent, nil, err)
}

func scanCounter(row pgx.Row) (item counterEntry, err error) {
	err = row.Scan(&item.ID, &item.HabitID, &item.Name, &item.StartedAt, &item.EndedAt, &item.Date, &item.CheckedIn, &item.Source, &item.GoalAlarmAt, &item.Counted)
	return
}
