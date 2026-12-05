package habit

import (
	"context"
	"errors"
	"log/slog"
	"net/http"
	"slices"
	"strconv"
	"strings"
	"time"

	"dev.agussuhardi.dayora/internal/identity"
	"dev.agussuhardi.dayora/internal/web"
	"github.com/jackc/pgx/v5"
	"github.com/jackc/pgx/v5/pgtype"
)

type reminder struct {
	LocalTime string `json:"localTime"`
	Timezone  string `json:"timezone"`
}

func (h Habits) reminder(w http.ResponseWriter, r *http.Request, a identity.Session) {
	id, err := habitID(r)
	if err != nil {
		writeHabitReply(w, 0, nil, err)
		return
	}
	ctx := r.Context()
	var out reminder
	var clock pgtype.Time
	code := 200
	switch r.Method {
	case http.MethodGet:
		err = h.DB.QueryRow(ctx, `select r.local_time,u.timezone from habit_reminder r
			join habit h on (h.owner_id,h.id)=(r.owner_id,r.habit_id) join app_user u on u.id=r.owner_id
			where r.owner_id=$1 and r.habit_id=$2 and h.deleted_at is null`, a.Owner, id).Scan(&clock, &out.Timezone)
	case http.MethodPut:
		var in struct{ LocalTime string }
		if web.Decode(w, r, &in, 8192) != nil {
			writeHabitReply(w, 0, nil, ErrInvalid)
			return
		}
		var wall time.Time
		if len(in.LocalTime) == 5 {
			wall, err = time.Parse("15:04", in.LocalTime)
		} else {
			wall, err = time.Parse("15:04:05", in.LocalTime)
		}
		if err != nil || wall.Second() != 0 || wall.Nanosecond() != 0 {
			writeHabitReply(w, 0, nil, ErrInvalid)
			return
		}
		clock = pgtype.Time{Microseconds: int64(wall.Hour()*60+wall.Minute()) * 60 * 1e6, Valid: true}
		err = h.lock(ctx, a.Owner, func(tx pgx.Tx) error {
			zone, err := habitZone(ctx, tx, a.Owner, id)
			if err != nil {
				return err
			}
			out.Timezone = zone.String()
			_, err = tx.Exec(ctx, `insert into habit_reminder(owner_id,habit_id,local_time,next_fire_at) values($1,$2,$3,$4)
				on conflict(habit_id) do update set local_time=excluded.local_time,next_fire_at=excluded.next_fire_at
				where habit_reminder.local_time is distinct from excluded.local_time`, a.Owner, id, clock, nextReminder(time.Now(), zone, clock))
			return err
		})
	default:
		code = 204
		err = h.lock(ctx, a.Owner, func(tx pgx.Tx) error {
			if _, err := habitZone(ctx, tx, a.Owner, id); err != nil {
				return err
			}
			_, err := tx.Exec(ctx, "delete from habit_reminder where owner_id=$1 and habit_id=$2", a.Owner, id)
			return err
		})
	}
	if clock.Valid {
		out.LocalTime = time.UnixMicro(clock.Microseconds).UTC().Format("15:04:05")
	}
	writeHabitReply(w, code, out, err)
}

func habitZone(ctx context.Context, db queryer, owner, id pgtype.UUID) (*time.Location, error) {
	var zone string
	err := db.QueryRow(ctx, `select u.timezone from habit h join app_user u on u.id=h.owner_id where h.owner_id=$1 and h.id=$2 and h.deleted_at is null`, owner, id).Scan(&zone)
	if err != nil {
		return nil, err
	}
	return time.LoadLocation(zone)
}

func nextReminder(now time.Time, zone *time.Location, clock pgtype.Time) time.Time {
	local := now.In(zone)
	date := calendarDate(local).Time
	at := func(day time.Time) time.Time {
		y, m, d := day.Date()
		hour := int(clock.Microseconds / 3600000000)
		minute := int(clock.Microseconds/60000000) % 60
		naive := time.Date(y, m, d, hour, minute, 0, 0, time.UTC)
		guess := time.Date(y, m, d, hour, minute, 0, 0, zone)
		var exact, gap time.Time
		for _, near := range []time.Time{guess.Add(-24 * time.Hour), guess, guess.Add(24 * time.Hour)} {
			_, offset := near.In(zone).Zone()
			candidate := naive.Add(-time.Duration(offset) * time.Second)
			shifted := candidate.In(zone)
			sy, sm, sd := shifted.Date()
			delta := time.Date(sy, sm, sd, shifted.Hour(), shifted.Minute(), shifted.Second(), 0, time.UTC).Sub(naive)
			if delta == 0 && (exact.IsZero() || candidate.Before(exact)) {
				exact = candidate
			}
			if delta > 0 && (gap.IsZero() || candidate.Before(gap)) {
				gap = candidate
			}
		}
		if !exact.IsZero() {
			return exact
		}
		if !gap.IsZero() {
			return gap
		}
		return guess
	}
	today := at(date)
	if today.After(now) {
		return today
	}
	return at(date.AddDate(0, 0, 1))
}

