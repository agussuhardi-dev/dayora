package focus

import (
	"context"
	"log/slog"
	"time"

	"github.com/jackc/pgx/v5"
	"github.com/jackc/pgx/v5/pgtype"
)

func (s Service) RunWorker(ctx context.Context) {
	ticker := time.NewTicker(time.Second)
	defer ticker.Stop()
	for {
		select {
		case <-ctx.Done():
			return
		case <-ticker.C:
			cycle, cancel := context.WithTimeout(ctx, 5*time.Second)
			s.advanceExpired(cycle)
			cancel()
		}
	}
}

func (s Service) advanceExpired(ctx context.Context) {
	type candidate struct{ Owner, ID pgtype.UUID }
	rows, err := s.DB.Query(ctx, `select owner_id,id from focus_session where mode='POMODORO' and state='RUNNING'
		and running_since+greatest(0,duration_seconds-active_duration_seconds)*interval '1 second'<=$1
		order by running_since,id limit 100`, nowUTC())
	if err != nil {
		if ctx.Err() == nil {
			slog.Error("find expired pomodoros", "error", err)
		}
		return
	}
	items, err := pgx.CollectRows(rows, pgx.RowToStructByPos[candidate])
	if err != nil {
		slog.Error("read expired pomodoros", "error", err)
		return
	}
	for _, row := range items {
		err := s.locked(ctx, row.Owner, func(tx pgx.Tx) error {
			item, err := find(ctx, tx, row.Owner, row.ID)
			if err != nil {
				return err
			}
			_, err = settle(ctx, tx, item, nowUTC())
			return err
		})
		if err != nil && ctx.Err() == nil {
			slog.Error("advance expired pomodoro", "error", err)
		}
	}
}
