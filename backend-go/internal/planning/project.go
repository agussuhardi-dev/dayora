package planning

import (
	"context"
	"errors"
	"log/slog"
	"net/http"
	"regexp"
	"strconv"
	"strings"
	"time"

	"dev.agussuhardi.dayora/internal/identity"
	"dev.agussuhardi.dayora/internal/web"
	"github.com/jackc/pgx/v5"
	"github.com/jackc/pgx/v5/pgconn"
	"github.com/jackc/pgx/v5/pgtype"
)

var (
	colorPattern = regexp.MustCompile(`^#[0-9a-fA-F]{6}$`)
	errConflict  = errors.New("stale project revision")
)

type project struct {
	ID             pgtype.UUID `json:"id"`
	WorkspaceID    pgtype.UUID `json:"workspaceId"`
	Name           string      `json:"name"`
	Color          *string     `json:"color"`
	Archived       bool        `json:"archived"`
	Revision       int64       `json:"revision"`
	CreatedAt      time.Time   `json:"createdAt"`
	UpdatedAt      time.Time   `json:"updatedAt"`
	TotalTasks     int64       `json:"totalTasks"`
	CompletedTasks int64       `json:"completedTasks"`
}

type ProjectInput struct {
	Name     string
	Color    *string
	Archived *bool
}

func (p Planning) projects(w http.ResponseWriter, r *http.Request, session identity.Session) {
	var scope pgtype.UUID
	if err := scope.Scan(r.PathValue("workspaceId")); err != nil {
		web.Error(w, http.StatusBadRequest)
		return
	}
	rows, err := p.DB.Query(r.Context(), projectQuery+" group by p.id order by p.created_at,p.id", session.Owner, scope)
	if err != nil {
		respondError(w, err)
		return
	}
	items, err := pgx.CollectRows(rows, pgx.RowToStructByPos[project])
	if err != nil {
		respondError(w, err)
		return
	}
	web.JSON(w, http.StatusOK, items)
}

func (p Planning) project(w http.ResponseWriter, r *http.Request, session identity.Session) {
	scope, id, err := projectPath(r)
	if err != nil {
		web.Error(w, http.StatusBadRequest)
		return
	}
	item, err := findProject(r.Context(), p.DB, session.Owner, scope, id)
	if err != nil {
		respondError(w, err)
		return
	}
	web.JSON(w, http.StatusOK, item)
}

func (p Planning) createProject(w http.ResponseWriter, r *http.Request, session identity.Session) {
	var scope pgtype.UUID
	input, ok := readProject(w, r)
	if !ok || scope.Scan(r.PathValue("workspaceId")) != nil {
		web.Error(w, http.StatusBadRequest)
		return
	}
	ctx := r.Context()
	item, err := ownedWrite(ctx, p.DB, session.Owner, func(tx pgx.Tx) (project, error) {
		return CreateProject(ctx, tx, session.Owner, scope, pgtype.UUID{}, input)
	})
	writeRecord(w, http.StatusCreated, item, err)
}

func (p Planning) updateProject(w http.ResponseWriter, r *http.Request, session identity.Session) {
	scope, id, pathErr := projectPath(r)
	revision, revisionErr := strconv.ParseInt(r.URL.Query().Get("baseRevision"), 10, 64)
	input, ok := readProject(w, r)
	if !ok || pathErr != nil || revisionErr != nil {
		web.Error(w, http.StatusBadRequest)
		return
	}
	ctx := r.Context()
	item, err := ownedWrite(ctx, p.DB, session.Owner, func(tx pgx.Tx) (project, error) {
		return UpdateProject(ctx, tx, session.Owner, scope, id, revision, input)
	})
	writeRecord(w, http.StatusOK, item, err)
}

func (p Planning) deleteProject(w http.ResponseWriter, r *http.Request, session identity.Session) {
	scope, id, pathErr := projectPath(r)
	revision, revisionErr := strconv.ParseInt(r.URL.Query().Get("baseRevision"), 10, 64)
	if pathErr != nil || revisionErr != nil {
		web.Error(w, http.StatusBadRequest)
		return
	}
	ctx := r.Context()
	_, err := ownedWrite(ctx, p.DB, session.Owner, func(tx pgx.Tx) (struct{}, error) {
		return struct{}{}, DeleteProject(ctx, tx, session.Owner, scope, id, revision)
	})
	writeRecord(w, http.StatusNoContent, nil, err)
}

type querier interface {
	Query(context.Context, string, ...any) (pgx.Rows, error)
}

