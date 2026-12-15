package migrations

import (
	"bytes"
	"context"
	"crypto/sha256"
	_ "embed"
	"fmt"

	"github.com/jackc/pgx/v5"
	"github.com/jackc/pgx/v5/pgxpool"
)

//go:embed 000001_initial.sql
var initial string

//go:embed 000002_push_jobs.sql
var pushJobs string

//go:embed 000003_ios_push.sql
var iosPush string

//go:embed 000004_ios_sleep.sql
var iosSleep string

//go:embed 000005_focus_push_wakeup.sql
var focusPushWakeup string

//go:embed 000006_habit_templates.sql
var habitTemplates string

//go:embed 000007_activity_agents.sql
var activityAgents string

//go:embed 000008_activity_agent_presence.sql
var activityAgentPresence string

//go:embed 000009_android_qr_signin.sql
var androidQRSignIn string

//go:embed 000010_activity_app_names.sql
var activityAppNames string

//go:embed 000011_activity_agent_receipts.sql
var activityAgentReceipts string

//go:embed 000012_activity_site_icons.sql
var activitySiteIcons string

//go:embed 000013_activity_page_title.sql
var activityPageTitle string

//go:embed 000014_activity_device_groups.sql
var activityDeviceGroups string

//go:embed 000015_wear_activity.sql
var wearActivity string

var scripts = []string{initial, pushJobs, iosPush, iosSleep, focusPushWakeup, habitTemplates, activityAgents, activityAgentPresence, androidQRSignIn, activityAppNames, activityAgentReceipts, activitySiteIcons, activityPageTitle, activityDeviceGroups, wearActivity}

// RestoreHabitTemplates reapplies the Go catalog additions after a Spring import.
func RestoreHabitTemplates(ctx context.Context, tx pgx.Tx) error {
	_, err := tx.Exec(ctx, habitTemplates)
	return err
}

func Apply(ctx context.Context, db *pgxpool.Pool) error {
	return pgx.BeginFunc(ctx, db, func(tx pgx.Tx) error {
		if _, err := tx.Exec(ctx, "select pg_advisory_xact_lock(824110720960123810)"); err != nil {
			return err
		}
		if _, err := tx.Exec(ctx, `create table if not exists public.dayora_migration (
			version integer primary key, checksum bytea not null, applied_at timestamptz not null default now()
		)`); err != nil {
			return err
		}
		version, err := readVersion(ctx, tx)
		if err != nil {
			return err
		}
		if version == 0 {
			var existing bool
			if err := tx.QueryRow(ctx, "select to_regclass('public.app_user') is not null").Scan(&existing); err != nil {
				return err
			}
			if existing {
				return fmt.Errorf("initial migration requires a fresh Dayora database")
			}
		}
		if _, err := tx.Exec(ctx, "set local search_path = public"); err != nil {
			return err
		}
		for i := version; i < len(scripts); i++ {
			script := scripts[i]
			if _, err := tx.Exec(ctx, script, pgx.QueryExecModeSimpleProtocol); err != nil {
				return fmt.Errorf("apply migration %d: %w", i+1, err)
			}
			checksum := sha256.Sum256([]byte(script))
			if _, err := tx.Exec(ctx, "insert into public.dayora_migration(version, checksum) values ($1, $2)", i+1, checksum[:]); err != nil {
				return err
			}
		}
		return nil
	})
}

type queryer interface {
	Query(context.Context, string, ...any) (pgx.Rows, error)
}

func readVersion(ctx context.Context, db queryer) (int, error) {
	rows, err := db.Query(ctx, "select version,checksum from public.dayora_migration order by version")
	if err != nil {
		return 0, fmt.Errorf("read migration version: %w", err)
	}
	defer rows.Close()
	current := 0
	for rows.Next() {
		var version int
		var observed []byte
		if err := rows.Scan(&version, &observed); err != nil {
			return 0, err
		}
		if version != current+1 || version > len(scripts) {
			return 0, fmt.Errorf("unknown or missing Dayora migration at version %d", version)
		}
		expected := sha256.Sum256([]byte(scripts[current]))
		if !bytes.Equal(expected[:], observed) {
			return 0, fmt.Errorf("Dayora migration %d checksum mismatch", version)
		}
		current++
	}
	return current, rows.Err()
}

func Verify(ctx context.Context, db queryer) error {
	version, err := readVersion(ctx, db)
	if err != nil {
		return err
	}
	if version != len(scripts) {
		return fmt.Errorf("database requires Dayora migration %d", len(scripts))
	}
	return nil
}
