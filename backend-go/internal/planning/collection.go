package planning

import (
	"context"
	"errors"
	"net/http"

	"dev.agussuhardi.dayora/internal/identity"
	"dev.agussuhardi.dayora/internal/web"
	"github.com/jackc/pgx/v5"
	"github.com/jackc/pgx/v5/pgtype"
)

type collection[Input, Record any] struct {
	path   string
	limit  int64
	list   func(*http.Request, pgtype.UUID) ([]Record, error)
	find   func(context.Context, rowQuery, pgtype.UUID, pgtype.UUID) (Record, error)
	create func(context.Context, pgx.Tx, pgtype.UUID, pgtype.UUID, Input) (Record, error)
	update func(context.Context, pgx.Tx, pgtype.UUID, pgtype.UUID, int64, Input) (Record, error)
	remove func(context.Context, pgx.Tx, pgtype.UUID, pgtype.UUID, int64) error
}

func (c collection[Input, Record]) routes(p Planning, mux *http.ServeMux, auth *identity.Identity) {
	mux.HandleFunc("GET "+c.path, auth.Require(func(w http.ResponseWriter, r *http.Request, s identity.Session) {
		items, err := c.list(r, s.Owner)
		writeCollection(w, http.StatusOK, items, err)
	}))
	mux.HandleFunc("GET "+c.path+"/{id}", auth.Require(func(w http.ResponseWriter, r *http.Request, s identity.Session) {
		id, err := requestID(r)
		if err != nil {
			respondError(w, ErrInvalid)
			return
		}
		item, err := c.find(r.Context(), p.DB, s.Owner, id)
		writeCollection(w, http.StatusOK, item, err)
	}))
	mux.HandleFunc("POST "+c.path, auth.Require(func(w http.ResponseWriter, r *http.Request, s identity.Session) {
		var input Input
		if err := web.Decode(w, r, &input, c.limit); err != nil {
			respondError(w, ErrInvalid)
			return
		}
		ctx := r.Context()
		item, err := ownedWrite(ctx, p.DB, s.Owner, func(tx pgx.Tx) (Record, error) {
			return c.create(ctx, tx, s.Owner, pgtype.UUID{}, input)
		})
		writeCollection(w, http.StatusCreated, item, err)
	}))
	mux.HandleFunc("PUT "+c.path+"/{id}", auth.Require(func(w http.ResponseWriter, r *http.Request, s identity.Session) {
		id, revision, err := revisionPath(r)
		var input Input
		if err != nil || web.Decode(w, r, &input, c.limit) != nil {
			respondError(w, ErrInvalid)
			return
		}
		ctx := r.Context()
		item, err := ownedWrite(ctx, p.DB, s.Owner, func(tx pgx.Tx) (Record, error) {
			return c.update(ctx, tx, s.Owner, id, revision, input)
		})
		writeCollection(w, http.StatusOK, item, err)
	}))
	mux.HandleFunc("DELETE "+c.path+"/{id}", auth.Require(func(w http.ResponseWriter, r *http.Request, s identity.Session) {
		id, revision, err := revisionPath(r)
		if err != nil {
			respondError(w, err)
			return
		}
		ctx := r.Context()
		_, err = ownedWrite(ctx, p.DB, s.Owner, func(tx pgx.Tx) (struct{}, error) {
			return struct{}{}, c.remove(ctx, tx, s.Owner, id, revision)
		})
		writeCollection(w, http.StatusNoContent, nil, err)
	}))
}

func writeCollection(w http.ResponseWriter, status int, item any, err error) {
	switch {
	case errors.Is(err, pgx.ErrNoRows):
		w.WriteHeader(http.StatusNotFound)
	case errors.Is(err, errConflict):
		w.WriteHeader(http.StatusConflict)
	default:
		writeRecord(w, status, item, err)
	}
}