func findProject(ctx context.Context, db querier, owner, scope, id pgtype.UUID) (project, error) {
	rows, err := db.Query(ctx, projectQuery+" and p.id=$3 group by p.id", owner, scope, id)
	if err != nil {
		return project{}, err
	}
	return pgx.CollectExactlyOneRow(rows, pgx.RowToStructByPos[project])
}

const projectQuery = `select p.id,p.workspace_id,p.name,p.color,p.archived,p.revision,p.created_at,p.updated_at,
	count(t.id),count(t.id) filter(where t.status='DONE')
	from project p left join task t on t.project_id=p.id and t.deleted_at is null
	where p.owner_id=$1 and p.workspace_id=$2 and p.deleted_at is null`

func projectPath(r *http.Request) (scope, id pgtype.UUID, err error) {
	if err = scope.Scan(r.PathValue("workspaceId")); err != nil {
		return
	}
	err = id.Scan(r.PathValue("id"))
	return
}

func readProject(w http.ResponseWriter, r *http.Request) (ProjectInput, bool) {
	var input ProjectInput
	err := web.Decode(w, r, &input, 8192)
	return input, err == nil && validProject(input)
}

func checkWrite(command pgconn.CommandTag, err error) error {
	if err == nil && command.RowsAffected() != 1 {
		return errConflict
	}
	return err
}

func respondError(w http.ResponseWriter, err error) {
	var pgErr *pgconn.PgError
	switch {
	case errors.Is(err, ErrInvalid):
		web.Error(w, http.StatusBadRequest)
	case errors.Is(err, pgx.ErrNoRows):
		web.Error(w, http.StatusNotFound)
	case errors.Is(err, errConflict),
		errors.As(err, &pgErr) && strings.HasPrefix(pgErr.Code, "23"):
		web.Error(w, http.StatusConflict)
	default:
		slog.Error("planning request failed", "error", err)
		web.Error(w, http.StatusInternalServerError)
	}
}

func writeRecord(w http.ResponseWriter, status int, value any, err error) {
	if err != nil {
		respondError(w, err)
	} else if status == http.StatusNoContent {
		w.WriteHeader(status)
	} else {
		web.JSON(w, status, value)
	}
}

func CreateProject(ctx context.Context, tx pgx.Tx, owner, scope, id pgtype.UUID, input ProjectInput) (project, error) {
	if !validProject(input) {
		return project{}, ErrInvalid
	}
	err := tx.QueryRow(ctx, `insert into project(id,owner_id,workspace_id,name,color,archived)
		values(coalesce($1,gen_random_uuid()),$2,$3,$4,$5,coalesce($6,false)) returning id`,
		id, owner, scope, strings.TrimSpace(input.Name), input.Color, input.Archived).Scan(&id)
	if err != nil {
		return project{}, err
	}
	return findProject(ctx, tx, owner, scope, id)
}

func UpdateProject(ctx context.Context, tx pgx.Tx, owner, scope, id pgtype.UUID, revision int64, input ProjectInput) (project, error) {
	if !validProject(input) {
		return project{}, ErrInvalid
	}
	command, err := tx.Exec(ctx, `update project set name=$5,color=$6,archived=coalesce($7,archived),revision=revision+1,updated_at=now()
		where owner_id=$1 and workspace_id=$2 and id=$3 and revision=$4 and deleted_at is null`,
		owner, scope, id, revision, strings.TrimSpace(input.Name), input.Color, input.Archived)
	if err := checkWrite(command, err); err != nil {
		return project{}, err
	}
	return findProject(ctx, tx, owner, scope, id)
}

func DeleteProject(ctx context.Context, tx pgx.Tx, owner, scope, id pgtype.UUID, revision int64) error {
	command, err := tx.Exec(ctx, `update project set deleted_at=now(),revision=revision+1,updated_at=now()
		where owner_id=$1 and workspace_id=$2 and id=$3 and revision=$4 and deleted_at is null`, owner, scope, id, revision)
	if err := checkWrite(command, err); err != nil {
		return err
	}
	_, err = tx.Exec(ctx, `update task set project_id=null,revision=revision+1,updated_at=now()
		where owner_id=$1 and workspace_id=$2 and project_id=$3 and deleted_at is null`, owner, scope, id)
	return err
}

func validProject(input ProjectInput) bool {
	return strings.TrimSpace(input.Name) != "" && web.TextLength(input.Name) <= 160 &&
		(input.Color == nil || colorPattern.MatchString(*input.Color))
}
