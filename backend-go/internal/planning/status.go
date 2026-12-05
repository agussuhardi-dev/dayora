package planning

import (
	"context"
	"io"
	"net/http"
	"strings"

	"dev.agussuhardi.dayora/internal/identity"
	"dev.agussuhardi.dayora/internal/web"
	"github.com/jackc/pgx/v5"
	"github.com/jackc/pgx/v5/pgtype"
)

type taskStatus struct {
	ID          pgtype.UUID `json:"id"`
	WorkspaceID pgtype.UUID `json:"workspaceId"`
	Name        string      `json:"name"`
	Category    string      `json:"category"`
	Color       *string     `json:"color"`
	Position    int         `json:"position"`
	IsDefault   bool        `json:"isDefault"`
	Archived    bool        `json:"archived"`
}

type statusInput struct {
	Name, Category, Color *string
	IsDefault             *bool
}

const statusColumns = "id,workspace_id,name,category,color,position,is_default,archived"

func (p Planning) statusRoutes(mux *http.ServeMux, auth *identity.Identity) {
	base := "/api/workspaces/{workspaceId}/task-statuses"
	mux.HandleFunc("GET "+base, auth.Require(p.statuses))
	for _, route := range []struct{ pattern, action string }{
		{"POST " + base, "create"},
		{"PATCH " + base + "/{id}", "patch"},
		{"POST " + base + "/reorder", "reorder"},
		{"POST " + base + "/{id}/archive", "archive"},
		{"POST " + base + "/{id}/restore", "restore"},
		{"DELETE " + base + "/{id}", "delete"},
	} {
		mux.HandleFunc(route.pattern, auth.Require(func(w http.ResponseWriter, r *http.Request, s identity.Session) {
			p.changeStatus(w, r, s, route.action)
		}))
	}
}

func (p Planning) statuses(w http.ResponseWriter, r *http.Request, s identity.Session) {
	scope, err := workspacePath(r)
	if err != nil {
		respondError(w, err)
		return
	}
	if err := RequireWorkspace(r.Context(), p.DB, s.Owner, scope); err != nil {
		respondError(w, err)
		return
	}
	items, err := listStatuses(r.Context(), p.DB, s.Owner, scope)
	writeRecord(w, http.StatusOK, items, err)
}

func (p Planning) changeStatus(w http.ResponseWriter, r *http.Request, s identity.Session, action string) {
	scope, err := workspacePath(r)
	if err != nil {
		respondError(w, err)
		return
	}
	var id pgtype.UUID
	var update statusInput
	var order struct{ StatusIDs []pgtype.UUID }
	var archive struct{ ReplacementStatusID pgtype.UUID }
	switch action {
	case "create", "patch":
		if err := web.Decode(w, r, &update, 8192); err != nil || !update.valid(action == "create") {
			respondError(w, ErrInvalid)
			return
		}
	case "reorder":
		if err := web.Decode(w, r, &order, 131072); err != nil || order.StatusIDs == nil {
			respondError(w, ErrInvalid)
			return
		}
	case "archive":
		if err := web.Decode(w, r, &archive, 8192); err != nil && err != io.EOF {
			respondError(w, ErrInvalid)
			return
		}
	}
	if action != "create" && action != "reorder" {
		id, err = requestID(r)
		if err != nil {
			respondError(w, ErrInvalid)
			return
		}
	}
	ctx := r.Context()
	item, err := ownedWrite(ctx, p.DB, s.Owner, func(tx pgx.Tx) (any, error) {
		if action == "create" || action == "reorder" {
			if err := RequireWorkspace(ctx, tx, s.Owner, scope); err != nil {
				return nil, err
			}
		}
		switch action {
		case "create":
			return createStatus(ctx, tx, s.Owner, scope, update)
		case "reorder":
			return reorderStatuses(ctx, tx, s.Owner, scope, order.StatusIDs)
		}
		old, err := findStatus(ctx, tx, s.Owner, scope, id)
		if err != nil {
			return nil, err
		}
		switch action {
		case "patch":
			return patchStatus(ctx, tx, s.Owner, old, update)
		case "delete", "archive":
			return removeStatus(ctx, tx, s.Owner, old, archive.ReplacementStatusID, action == "archive")
		default:
			_, err := tx.Exec(ctx, "update task_status set archived=false where owner_id=$1 and workspace_id=$2 and id=$3", s.Owner, scope, id)
			old.Archived = false
			return old, err
		}
	})
	status := http.StatusOK
	if action == "create" {
		status = http.StatusCreated
	} else if action == "delete" {
		status = http.StatusNoContent
	}
	writeRecord(w, status, item, err)
}

