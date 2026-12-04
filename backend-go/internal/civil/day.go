package civil

import "time"

// Java atStartOfDay uses the earliest instant in an overlap and the start of
// the first valid offset in a gap. Go's time.Date can choose either offset.
func StartOfDay(date time.Time, zone *time.Location) time.Time {
	y, m, d := date.Date()
	midnight := time.Date(y, m, d, 0, 0, 0, 0, time.UTC)
	start := time.Date(y, m, d, 0, 0, 0, 0, zone)
	for _, boundary := range []time.Time{start.Add(-24 * time.Hour), start, start.Add(24 * time.Hour)} {
		_, offset := boundary.In(zone).Zone()
		candidate := midnight.Add(-time.Duration(offset) * time.Second).In(zone)
		if candidate.Format(time.DateTime) == midnight.Format(time.DateTime) {
			if start.Format(time.DateTime) != midnight.Format(time.DateTime) || candidate.Before(start) {
				start = candidate
			}
		}
	}
	if start.Format(time.DateTime) == midnight.Format(time.DateTime) {
		return start
	}
	if start.Format(time.DateTime) < midnight.Format(time.DateTime) {
		_, next := start.ZoneBounds()
		return next
	}
	first, _ := start.ZoneBounds()
	return first
}
