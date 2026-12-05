package habit

import (
	"context"
	"errors"
	"regexp"
	"strconv"
	"strings"
	"unicode"

	"dev.agussuhardi.dayora/internal/web"
	"github.com/jackc/pgx/v5"
	"github.com/jackc/pgx/v5/pgtype"
)

var (
	ErrInvalid   = errors.New("invalid habit")
	ErrConflict  = errors.New("stale habit revision")
	colorPattern = regexp.MustCompile(`^#[0-9a-fA-F]{6}$`)
)

type Input struct {
	Name               string
	Color              *string
	Frequency          string
	Weekdays           *string
	Archived           *bool
	Emoji              *string
	DailyTargetMinutes *int
}

func (input Input) valid() bool {
	if strings.TrimSpace(input.Name) == "" || web.TextLength(input.Name) > 200 ||
		input.Color != nil && !colorPattern.MatchString(*input.Color) ||
		input.Emoji != nil && (web.TextLength(*input.Emoji) > 16 || strings.ContainsFunc(*input.Emoji, unicode.IsControl)) ||
		input.DailyTargetMinutes != nil && (*input.DailyTargetMinutes < 0 || *input.DailyTargetMinutes > 1440) {
		return false
	}
	if input.Frequency == "DAILY" {
		return input.Weekdays == nil
	}
	if input.Frequency != "WEEKLY" || input.Weekdays == nil || len(*input.Weekdays) > 32 {
		return false
	}
	seen := make(map[int]bool)
	for _, value := range strings.Split(*input.Weekdays, ",") {
		day, err := strconv.Atoi(value)
		if err != nil || day < 1 || day > 7 || seen[day] {
			return false
		}
		seen[day] = true
	}
	return true
}

func Save(ctx context.Context, tx pgx.Tx, owner, id pgtype.UUID, revision int64, input Input) (pgtype.UUID, error) {
	if !input.valid() {
		return id, ErrInvalid
	}
	if revision == 0 {
		err := tx.QueryRow(ctx, `insert into habit(id,owner_id,name,color,frequency,weekdays,archived,emoji,daily_target_minutes)
			values(coalesce($1,gen_random_uuid()),$2,$3,$4,$5,$6,coalesce($7,false),nullif($8,''),nullif($9,0)) returning id`,
			id, owner, strings.TrimSpace(input.Name), input.Color, input.Frequency, input.Weekdays, input.Archived,
			input.Emoji, input.DailyTargetMinutes).Scan(&id)
		return id, err
	}
	tag, err := tx.Exec(ctx, `update habit set name=$4,color=$5,frequency=$6,weekdays=$7,archived=coalesce($8,false),
		emoji=case when $9::text is null then emoji else nullif($9,'') end,
		daily_target_minutes=case when $10::integer is null then daily_target_minutes else nullif($10,0) end,
		revision=revision+1,updated_at=now() where owner_id=$1 and id=$2 and revision=$3 and deleted_at is null`,
		owner, id, revision, strings.TrimSpace(input.Name), input.Color, input.Frequency, input.Weekdays, input.Archived,
		input.Emoji, input.DailyTargetMinutes)
	if err == nil && tag.RowsAffected() != 1 {
		err = ErrConflict
	}
	return id, err
}

func Delete(ctx context.Context, tx pgx.Tx, owner, id pgtype.UUID, revision int64) error {
	tag, err := tx.Exec(ctx, `update habit set deleted_at=now(),updated_at=now(),revision=revision+1
		where owner_id=$1 and id=$2 and revision=$3 and deleted_at is null`, owner, id, revision)
	if err == nil && tag.RowsAffected() != 1 {
		err = ErrConflict
	}
	return err
}

func RecordCheckIn(ctx context.Context, tx pgx.Tx, owner, habit pgtype.UUID, day pgtype.Date) error {
	_, err := tx.Exec(ctx, `insert into habit_log(owner_id,habit_id,completed_date) values($1,$2,$3)
		on conflict(habit_id,completed_date) do nothing`, owner, habit, day)
	return err
}

func RemoveCheckIn(ctx context.Context, tx pgx.Tx, owner, habit pgtype.UUID, day pgtype.Date) error {
	_, err := tx.Exec(ctx, "delete from habit_log where owner_id=$1 and habit_id=$2 and completed_date=$3", owner, habit, day)
	return err
}
