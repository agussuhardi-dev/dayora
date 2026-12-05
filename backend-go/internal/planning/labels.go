package planning

import (
	"context"
	"net/http"
	"strings"

	"dev.agussuhardi.dayora/internal/identity"
	"dev.agussuhardi.dayora/internal/web"
	"github.com/jackc/pgx/v5"
	"github.com/jackc/pgx/v5/pgtype"
)

type label struct {
	ID          pgtype.UUID `json:"id"`
	WorkspaceID pgtype.UUID `json:"workspaceId"`
	Name        string      `json:"name"`
	Color       string      `json:"color"`
}

func (p Planning) labelRoutes(mux *http.ServeMux, auth *identity.Identity) {
	mux.HandleFunc("GET /api/workspaces/{workspaceId}/labels", auth.Require(p.workspaceLabels))
	mux.HandleFunc("POST /api/workspaces/{workspaceId}/labels", auth.Require(p.createLabel))
	mux.HandleFunc("DELETE /api/workspaces/{workspaceId}/labels/{id}", auth.Require(p.deleteLabel))
	mux.HandleFunc("GET /api/tasks/{id}/labels", auth.Require(p.taskLabels))
	mux.HandleFunc("PUT /api/tasks/{id}/labels", auth.Require(p.setLabels))
}

func (p Planning) workspaceLabels(w http.ResponseWriter, r *http.Request, s identity.Session) {
	scope, err := workspacePath(r)
	if err != nil {
		respondError(w, err)
		return
	}
	ctx := r.Context()
	if err := RequireWorkspace(ctx, p.DB, s.Owner, scope); err != nil {
		respondError(w, err)
		return
	}
	items, err := collectLabels(ctx, p.DB, `select id,workspace_id,name,color from label
		where owner_id=$1 and workspace_id=$2 order by lower(name),id`, s.Owner, scope)
	writeRecord(w, http.StatusOK, items, err)
}

func (p Planning) createLabel(w http.ResponseWriter, r *http.Request, s identity.Session) {
	scope, err := workspacePath(r)
	var in struct{ Name, Color string }
	if err != nil || web.Decode(w, r, &in, 8192) != nil {
		respondError(w, ErrInvalid)
		return
	}
	in.Name = strings.TrimSpace(in.Name)
	if in.Name == "" || web.TextLength(in.Name) > 120 || !colorPattern.MatchString(in.Color) {
		respondError(w, ErrInvalid)
		return
	}
	ctx := r.Context()
	item, err := ownedWrite(ctx, p.DB, s.Owner, func(tx pgx.Tx) (label, error) {
		var item label
		if err := RequireWorkspace(ctx, tx, s.Owner, scope); err != nil {
			return item, err
		}
		err := tx.QueryRow(ctx, `insert into label(id,owner_id,workspace_id,name,color)
			values(gen_random_uuid(),$1,$2,$3,$4) returning id,workspace_id,name,color`,
			s.Owner, scope, in.Name, in.Color).Scan(&item.ID, &item.WorkspaceID, &item.Name, &item.Color)
		return item, err
	})
	writeRecord(w, http.StatusCreated, item, err)
}

func (p Planning) deleteLabel(w http.ResponseWriter, r *http.Request, s identity.Session) {
	scope, scopeErr := workspacePath(r)
	id, err := requestID(r)
	if scopeErr != nil || err != nil {
		respondError(w, ErrInvalid)
		return
	}
	ctx := r.Context()
	_, err = ownedWrite(ctx, p.DB, s.Owner, func(tx pgx.Tx) (struct{}, error) {
		if err := RequireWorkspace(ctx, tx, s.Owner, scope); err != nil {
			return struct{}{}, err
		}
		tag, err := tx.Exec(ctx, "delete from label where owner_id=$1 and workspace_id=$2 and id=$3", s.Owner, scope, id)
		if err == nil && tag.RowsAffected() == 0 {
			err = pgx.ErrNoRows
		}
		return struct{}{}, err
	})
	writeRecord(w, http.StatusNoContent, nil, err)
}

func (p Planning) taskLabels(w http.ResponseWriter, r *http.Request, s identity.Session) {
	id, err := requestID(r)
	if err != nil {
		respondError(w, ErrInvalid)
		return
	}
	ctx := r.Context()
	if _, err := FindTask(ctx, p.DB, s.Owner, id); err != nil {
		respondError(w, err)
		return
	}
	items, err := collectLabels(ctx, p.DB, `select l.id,l.workspace_id,l.name,l.color
		from task_label t join label l on l.id=t.label_id where t.owner_id=$1 and t.task_id=$2 order by lower(l.name),l.id`,
		s.Owner, id)
	writeRecord(w, http.StatusOK, items, err)
}

func (p Planning) setLabels(w http.ResponseWriter, r *http.Request, s identity.Session) {
	id, err := requestID(r)
	var in struct{ LabelIDs []pgtype.UUID }
	if err != nil || web.Decode(w, r, &in, 131072) != nil || in.LabelIDs == nil {
		respondError(w, ErrInvalid)
		return
	}
	unique := make(map[pgtype.UUID]bool)
	for _, labelID := range in.LabelIDs {
		if !labelID.Valid {
			respondError(w, ErrInvalid)
			return
		}
		unique[labelID] = true
	}
	ctx := r.Context()
	items, err := ownedWrite(ctx, p.DB, s.Owner, func(tx pgx.Tx) ([]label, error) {
		task, err := FindTask(ctx, tx, s.Owner, id)
		if err != nil {
			return nil, err
		}
		items, err := collectLabels(ctx, tx, `select id,workspace_id,name,color from label where owner_id=$1
			and workspace_id=$2 and id=any($3::uuid[]) order by lower(name),id`, s.Owner, task.WorkspaceID, in.LabelIDs)
		if err != nil {
			return nil, err
		}
		if len(items) != len(unique) {
			return nil, ErrInvalid
		}
		if _, err := tx.Exec(ctx, "delete from task_label where owner_id=$1 and task_id=$2", s.Owner, id); err != nil {
			return nil, err
		}
		_, err = tx.Exec(ctx, `insert into task_label(owner_id,workspace_id,task_id,label_id)
			select $1,$2,$3,id from unnest($4::uuid[]) as requested(id) group by id`, s.Owner, task.WorkspaceID, id, in.LabelIDs)
		return items, err
	})
	writeRecord(w, http.StatusOK, items, err)
}

func workspacePath(r *http.Request) (scope pgtype.UUID, err error) {
	if err = scope.Scan(r.PathValue("workspaceId")); err != nil {
		err = ErrInvalid
	}
	return
}

func collectLabels(ctx context.Context, db querier, query string, args ...any) ([]label, error) {
	rows, err := db.Query(ctx, query, args...)
	if err != nil {
		return nil, err
	}
	return pgx.CollectRows(rows, pgx.RowToStructByPos[label])
}
