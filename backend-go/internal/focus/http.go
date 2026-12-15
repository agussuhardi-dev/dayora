package focus

import (
	"errors"
	"log/slog"
	"net/http"
	"time"

	"dev.agussuhardi.dayora/internal/habit"
	"dev.agussuhardi.dayora/internal/identity"
	"dev.agussuhardi.dayora/internal/planning"
	"dev.agussuhardi.dayora/internal/web"
	"github.com/jackc/pgx/v5"
	"github.com/jackc/pgx/v5/pgtype"
)

func (s Service) Routes(mux *http.ServeMux, auth *identity.Identity) {
	mux.HandleFunc("POST /api/focus", auth.Require(s.start))
	mux.HandleFunc("GET /api/focus/current", auth.Require(s.current))
	mux.HandleFunc("GET /api/focus/status", auth.Require(s.status))
	mux.HandleFunc("GET /api/focus/history", auth.Require(s.history))
	mux.HandleFunc("GET /api/focus/time", auth.Require(func(w http.ResponseWriter, _ *http.Request, _ identity.Session) {
		w.Header().Set("Cache-Control", "no-store")
		web.JSON(w, http.StatusOK, map[string]int64{"epochMillis": time.Now().UnixMilli()})
	}))
	mux.HandleFunc("GET /api/focus/habit-check-in", auth.Require(s.checkIn))
	mux.HandleFunc("POST /api/focus/{id}/habit-check-in", auth.Require(s.checkIn))
	mux.HandleFunc("GET /api/focus/{id}", auth.Require(s.action))
	for _, action := range []string{"pause", "resume", "complete", "cancel", "next"} {
		mux.HandleFunc("POST /api/focus/{id}/"+action, auth.Require(func(w http.ResponseWriter, r *http.Request, a identity.Session) {
			s.operate(w, r, a, action)
		}))
	}
}

type mutationResult struct {
	session
	EpochMillis int64 `json:"epochMillis"`
}

func (s Service) start(w http.ResponseWriter, r *http.Request, account identity.Session) {
	var request input
	if err := web.Decode(w, r, &request, 8192); err != nil {
		reply(w, 0, nil, planning.ErrInvalid)
		return
	}
	var result mutationResult
	err := s.locked(r.Context(), account.Owner, func(tx pgx.Tx) error {
		now := nowUTC()
		result.EpochMillis = now.UnixMilli()
		var err error
		result.session, err = start(r.Context(), tx, account.Owner, request, now)
		return err
	})
	reply(w, http.StatusCreated, result, err)
}

func (s Service) current(w http.ResponseWriter, r *http.Request, account identity.Session) {
	w.Header().Set("Cache-Control", "no-store")
	var item *session
	err := s.locked(r.Context(), account.Owner, func(tx pgx.Tx) error {
		var err error
		item, err = current(r.Context(), tx, account.Owner, nowUTC())
		return err
	})
	if err == nil && item == nil {
		w.WriteHeader(http.StatusNoContent)
		return
	}
	reply(w, http.StatusOK, item, err)
}

func (s Service) status(w http.ResponseWriter, r *http.Request, account identity.Session) {
	w.Header().Set("Cache-Control", "no-store")
	var result struct {
		Current             *session `json:"current"`
		Latest              *session `json:"latest"`
		EpochMillis         int64    `json:"epochMillis"`
		HabitCounterRunning bool     `json:"habitCounterRunning"`
	}
	ctx := r.Context()
	err := s.locked(ctx, account.Owner, func(tx pgx.Tx) error {
		now := nowUTC()
		var err error
		result.Current, err = current(ctx, tx, account.Owner, now)
		if err != nil {
			return err
		}
		result.Latest = result.Current
		if result.Latest == nil {
			result.Latest, err = newest(ctx, tx, account.Owner, false)
			if err != nil {
				return err
			}
		}
		result.EpochMillis = now.UnixMilli()
		result.HabitCounterRunning, err = habitRunning(ctx, tx, account.Owner)
		return err
	})
	reply(w, http.StatusOK, result, err)
}

func (s Service) history(w http.ResponseWriter, r *http.Request, account identity.Session) {
	ctx := r.Context()
	var scope pgtype.UUID
	if raw := r.URL.Query().Get("workspaceId"); raw != "" && scope.Scan(raw) != nil {
		reply(w, 0, nil, planning.ErrInvalid)
		return
	}
	var since *time.Time
	if raw := r.URL.Query().Get("since"); raw != "" {
		value, err := time.Parse(time.RFC3339Nano, raw)
		now := nowUTC()
		if err != nil || value.After(now) || value.Before(now.Add(-48*time.Hour)) {
			reply(w, 0, nil, planning.ErrInvalid)
			return
		}
		since = &value
	}
	var items []session
	err := s.locked(ctx, account.Owner, func(tx pgx.Tx) error {
		if _, err := current(ctx, tx, account.Owner, nowUTC()); err != nil {
			return err
		}
		if scope.Valid {
			if err := planning.RequireWorkspace(ctx, tx, account.Owner, scope); err != nil {
				return err
			}
		}
		rows, err := tx.Query(ctx, "select "+columns+` from focus_session where owner_id=$1
			and ($2::uuid is null or workspace_id=$2) and ($3::timestamptz is null or started_at>=$3)
			order by started_at desc,id desc`, account.Owner, scope, since)
		if err != nil {
			return err
		}
		items, err = pgx.CollectRows(rows, pgx.RowToStructByPos[session])
		return err
	})
	reply(w, http.StatusOK, items, err)
}

