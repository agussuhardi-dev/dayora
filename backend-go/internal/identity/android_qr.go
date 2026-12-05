package identity

import (
	"crypto/rand"
	"crypto/sha256"
	"crypto/subtle"
	"encoding/binary"
	"errors"
	"fmt"
	"net/http"
	"regexp"

	"dev.agussuhardi.dayora/internal/web"
	"github.com/jackc/pgx/v5"
	"github.com/jackc/pgx/v5/pgtype"
)

const androidQRPath = "/api/auth/android-qr"

var qrSecret = regexp.MustCompile(`^[A-Za-z0-9_-]{32,128}$`)

func (i *Identity) androidQRRoutes(mux *http.ServeMux) {
	mux.HandleFunc("POST "+androidQRPath, i.Require(i.createAndroidQR))
	mux.HandleFunc("GET "+androidQRPath+"/{id}", i.Require(i.androidQRStatus))
	mux.HandleFunc("POST "+androidQRPath+"/{id}/approve", i.Require(i.approveAndroidQR))
	mux.HandleFunc("DELETE "+androidQRPath+"/{id}", i.Require(i.cancelAndroidQR))
	mux.HandleFunc("POST "+androidQRPath+"/exchange", i.guardAuth(45, i.exchangeAndroidQR))
}

func (i *Identity) createAndroidQR(w http.ResponseWriter, r *http.Request, browser Session) {
	challenge := rand.Text() + rand.Text()
	hash := sha256.Sum256([]byte(challenge))
	var id pgtype.UUID
	err := pgx.BeginFunc(r.Context(), i.db, func(tx pgx.Tx) error {
		if _, err := tx.Exec(r.Context(), "delete from android_qr_signin where expires_at<=now()"); err != nil {
			return err
		}
		return tx.QueryRow(r.Context(), `insert into android_qr_signin(browser_session_id, challenge_hash)
			values($1,$2) on conflict(browser_session_id) do update set id=excluded.id,
			challenge_hash=excluded.challenge_hash, expires_at=excluded.expires_at, phone_hash=null,
			device_name=null, confirmation=null, approved=false, completed=false returning id`,
			browser.ID, hash[:]).Scan(&id)
	})
	if err != nil {
		fail(w, err)
		return
	}
	w.Header().Set("Cache-Control", "no-store")
	web.JSON(w, http.StatusCreated, map[string]string{"id": id.String(), "challenge": challenge})
}

func (i *Identity) androidQRStatus(w http.ResponseWriter, r *http.Request, browser Session) {
	var id pgtype.UUID
	if id.Scan(r.PathValue("id")) != nil {
		web.Error(w, http.StatusNotFound)
		return
	}
	var name, confirmation string
	var approved, completed bool
	err := i.db.QueryRow(r.Context(), `select coalesce(device_name,''), coalesce(confirmation,''), approved, completed
		from android_qr_signin where id=$1 and browser_session_id=$2 and expires_at>now()`,
		id, browser.ID).Scan(&name, &confirmation, &approved, &completed)
	if errors.Is(err, pgx.ErrNoRows) {
		web.Error(w, http.StatusNotFound)
		return
	}
	if err != nil {
		fail(w, err)
		return
	}
	w.Header().Set("Cache-Control", "no-store")
	web.JSON(w, http.StatusOK, map[string]any{"deviceName": name, "confirmation": confirmation, "approved": approved, "completed": completed})
}

func (i *Identity) approveAndroidQR(w http.ResponseWriter, r *http.Request, browser Session) {
	var id pgtype.UUID
	var in struct{ Confirmation string }
	if id.Scan(r.PathValue("id")) != nil || web.Decode(w, r, &in, 1024) != nil || len(in.Confirmation) != 6 {
		web.Error(w, http.StatusBadRequest)
		return
	}
	tag, err := i.db.Exec(r.Context(), `update android_qr_signin set approved=true
		where id=$1 and browser_session_id=$2 and expires_at>now() and confirmation=$3 and not completed`,
		id, browser.ID, in.Confirmation)
	if err != nil {
		fail(w, err)
		return
	}
	if tag.RowsAffected() != 1 {
		web.Error(w, http.StatusNotFound)
		return
	}
	w.WriteHeader(http.StatusNoContent)
}

