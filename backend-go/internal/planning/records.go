package planning

import (
	"context"
	"errors"
	"net/http"
	"strconv"
	"strings"
	"time"

	"dev.agussuhardi.dayora/internal/postgres"
	"github.com/jackc/pgx/v5"
	"github.com/jackc/pgx/v5/pgtype"
)

var ErrInvalid = errors.New("invalid planning input")

type rowQuery interface {
	QueryRow(context.Context, string, ...any) pgx.Row
}

func RequireWorkspace(ctx context.Context, db rowQuery, owner, scope pgtype.UUID) error {
	var exists bool
	if err := db.QueryRow(ctx, "select exists(select 1 from workspace where owner_id=$1 and id=$2)", owner, scope).Scan(&exists); err != nil {
		return err
	}
	if !exists {
		return ErrInvalid
	}
	return nil
}

func ResolveWorkspace(ctx context.Context, tx pgx.Tx, owner, scope pgtype.UUID) (pgtype.UUID, error) {
	if !scope.Valid {
		return personalWorkspace(ctx, tx, owner)
	}
	return scope, RequireWorkspace(ctx, tx, owner, scope)
}

func RequireTask(ctx context.Context, db rowQuery, owner, scope, id pgtype.UUID) error {
	if !id.Valid {
		return nil
	}
	var exists bool
	if err := db.QueryRow(ctx, `select exists(select 1 from task where owner_id=$1
		and workspace_id=$2 and id=$3 and deleted_at is null)`, owner, scope, id).Scan(&exists); err != nil {
		return err
	}
	if !exists {
		return ErrInvalid
	}
	return nil
}

func requireProject(ctx context.Context, db rowQuery, owner, scope, id pgtype.UUID, active bool) error {
	if !id.Valid {
		return nil
	}
	var exists bool
	if err := db.QueryRow(ctx, `select exists(select 1 from project where owner_id=$1
		and workspace_id=$2 and id=$3 and deleted_at is null and (not $4 or not archived))`, owner, scope, id, active).Scan(&exists); err != nil {
		return err
	}
	if !exists {
		return ErrInvalid
	}
	return nil
}

func ownedWrite[T any](ctx context.Context, db interface {
	Begin(context.Context) (pgx.Tx, error)
},
	owner pgtype.UUID, write func(pgx.Tx) (T, error)) (T, error) {
	var result T
	err := pgx.BeginFunc(ctx, db, func(tx pgx.Tx) error {
		if err := postgres.LockAccount(ctx, tx, owner); err != nil {
			return err
		}
		var err error
		result, err = write(tx)
		return err
	})
	return result, err
}

func requestID(r *http.Request) (id pgtype.UUID, err error) {
	err = id.Scan(r.PathValue("id"))
	return
}

func revisionPath(r *http.Request) (pgtype.UUID, int64, error) {
	id, err := requestID(r)
	if err != nil {
		return id, 0, ErrInvalid
	}
	revision, err := strconv.ParseInt(r.URL.Query().Get("baseRevision"), 10, 64)
	if err != nil {
		return id, 0, ErrInvalid
	}
	return id, revision, nil
}

func workspaceFilter(r *http.Request) (scope pgtype.UUID, err error) {
	if value := r.URL.Query().Get("workspaceId"); value != "" {
		err = scope.Scan(value)
	}
	return
}

func rangeFilter(r *http.Request, max time.Duration) (time.Time, time.Time, error) {
	from, errFrom := time.Parse(time.RFC3339Nano, r.URL.Query().Get("from"))
	to, errTo := time.Parse(time.RFC3339Nano, r.URL.Query().Get("to"))
	if errFrom != nil || errTo != nil || !to.After(from) || to.Sub(from) > max {
		return time.Time{}, time.Time{}, ErrInvalid
	}
	return from, to, nil
}

func titleValid(text string, length int) bool {
	return strings.TrimSpace(text) != "" && length <= 240
}

// IsConflict reports a revision or idempotency conflict from a planning write.
func IsConflict(err error) bool { return errors.Is(err, errConflict) }
