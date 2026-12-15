package activity

import (
	"testing"
	"time"

	"github.com/jackc/pgx/v5/pgtype"
)

func TestNormalizeWearActivity(t *testing.T) {
	now := time.Date(2026, 12, 15, 10, 0, 0, 0, time.UTC)
	end := now.Add(30 * time.Minute)
	id := pgtype.UUID{Bytes: [16]byte{1, 2, 3, 4}, Valid: true}
	name := "Running"

	ev := event{
		ID:         id,
		Kind:       "USAGE",
		TargetType: "ACTIVITY",
		Target:     " Running ",
		AppName:    &name,
		Category:   "EXERCISE",
		StartedAt:  now,
		EndedAt:    &end,
	}
	if err := normalize(&ev, end.Add(time.Minute)); err != nil {
		t.Fatalf("normalize valid wear activity failed: %v", err)
	}
	if ev.Target != "running" {
		t.Fatalf("normalized target = %q, want running", ev.Target)
	}

	ev.Category = "REST"
	ev.Target = "sleep"
	if err := normalize(&ev, end.Add(time.Minute)); err != nil {
		t.Fatalf("normalize REST sleep failed: %v", err)
	}

	ev.Target = "bad target with spaces"
	if err := normalize(&ev, end.Add(time.Minute)); err == nil {
		t.Fatalf("expected invalid target error")
	}

	ev.Target = "running"
	ev.Category = "INVALID"
	if err := normalize(&ev, end.Add(time.Minute)); err == nil {
		t.Fatalf("expected invalid category error")
	}
}