func (input statusInput) valid(create bool) bool {
	if create && (input.Name == nil || input.Category == nil) {
		return false
	}
	if input.Name != nil {
		name := strings.TrimSpace(*input.Name)
		if name == "" || web.TextLength(name) > 120 {
			return false
		}
		*input.Name = name
	}
	if input.Category != nil && !validCategory(*input.Category) {
		return false
	}
	return input.Color == nil || colorPattern.MatchString(*input.Color)
}

func validCategory(value string) bool {
	switch value {
	case "UNSTARTED", "STARTED", "COMPLETED", "CANCELED":
		return true
	}
	return false
}

func findStatus(ctx context.Context, db rowQuery, owner, workspace, id pgtype.UUID) (taskStatus, error) {
	return scanStatus(db.QueryRow(ctx, "select "+statusColumns+" from task_status where owner_id=$1 and workspace_id=$2 and id=$3", owner, workspace, id))
}

func scanStatus(row pgx.Row) (item taskStatus, err error) {
	err = row.Scan(&item.ID, &item.WorkspaceID, &item.Name, &item.Category, &item.Color, &item.Position, &item.IsDefault, &item.Archived)
	return
}

func listStatuses(ctx context.Context, db querier, owner, workspace pgtype.UUID) ([]taskStatus, error) {
	rows, err := db.Query(ctx, "select "+statusColumns+" from task_status where owner_id=$1 and workspace_id=$2 order by position,id", owner, workspace)
	if err != nil {
		return nil, err
	}
	return pgx.CollectRows(rows, pgx.RowToStructByPos[taskStatus])
}

func createStatus(ctx context.Context, tx pgx.Tx, owner, scope pgtype.UUID, input statusInput) (taskStatus, error) {
	isDefault := input.IsDefault != nil && *input.IsDefault
	if isDefault && *input.Category != "UNSTARTED" {
		return taskStatus{}, ErrInvalid
	}
	if isDefault {
		if err := clearDefault(ctx, tx, owner, scope); err != nil {
			return taskStatus{}, err
		}
	}
	return scanStatus(tx.QueryRow(ctx, `insert into task_status(id,owner_id,workspace_id,name,category,color,position,is_default)
		values(gen_random_uuid(),$1,$2,$3,$4,$5,coalesce((select max(position)+1 from task_status where workspace_id=$2),0),$6)
		returning `+statusColumns, owner, scope, *input.Name, *input.Category, input.Color, isDefault))
}

func patchStatus(ctx context.Context, tx pgx.Tx, owner pgtype.UUID, old taskStatus, input statusInput) (taskStatus, error) {
	category, isDefault := old.Category, old.IsDefault
	if input.Category != nil {
		category = *input.Category
	}
	if input.IsDefault != nil {
		isDefault = *input.IsDefault
	}
	if isDefault && (category != "UNSTARTED" || old.Archived) || old.IsDefault && !isDefault {
		return taskStatus{}, ErrInvalid
	}
	if category != old.Category {
		used, err := statusUsed(ctx, tx, owner, old)
		if err != nil {
			return taskStatus{}, err
		}
		if used || old.IsDefault {
			return taskStatus{}, ErrInvalid
		}
		if err := keepCategory(ctx, tx, owner, old); err != nil {
			return taskStatus{}, err
		}
	}
	if input.IsDefault != nil && *input.IsDefault {
		if err := clearDefault(ctx, tx, owner, old.WorkspaceID); err != nil {
			return taskStatus{}, err
		}
	}
	return scanStatus(tx.QueryRow(ctx, `update task_status set name=coalesce($4,name),category=$5,color=coalesce($6,color),is_default=$7
		where owner_id=$1 and workspace_id=$2 and id=$3 returning `+statusColumns,
		owner, old.WorkspaceID, old.ID, input.Name, category, input.Color, isDefault))
}

