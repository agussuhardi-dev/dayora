package cutover

import (
	"context"
	"errors"
	"fmt"
	"io"
	"log/slog"
	"strings"

	"dev.agussuhardi.dayora/migrations"
	"github.com/jackc/pgx/v5"
	"github.com/jackc/pgx/v5/pgxpool"
)

// Parents precede children. Auth sessions, push registrations and expiring
// pairing tokens belong to the old deployment and are issued again by Go.
var tables = strings.Fields(`app_user external_identity account_settings account_event_counter
	workspace project task_status task label task_label calendar_event note habit habit_log habit_goal
	habit_template habit_reminder habit_timer focus_session time_entry activity_device activity_event
	activity_app_icon activity_exclusion activity_focus_period activity_purge activity_rule
	sync_device sync_entity sync_change sync_receipt wear_device wear_command`)

func Import(ctx context.Context, dst *pgxpool.Pool, sourceDSN string) error {
	if err := migrations.Verify(ctx, dst); err != nil {
		return err
	}
	src, err := pgx.Connect(ctx, sourceDSN)
	if err != nil {
		return errors.New("cannot connect to the Spring source database")
	}
	defer src.Close(context.WithoutCancel(ctx))
	snapshot, err := src.BeginTx(ctx, pgx.TxOptions{IsoLevel: pgx.RepeatableRead, AccessMode: pgx.ReadOnly})
	if err != nil {
		return err
	}
	defer snapshot.Rollback(context.WithoutCancel(ctx))
	var compatible bool
	err = snapshot.QueryRow(ctx, `select count(*)=17 and bool_and(author='dayora')
		and bool_or(id='baseline-01-identity-workspace') and bool_or(id='017-activity-app-icons')
		from public.databasechangelog`).Scan(&compatible)
	if err != nil || !compatible {
		return errors.New("source must have the 17 Dayora Spring changesets applied")
	}
	return pgx.BeginFunc(ctx, dst, func(tx pgx.Tx) error {
		if _, err := tx.Exec(ctx, "select pg_advisory_xact_lock(824110720960123810)"); err != nil {
			return err
		}
		if _, err := tx.Exec(ctx, "lock table public.app_user in access exclusive mode"); err != nil {
			return err
		}
		for _, table := range tables {
			if table == "habit_template" {
				continue
			}
			var exists bool
			if err := tx.QueryRow(ctx, "select exists(select 1 from "+name(table)+")").Scan(&exists); err != nil {
				return err
			}
			if exists {
				return fmt.Errorf("import requires an empty Go database: %s already has rows", table)
			}
		}
		if _, err := tx.Exec(ctx, "delete from public.habit_template"); err != nil {
			return err
		}
		for _, table := range tables {
			if _, err := tx.Exec(ctx, "alter table "+name(table)+" disable trigger user"); err != nil {
				return err
			}
		}
		for _, table := range tables {
			if err := copyTable(ctx, snapshot, tx, table); err != nil {
				return fmt.Errorf("import %s: %w", table, err)
			}
		}
		for _, table := range tables {
			if _, err := tx.Exec(ctx, "alter table "+name(table)+" enable trigger user"); err != nil {
				return err
			}
		}
		if err := migrations.RestoreHabitTemplates(ctx, tx); err != nil {
			return fmt.Errorf("restore Go habit templates: %w", err)
		}
		var next int64
		if err := tx.QueryRow(ctx, "select coalesce(max(id),0)+1 from public.activity_purge").Scan(&next); err != nil {
			return err
		}
		_, err := tx.Exec(ctx, fmt.Sprintf("alter table public.activity_purge alter column id restart with %d", next))
		return err
	})
}

func name(table string) string { return pgx.Identifier{"public", table}.Sanitize() }

func copyTable(ctx context.Context, src, dst pgx.Tx, table string) error {
	rows, err := dst.Query(ctx, `select column_name from information_schema.columns where table_schema='public' and table_name=$1
		and is_generated='NEVER' and not (table_name='activity_event' and column_name in ('app_name','page_title'))
		order by ordinal_position`, table)
	if err != nil {
		return err
	}
	columns, err := pgx.CollectRows(rows, pgx.RowTo[string])
	if err != nil {
		return err
	}
	if len(columns) == 0 {
		return errors.New("target table has no importable columns")
	}
	for i, column := range columns {
		columns[i] = pgx.Identifier{column}.Sanitize()
	}
	projection := strings.Join(columns, ",")
	reader, writer := io.Pipe()
	type copyResult struct {
		count int64
		err   error
	}
	done := make(chan copyResult, 1)
	go func() {
		tag, err := src.Conn().PgConn().CopyTo(ctx, writer, "copy (select "+projection+" from "+name(table)+") to stdout")
		_ = writer.CloseWithError(err)
		done <- copyResult{tag.RowsAffected(), err}
	}()
	tag, err := dst.Conn().PgConn().CopyFrom(ctx, reader, "copy "+name(table)+" ("+projection+") from stdin")
	_ = reader.CloseWithError(err)
	result := <-done
	if result.err != nil && err == nil {
		return result.err
	}
	if err != nil {
		return err
	}
	if tag.RowsAffected() != result.count {
		return errors.New("copied row count differs from source snapshot")
	}
	slog.Info("copied table", "table", table, "rows", result.count)
	return nil
}
