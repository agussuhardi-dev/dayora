package planning

import (
	"context"
	"errors"
	"net/http"
	"strconv"
	"time"

	"dev.agussuhardi.dayora/internal/identity"
	"dev.agussuhardi.dayora/internal/web"
	"github.com/jackc/pgx/v5"
	"github.com/jackc/pgx/v5/pgtype"
)

type Task struct {
	ID          pgtype.UUID `json:"id"`
	Title       string      `json:"title"`
	Notes       *string     `json:"notes"`
	Priority    string      `json:"priority"`
	DueDate     pgtype.Date `json:"dueDate"`
	CompletedAt *time.Time  `json:"completedAt"`
	Revision    int64       `json:"revision"`
	WorkspaceID pgtype.UUID `json:"workspaceId"`
	Status      string      `json:"status"`
	StatusID    pgtype.UUID `json:"statusId"`
	ProjectID   pgtype.UUID `json:"projectId"`
}

type TaskInput struct {
	Title       string
	Notes       *string
	Priority    *string
	DueDate     pgtype.Date
	CompletedAt *time.Time
	WorkspaceID pgtype.UUID
	Status      *string
	StatusID    pgtype.UUID
	ProjectID   pgtype.UUID
}

const taskColumns = "id,title,notes,priority,due_date,completed_at,revision,workspace_id,status,status_id,project_id"

func (p Planning) taskRoutes(mux *http.ServeMux, auth *identity.Identity) {
	mux.HandleFunc("GET /api/tasks", auth.Require(p.tasks))
	mux.HandleFunc("POST /api/tasks", auth.Require(p.createTask))
	mux.HandleFunc("GET /api/tasks/{id}", auth.Require(p.task))
	mux.HandleFunc("PUT /api/tasks/{id}", auth.Require(p.updateTask))
	mux.HandleFunc("PUT /api/tasks/{id}/project", auth.Require(p.assignTask))
	mux.HandleFunc("DELETE /api/tasks/{id}", auth.Require(p.deleteTask))
}

func (p Planning) tasks(w http.ResponseWriter, r *http.Request, s identity.Session) {
	scope, err := workspaceFilter(r)
	page, okPage := pageParam(r, "page", 0, 0, 2147483647)
	size, okSize := pageParam(r, "size", 20, 1, 100)
	if err != nil || !okPage || !okSize {
		respondError(w, ErrInvalid)
		return
	}
	ctx := r.Context()
	var items []Task
	var total int64
	err = pgx.BeginTxFunc(ctx, p.DB, pgx.TxOptions{IsoLevel: pgx.RepeatableRead, AccessMode: pgx.ReadOnly}, func(tx pgx.Tx) error {
		if scope.Valid {
			if err := RequireWorkspace(ctx, tx, s.Owner, scope); err != nil {
				return err
			}
		}
		const where = " from task where owner_id=$1 and ($2::uuid is null or workspace_id=$2) and deleted_at is null"
		if err := tx.QueryRow(ctx, "select count(*)"+where, s.Owner, scope).Scan(&total); err != nil {
			return err
		}
		rows, err := tx.Query(ctx, "select "+taskColumns+where+" order by id limit $3 offset $4", s.Owner, scope, size, page*size)
		if err != nil {
			return err
		}
		items, err = pgx.CollectRows(rows, pgx.RowToStructByPos[Task])
		return err
	})
	if err != nil {
		respondError(w, err)
		return
	}
	pages := (total + size - 1) / size
	sort := map[string]bool{"empty": true, "sorted": false, "unsorted": true}
	web.JSON(w, http.StatusOK, map[string]any{
		"content": items, "totalElements": total, "totalPages": pages, "size": size, "number": page,
		"first": page == 0, "last": page+1 >= pages, "numberOfElements": len(items), "empty": len(items) == 0, "sort": sort,
		"pageable": map[string]any{"pageNumber": page, "pageSize": size, "offset": page * size, "paged": true, "unpaged": false, "sort": sort},
	})
}

func pageParam(r *http.Request, key string, fallback, minValue, maxValue int64) (int64, bool) {
	raw := r.URL.Query().Get(key)
	if raw == "" {
		return fallback, true
	}
	value, err := strconv.ParseInt(raw, 10, 64)
	return value, err == nil && value >= minValue && value <= maxValue
}

func (p Planning) task(w http.ResponseWriter, r *http.Request, s identity.Session) {
	id, err := requestID(r)
	if err != nil {
		respondError(w, ErrInvalid)
		return
	}
	item, err := FindTask(r.Context(), p.DB, s.Owner, id)
	writeRecord(w, http.StatusOK, item, err)
}