func reorderStatuses(ctx context.Context, tx pgx.Tx, owner, scope pgtype.UUID, ids []pgtype.UUID) ([]taskStatus, error) {
	all, err := listStatuses(ctx, tx, owner, scope)
	if err != nil {
		return nil, err
	}
	if len(all) != len(ids) {
		return nil, ErrInvalid
	}
	valid := make(map[pgtype.UUID]bool, len(all))
	for _, item := range all {
		valid[item.ID] = true
	}
	for _, id := range ids {
		if !valid[id] {
			return nil, ErrInvalid
		}
		delete(valid, id)
	}
	_, err = tx.Exec(ctx, `update task_status s set position=requested.ordinality-1
		from unnest($3::uuid[]) with ordinality requested(id,ordinality)
		where s.owner_id=$1 and s.workspace_id=$2 and s.id=requested.id`, owner, scope, ids)
	if err != nil {
		return nil, err
	}
	return listStatuses(ctx, tx, owner, scope)
}

func removeStatus(ctx context.Context, tx pgx.Tx, owner pgtype.UUID, old taskStatus, replacement pgtype.UUID, archive bool) (taskStatus, error) {
	if old.IsDefault || archive && replacement == old.ID {
		return old, ErrInvalid
	}
	if err := keepCategory(ctx, tx, owner, old); err != nil {
		return old, err
	}
	used, err := statusUsed(ctx, tx, owner, old)
	if err != nil {
		return old, err
	}
	if !archive {
		if used {
			return old, ErrInvalid
		}
		_, err := tx.Exec(ctx, "delete from task_status where owner_id=$1 and workspace_id=$2 and id=$3", owner, old.WorkspaceID, old.ID)
		return old, err
	}
	if used {
		if !replacement.Valid {
			return old, ErrInvalid
		}
		target, err := findStatus(ctx, tx, owner, old.WorkspaceID, replacement)
		if err != nil {
			return old, err
		}
		if target.Archived {
			return old, ErrInvalid
		}
		// The task trigger maps the new category to legacy status and completion.
		if _, err := tx.Exec(ctx, `update task set status_id=$4,revision=revision+1,updated_at=now()
			where owner_id=$1 and workspace_id=$2 and status_id=$3`, owner, old.WorkspaceID, old.ID, target.ID); err != nil {
			return old, err
		}
	}
	_, err = tx.Exec(ctx, "update task_status set archived=true where owner_id=$1 and workspace_id=$2 and id=$3", owner, old.WorkspaceID, old.ID)
	old.Archived = true
	return old, err
}

func statusUsed(ctx context.Context, db rowQuery, owner pgtype.UUID, item taskStatus) (bool, error) {
	var used bool
	err := db.QueryRow(ctx, "select exists(select 1 from task where owner_id=$1 and workspace_id=$2 and status_id=$3)", owner, item.WorkspaceID, item.ID).Scan(&used)
	return used, err
}

func keepCategory(ctx context.Context, db rowQuery, owner pgtype.UUID, item taskStatus) error {
	if item.Archived || (item.Category != "UNSTARTED" && item.Category != "COMPLETED") {
		return nil
	}
	var remains bool
	err := db.QueryRow(ctx, `select exists(select 1 from task_status where owner_id=$1 and workspace_id=$2
		and category=$3 and id<>$4 and not archived)`, owner, item.WorkspaceID, item.Category, item.ID).Scan(&remains)
	if err == nil && !remains {
		return ErrInvalid
	}
	return err
}

func clearDefault(ctx context.Context, tx pgx.Tx, owner, scope pgtype.UUID) error {
	_, err := tx.Exec(ctx, "update task_status set is_default=false where owner_id=$1 and workspace_id=$2 and is_default", owner, scope)
	return err
}
