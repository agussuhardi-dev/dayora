package wear

import (
	"context"
	"crypto/rand"
	"crypto/sha256"
	"encoding/base64"
	"encoding/hex"
	"encoding/json"
	"errors"
	"log/slog"
	"net/http"
	"regexp"
	"strconv"
	"strings"
	"time"

	"dev.agussuhardi.dayora/internal/focus"
	"dev.agussuhardi.dayora/internal/identity"
	"dev.agussuhardi.dayora/internal/planning"
	"dev.agussuhardi.dayora/internal/postgres"
	"dev.agussuhardi.dayora/internal/web"
	"github.com/jackc/pgx/v5"
	"github.com/jackc/pgx/v5/pgtype"
	"github.com/jackc/pgx/v5/pgxpool"
)

type Relay struct{ DB *pgxpool.Pool }

type device struct {
	DeviceID string    `json:"deviceId"`
	PairedAt time.Time `json:"pairedAt"`
}

type command struct {
	OperationID                                       pgtype.UUID
	DeviceID                                          string
	Action                                            string
	SessionID                                         pgtype.UUID
	Mode                                              *string
	FocusMinutes, ShortBreakMinutes, LongBreakMinutes *int
}

var (
	errUnpaired    = errors.New("watch is not paired")
	errConflict    = errors.New("wear operation conflict")
	pairingPattern = regexp.MustCompile(`^[A-Za-z0-9_-]{43}$`)
)

func (r Relay) Routes(mux *http.ServeMux, auth *identity.Identity) {
	const base = "/api/wear"
	mux.HandleFunc("POST "+base+"/pairing", auth.Require(r.pair))
	mux.HandleFunc("POST "+base+"/pairing/consume", auth.Require(r.consume))
	mux.HandleFunc("GET "+base+"/devices", auth.Require(r.devices))
	mux.HandleFunc("DELETE "+base+"/devices/{id}", auth.Require(r.revoke))
	mux.HandleFunc("GET "+base+"/state", auth.Require(r.state))
	mux.HandleFunc("POST "+base+"/commands", auth.Require(r.command))
}

func (r Relay) transaction(ctx context.Context, owner pgtype.UUID, fn func(pgx.Tx) error) error {
	return pgx.BeginFunc(ctx, r.DB, func(tx pgx.Tx) error {
		if err := postgres.LockAccount(ctx, tx, owner); err != nil {
			return err
		}
		return fn(tx)
	})
}

func (r Relay) pair(w http.ResponseWriter, req *http.Request, s identity.Session) {
	ctx := req.Context()
	var in struct{ DeviceID string }
	if web.Decode(w, req, &in, 8192) != nil || !validDevice(in.DeviceID) {
		reply(w, 0, nil, planning.ErrInvalid)
		return
	}
	token := base64.RawURLEncoding.EncodeToString(randBytes())
	expires := time.Now().UTC().Add(2 * time.Minute)
	err := r.transaction(ctx, s.Owner, func(tx pgx.Tx) error {
		if _, err := tx.Exec(ctx, `delete from wear_pairing_token where owner_id=$1 and (device_id=$2 or expires_at<now())`,
			s.Owner, in.DeviceID); err != nil {
			return err
		}
		_, err := tx.Exec(ctx, "insert into wear_pairing_token(token_hash,owner_id,device_id,expires_at) values($1,$2,$3,$4)",
			hash(token), s.Owner, in.DeviceID, expires)
		return err
	})
	reply(w, http.StatusOK, map[string]any{"token": token, "expiresAt": expires}, err)
}

func (r Relay) consume(w http.ResponseWriter, req *http.Request, s identity.Session) {
	ctx := req.Context()
	var in struct{ DeviceID, Token string }
	if web.Decode(w, req, &in, 8192) != nil || !validDevice(in.DeviceID) || !pairingPattern.MatchString(in.Token) {
		reply(w, 0, nil, planning.ErrInvalid)
		return
	}
	err := r.transaction(ctx, s.Owner, func(tx pgx.Tx) error {
		tag, err := tx.Exec(ctx, `delete from wear_pairing_token where token_hash=$1 and owner_id=$2 and device_id=$3 and expires_at>now()`,
			hash(in.Token), s.Owner, in.DeviceID)
		if err != nil {
			return err
		}
		if tag.RowsAffected() != 1 {
			return errConflict
		}
		_, err = tx.Exec(ctx, "insert into wear_device(owner_id,device_id) values($1,$2) on conflict(owner_id,device_id) do nothing",
			s.Owner, in.DeviceID)
		return err
	})
	reply(w, http.StatusOK, map[string]string{"deviceId": in.DeviceID}, err)
}

func (r Relay) devices(w http.ResponseWriter, req *http.Request, s identity.Session) {
	rows, err := r.DB.Query(req.Context(), "select device_id,paired_at from wear_device where owner_id=$1 order by paired_at,device_id", s.Owner)
	if err != nil {
		reply(w, 0, nil, err)
		return
	}
	items, err := pgx.CollectRows(rows, pgx.RowToStructByPos[device])
	reply(w, http.StatusOK, items, err)
}

func (r Relay) revoke(w http.ResponseWriter, req *http.Request, s identity.Session) {
	ctx := req.Context()
	id := req.PathValue("id")
	err := r.transaction(ctx, s.Owner, func(tx pgx.Tx) error {
		if _, err := tx.Exec(ctx, "delete from wear_device where owner_id=$1 and device_id=$2", s.Owner, id); err != nil {
			return err
		}
		_, err := tx.Exec(ctx, "delete from wear_pairing_token where owner_id=$1 and device_id=$2", s.Owner, id)
		return err
	})
	reply(w, http.StatusNoContent, nil, err)
}