func (h Habits) RunNotifications(ctx context.Context) {
	alarms := time.NewTicker(3 * time.Second)
	reminders := time.NewTicker(30 * time.Second)
	defer alarms.Stop()
	defer reminders.Stop()
	for {
		select {
		case <-ctx.Done():
			return
		case now := <-alarms.C:
			err := h.enqueueAlarms(ctx, now)
			if err != nil && ctx.Err() == nil {
				slog.Warn("habit alarms", "error", err)
			}
		case now := <-reminders.C:
			err := h.enqueueReminders(ctx, now)
			if err != nil && ctx.Err() == nil {
				slog.Warn("habit reminders", "error", err)
			}
		}
	}
}

func (h Habits) enqueueAlarms(ctx context.Context, now time.Time) error {
	_, err := h.DB.Exec(ctx, `with due as (
		select t.id,h.name from habit_timer t join habit h on (h.owner_id,h.id)=(t.owner_id,t.habit_id)
		join app_user u on u.id=t.owner_id where t.goal_alarm_sent_at is null and t.goal_alarm_at between $1 and $2
		and (t.ended_at is null or t.ended_at>=t.goal_alarm_at) and h.deleted_at is null and not h.archived and u.status='ACTIVE'
		order by t.goal_alarm_at,t.id limit 100 for update of t skip locked
	), claimed as (
		update habit_timer t set goal_alarm_sent_at=$2 from due where t.id=due.id returning t.owner_id,t.id,due.name
	) insert into push_job(job_key,owner_id,payload)
	select 'goal:'||id::text,owner_id,jsonb_build_object('type','habit_goal_reached','timerId',id::text,'habitName',name) from claimed
	on conflict do nothing`, now.Add(-5*time.Minute), now)
	return err
}

func (h Habits) enqueueReminders(ctx context.Context, now time.Time) error {
	type candidate struct{ Owner, ID pgtype.UUID }
	rows, err := h.DB.Query(ctx, `select r.owner_id,r.habit_id from habit_reminder r
		join habit h on (h.owner_id,h.id)=(r.owner_id,r.habit_id) join app_user u on u.id=r.owner_id
		where r.next_fire_at<=$1 and h.deleted_at is null and not h.archived and u.status='ACTIVE'
		order by r.next_fire_at,r.habit_id limit 100`, now)
	if err != nil {
		return err
	}
	items, err := pgx.CollectRows(rows, pgx.RowToStructByPos[candidate])
	if err != nil {
		return err
	}
	var first error
	for _, c := range items {
		err := h.lock(ctx, c.Owner, func(tx pgx.Tx) error { return claimReminder(ctx, tx, c.Owner, c.ID, now) })
		if err != nil && first == nil {
			first = err
		}
	}
	return first
}

func claimReminder(ctx context.Context, tx pgx.Tx, owner, id pgtype.UUID, now time.Time) error {
	var clock pgtype.Time
	var due time.Time
	var zoneName, frequency string
	var days *string
	err := tx.QueryRow(ctx, `select r.local_time,r.next_fire_at,u.timezone,h.frequency,h.weekdays from habit_reminder r
		join habit h on (h.owner_id,h.id)=(r.owner_id,r.habit_id) join app_user u on u.id=r.owner_id
		where r.owner_id=$1 and r.habit_id=$2 and r.next_fire_at<=$3 and h.deleted_at is null and not h.archived and u.status='ACTIVE'`,
		owner, id, now).Scan(&clock, &due, &zoneName, &frequency, &days)
	if errors.Is(err, pgx.ErrNoRows) {
		return nil
	}
	if err != nil {
		return err
	}
	zone, err := time.LoadLocation(zoneName)
	if err != nil {
		return err
	}
	if _, err := tx.Exec(ctx, "update habit_reminder set next_fire_at=$3 where owner_id=$1 and habit_id=$2", owner, id, nextReminder(now, zone, clock)); err != nil {
		return err
	}
	local := now.In(zone)
	date := calendarDate(local)
	if due.Before(now.Add(-15*time.Minute)) || !calendarDate(due.In(zone)).Time.Equal(date.Time) {
		return nil
	}
	if frequency != "DAILY" && (days == nil || !slices.Contains(strings.Split(*days, ","), strconv.Itoa(dayOfWeek(local)))) {
		return nil
	}
	label := date.Time.Format(time.DateOnly)
	_, err = tx.Exec(ctx, `insert into push_job(job_key,owner_id,payload)
		select $2,$1,jsonb_build_object('type','habit_reminder','habitId',$3::uuid::text,'date',$4::text,
		'title','Dayora','body','It’s time for your habit. Open Habit Counter to begin.')
		where not exists(select 1 from habit_log where owner_id=$1 and habit_id=$3 and completed_date=$5) on conflict do nothing`,
		owner, "reminder:"+id.String()+":"+label, id, label, date)
	return err
}
