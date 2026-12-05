package planning

import (
	"context"
	"errors"
	"net/http"
	"strings"

	"dev.agussuhardi.dayora/internal/identity"
	"dev.agussuhardi.dayora/internal/postgres"
	"dev.agussuhardi.dayora/internal/web"
	"github.com/jackc/pgx/v5"
	"github.com/jackc/pgx/v5/pgtype"
	"github.com/jackc/pgx/v5/pgxpool"
)

type Planning struct {
	DB *pgxpool.Pool
}

type workspace struct {
	ID      pgtype.UUID `json:"id"`
	OwnerID pgtype.UUID `json:"ownerId"`
	Name    string      `json:"name"`
}

func (p Planning) Routes(mux *http.ServeMux, auth *identity.Identity) {
	mux.HandleFunc("GET /api/workspaces", auth.Require(p.workspaces))
	mux.HandleFunc("POST /api/workspaces", auth.Require(p.createWorkspace))
	p.taskRoutes(mux, auth)
	p.statusRoutes(mux, auth)
	p.labelRoutes(mux, auth)
	p.trackingRoutes(mux, auth)
	collection[NoteInput, Note]{path: "/api/notes", limit: 8 << 20, list: p.notes, find: findNote,
		create: CreateNote, update: UpdateNote, remove: DeleteNote}.routes(p, mux, auth)
	collection[EventInput, Event]{path: "/api/calendar", limit: 8192, list: p.calendar, find: findEvent,
		create: CreateEvent, update: UpdateEvent, remove: DeleteEvent}.routes(p, mux, auth)
	base := "/api/workspaces/{workspaceId}/projects"
	mux.HandleFunc("GET "+base, auth.Require(p.projects))
	mux.HandleFunc("POST "+base, auth.Require(p.createProject))
	mux.HandleFunc("GET "+base+"/{id}", auth.Require(p.project))
	mux.HandleFunc("PUT "+base+"/{id}", auth.Require(p.updateProject))
	mux.HandleFunc("DELETE "+base+"/{id}", auth.Require(p.deleteProject))
}

func personalWorkspace(ctx context.Context, tx pgx.Tx, owner pgtype.UUID) (pgtype.UUID, error) {
	var id pgtype.UUID
	err := tx.QueryRow(ctx, "select id from workspace where owner_id=$1 and name='Personal'", owner).Scan(&id)
	if !errors.Is(err, pgx.ErrNoRows) {
		return id, err
	}
	if err := postgres.LockAccount(ctx, tx, owner); err != nil {
		return id, err
	}
	if _, err := tx.Exec(ctx, `insert into workspace(id,owner_id,name,created_at)
		values(gen_random_uuid(),$1,'Personal',now()) on conflict(owner_id,name) do nothing`, owner); err != nil {
		return id, err
	}
	err = tx.QueryRow(ctx, "select id from workspace where owner_id=$1 and name='Personal'", owner).Scan(&id)
	return id, err
}

func (p Planning) workspaces(w http.ResponseWriter, r *http.Request, session identity.Session) {
	ctx := r.Context()
	var items []workspace
	err := pgx.BeginFunc(ctx, p.DB, func(tx pgx.Tx) error {
		if _, err := personalWorkspace(ctx, tx, session.Owner); err != nil {
			return err
		}
		rows, err := tx.Query(ctx, "select id,owner_id,name from workspace where owner_id=$1 order by created_at,id", session.Owner)
		if err != nil {
			return err
		}
		items, err = pgx.CollectRows(rows, pgx.RowToStructByPos[workspace])
		return err
	})
	if err != nil {
		respondError(w, err)
		return
	}
	web.JSON(w, http.StatusOK, items)
}

func (p Planning) createWorkspace(w http.ResponseWriter, r *http.Request, session identity.Session) {
	var input struct{ Name string }
	if err := web.Decode(w, r, &input, 8192); err != nil {
		web.Error(w, http.StatusBadRequest)
		return
	}
	input.Name = strings.TrimSpace(input.Name)
	if input.Name == "" || web.TextLength(input.Name) > 120 {
		web.Error(w, http.StatusBadRequest)
		return
	}
	ctx := r.Context()
	item := workspace{OwnerID: session.Owner, Name: input.Name}
	err := pgx.BeginFunc(ctx, p.DB, func(tx pgx.Tx) error {
		if err := postgres.LockAccount(ctx, tx, session.Owner); err != nil {
			return err
		}
		return tx.QueryRow(ctx, `insert into workspace(id,owner_id,name,created_at) values(gen_random_uuid(),$1,$2,now())
			returning id`, session.Owner, input.Name).Scan(&item.ID)
	})
	if err != nil {
		respondError(w, err)
		return
	}
	web.JSON(w, http.StatusCreated, item)
}