func (p Planning) createTask(w http.ResponseWriter, r *http.Request, s identity.Session) {
	var input TaskInput
	var key pgtype.UUID
	if raw := r.Header.Get("Idempotency-Key"); raw != "" {
		if err := key.Scan(raw); err != nil {
			respondError(w, ErrInvalid)
			return
		}
	}
	if err := web.Decode(w, r, &input, 131072); err != nil {
		respondError(w, ErrInvalid)
		return
	}
	ctx := r.Context()
	item, err := ownedWrite(ctx, p.DB, s.Owner, func(tx pgx.Tx) (Task, error) {
		return CreateTask(ctx, tx, s.Owner, key, input)
	})
	writeRecord(w, http.StatusCreated, item, err)
}

func (p Planning) updateTask(w http.ResponseWriter, r *http.Request, s identity.Session) {
	id, revision, err := revisionPath(r)
	var input TaskInput
	if err != nil || web.Decode(w, r, &input, 131072) != nil {
		respondError(w, ErrInvalid)
		return
	}
	ctx := r.Context()
	item, err := ownedWrite(ctx, p.DB, s.Owner, func(tx pgx.Tx) (Task, error) {
		return UpdateTask(ctx, tx, s.Owner, id, revision, input)
	})
	writeRecord(w, http.StatusOK, item, err)
}

func (p Planning) assignTask(w http.ResponseWriter, r *http.Request, s identity.Session) {
	id, revision, err := revisionPath(r)
	var input struct{ ProjectID pgtype.UUID }
	if err != nil || r.ContentLength != 0 && web.Decode(w, r, &input, 8192) != nil {
		respondError(w, ErrInvalid)
		return
	}
	ctx := r.Context()
	item, err := ownedWrite(ctx, p.DB, s.Owner, func(tx pgx.Tx) (Task, error) {
		return AssignTaskProject(ctx, tx, s.Owner, id, revision, input.ProjectID)
	})
	writeRecord(w, http.StatusOK, item, err)
}

func (p Planning) deleteTask(w http.ResponseWriter, r *http.Request, s identity.Session) {
	id, revision, err := revisionPath(r)
	if err != nil {
		respondError(w, err)
		return
	}
	ctx := r.Context()
	_, err = ownedWrite(ctx, p.DB, s.Owner, func(tx pgx.Tx) (struct{}, error) {
		return struct{}{}, DeleteTask(ctx, tx, s.Owner, id, revision)
	})
	writeRecord(w, http.StatusNoContent, nil, err)
}

func FindTask(ctx context.Context, db rowQuery, owner, id pgtype.UUID) (Task, error) {
	return scanTask(db.QueryRow(ctx, "select "+taskColumns+" from task where owner_id=$1 and id=$2 and deleted_at is null", owner, id))
}

func scanTask(row pgx.Row) (item Task, err error) {
	err = row.Scan(&item.ID, &item.Title, &item.Notes, &item.Priority, &item.DueDate, &item.CompletedAt,
		&item.Revision, &item.WorkspaceID, &item.Status, &item.StatusID, &item.ProjectID)
	return
}

func CreateTask(ctx context.Context, tx pgx.Tx, owner, key pgtype.UUID, input TaskInput) (Task, error) {
	priority, err := validateTask(input)
	if err != nil {
		return Task{}, err
	}
	scope, err := ResolveWorkspace(ctx, tx, owner, input.WorkspaceID)
	if err != nil {
		return Task{}, err
	}
	status, legacy, err := resolveStatus(ctx, tx, owner, scope, input, Task{})
	if err != nil {
		return Task{}, err
	}
	if key.Valid {
		saved, err := FindTask(ctx, tx, owner, key)
		if err == nil {
			if saved.Title != input.Title || !sameString(saved.Notes, input.Notes) || saved.Priority != priority ||
				!sameDate(saved.DueDate, input.DueDate) || saved.WorkspaceID != scope || saved.StatusID != status ||
				input.ProjectID.Valid && input.ProjectID != saved.ProjectID ||
				input.CompletedAt != nil && legacy == "DONE" && (saved.CompletedAt == nil || !saved.CompletedAt.Equal(input.CompletedAt.Truncate(time.Microsecond))) {
				return Task{}, errConflict
			}
			return saved, nil
		}
		if !errors.Is(err, pgx.ErrNoRows) {
			return Task{}, err
		}
	}
	if err := requireProject(ctx, tx, owner, scope, input.ProjectID, true); err != nil {
		return Task{}, err
	}
	return scanTask(tx.QueryRow(ctx, `insert into task(id,owner_id,workspace_id,title,notes,priority,due_date,completed_at,status,status_id,project_id)
		values(coalesce($1,gen_random_uuid()),$2,$3,$4,$5,$6,$7,$8,$9,$10,$11) returning `+taskColumns,
		key, owner, scope, input.Title, input.Notes, priority, input.DueDate, input.CompletedAt, legacy, status, input.ProjectID))
}

