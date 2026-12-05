package planning

import (
	"context"
	"net/http"
	"time"

	"dev.agussuhardi.dayora/internal/web"
	"github.com/jackc/pgx/v5"
	"github.com/jackc/pgx/v5/pgtype"
)

type Event struct {
	ID          pgtype.UUID `json:"id"`
	OwnerID     pgtype.UUID `json:"ownerId"`
	TaskID      pgtype.UUID `json:"taskId"`
	Title       string      `json:"title"`
	StartsAt    time.Time   `json:"startsAt"`
	EndsAt      time.Time   `json:"endsAt"`
	Timezone    string      `json:"timezone"`
	Category    *string     `json:"category"`
	Color       *string     `json:"color"`
	Revision    int64       `json:"revision"`
	CreatedAt   time.Time   `json:"createdAt"`
	UpdatedAt   time.Time   `json:"updatedAt"`
	DeletedAt   *time.Time  `json:"deletedAt"`
	WorkspaceID pgtype.UUID `json:"workspaceId"`
	Kind        string      `json:"kind"`
	ProjectID   pgtype.UUID `json:"projectId"`
}

type EventInput struct {
	TaskID      pgtype.UUID
	Title       string
	StartsAt    time.Time
	EndsAt      time.Time
	Timezone    string
	Category    *string
	Color       *string
	WorkspaceID pgtype.UUID
	Kind        *string
	ProjectID   pgtype.UUID
}

const eventColumns = "id,owner_id,task_id,title,starts_at,ends_at,timezone,category,color,revision,created_at,updated_at,deleted_at,workspace_id,kind,project_id"

func (p Planning) calendar(r *http.Request, owner pgtype.UUID) ([]Event, error) {
	scope, scopeErr := workspaceFilter(r)
	from, to, err := rangeFilter(r, 7*24*time.Hour)
	if scopeErr != nil || err != nil {
		return nil, ErrInvalid
	}
	ctx := r.Context()
	if scope.Valid {
		if err := RequireWorkspace(ctx, p.DB, owner, scope); err != nil {
			return nil, err
		}
	}
	rows, err := p.DB.Query(ctx, "select "+eventColumns+` from calendar_event where owner_id=$1 and deleted_at is null
		and ($2::uuid is null or workspace_id=$2) and starts_at<$4 and ends_at>$3 order by starts_at,id`, owner, scope, from, to)
	if err != nil {
		return nil, err
	}
	return pgx.CollectRows(rows, pgx.RowToStructByPos[Event])
}

func findEvent(ctx context.Context, db rowQuery, owner, id pgtype.UUID) (Event, error) {
	return scanEvent(db.QueryRow(ctx, "select "+eventColumns+" from calendar_event where owner_id=$1 and id=$2 and deleted_at is null", owner, id))
}

func scanEvent(row pgx.Row) (item Event, err error) {
	err = row.Scan(&item.ID, &item.OwnerID, &item.TaskID, &item.Title, &item.StartsAt, &item.EndsAt, &item.Timezone, &item.Category,
		&item.Color, &item.Revision, &item.CreatedAt, &item.UpdatedAt, &item.DeletedAt, &item.WorkspaceID, &item.Kind, &item.ProjectID)
	return
}

func CreateEvent(ctx context.Context, tx pgx.Tx, owner, id pgtype.UUID, input EventInput) (Event, error) {
	if !validEvent(input) {
		return Event{}, ErrInvalid
	}
	scope, err := ResolveWorkspace(ctx, tx, owner, input.WorkspaceID)
	if err != nil {
		return Event{}, err
	}
	if err := RequireTask(ctx, tx, owner, scope, input.TaskID); err != nil {
		return Event{}, err
	}
	if err := requireProject(ctx, tx, owner, scope, input.ProjectID, false); err != nil {
		return Event{}, err
	}
	return scanEvent(tx.QueryRow(ctx, `insert into calendar_event(id,owner_id,workspace_id,task_id,title,starts_at,ends_at,timezone,category,color,kind,project_id,created_at,updated_at)
		values(coalesce($1,gen_random_uuid()),$2,$3,$4,$5,$6,$7,$8,$9,$10,coalesce($11,'EVENT'),$12,now(),now()) returning `+eventColumns,
		id, owner, scope, input.TaskID, input.Title, input.StartsAt, input.EndsAt, input.Timezone, input.Category, input.Color, input.Kind, input.ProjectID))
}

func UpdateEvent(ctx context.Context, tx pgx.Tx, owner, id pgtype.UUID, revision int64, input EventInput) (Event, error) {
	if !validEvent(input) {
		return Event{}, ErrInvalid
	}
	old, err := findEvent(ctx, tx, owner, id)
	if err != nil {
		return Event{}, err
	}
	if old.Revision != revision {
		return Event{}, errConflict
	}
	if input.WorkspaceID.Valid && input.WorkspaceID != old.WorkspaceID {
		return Event{}, ErrInvalid
	}
	if err := RequireTask(ctx, tx, owner, old.WorkspaceID, input.TaskID); err != nil {
		return Event{}, err
	}
	project := input.ProjectID
	if input.Kind == nil && !project.Valid {
		project = old.ProjectID
	}
	if project != old.ProjectID {
		if err := requireProject(ctx, tx, owner, old.WorkspaceID, project, false); err != nil {
			return Event{}, err
		}
	}
	return scanEvent(tx.QueryRow(ctx, `update calendar_event set task_id=$3,title=$4,starts_at=$5,ends_at=$6,timezone=$7,category=$8,color=$9,
		kind=coalesce($10,kind),project_id=$11,revision=revision+1,updated_at=now()
		where owner_id=$1 and id=$2 returning `+eventColumns, owner, id, input.TaskID, input.Title, input.StartsAt, input.EndsAt,
		input.Timezone, input.Category, input.Color, input.Kind, project))
}

func DeleteEvent(ctx context.Context, tx pgx.Tx, owner, id pgtype.UUID, revision int64) error {
	old, err := findEvent(ctx, tx, owner, id)
	if err != nil {
		return err
	}
	if old.Revision != revision {
		return errConflict
	}
	_, err = tx.Exec(ctx, "update calendar_event set deleted_at=now(),updated_at=now(),revision=revision+1 where owner_id=$1 and id=$2", owner, id)
	return err
}

func validEvent(input EventInput) bool {
	_, zoneErr := time.LoadLocation(input.Timezone)
	return titleValid(input.Title, web.TextLength(input.Title)) && !input.StartsAt.IsZero() && input.EndsAt.After(input.StartsAt) &&
		zoneErr == nil && input.Timezone != "" && input.Timezone != "Local" &&
		(input.Category == nil || web.TextLength(*input.Category) <= 64) && (input.Color == nil || web.TextLength(*input.Color) <= 32) &&
		(input.Kind == nil || *input.Kind == "EVENT" || *input.Kind == "TIME_BLOCK")
}
