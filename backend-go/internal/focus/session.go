package focus

import (
	"context"
	"encoding/json"
	"errors"
	"time"

	"dev.agussuhardi.dayora/internal/civil"
	"dev.agussuhardi.dayora/internal/planning"
	"dev.agussuhardi.dayora/internal/postgres"
	"github.com/jackc/pgx/v5"
	"github.com/jackc/pgx/v5/pgtype"
	"github.com/jackc/pgx/v5/pgxpool"
)

var errConflict = errors.New("focus state conflict")

type Service struct{ DB *pgxpool.Pool }

type session struct {
	ID                        pgtype.UUID `json:"id"`
	OwnerID                   pgtype.UUID `json:"ownerId"`
	WorkspaceID               pgtype.UUID `json:"workspaceId"`
	TaskID                    pgtype.UUID `json:"taskId"`
	HabitID                   pgtype.UUID `json:"habitId"`
	State                     string      `json:"state"`
	Mode                      string      `json:"mode"`
	Phase                     string      `json:"phase"`
	CompletedFocusCount       int         `json:"completedFocusCount"`
	DurationSeconds           int64       `json:"durationSeconds"`
	ActiveDurationSeconds     int64       `json:"activeDurationSeconds"`
	FocusDurationMinutes      int         `json:"focusDurationMinutes"`
	ShortBreakDurationMinutes int         `json:"shortBreakDurationMinutes"`
	LongBreakDurationMinutes  int         `json:"longBreakDurationMinutes"`
	CyclesBeforeLongBreak     int         `json:"cyclesBeforeLongBreak"`
	StartedAt                 time.Time   `json:"startedAt"`
	RunningSince              *time.Time  `json:"runningSince"`
	EndedAt                   *time.Time  `json:"endedAt"`
}

type input struct {
	WorkspaceID, TaskID, HabitID                                                                     pgtype.UUID
	Mode                                                                                             *string
	DurationSeconds                                                                                  *int64
	FocusDurationMinutes, ShortBreakDurationMinutes, LongBreakDurationMinutes, CyclesBeforeLongBreak *int
}

const columns = `id,owner_id,workspace_id,task_id,habit_id,state,mode,phase,completed_focus_count,duration_seconds,
	active_duration_seconds,focus_duration_minutes,short_break_duration_minutes,long_break_duration_minutes,
	cycles_before_long_break,started_at,running_since,ended_at`

func (s Service) locked(ctx context.Context, owner pgtype.UUID, fn func(pgx.Tx) error) error {
	return pgx.BeginFunc(ctx, s.DB, func(tx pgx.Tx) error {
		if err := postgres.LockAccount(ctx, tx, owner); err != nil {
			return err
		}
		return fn(tx)
	})
}

