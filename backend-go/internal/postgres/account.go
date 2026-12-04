package postgres

import (
	"context"

	"github.com/jackc/pgx/v5"
	"github.com/jackc/pgx/v5/pgtype"
)

// LockAccount keeps write transactions and sync snapshots in the same lock order.
func LockAccount(ctx context.Context, tx pgx.Tx, owner pgtype.UUID) error {
	if _, err := tx.Exec(ctx, `insert into account_event_counter(owner_id) values ($1)
		on conflict (owner_id) do nothing`, owner); err != nil {
		return err
	}
	var sequence int64
	return tx.QueryRow(ctx, "select next_sequence from account_event_counter where owner_id=$1 for update", owner).Scan(&sequence)
}
