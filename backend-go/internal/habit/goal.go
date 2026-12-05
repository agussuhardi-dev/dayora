package habit

import (
	"context"
	"net/http"
	"time"

	"dev.agussuhardi.dayora/internal/identity"
	"dev.agussuhardi.dayora/internal/web"
	"github.com/jackc/pgx/v5"
	"github.com/jackc/pgx/v5/pgtype"
)

type goalProgress struct {
	WeekStart        pgtype.Date `json:"weekStart"`
	WeekEndExclusive pgtype.Date `json:"weekEndExclusive"`
	EffectiveWeek    pgtype.Date `json:"effectiveWeek"`
	TargetCount      *int        `json:"targetCount"`
	CompletedCount   int         `json:"completedCount"`
	Reached          bool        `json:"reached"`
}

func (h Habits) goal(w http.ResponseWriter, r *http.Request, s identity.Session) {
	id, err := habitID(r)
	if err != nil {
		writeHabitReply(w, 0, nil, err)
		return
	}
	var in struct {
		TargetCount   *int
		EffectiveWeek *string
	}
	var selected pgtype.Date
	switch r.Method {
	case http.MethodPut:
		if web.Decode(w, r, &in, 8192) != nil || in.TargetCount == nil || *in.TargetCount < 1 || *in.TargetCount > 7 {
			writeHabitReply(w, 0, nil, ErrInvalid)
			return
		}
		if in.EffectiveWeek != nil {
			selected, err = dateValue(*in.EffectiveWeek)
		}
	case http.MethodDelete:
		if raw := r.URL.Query().Get("effectiveWeek"); raw != "" {
			selected, err = dateValue(raw)
		}
	default:
		if raw := r.URL.Query().Get("week"); raw != "" {
			selected, err = dateValue(raw)
		}
	}
	if err != nil {
		writeHabitReply(w, 0, nil, err)
		return
	}
	ctx := r.Context()
	var output goalProgress
	action := func(db queryer, tx pgx.Tx) error {
		var zone string
		err := db.QueryRow(ctx, `select u.timezone from habit h join app_user u on u.id=h.owner_id
			where h.owner_id=$1 and h.id=$2 and h.deleted_at is null`, s.Owner, id).Scan(&zone)
		if err != nil {
			return err
		}
		loc, err := time.LoadLocation(zone)
		if err != nil {
			return err
		}
		today := calendarDate(time.Now().In(loc))
		current := weekStart(today)
		if !selected.Valid {
			selected = current
		}
		if tx != nil {
			if selected.Time.Weekday() != time.Monday || selected.Time.Before(current.Time) {
				return ErrInvalid
			}
			_, err = tx.Exec(ctx, `insert into habit_goal(owner_id,habit_id,effective_week,target_count) values($1,$2,$3,$4)
				on conflict(habit_id,effective_week) do update set target_count=excluded.target_count,updated_at=now()
				where habit_goal.target_count is distinct from excluded.target_count`, s.Owner, id, selected, in.TargetCount)
			if err != nil || r.Method == http.MethodDelete {
				return err
			}
		}
		output, err = readGoal(ctx, db, s.Owner, id, weekStart(selected), today)
		return err
	}
	if r.Method == http.MethodGet {
		err = action(h.DB, nil)
	} else {
		err = h.lock(ctx, s.Owner, func(tx pgx.Tx) error { return action(tx, tx) })
	}
	status := http.StatusOK
	if r.Method == http.MethodDelete {
		status = http.StatusNoContent
	}
	writeHabitReply(w, status, output, err)
}

func weekStart(day pgtype.Date) pgtype.Date {
	day.Time = day.Time.AddDate(0, 0, 1-dayOfWeek(day.Time))
	return day
}

func readGoal(ctx context.Context, db queryer, owner, id pgtype.UUID, start, today pgtype.Date) (goalProgress, error) {
	item := goalProgress{WeekStart: start, WeekEndExclusive: pgtype.Date{Time: start.Time.AddDate(0, 0, 7), Valid: true}}
	err := db.QueryRow(ctx, `select goal.effective_week,goal.target_count,
		(select count(*) from habit_log where owner_id=$1 and habit_id=$2 and completed_date >= $3 and completed_date < $4 and completed_date <= $5)
		from (select true) as input left join lateral(select effective_week,target_count from habit_goal
		where owner_id=$1 and habit_id=$2 and effective_week<=$3 order by effective_week desc limit 1) goal on true`,
		owner, id, start, item.WeekEndExclusive, today).Scan(&item.EffectiveWeek, &item.TargetCount, &item.CompletedCount)
	item.Reached = item.TargetCount != nil && item.CompletedCount >= *item.TargetCount
	return item, err
}
