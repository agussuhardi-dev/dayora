package syncapi

import (
	"context"
	"encoding/json"
	"errors"
	"log/slog"
	"net/http"
	"strings"

	"dev.agussuhardi.dayora/internal/habit"
	"dev.agussuhardi.dayora/internal/identity"
	"dev.agussuhardi.dayora/internal/planning"
	"dev.agussuhardi.dayora/internal/postgres"
	"dev.agussuhardi.dayora/internal/web"
	"github.com/jackc/pgx/v5"
	"github.com/jackc/pgx/v5/pgconn"
	"github.com/jackc/pgx/v5/pgtype"
)

type operation struct {
	OperationID  pgtype.UUID     `json:"operationId"`
	EntityType   string          `json:"entityType"`
	EntityID     pgtype.UUID     `json:"entityId"`
	BaseRevision int64           `json:"baseRevision"`
	Action       string          `json:"action"`
	Payload      json.RawMessage `json:"payload"`
}

type result struct {
	OperationID pgtype.UUID     `json:"operationId"`
	EntityType  string          `json:"entityType"`
	EntityID    pgtype.UUID     `json:"entityId"`
	Revision    int64           `json:"revision"`
	Deleted     bool            `json:"deleted"`
	Payload     json.RawMessage `json:"payload"`
}

type pushResult struct {
	Cursor  int64    `json:"cursor"`
	Results []result `json:"results"`
}

var (
	errInvalidOperation = errors.New("invalid sync operation")
	errConflict         = errors.New("sync conflict")
)

func (s Sync) push(w http.ResponseWriter, r *http.Request, session identity.Session) {
	var input struct {
		DeviceID   pgtype.UUID
		Operations []operation
	}
	if err := web.Decode(w, r, &input, 16<<20); err != nil || !input.DeviceID.Valid || len(input.Operations) < 1 || len(input.Operations) > 100 {
		web.Error(w, http.StatusBadRequest)
		return
	}
	ctx := r.Context()
	output := pushResult{Results: make([]result, 0, len(input.Operations))}
	err := pgx.BeginFunc(ctx, s.DB, func(tx pgx.Tx) error {
		if err := postgres.LockAccount(ctx, tx, session.Owner); err != nil {
			return err
		}
		if err := touchDevice(ctx, tx, session.Owner, input.DeviceID); err != nil {
			return err
		}
		for _, op := range input.Operations {
			entry, err := applyOperation(ctx, tx, session.Owner, input.DeviceID, op)
			if err != nil {
				return err
			}
			output.Results = append(output.Results, entry)
		}
		var err error
		output.Cursor, err = currentCursor(ctx, tx, session.Owner)
		return err
	})
	var pgErr *pgconn.PgError
	switch {
	case err == nil:
		web.JSON(w, http.StatusOK, output)
	case errors.Is(err, errInvalidOperation), errors.Is(err, errUnknownDevice), errors.Is(err, planning.ErrInvalid),
		errors.Is(err, habit.ErrInvalid), errors.Is(err, identity.ErrInvalidSettings):
		web.Error(w, http.StatusBadRequest)
	case errors.Is(err, errConflict), planning.IsConflict(err), errors.Is(err, habit.ErrConflict), errors.Is(err, identity.ErrStaleSettings),
		errors.As(err, &pgErr) && strings.HasPrefix(pgErr.Code, "23"):
		web.Error(w, http.StatusConflict)
	case errors.Is(err, pgx.ErrNoRows):
		web.Error(w, http.StatusNotFound)
	default:
		slog.Error("sync push failed", "error", err)
		web.Error(w, http.StatusInternalServerError)
	}
}

func touchDevice(ctx context.Context, tx pgx.Tx, owner, device pgtype.UUID) error {
	tag, err := tx.Exec(ctx, "update sync_device set last_seen_at=now() where owner_id=$1 and id=$2", owner, device)
	if err == nil && tag.RowsAffected() != 1 {
		return errUnknownDevice
	}
	return err
}