func (r Relay) state(w http.ResponseWriter, req *http.Request, s identity.Session) {
	ctx := req.Context()
	name := req.URL.Query().Get("timezone")
	if name == "" {
		name = "UTC"
	}
	zone, err := time.LoadLocation(name)
	if err != nil || name == "Local" {
		reply(w, 0, nil, planning.ErrInvalid)
		return
	}
	var value any
	err = r.transaction(ctx, s.Owner, func(tx pgx.Tx) error {
		var err error
		value, err = focus.WatchState(ctx, tx, s.Owner, time.Now().UTC().Truncate(time.Microsecond), zone)
		return err
	})
	reply(w, http.StatusOK, value, err)
}

func (r Relay) command(w http.ResponseWriter, req *http.Request, s identity.Session) {
	ctx := req.Context()
	var in command
	if web.Decode(w, req, &in, 8192) != nil || !in.valid() {
		reply(w, 0, nil, planning.ErrInvalid)
		return
	}
	var response string
	err := r.transaction(ctx, s.Owner, func(tx pgx.Tx) error {
		var paired bool
		if err := tx.QueryRow(ctx, "select exists(select 1 from wear_device where owner_id=$1 and device_id=$2)", s.Owner, in.DeviceID).Scan(&paired); err != nil {
			return err
		}
		if !paired {
			return errUnpaired
		}
		payloadHash := in.payloadHash()
		var stored string
		err := tx.QueryRow(ctx, "select payload_hash,response from wear_command where owner_id=$1 and operation_id=$2", s.Owner, in.OperationID).
			Scan(&stored, &response)
		if err == nil {
			if stored != payloadHash {
				return errConflict
			}
			return nil
		}
		if !errors.Is(err, pgx.ErrNoRows) {
			return err
		}
		var item any
		if in.Action == "start" {
			item, err = focus.WatchStart(ctx, tx, s.Owner, in.Mode, in.FocusMinutes, in.ShortBreakMinutes, in.LongBreakMinutes)
		} else {
			if !in.SessionID.Valid {
				return planning.ErrInvalid
			}
			item, err = focus.WatchTransition(ctx, tx, s.Owner, in.SessionID, in.Action)
		}
		if err != nil {
			return err
		}
		encoded, err := json.Marshal(item)
		if err != nil {
			return err
		}
		response = string(encoded)
		_, err = tx.Exec(ctx, "insert into wear_command(owner_id,operation_id,device_id,payload_hash,response) values($1,$2,$3,$4,$5)",
			s.Owner, in.OperationID, in.DeviceID, payloadHash, response)
		return err
	})
	if err != nil {
		reply(w, 0, nil, err)
		return
	}
	w.Header().Set("Content-Type", "application/json")
	_, _ = w.Write([]byte(response))
}

func (in command) valid() bool {
	if !in.OperationID.Valid || !validDevice(in.DeviceID) ||
		in.Mode != nil && *in.Mode != "NORMAL" && *in.Mode != "POMODORO" {
		return false
	}
	for _, minutes := range []*int{in.FocusMinutes, in.ShortBreakMinutes, in.LongBreakMinutes} {
		if minutes != nil && (*minutes < 1 || *minutes > 240) {
			return false
		}
	}
	switch in.Action {
	case "start", "pause", "resume", "complete", "cancel":
		return true
	}
	return false
}

func (in command) payloadHash() string {
	parts := []string{in.DeviceID, in.Action, in.SessionID.String()}
	if in.Mode == nil && in.FocusMinutes == nil && in.ShortBreakMinutes == nil && in.LongBreakMinutes == nil {
		return hash(strings.Join(parts, "\n"))
	}
	var mode string
	if in.Mode != nil {
		mode = *in.Mode
	}
	parts = append(parts, mode)
	for _, value := range []*int{in.FocusMinutes, in.ShortBreakMinutes, in.LongBreakMinutes} {
		text := ""
		if value != nil {
			text = strconv.Itoa(*value)
		}
		parts = append(parts, text)
	}
	return hash(strings.Join(parts, "\n"))
}

func validDevice(id string) bool { return strings.TrimSpace(id) != "" && web.TextLength(id) <= 120 }
func randBytes() []byte          { var value [32]byte; rand.Read(value[:]); return value[:] }
func hash(value string) string {
	digest := sha256.Sum256([]byte(value))
	return hex.EncodeToString(digest[:])
}

func reply(w http.ResponseWriter, code int, item any, err error) {
	switch {
	case err == nil && code == http.StatusNoContent:
		w.WriteHeader(code)
	case err == nil:
		web.JSON(w, code, item)
	case errors.Is(err, planning.ErrInvalid):
		web.Error(w, http.StatusBadRequest)
	case errors.Is(err, errUnpaired):
		web.Error(w, http.StatusForbidden)
	case errors.Is(err, errConflict), focus.IsConflict(err):
		web.Error(w, http.StatusConflict)
	case errors.Is(err, pgx.ErrNoRows):
		web.Error(w, http.StatusNotFound)
	default:
		slog.Error("wear request failed", "error", err)
		web.Error(w, http.StatusInternalServerError)
	}
}