func start(ctx context.Context, tx pgx.Tx, owner pgtype.UUID, in input, now time.Time) (session, error) {
	item := session{OwnerID: owner, TaskID: in.TaskID, HabitID: in.HabitID, State: "RUNNING", Phase: "FOCUS",
		DurationSeconds: 86400, Mode: "NORMAL", StartedAt: now, RunningSince: &now,
		FocusDurationMinutes: intValue(in.FocusDurationMinutes, 25), ShortBreakDurationMinutes: intValue(in.ShortBreakDurationMinutes, 5),
		LongBreakDurationMinutes: intValue(in.LongBreakDurationMinutes, 15), CyclesBeforeLongBreak: intValue(in.CyclesBeforeLongBreak, 4)}
	if in.DurationSeconds != nil {
		item.DurationSeconds = *in.DurationSeconds
	}
	if in.Mode != nil {
		item.Mode = *in.Mode
	}
	if item.DurationSeconds < 1 || item.DurationSeconds > 86400 || (item.Mode != "NORMAL" && item.Mode != "POMODORO") ||
		item.CyclesBeforeLongBreak < 1 || item.CyclesBeforeLongBreak > 12 || !validMinutes(item.FocusDurationMinutes) ||
		!validMinutes(item.ShortBreakDurationMinutes) || !validMinutes(item.LongBreakDurationMinutes) ||
		(in.TaskID.Valid && in.HabitID.Valid) {
		return session{}, planning.ErrInvalid
	}
	var err error
	item.WorkspaceID, err = planning.ResolveWorkspace(ctx, tx, owner, in.WorkspaceID)
	if err != nil {
		return session{}, err
	}
	var task planning.Task
	if item.TaskID.Valid {
		task, err = planning.FindTask(ctx, tx, owner, item.TaskID)
		if err != nil {
			return session{}, err
		}
		if task.WorkspaceID != item.WorkspaceID {
			return session{}, planning.ErrInvalid
		}
	}
	if item.HabitID.Valid {
		var exists bool
		err := tx.QueryRow(ctx, `select exists(select 1 from habit where owner_id=$1 and id=$2
			and deleted_at is null and not archived)`, owner, item.HabitID).Scan(&exists)
		if err != nil {
			return session{}, err
		}
		if !exists {
			return session{}, planning.ErrInvalid
		}
	}
	if err := ensureHabitIdle(ctx, tx, owner); err != nil {
		return session{}, err
	}
	active, err := current(ctx, tx, owner, now)
	if err != nil {
		return session{}, err
	}
	if active != nil {
		return session{}, errConflict
	}
	if task.Status == "TODO" {
		status := "IN_PROGRESS"
		_, err := planning.UpdateTask(ctx, tx, owner, task.ID, task.Revision, planning.TaskInput{
			Title: task.Title, Notes: task.Notes, Priority: &task.Priority, DueDate: task.DueDate, Status: &status,
		})
		if err != nil {
			return session{}, err
		}
	}
	if item.Mode == "POMODORO" {
		item.DurationSeconds = int64(item.FocusDurationMinutes) * 60
	}
	return insert(ctx, tx, item)
}

func validMinutes(value int) bool { return value >= 1 && value <= 1440 }

func intValue(value *int, fallback int) int {
	if value == nil {
		return fallback
	}
	return *value
}

func ensureHabitIdle(ctx context.Context, tx pgx.Tx, owner pgtype.UUID) error {
	active, err := habitRunning(ctx, tx, owner)
	if err == nil && active {
		return errConflict
	}
	return err
}

func habitRunning(ctx context.Context, tx pgx.Tx, owner pgtype.UUID) (bool, error) {
	var active bool
	err := tx.QueryRow(ctx, "select exists(select 1 from habit_timer where owner_id=$1 and ended_at is null)", owner).Scan(&active)
	return active, err
}

func find(ctx context.Context, tx pgx.Tx, owner, id pgtype.UUID) (session, error) {
	return scanSession(tx.QueryRow(ctx, "select "+columns+" from focus_session where owner_id=$1 and id=$2", owner, id))
}

func newest(ctx context.Context, tx pgx.Tx, owner pgtype.UUID, active bool) (*session, error) {
	item, err := scanSession(tx.QueryRow(ctx, "select "+columns+` from focus_session where owner_id=$1
		and (not $2 or state in ('RUNNING','PAUSED')) order by started_at desc,id desc limit 1`, owner, active))
	if errors.Is(err, pgx.ErrNoRows) {
		return nil, nil
	}
	return &item, err
}

func scanSession(row pgx.Row) (item session, err error) {
	err = row.Scan(&item.ID, &item.OwnerID, &item.WorkspaceID, &item.TaskID, &item.HabitID, &item.State, &item.Mode, &item.Phase,
		&item.CompletedFocusCount, &item.DurationSeconds, &item.ActiveDurationSeconds, &item.FocusDurationMinutes,
		&item.ShortBreakDurationMinutes, &item.LongBreakDurationMinutes, &item.CyclesBeforeLongBreak, &item.StartedAt, &item.RunningSince, &item.EndedAt)
	return
}

func insert(ctx context.Context, tx pgx.Tx, item session) (session, error) {
	err := tx.QueryRow(ctx, "insert into focus_session("+columns+`) values(gen_random_uuid(),$1,$2,$3,$4,$5,$6,$7,$8,$9,
		$10,$11,$12,$13,$14,$15,$16,$17) returning id`, item.OwnerID, item.WorkspaceID, item.TaskID, item.HabitID, item.State,
		item.Mode, item.Phase, item.CompletedFocusCount, item.DurationSeconds, item.ActiveDurationSeconds, item.FocusDurationMinutes,
		item.ShortBreakDurationMinutes, item.LongBreakDurationMinutes, item.CyclesBeforeLongBreak, item.StartedAt, item.RunningSince, item.EndedAt).Scan(&item.ID)
	return item, err
}