func applyOperation(ctx context.Context, tx pgx.Tx, owner, device pgtype.UUID, op operation) (result, error) {
	var out result
	var fields map[string]json.RawMessage
	if !op.OperationID.Valid || !op.EntityID.Valid || op.BaseRevision < 0 ||
		(op.Action != "UPSERT" && op.Action != "DELETE") ||
		json.Unmarshal(op.Payload, &fields) != nil || fields == nil {
		return out, errInvalidOperation
	}
	switch op.EntityType {
	case "TASK", "PROJECT", "CALENDAR_EVENT", "NOTE", "HABIT", "HABIT_LOG", "SETTINGS", "WORKSPACE":
	default:
		return out, errInvalidOperation
	}
	wire, err := json.Marshal(op)
	if err != nil {
		return out, err
	}
	var matches bool
	err = tx.QueryRow(ctx, `select request=$4,response from sync_receipt
		where owner_id=$1 and device_id=$2 and operation_id=$3`, owner, device, op.OperationID, json.RawMessage(wire)).
		Scan(&matches, &out)
	if err == nil {
		if !matches {
			return out, errConflict
		}
		return out, nil
	}
	if !errors.Is(err, pgx.ErrNoRows) {
		return out, err
	}
	var revision int64
	err = tx.QueryRow(ctx, `select coalesce((select revision from sync_entity where owner_id=$1 and entity_type=$2 and entity_id=$3),0)`,
		owner, op.EntityType, op.EntityID).Scan(&revision)
	if err != nil {
		return out, err
	}
	if revision != op.BaseRevision || op.Action == "DELETE" && revision == 0 {
		return out, errConflict
	}
	if err := mutate(ctx, tx, owner, op, fields); err != nil {
		return out, err
	}
	out.OperationID = op.OperationID
	err = tx.QueryRow(ctx, `select entity_type,entity_id,revision,deleted,payload from sync_entity
		where owner_id=$1 and entity_type=$2 and entity_id=$3`, owner, op.EntityType, op.EntityID).
		Scan(&out.EntityType, &out.EntityID, &out.Revision, &out.Deleted, &out.Payload)
	if err != nil {
		return out, err
	}
	_, err = tx.Exec(ctx, `insert into sync_receipt(owner_id,device_id,operation_id,request,response)
		values($1,$2,$3,$4,$5)`, owner, device, op.OperationID, json.RawMessage(wire), out)
	return out, err
}

