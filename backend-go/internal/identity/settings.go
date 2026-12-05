package identity

import (
	"context"
	"encoding/json"
	"errors"
	"net/http"
	"regexp"
	"slices"

	"dev.agussuhardi.dayora/internal/postgres"
	"dev.agussuhardi.dayora/internal/web"
	"github.com/jackc/pgx/v5"
	"github.com/jackc/pgx/v5/pgtype"
)

const defaultSettings = `{"schemaVersion":1,"pomodoro":{"focusMinutes":25,"shortBreakMinutes":5,"longBreakMinutes":15,"cyclesBeforeLongBreak":4,"mode":"POMODORO"},"sound":{"enabled":true,"breakTicking":true},"appearance":{"theme":"system","accent":"#7561d8"}}`

var (
	ErrStaleSettings = errors.New("stale settings revision")
	accentPattern    = regexp.MustCompile(`^#[0-9a-fA-F]{6}$`)
)

type settingsState struct {
	Revision int64           `json:"revision"`
	Settings json.RawMessage `json:"settings"`
}

type settingsQuery interface {
	QueryRow(context.Context, string, ...any) pgx.Row
}

func readSettings(ctx context.Context, db settingsQuery, owner pgtype.UUID) (settingsState, error) {
	var state settingsState
	err := db.QueryRow(ctx, "select revision,settings from account_settings where owner_id=$1", owner).
		Scan(&state.Revision, &state.Settings)
	if errors.Is(err, pgx.ErrNoRows) {
		return settingsState{Settings: json.RawMessage(defaultSettings)}, nil
	}
	if err != nil {
		return state, err
	}
	state.Settings, err = normalizeSettings(state.Settings, false)
	return state, err
}

func (i *Identity) getSettings(w http.ResponseWriter, r *http.Request, s Session) {
	state, err := readSettings(r.Context(), i.db, s.Owner)
	if err != nil {
		fail(w, err)
		return
	}
	web.JSON(w, http.StatusOK, state)
}

func (i *Identity) putSettings(w http.ResponseWriter, r *http.Request, s Session) {
	var input struct {
		Revision *int64
		Settings json.RawMessage
	}
	if err := web.Decode(w, r, &input, 65536); err != nil || input.Revision == nil || *input.Revision < 0 {
		web.Error(w, http.StatusBadRequest)
		return
	}
	ctx := r.Context()
	var state settingsState
	err := pgx.BeginFunc(ctx, i.db, func(tx pgx.Tx) error {
		if err := postgres.LockAccount(ctx, tx, s.Owner); err != nil {
			return err
		}
		var err error
		state, err = SaveSettings(ctx, tx, s.Owner, *input.Revision, input.Settings)
		return err
	})
	switch {
	case errors.Is(err, ErrInvalidSettings):
		web.Error(w, http.StatusBadRequest)
	case errors.Is(err, ErrStaleSettings):
		web.Error(w, http.StatusConflict)
	case err != nil:
		fail(w, err)
	default:
		web.JSON(w, http.StatusOK, state)
	}
}

var ErrInvalidSettings = errors.New("invalid settings")

func SaveSettings(ctx context.Context, tx pgx.Tx, owner pgtype.UUID, revision int64, raw json.RawMessage) (settingsState, error) {
	settings, err := normalizeSettings(raw, true)
	if err != nil || len(settings) > 16384 {
		return settingsState{}, ErrInvalidSettings
	}
	current, err := readSettings(ctx, tx, owner)
	if err != nil {
		return settingsState{}, err
	}
	if current.Revision != revision {
		return settingsState{}, ErrStaleSettings
	}
	state := settingsState{Revision: revision + 1, Settings: settings}
	_, err = tx.Exec(ctx, `insert into account_settings(owner_id,revision,settings) values($1,$2,$3)
		on conflict(owner_id) do update set revision=excluded.revision,settings=excluded.settings,updated_at=now()`,
		owner, state.Revision, state.Settings)
	return state, err
}

func normalizeSettings(raw json.RawMessage, validate bool) (json.RawMessage, error) {
	var data map[string]json.RawMessage
	if err := json.Unmarshal(raw, &data); err != nil {
		return nil, err
	}
	var pomodoro map[string]json.RawMessage
	_ = json.Unmarshal(data["pomodoro"], &pomodoro)
	if pomodoro != nil && pomodoro["cyclesBeforeLongBreak"] == nil {
		pomodoro["cyclesBeforeLongBreak"] = json.RawMessage("4")
		updated, err := json.Marshal(pomodoro)
		if err != nil {
			return nil, err
		}
		data["pomodoro"] = updated
	}
	if validate && !validSettings(data, pomodoro) {
		return nil, errors.New("invalid settings")
	}
	return json.Marshal(data)
}

func validSettings(data, pomodoro map[string]json.RawMessage) bool {
	var sound, appearance map[string]json.RawMessage
	_ = json.Unmarshal(data["sound"], &sound)
	_ = json.Unmarshal(data["appearance"], &appearance)
	return intRange(data["schemaVersion"], 1, 1) &&
		intRange(pomodoro["focusMinutes"], 1, 240) &&
		intRange(pomodoro["shortBreakMinutes"], 1, 240) &&
		intRange(pomodoro["longBreakMinutes"], 1, 240) &&
		intRange(pomodoro["cyclesBeforeLongBreak"], 1, 12) &&
		stringChoice(pomodoro["mode"], "POMODORO", "NORMAL") &&
		boolJSON(sound["enabled"]) && boolJSON(sound["breakTicking"]) &&
		stringChoice(appearance["theme"], "system", "light", "dark") &&
		accentPattern.MatchString(stringJSON(appearance["accent"]))
}

func intRange(raw json.RawMessage, minValue, maxValue int64) bool {
	var value *int64
	return json.Unmarshal(raw, &value) == nil && value != nil && *value >= minValue && *value <= maxValue
}

func boolJSON(raw json.RawMessage) bool {
	var value *bool
	return json.Unmarshal(raw, &value) == nil && value != nil
}

func stringJSON(raw json.RawMessage) string {
	var value string
	_ = json.Unmarshal(raw, &value)
	return value
}

func stringChoice(raw json.RawMessage, choices ...string) bool {
	return slices.Contains(choices, stringJSON(raw))
}