func save(ctx context.Context, tx pgx.Tx, item session) error {
	_, err := tx.Exec(ctx, `update focus_session set state=$3,active_duration_seconds=$4,running_since=$5,ended_at=$6,completed_focus_count=$7
		where owner_id=$1 and id=$2`, item.OwnerID, item.ID, item.State, item.ActiveDurationSeconds, item.RunningSince, item.EndedAt, item.CompletedFocusCount)
	if err != nil || item.State != "COMPLETED" || item.Phase != "FOCUS" {
		return err
	}
	_, err = tx.Exec(ctx, `insert into time_entry(id,owner_id,workspace_id,focus_session_id,task_id,duration_seconds,started_at,ended_at)
		values(gen_random_uuid(),$1,$2,$3,$4,$5,$6,$7) on conflict(focus_session_id) do nothing`, item.OwnerID, item.WorkspaceID,
		item.ID, item.TaskID, item.ActiveDurationSeconds, item.StartedAt, item.EndedAt)
	return err
}

func current(ctx context.Context, tx pgx.Tx, owner pgtype.UUID, now time.Time) (*session, error) {
	item, err := newest(ctx, tx, owner, true)
	if err != nil || item == nil {
		return item, err
	}
	resolved, err := settle(ctx, tx, *item, now)
	if err != nil {
		return nil, err
	}
	if resolved.State == "COMPLETED" {
		if resolved.Mode == "POMODORO" {
			return newest(ctx, tx, owner, true)
		}
		return nil, nil
	}
	return &resolved, nil
}

func settle(ctx context.Context, tx pgx.Tx, item session, now time.Time) (session, error) {
	if item.State != "RUNNING" || item.RunningSince == nil {
		return item, nil
	}
	deadline := item.RunningSince.Add(time.Duration(max(0, item.DurationSeconds-item.ActiveDurationSeconds)) * time.Second)
	if now.Before(deadline) {
		return item, nil
	}
	accumulate(&item, deadline)
	item.State, item.EndedAt = "COMPLETED", &deadline
	if item.Mode == "POMODORO" && item.Phase == "FOCUS" {
		item.CompletedFocusCount++
	}
	if err := save(ctx, tx, item); err != nil {
		return item, err
	}
	if item.Mode == "POMODORO" {
		_, err := advance(ctx, tx, item, now)
		return item, err
	}
	return item, nil
}

func advance(ctx context.Context, tx pgx.Tx, previous session, now time.Time) (session, error) {
	next := previous
	next.State, next.StartedAt, next.RunningSince, next.EndedAt, next.ActiveDurationSeconds = "RUNNING", now, &now, nil, 0
	next.Phase, next.DurationSeconds = "FOCUS", int64(previous.FocusDurationMinutes)*60
	if previous.Phase == "FOCUS" {
		next.Phase, next.DurationSeconds = "SHORT_BREAK", int64(previous.ShortBreakDurationMinutes)*60
		if previous.ActiveDurationSeconds >= previous.DurationSeconds && previous.CompletedFocusCount > 0 &&
			previous.CompletedFocusCount%previous.CyclesBeforeLongBreak == 0 {
			next.Phase, next.DurationSeconds = "LONG_BREAK", int64(previous.LongBreakDurationMinutes)*60
		}
	}
	return insert(ctx, tx, next)
}

func transition(ctx context.Context, tx pgx.Tx, item session, action string, now time.Time) (session, error) {
	if action == "complete" && item.State == "COMPLETED" {
		return item, nil
	}
	if item.State == "COMPLETED" || item.State == "CANCELLED" {
		return item, errConflict
	}
	previousState := item.State
	accumulate(&item, now)
	switch action {
	case "pause":
		if previousState != "RUNNING" {
			return item, errConflict
		}
		item.State = "PAUSED"
	case "resume":
		if previousState != "PAUSED" {
			return item, errConflict
		}
		if err := ensureHabitIdle(ctx, tx, item.OwnerID); err != nil {
			return item, err
		}
		item.State, item.RunningSince = "RUNNING", &now
	case "cancel":
		item.State, item.EndedAt = "CANCELLED", &now
	case "complete":
		item.State, item.EndedAt = "COMPLETED", &now
		if item.Mode == "POMODORO" && item.Phase == "FOCUS" {
			item.CompletedFocusCount++
		}
	default:
		return item, planning.ErrInvalid
	}
	return item, save(ctx, tx, item)
}

