package analytics

import (
	"dev.agussuhardi.dayora/internal/civil"
	"testing"
	"time"
	_ "time/tzdata"
)

func TestStartOfDay(t *testing.T) {
	for _, tc := range []struct{ zone, date, want string }{
		{"Asia/Makassar", "2026-12-03", "2026-12-02T16:00:00Z"},
		{"America/Sao_Paulo", "2018-11-04", "2018-11-04T03:00:00Z"},
		{"Pacific/Apia", "2011-12-30", "2011-12-30T10:00:00Z"},
		{"America/Havana", "2020-11-01", "2020-11-01T04:00:00Z"},
	} {
		t.Run(tc.zone+"/"+tc.date, func(t *testing.T) {
			date, err := time.Parse(time.DateOnly, tc.date)
			if err != nil {
				t.Fatal(err)
			}
			zone, err := reportZone(tc.zone)
			if err != nil {
				t.Fatal(err)
			}
			if got := civil.StartOfDay(date, zone).UTC().Format(time.RFC3339); got != tc.want {
				t.Fatalf("got %s, want %s", got, tc.want)
			}
		})
	}
}