func (i *Identity) cancelAndroidQR(w http.ResponseWriter, r *http.Request, browser Session) {
	var id pgtype.UUID
	if id.Scan(r.PathValue("id")) != nil {
		web.Error(w, http.StatusNotFound)
		return
	}
	if _, err := i.db.Exec(r.Context(), "delete from android_qr_signin where id=$1 and browser_session_id=$2", id, browser.ID); err != nil {
		fail(w, err)
		return
	}
	w.WriteHeader(http.StatusNoContent)
}

func (i *Identity) exchangeAndroidQR(w http.ResponseWriter, r *http.Request) {
	var in struct{ Challenge, Verifier string }
	if web.Decode(w, r, &in, 2048) != nil || !qrSecret.MatchString(in.Challenge) || !qrSecret.MatchString(in.Verifier) {
		web.Error(w, http.StatusBadRequest)
		return
	}
	challenge := sha256.Sum256([]byte(in.Challenge))
	phone := sha256.Sum256([]byte(in.Verifier))
	confirmation := fmt.Sprintf("%06d", binary.BigEndian.Uint32(phone[:4])%1_000_000)
	token := ""
	ctx := r.Context()
	err := pgx.BeginFunc(ctx, i.db, func(tx pgx.Tx) error {
		var id, browser pgtype.UUID
		var registeredPhone []byte
		var approved bool
		err := tx.QueryRow(ctx, `select q.id, s.id, q.phone_hash, q.approved
			from android_qr_signin q join auth_session s on s.id=q.browser_session_id
			join app_user u on u.id=s.owner_id
			where q.challenge_hash=$1 and q.expires_at>now() and not q.completed
			  and s.expires_at>now() and u.status='ACTIVE' and u.updated_at=s.credential_version
			for update of q`, challenge[:]).Scan(&id, &browser, &registeredPhone, &approved)
		if err != nil {
			return err
		}
		if registeredPhone == nil {
			_, err := tx.Exec(ctx, "update android_qr_signin set phone_hash=$2,confirmation=$3,device_name=$4 where id=$1",
				id, phone[:], confirmation, deviceName(r))
			return err
		}
		if subtle.ConstantTimeCompare(registeredPhone, phone[:]) != 1 {
			return pgx.ErrNoRows
		}
		if !approved {
			return nil
		}

		token = rand.Text() + rand.Text()
		tokenHash := sha256.Sum256([]byte(token))
		tag, err := tx.Exec(ctx, `insert into auth_session(owner_id, token_hash, device_name, credential_version, expires_at)
			select u.id, $2, q.device_name, u.updated_at, now()+interval '24 hours'
			from android_qr_signin q join auth_session s on s.id=q.browser_session_id join app_user u on u.id=s.owner_id
			where q.id=$1 and s.id=$3 and s.expires_at>now() and u.status='ACTIVE' and u.updated_at=s.credential_version`,
			id, tokenHash[:], browser)
		if err != nil {
			return err
		}
		if tag.RowsAffected() != 1 {
			return pgx.ErrNoRows
		}
		_, err = tx.Exec(ctx, "update android_qr_signin set completed=true where id=$1", id)
		return err
	})
	if errors.Is(err, pgx.ErrNoRows) {
		web.Error(w, http.StatusNotFound)
		return
	}
	if err != nil {
		fail(w, err)
		return
	}
	w.Header().Set("Cache-Control", "no-store")
	if token == "" {
		web.JSON(w, http.StatusAccepted, map[string]string{"confirmation": confirmation})
		return
	}
	i.setCookie(w, sessionCookie, token, int(idle.Seconds()))
	i.setCookie(w, i.csrfName(), "", -1)
	w.WriteHeader(http.StatusNoContent)
}