func mutate(ctx context.Context, tx pgx.Tx, owner pgtype.UUID, op operation, fields map[string]json.RawMessage) error {
	id, revision := op.EntityID, op.BaseRevision
	remove := op.Action == "DELETE"
	switch op.EntityType {
	case "TASK":
		if remove {
			return planning.DeleteTask(ctx, tx, owner, id, revision)
		}
		var input planning.TaskInput
		if err := decodeOperation(op, &input); err != nil {
			return err
		}
		project := input.ProjectID
		input.ProjectID = pgtype.UUID{}
		var item planning.Task
		var err error
		if revision == 0 {
			if input.Status == nil {
				value := "TODO"
				input.Status = &value
			}
			item, err = planning.CreateTask(ctx, tx, owner, id, input)
		} else {
			item, err = planning.UpdateTask(ctx, tx, owner, id, revision, input)
		}
		if err == nil && fields["projectId"] != nil {
			_, err = planning.AssignTaskProject(ctx, tx, owner, id, item.Revision, project)
		}
		return err
	case "CALENDAR_EVENT":
		if remove {
			return planning.DeleteEvent(ctx, tx, owner, id, revision)
		}
		var input planning.EventInput
		if err := decodeOperation(op, &input); err != nil {
			return err
		}
		if revision == 0 {
			_, err := planning.CreateEvent(ctx, tx, owner, id, input)
			return err
		}
		_, err := planning.UpdateEvent(ctx, tx, owner, id, revision, input)
		return err
	case "NOTE":
		var input planning.NoteInput
		if err := decodeOperation(op, &input); err != nil {
			return err
		}
		if revision == 0 {
			if !input.WorkspaceID.Valid {
				return errInvalidOperation
			}
			_, err := planning.CreateNote(ctx, tx, owner, id, input)
			return err
		}
		if input.WorkspaceID.Valid {
			var scope pgtype.UUID
			if err := tx.QueryRow(ctx, "select workspace_id from note where owner_id=$1 and id=$2 and deleted_at is null", owner, id).Scan(&scope); err != nil {
				return err
			}
			if scope != input.WorkspaceID {
				return errConflict
			}
		}
		if remove {
			return planning.DeleteNote(ctx, tx, owner, id, revision)
		}
		_, err := planning.UpdateNote(ctx, tx, owner, id, revision, input)
		return err
	case "PROJECT":
		var input struct {
			planning.ProjectInput
			WorkspaceID pgtype.UUID
		}
		if err := decodeOperation(op, &input); err != nil {
			return err
		}
		if err := planning.RequireWorkspace(ctx, tx, owner, input.WorkspaceID); err != nil {
			return err
		}
		if remove {
			return planning.DeleteProject(ctx, tx, owner, input.WorkspaceID, id, revision)
		}
		if revision == 0 {
			_, err := planning.CreateProject(ctx, tx, owner, input.WorkspaceID, id, input.ProjectInput)
			return err
		}
		_, err := planning.UpdateProject(ctx, tx, owner, input.WorkspaceID, id, revision, input.ProjectInput)
		return err
	case "HABIT":
		if remove {
			return habit.Delete(ctx, tx, owner, id, revision)
		}
		var input habit.Input
		if err := decodeOperation(op, &input); err != nil {
			return err
		}
		_, err := habit.Save(ctx, tx, owner, id, revision, input)
		return err
	case "HABIT_LOG":
		return mutateHabitLog(ctx, tx, owner, op)
	case "WORKSPACE":
		var input struct{ Name string }
		if remove || decodeOperation(op, &input) != nil {
			return errInvalidOperation
		}
		name := strings.TrimSpace(input.Name)
		if name == "" || web.TextLength(name) > 120 {
			return errInvalidOperation
		}
		if revision == 0 {
			_, err := tx.Exec(ctx, "insert into workspace(id,owner_id,name,created_at) values($1,$2,$3,now())", id, owner, name)
			return err
		}
		tag, err := tx.Exec(ctx, "update workspace set name=$3 where owner_id=$1 and id=$2", owner, id, name)
		if err == nil && tag.RowsAffected() != 1 {
			return errConflict
		}
		return err
	case "SETTINGS":
		if remove || id != owner {
			return errInvalidOperation
		}
		raw := fields["settings"]
		if raw == nil {
			raw = op.Payload
		}
		_, err := identity.SaveSettings(ctx, tx, owner, revision, raw)
		return err
	default:
		return errInvalidOperation
	}
}

func mutateHabitLog(ctx context.Context, tx pgx.Tx, owner pgtype.UUID, op operation) error {
	var input struct {
		HabitID       pgtype.UUID
		CompletedDate pgtype.Date
	}
	if err := decodeOperation(op, &input); err != nil || !input.HabitID.Valid || !input.CompletedDate.Valid ||
		input.CompletedDate.InfinityModifier != pgtype.Finite {
		return errInvalidOperation
	}
	var expected pgtype.UUID
	err := tx.QueryRow(ctx, `select habit_log_sync_id(id,$3) from habit
		where owner_id=$1 and id=$2 and deleted_at is null`, owner, input.HabitID, input.CompletedDate).Scan(&expected)
	if errors.Is(err, pgx.ErrNoRows) || err == nil && expected != op.EntityID {
		return errInvalidOperation
	}
	if err != nil {
		return err
	}
	if op.Action == "DELETE" {
		return habit.RemoveCheckIn(ctx, tx, owner, input.HabitID, input.CompletedDate)
	}
	return habit.RecordCheckIn(ctx, tx, owner, input.HabitID, input.CompletedDate)
}

func decodeOperation(op operation, dest any) error {
	if err := json.Unmarshal(op.Payload, dest); err != nil {
		return errInvalidOperation
	}
	return nil
}