func UpdateTask(ctx context.Context, tx pgx.Tx, owner, id pgtype.UUID, revision int64, input TaskInput) (Task, error) {
	priority, err := validateTask(input)
	if err != nil {
		return Task{}, err
	}
	old, err := taskAtRevision(ctx, tx, owner, id, revision)
	if err != nil {
		return Task{}, err
	}
	if input.WorkspaceID.Valid && input.WorkspaceID != old.WorkspaceID {
		return Task{}, ErrInvalid
	}
	status, legacy, err := resolveStatus(ctx, tx, owner, old.WorkspaceID, input, old)
	if err != nil {
		return Task{}, err
	}
	return scanTask(tx.QueryRow(ctx, `update task set title=$3,notes=$4,priority=$5,due_date=$6,completed_at=$7,status=$8,status_id=$9,
		revision=revision+1,updated_at=now() where owner_id=$1 and id=$2 returning `+taskColumns,
		owner, id, input.Title, input.Notes, priority, input.DueDate, input.CompletedAt, legacy, status))
}

func AssignTaskProject(ctx context.Context, tx pgx.Tx, owner, id pgtype.UUID, revision int64, project pgtype.UUID) (Task, error) {
	old, err := taskAtRevision(ctx, tx, owner, id, revision)
	if err != nil {
		return Task{}, err
	}
	if err := requireProject(ctx, tx, owner, old.WorkspaceID, project, false); err != nil {
		return Task{}, err
	}
	return scanTask(tx.QueryRow(ctx, `update task set project_id=$3,revision=revision+1,updated_at=now()
		where owner_id=$1 and id=$2 returning `+taskColumns, owner, id, project))
}

func DeleteTask(ctx context.Context, tx pgx.Tx, owner, id pgtype.UUID, revision int64) error {
	if _, err := taskAtRevision(ctx, tx, owner, id, revision); err != nil {
		return err
	}
	_, err := tx.Exec(ctx, "update task set deleted_at=now(),updated_at=now(),revision=revision+1 where owner_id=$1 and id=$2", owner, id)
	return err
}

func taskAtRevision(ctx context.Context, tx pgx.Tx, owner, id pgtype.UUID, revision int64) (Task, error) {
	old, err := FindTask(ctx, tx, owner, id)
	if err == nil && old.Revision != revision {
		return Task{}, errConflict
	}
	return old, err
}

func validateTask(input TaskInput) (string, error) {
	if !titleValid(input.Title, web.TextLength(input.Title)) || input.Notes != nil && web.TextLength(*input.Notes) > 10000 ||
		input.Status != nil && category(*input.Status) == "" {
		return "", ErrInvalid
	}
	priority := "NONE"
	if input.Priority != nil {
		priority = *input.Priority
	}
	switch priority {
	case "NONE", "LOW", "MEDIUM", "HIGH":
		return priority, nil
	default:
		return "", ErrInvalid
	}
}

func resolveStatus(ctx context.Context, db rowQuery, owner, scope pgtype.UUID, input TaskInput, old Task) (pgtype.UUID, string, error) {
	status := input.StatusID
	if !status.Valid && input.Status == nil && input.CompletedAt == nil {
		status = old.StatusID
	}
	legacy := "TODO"
	if input.Status != nil {
		legacy = *input.Status
	} else if input.CompletedAt != nil {
		legacy = "DONE"
	}
	var selected pgtype.UUID
	var selectedCategory string
	var archived bool
	err := db.QueryRow(ctx, `select id,category,archived from task_status where owner_id=$1 and workspace_id=$2
		and (($3::uuid is not null and id=$3) or ($3::uuid is null and category=$4 and not archived))
		order by is_default desc,position,id limit 1 for share`, owner, scope, status, category(legacy)).
		Scan(&selected, &selectedCategory, &archived)
	if errors.Is(err, pgx.ErrNoRows) || err == nil && archived && selected != old.StatusID {
		return selected, "", ErrInvalid
	}
	return selected, legacyStatus(selectedCategory), err
}

func category(status string) string {
	switch status {
	case "TODO":
		return "UNSTARTED"
	case "IN_PROGRESS":
		return "STARTED"
	case "DONE":
		return "COMPLETED"
	case "CANCELED":
		return "CANCELED"
	default:
		return ""
	}
}

func legacyStatus(category string) string {
	switch category {
	case "UNSTARTED":
		return "TODO"
	case "STARTED":
		return "IN_PROGRESS"
	case "COMPLETED":
		return "DONE"
	default:
		return "CANCELED"
	}
}

func sameString(a, b *string) bool {
	return a == nil && b == nil || a != nil && b != nil && *a == *b
}

func sameDate(a, b pgtype.Date) bool {
	return a.Valid == b.Valid && a.InfinityModifier == b.InfinityModifier && (!a.Valid || a.Time.Equal(b.Time))
}
