package habit

import (
	"os"
	"testing"
	"time"

	"dev.agussuhardi.dayora/migrations"
	"github.com/jackc/pgx/v5/pgtype"
	"github.com/jackc/pgx/v5/pgxpool"
)

func TestReminderAndAlarmClaims(t *testing.T) {
	dsn := os.Getenv("DAYORA_GO_TEST_DATABASE_URL")
	if dsn == "" {
		t.Skip("set DAYORA_GO_TEST_DATABASE_URL to a disposable empty PostgreSQL database")
	}
	ctx := t.Context()
	db, err := pgxpool.New(ctx, dsn)
	if err != nil {
		t.Fatal(err)
	}
	defer db.Close()
	if err := migrations.Apply(ctx, db); err != nil {
		t.Fatal(err)
	}
	var owner, habitID pgtype.UUID
	if err := db.QueryRow(ctx, `insert into app_user(id,username,normalized_username,password_hash)
		select id,id::text,id::text,'fixture' from (select gen_random_uuid() id) s returning id`).Scan(&owner); err != nil {
		t.Fatal(err)
	}
	if err := db.QueryRow(ctx, "select id from habit where owner_id=$1 and preset_key='READ'", owner).Scan(&habitID); err != nil {
		t.Fatal(err)
	}
	now := time.Date(2026, 12, 4, 11, 0, 0, 0, time.UTC)
	if _, err := db.Exec(ctx, "insert into habit_reminder(habit_id,owner_id,local_time,next_fire_at) values($1,$2,'11:00',$3)", habitID, owner, now); err != nil {
		t.Fatal(err)
	}
	if _, err := db.Exec(ctx, `insert into habit_timer(id,owner_id,habit_id,started_at,goal_alarm_at)
		values(gen_random_uuid(),$1,$2,$3,$4)`, owner, habitID, now.Add(-20*time.Minute), now); err != nil {
		t.Fatal(err)
	}
	h := Habits{DB: db}
	for range 2 {
		if err := h.enqueueReminders(ctx, now); err != nil {
			t.Fatal(err)
		}
		if err := h.enqueueAlarms(ctx, now); err != nil {
			t.Fatal(err)
		}
	}
	var reminders, alarms int
	if err := db.QueryRow(ctx, `select count(*) filter(where payload->>'type'='habit_reminder'),
		count(*) filter(where payload->>'type'='habit_goal_reached') from push_job where owner_id=$1`, owner).Scan(&reminders, &alarms); err != nil {
		t.Fatal(err)
	}
	if reminders != 1 || alarms != 1 {
		t.Fatalf("queued reminders=%d alarms=%d", reminders, alarms)
	}
	var next time.Time
	if err := db.QueryRow(ctx, "select next_fire_at from habit_reminder where owner_id=$1 and habit_id=$2", owner, habitID).Scan(&next); err != nil {
		t.Fatal(err)
	}
	if !next.Equal(now.AddDate(0, 0, 1)) {
		t.Fatalf("next reminder = %s", next)
	}
}
