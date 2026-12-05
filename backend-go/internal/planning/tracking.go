package planning

import (
	"context"
	"net/http"
	"time"

	"dev.agussuhardi.dayora/internal/identity"
	"dev.agussuhardi.dayora/internal/web"
	"github.com/jackc/pgx/v5"
	"github.com/jackc/pgx/v5/pgtype"
)

type timeEntry struct {
	ID              pgtype.UUID `json:"id"`
	WorkspaceID     pgtype.UUID `json:"workspaceId"`
	TaskID          pgtype.UUID `json:"taskId"`
	FocusSessionID  pgtype.UUID `json:"focusSessionId"`
	Source          string      `json:"source"`
	StartedAt       time.Time   `json:"startedAt"`
	EndedAt         time.Time   `json:"endedAt"`
	DurationSeconds int64       `json:"durationSeconds"`
	Revision        int64       `json:"revision"`
	CreatedAt       time.Time   `json:"createdAt"`
	UpdatedAt       time.Time   `json:"updatedAt"`
}

type timeEntryInput struct {
	WorkspaceID pgtype.UUID
	TaskID      pgtype.UUID
	StartedAt   time.Time
	EndedAt     time.Time
}

const entryColumns = "id,workspace_id,task_id,focus_session_id,source,started_at,ended_at,duration_seconds,revision,created_at,updated_at"

func (p Planning) trackingRoutes(mux *http.ServeMux, auth *identity.Identity) {
	mux.HandleFunc("GET /api/time-entries", auth.Require(p.entries))
	mux.HandleFunc("POST /api/time-entries", auth.Require(p.saveEntry))
	mux.HandleFunc("PUT /api/time-entries/{id}", auth.Require(p.saveEntry))
	mux.HandleFunc("DELETE /api/time-entries/{id}", auth.Require(p.deleteEntry))
}

func (p Planning) entries(w http.ResponseWriter, r *http.Request, s identity.Session) {
	scope, scopeErr := workspaceFilter(r)
	from, to, err := rangeFilter(r, 366*24*time.Hour)
	if scopeErr != nil || err != nil {
		respondError(w, ErrInvalid)
		return
	}
	ctx := r.Context()
	if scope.Valid {
		if err := RequireWorkspace(ctx, p.DB, s.Owner, scope); err != nil {
			respondError(w, err)
			return
		}
	}
	rows, err := p.DB.Query(ctx, "select "+entryColumns+` from time_entry where owner_id=$1 and deleted_at is null
		and ($2::uuid is null or workspace_id=$2) and started_at<$4 and (ended_at>$3 or started_at>=$3)
		order by started_at,id`, s.Owner, scope, from, to)
	if err != nil {
		respondError(w, err)
		return
	}
	items, err := pgx.CollectRows(rows, pgx.RowToStructByPos[timeEntry])
	writeRecord(w, http.StatusOK, items, err)
}

func (p Planning) saveEntry(w http.ResponseWriter, r *http.Request, s identity.Session) {
	var input timeEntryInput
	if err := web.Decode(w, r, &input, 8192); err != nil {
		respondError(w, ErrInvalid)
		return
	}
	input.StartedAt = input.StartedAt.Truncate(time.Microsecond)
	input.EndedAt = input.EndedAt.Truncate(time.Microsecond)
	duration := input.EndedAt.Unix() - input.StartedAt.Unix()
	if input.EndedAt.Nanosecond() < input.StartedAt.Nanosecond() {
		duration--
	}
	if input.StartedAt.IsZero() || duration < 1 {
		respondError(w, ErrInvalid)
		return
	}
	ctx := r.Context()
	status := http.StatusCreated
	var id pgtype.UUID
	var revision int64
	if r.Method == http.MethodPut {
		status = http.StatusOK
		var err error
		id, revision, err = revisionPath(r)
		if err != nil {
			respondError(w, err)
			return
		}
	}
	entry, err := ownedWrite(ctx, p.DB, s.Owner, func(tx pgx.Tx) (timeEntry, error) {
		if id.Valid {
			old, err := manualEntry(ctx, tx, s.Owner, id, revision)
			if err != nil {
				return timeEntry{}, err
			}
			if input.WorkspaceID.Valid && input.WorkspaceID != old.WorkspaceID {
				return timeEntry{}, ErrInvalid
			}
			if input.TaskID != old.TaskID {
				if err := RequireTask(ctx, tx, s.Owner, old.WorkspaceID, input.TaskID); err != nil {
					return timeEntry{}, err
				}
			}
			return scanEntry(tx.QueryRow(ctx, `update time_entry set task_id=$3,started_at=$4,ended_at=$5,duration_seconds=$6,
				revision=revision+1,updated_at=now() where owner_id=$1 and id=$2 returning `+entryColumns,
				s.Owner, id, input.TaskID, input.StartedAt, input.EndedAt, duration))
		}
		scope, err := ResolveWorkspace(ctx, tx, s.Owner, input.WorkspaceID)
		if err != nil {
			return timeEntry{}, err
		}
		if err := RequireTask(ctx, tx, s.Owner, scope, input.TaskID); err != nil {
			return timeEntry{}, err
		}
		return scanEntry(tx.QueryRow(ctx, `insert into time_entry(id,owner_id,workspace_id,task_id,source,started_at,ended_at,duration_seconds)
			values(gen_random_uuid(),$1,$2,$3,'MANUAL',$4,$5,$6) returning `+entryColumns,
			s.Owner, scope, input.TaskID, input.StartedAt, input.EndedAt, duration))
	})
	writeRecord(w, status, entry, err)
}

func (p Planning) deleteEntry(w http.ResponseWriter, r *http.Request, s identity.Session) {
	id, revision, err := revisionPath(r)
	if err != nil {
		respondError(w, err)
		return
	}
	ctx := r.Context()
	_, err = ownedWrite(ctx, p.DB, s.Owner, func(tx pgx.Tx) (struct{}, error) {
		if _, err := manualEntry(ctx, tx, s.Owner, id, revision); err != nil {
			return struct{}{}, err
		}
		_, err := tx.Exec(ctx, `update time_entry set deleted_at=now(),updated_at=now(),revision=revision+1
			where owner_id=$1 and id=$2`, s.Owner, id)
		return struct{}{}, err
	})
	writeRecord(w, http.StatusNoContent, nil, err)
}

func manualEntry(ctx context.Context, db rowQuery, owner, id pgtype.UUID, revision int64) (timeEntry, error) {
	entry, err := scanEntry(db.QueryRow(ctx, "select "+entryColumns+" from time_entry where owner_id=$1 and id=$2 and source='MANUAL' and deleted_at is null", owner, id))
	if err == nil && entry.Revision != revision {
		return timeEntry{}, errConflict
	}
	return entry, err
}

func scanEntry(row pgx.Row) (item timeEntry, err error) {
	err = row.Scan(&item.ID, &item.WorkspaceID, &item.TaskID, &item.FocusSessionID, &item.Source, &item.StartedAt, &item.EndedAt,
		&item.DurationSeconds, &item.Revision, &item.CreatedAt, &item.UpdatedAt)
	return
}
