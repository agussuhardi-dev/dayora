package syncapi

import (
	"context"
	"encoding/json"
	"errors"
	"log/slog"
	"net/http"
	"strconv"

	"dev.agussuhardi.dayora/internal/identity"
	"dev.agussuhardi.dayora/internal/postgres"
	"dev.agussuhardi.dayora/internal/web"
	"github.com/jackc/pgx/v5"
	"github.com/jackc/pgx/v5/pgtype"
	"github.com/jackc/pgx/v5/pgxpool"
)

type Sync struct{ DB *pgxpool.Pool }

type change struct {
	Cursor     int64           `json:"cursor"`
	EntityType string          `json:"entityType"`
	EntityID   pgtype.UUID     `json:"entityId"`
	Revision   int64           `json:"revision"`
	Deleted    bool            `json:"deleted"`
	Payload    json.RawMessage `json:"payload"`
}

type page struct {
	Cursor  int64    `json:"cursor"`
	Changes []change `json:"changes"`
	HasMore bool     `json:"hasMore"`
}

var errUnknownDevice = errors.New("unknown sync device")

func (s Sync) Routes(mux *http.ServeMux, auth *identity.Identity) {
	mux.HandleFunc("GET /api/sync/bootstrap", auth.Require(s.bootstrap))
	mux.HandleFunc("GET /api/sync/pull", auth.Require(s.pull))
	mux.HandleFunc("POST /api/sync/push", auth.Require(s.push))
}

func (s Sync) bootstrap(w http.ResponseWriter, r *http.Request, session identity.Session) {
	var device pgtype.UUID
	if err := device.Scan(r.URL.Query().Get("deviceId")); err != nil {
		web.Error(w, http.StatusBadRequest)
		return
	}

	ctx := r.Context()
	var result page
	err := pgx.BeginFunc(ctx, s.DB, func(tx pgx.Tx) error {
		if err := postgres.LockAccount(ctx, tx, session.Owner); err != nil {
			return err
		}
		if _, err := tx.Exec(ctx, `insert into sync_device(owner_id,id) values($1,$2)
			on conflict(owner_id,id) do update set last_seen_at=now()`, session.Owner, device); err != nil {
			return err
		}
		rows, err := tx.Query(ctx, `select 0::bigint,entity_type,entity_id,revision,deleted,payload
			from sync_entity where owner_id=$1 order by entity_type,entity_id`, session.Owner)
		if err != nil {
			return err
		}
		result.Changes, err = pgx.CollectRows(rows, pgx.RowToStructByPos[change])
		if err != nil {
			return err
		}
		result.Cursor, err = currentCursor(ctx, tx, session.Owner)
		return err
	})
	writePage(w, result, err)
}

func (s Sync) pull(w http.ResponseWriter, r *http.Request, session identity.Session) {
	q := r.URL.Query()
	var device pgtype.UUID
	cursor, err := strconv.ParseInt(q.Get("cursor"), 10, 64)
	if device.Scan(q.Get("deviceId")) != nil || err != nil || cursor < 0 {
		web.Error(w, http.StatusBadRequest)
		return
	}
	limit := 500
	if value := q.Get("limit"); value != "" {
		limit, err = strconv.Atoi(value)
		if err != nil || limit < 1 || limit > 1000 {
			web.Error(w, http.StatusBadRequest)
			return
		}
	}

	ctx := r.Context()
	result := page{Cursor: cursor}
	err = pgx.BeginFunc(ctx, s.DB, func(tx pgx.Tx) error {
		if err := touchDevice(ctx, tx, session.Owner, device); err != nil {
			return err
		}
		rows, err := tx.Query(ctx, `select cursor,entity_type,entity_id,revision,deleted,payload from sync_change
			where owner_id=$1 and cursor>$2 order by cursor limit $3`, session.Owner, cursor, limit+1)
		if err != nil {
			return err
		}
		result.Changes, err = pgx.CollectRows(rows, pgx.RowToStructByPos[change])
		if err != nil {
			return err
		}
		if len(result.Changes) > limit {
			result.HasMore = true
			result.Changes = result.Changes[:limit]
		}
		if count := len(result.Changes); count > 0 {
			result.Cursor = result.Changes[count-1].Cursor
		}
		return nil
	})
	writePage(w, result, err)
}

func currentCursor(ctx context.Context, tx pgx.Tx, owner pgtype.UUID) (int64, error) {
	var cursor int64
	err := tx.QueryRow(ctx, "select coalesce(max(cursor),0) from sync_change where owner_id=$1", owner).Scan(&cursor)
	return cursor, err
}

func writePage(w http.ResponseWriter, result page, err error) {
	switch {
	case errors.Is(err, errUnknownDevice):
		web.Error(w, http.StatusBadRequest)
	case err != nil:
		slog.Error("sync query failed", "error", err)
		web.Error(w, http.StatusInternalServerError)
	default:
		web.JSON(w, http.StatusOK, result)
	}
}
