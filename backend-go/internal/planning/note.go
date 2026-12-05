package planning

import (
	"context"
	"net/http"
	"strings"
	"time"

	"dev.agussuhardi.dayora/internal/web"
	"github.com/jackc/pgx/v5"
	"github.com/jackc/pgx/v5/pgtype"
)

type Note struct {
	ID          pgtype.UUID `json:"id"`
	OwnerID     pgtype.UUID `json:"ownerId"`
	WorkspaceID pgtype.UUID `json:"workspaceId"`
	Title       string      `json:"title"`
	Body        string      `json:"body"`
	Revision    int64       `json:"revision"`
	CreatedAt   time.Time   `json:"createdAt"`
	UpdatedAt   time.Time   `json:"updatedAt"`
	DeletedAt   *time.Time  `json:"deletedAt"`
	BodyFormat  string      `json:"bodyFormat"`
}

type NoteInput struct {
	Title       string
	Body        *string
	WorkspaceID pgtype.UUID
	BodyFormat  *string
}

const noteColumns = "id,owner_id,workspace_id,title,body,revision,created_at,updated_at,deleted_at,body_format"

func (p Planning) notes(r *http.Request, owner pgtype.UUID) ([]Note, error) {
	scope, err := workspaceFilter(r)
	if err != nil {
		return nil, ErrInvalid
	}
	search := r.URL.Query().Get("q")
	if strings.TrimSpace(search) != "" && web.TextLength(search) > 240 {
		return nil, ErrInvalid
	}
	search = strings.TrimSpace(search)
	ctx := r.Context()
	if scope.Valid {
		if err := RequireWorkspace(ctx, p.DB, owner, scope); err != nil {
			return nil, err
		}
	}
	query := "select " + noteColumns + " from note where owner_id=$1 and ($2::uuid is null or workspace_id=$2) and deleted_at is null"
	args := []any{owner, scope}
	if search != "" {
		query += " and (to_tsvector('simple',title) || to_tsvector('simple',body)) @@ plainto_tsquery('simple',$3)"
		args = append(args, search)
	}
	query += " order by updated_at desc,id"
	if search != "" {
		query += " limit 100"
	}
	rows, err := p.DB.Query(ctx, query, args...)
	if err != nil {
		return nil, err
	}
	return pgx.CollectRows(rows, pgx.RowToStructByPos[Note])
}

func findNote(ctx context.Context, db rowQuery, owner, id pgtype.UUID) (Note, error) {
	return scanNote(db.QueryRow(ctx, "select "+noteColumns+" from note where owner_id=$1 and id=$2 and deleted_at is null", owner, id))
}

func scanNote(r pgx.Row) (item Note, err error) {
	err = r.Scan(&item.ID, &item.OwnerID, &item.WorkspaceID, &item.Title, &item.Body, &item.Revision,
		&item.CreatedAt, &item.UpdatedAt, &item.DeletedAt, &item.BodyFormat)
	return
}

func CreateNote(ctx context.Context, tx pgx.Tx, owner, id pgtype.UUID, input NoteInput) (Note, error) {
	if !validNote(input) {
		return Note{}, ErrInvalid
	}
	scope, err := ResolveWorkspace(ctx, tx, owner, input.WorkspaceID)
	if err != nil {
		return Note{}, err
	}
	return scanNote(tx.QueryRow(ctx, `insert into note(id,owner_id,workspace_id,title,body,body_format)
		values(coalesce($1,gen_random_uuid()),$2,$3,$4,$5,coalesce($6,'PLAIN_TEXT')) returning `+noteColumns,
		id, owner, scope, input.Title, input.Body, input.BodyFormat))
}

func UpdateNote(ctx context.Context, tx pgx.Tx, owner, id pgtype.UUID, revision int64, input NoteInput) (Note, error) {
	if !validNote(input) {
		return Note{}, ErrInvalid
	}
	old, err := findNote(ctx, tx, owner, id)
	if err != nil {
		return Note{}, err
	}
	if revision != old.Revision {
		return Note{}, errConflict
	}
	return scanNote(tx.QueryRow(ctx, `update note set title=$3,body=$4,body_format=coalesce($5,body_format),
		revision=revision+1,updated_at=now() where owner_id=$1 and id=$2 returning `+noteColumns,
		owner, id, input.Title, input.Body, input.BodyFormat))
}

func DeleteNote(ctx context.Context, tx pgx.Tx, owner, id pgtype.UUID, revision int64) error {
	old, err := findNote(ctx, tx, owner, id)
	if err != nil {
		return err
	}
	if revision != old.Revision {
		return errConflict
	}
	_, err = tx.Exec(ctx, "update note set deleted_at=now(),updated_at=now(),revision=revision+1 where owner_id=$1 and id=$2", owner, id)
	return err
}

func validNote(input NoteInput) bool {
	return titleValid(input.Title, web.TextLength(input.Title)) && input.Body != nil &&
		(input.BodyFormat == nil || *input.BodyFormat == "PLAIN_TEXT" || *input.BodyFormat == "MARKDOWN")
}