func accumulate(item *session, now time.Time) {
	if item.RunningSince != nil {
		item.ActiveDurationSeconds += max(0, int64(now.Sub(*item.RunningSince)/time.Second))
		item.RunningSince = nil
	}
}

// PauseForHabit pauses the active session inside the counter's account transaction.
func PauseForHabit(ctx context.Context, tx pgx.Tx, owner pgtype.UUID, now time.Time) error {
	item, err := current(ctx, tx, owner, now)
	if err != nil || item == nil || item.State != "RUNNING" {
		return err
	}
	_, err = transition(ctx, tx, *item, "pause", now)
	return err
}

// WatchState reads and settles Focus under the relay's existing transaction.
func WatchState(ctx context.Context, tx pgx.Tx, owner pgtype.UUID, now time.Time, zone *time.Location) (any, error) {
	item, err := current(ctx, tx, owner, now)
	if err != nil {
		return nil, err
	}
	y, m, d := now.In(zone).Date()
	date := time.Date(y, m, d, 0, 0, 0, 0, time.UTC)
	var completed int
	err = tx.QueryRow(ctx, `select count(*) from focus_session where owner_id=$1 and state='COMPLETED'
		and ended_at >= $2 and ended_at < $3`, owner, civil.StartOfDay(date, zone), civil.StartOfDay(date.AddDate(0, 0, 1), zone)).Scan(&completed)
	return struct {
		Session        *session `json:"session"`
		CompletedToday int      `json:"completedToday"`
	}{item, completed}, err
}

func WatchStart(ctx context.Context, tx pgx.Tx, owner pgtype.UUID, mode *string, focusMinutes, shortBreak, longBreak *int) (any, error) {
	if mode == nil || focusMinutes == nil || shortBreak == nil || longBreak == nil {
		saved := struct {
			Mode                                              string
			FocusMinutes, ShortBreakMinutes, LongBreakMinutes int
		}{"POMODORO", 25, 5, 15}
		var raw []byte
		err := tx.QueryRow(ctx, "select settings->'pomodoro' from account_settings where owner_id=$1", owner).Scan(&raw)
		if err == nil {
			if err := json.Unmarshal(raw, &saved); err != nil {
				return nil, err
			}
		} else if !errors.Is(err, pgx.ErrNoRows) {
			return nil, err
		}
		if mode == nil {
			mode = &saved.Mode
		}
		if focusMinutes == nil {
			focusMinutes = &saved.FocusMinutes
		}
		if shortBreak == nil {
			shortBreak = &saved.ShortBreakMinutes
		}
		if longBreak == nil {
			longBreak = &saved.LongBreakMinutes
		}
	}
	return start(ctx, tx, owner, input{Mode: mode, FocusDurationMinutes: focusMinutes,
		ShortBreakDurationMinutes: shortBreak, LongBreakDurationMinutes: longBreak}, nowUTC())
}

func WatchTransition(ctx context.Context, tx pgx.Tx, owner, id pgtype.UUID, action string) (any, error) {
	now := nowUTC()
	item, err := find(ctx, tx, owner, id)
	if err != nil {
		return nil, err
	}
	item, err = settle(ctx, tx, item, now)
	if err != nil {
		return nil, err
	}
	return transition(ctx, tx, item, action, now)
}

func IsConflict(err error) bool { return errors.Is(err, errConflict) }

// FocusRunning settles the current timer before evaluating activity policy.
func FocusRunning(ctx context.Context, tx pgx.Tx, owner pgtype.UUID, now time.Time) (bool, error) {
	item, err := current(ctx, tx, owner, now)
	return err == nil && item != nil && item.State == "RUNNING" && item.Phase == "FOCUS", err
}