func (s Service) action(w http.ResponseWriter, r *http.Request, account identity.Session) {
	s.operate(w, r, account, "get")
}

func (s Service) operate(w http.ResponseWriter, r *http.Request, account identity.Session, action string) {
	var id pgtype.UUID
	if err := id.Scan(r.PathValue("id")); err != nil {
		reply(w, 0, nil, planning.ErrInvalid)
		return
	}
	ctx := r.Context()
	var item session
	var epochMillis int64
	err := s.locked(ctx, account.Owner, func(tx pgx.Tx) error {
		now := nowUTC()
		epochMillis = now.UnixMilli()
		var err error
		item, err = find(ctx, tx, account.Owner, id)
		if err != nil {
			return err
		}
		item, err = settle(ctx, tx, item, now)
		if err != nil || action == "get" {
			return err
		}
		if action != "next" {
			item, err = transition(ctx, tx, item, action, now)
			return err
		}
		if item.Mode != "POMODORO" {
			return errConflict
		}
		if active, err := newest(ctx, tx, account.Owner, true); err != nil {
			return err
		} else if active != nil && active.ID != item.ID {
			// The deadline settlement may already have created the next phase.
			item = *active
			return nil
		}
		if err := ensureHabitIdle(ctx, tx, account.Owner); err != nil {
			return err
		}
		if item.State != "RUNNING" && item.State != "PAUSED" {
			return errConflict
		}
		// Next Step is an explicit phase skip. Close an active phase first so
		// elapsed time is preserved, then create the next running phase.
		if item.State == "RUNNING" || item.State == "PAUSED" {
			accumulate(&item, now)
			item.State, item.EndedAt = "COMPLETED", &now
			if item.Phase == "FOCUS" {
				item.CompletedFocusCount++
			}
			if err := save(ctx, tx, item); err != nil {
				return err
			}
		}
		item, err = advance(ctx, tx, item, now)
		return err
	})
	status := http.StatusOK
	if action == "next" {
		status = http.StatusCreated
	}
	if action == "get" {
		reply(w, status, item, err)
		return
	}
	reply(w, status, mutationResult{session: item, EpochMillis: epochMillis}, err)
}

type checkInCandidate struct {
	SessionID pgtype.UUID `json:"sessionId"`
	HabitID   pgtype.UUID `json:"habitId"`
	Name      string      `json:"name"`
	Date      pgtype.Date `json:"date"`
	CheckedIn bool        `json:"checkedIn"`
}

func (s Service) checkIn(w http.ResponseWriter, r *http.Request, account identity.Session) {
	ctx := r.Context()
	var id pgtype.UUID
	latest := r.Method == http.MethodGet
	key := r.PathValue("id")
	if latest {
		key = r.URL.Query().Get("workspaceId")
		w.Header().Set("Cache-Control", "no-store")
	}
	if id.Scan(key) != nil {
		reply(w, 0, nil, planning.ErrInvalid)
		return
	}
	var item *checkInCandidate
	err := s.locked(ctx, account.Owner, func(tx pgx.Tx) error {
		if latest {
			if err := planning.RequireWorkspace(ctx, tx, account.Owner, id); err != nil {
				return err
			}
		}
		const query = `select f.id,h.id,h.name,(f.ended_at at time zone u.timezone)::date,
			exists(select 1 from habit_log where owner_id=f.owner_id and habit_id=h.id and completed_date=(f.ended_at at time zone u.timezone)::date)
			from focus_session f join habit h on (h.owner_id,h.id)=(f.owner_id,f.habit_id)
			join app_user u on u.id=f.owner_id where f.owner_id=$1 and f.state='COMPLETED' and f.phase='FOCUS'
			and h.deleted_at is null and not h.archived`
		filter := " and f.id=$2"
		if latest {
			filter = " and f.workspace_id=$2 order by f.ended_at desc,f.id desc limit 1"
		}
		var found checkInCandidate
		err := tx.QueryRow(ctx, query+filter, account.Owner, id).Scan(&found.SessionID, &found.HabitID, &found.Name, &found.Date, &found.CheckedIn)
		if latest && errors.Is(err, pgx.ErrNoRows) {
			return nil
		}
		if err != nil {
			return err
		}
		item = &found
		if latest {
			return nil
		}
		item.CheckedIn = true
		return habit.RecordCheckIn(ctx, tx, account.Owner, item.HabitID, item.Date)
	})
	if latest {
		reply(w, http.StatusOK, map[string]*checkInCandidate{"checkIn": item}, err)
		return
	}
	reply(w, http.StatusOK, item, err)
}

func nowUTC() time.Time { return time.Now().UTC().Truncate(time.Microsecond) }

func reply(w http.ResponseWriter, status int, item any, err error) {
	switch {
	case err == nil:
		web.JSON(w, status, item)
	case errors.Is(err, planning.ErrInvalid):
		web.Error(w, http.StatusBadRequest)
	case errors.Is(err, errConflict):
		web.Error(w, http.StatusConflict)
	case errors.Is(err, pgx.ErrNoRows):
		web.Error(w, http.StatusNotFound)
	default:
		slog.Error("focus request failed", "error", err)
		web.Error(w, http.StatusInternalServerError)
	}
}
