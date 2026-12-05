package identity

import (
	"context"
	"errors"
	"net/http"
	"strings"
	"time"

	"dev.agussuhardi.dayora/internal/postgres"
	"dev.agussuhardi.dayora/internal/web"
	"github.com/jackc/pgx/v5"
	"github.com/jackc/pgx/v5/pgconn"
	"github.com/jackc/pgx/v5/pgtype"
	"github.com/jackc/pgx/v5/pgxpool"
	"golang.org/x/crypto/bcrypt"
)

var errInvalidAccount = errors.New("invalid account")

type adminUser struct {
	ID       pgtype.UUID `json:"id"`
	Username string      `json:"username"`
	Role     string      `json:"role"`
	Enabled  bool        `json:"enabled"`
	Timezone string      `json:"timezone"`
}

func (i *Identity) adminRoutes(mux *http.ServeMux) {
	const base = "/api/admin/users"
	mux.HandleFunc("POST "+base, i.admin(i.createUser))
	mux.HandleFunc("POST "+base+"/{id}/enable", i.admin(func(w http.ResponseWriter, r *http.Request) { i.setEnabled(w, r, true) }))
	mux.HandleFunc("POST "+base+"/{id}/disable", i.admin(func(w http.ResponseWriter, r *http.Request) { i.setEnabled(w, r, false) }))
	mux.HandleFunc("PUT "+base+"/{id}/password", i.admin(i.resetPassword))
}

func (i *Identity) admin(handler http.HandlerFunc) http.HandlerFunc {
	return i.Require(func(w http.ResponseWriter, r *http.Request, s Session) {
		if s.Role != "ADMIN" {
			web.Error(w, http.StatusForbidden)
			return
		}
		handler(w, r)
	})
}

func (i *Identity) createUser(w http.ResponseWriter, r *http.Request) {
	var in struct{ Username, Password, Timezone string }
	if web.Decode(w, r, &in, 8192) != nil || web.TextLength(in.Password) < 12 {
		accountError(w, errInvalidAccount)
		return
	}
	item, err := createAccount(r.Context(), i.db, in.Username, in.Password, in.Timezone, "USER", false)
	if err != nil {
		accountError(w, err)
		return
	}
	web.JSON(w, http.StatusCreated, item)
}

func (i *Identity) setEnabled(w http.ResponseWriter, r *http.Request, enabled bool) {
	var id pgtype.UUID
	if id.Scan(r.PathValue("id")) != nil {
		accountError(w, errInvalidAccount)
		return
	}
	item, err := i.updateUser(r.Context(), id, func(tx pgx.Tx) (adminUser, error) {
		return scanAccount(tx.QueryRow(r.Context(), `update app_user set status=case when $2 then 'ACTIVE' else 'DISABLED' end,
			updated_at=now() where id=$1 returning id,username,role,status='ACTIVE',timezone`, id, enabled))
	})
	if err != nil {
		accountError(w, err)
		return
	}
	web.JSON(w, http.StatusOK, item)
}

func (i *Identity) resetPassword(w http.ResponseWriter, r *http.Request) {
	var id pgtype.UUID
	var in struct{ Password string }
	if id.Scan(r.PathValue("id")) != nil || web.Decode(w, r, &in, 8192) != nil ||
		!validPassword(in.Password) || web.TextLength(in.Password) < 12 {
		accountError(w, errInvalidAccount)
		return
	}
	hash, err := bcrypt.GenerateFromPassword([]byte(in.Password), bcrypt.DefaultCost)
	if err != nil {
		fail(w, err)
		return
	}
	_, err = i.updateUser(r.Context(), id, func(tx pgx.Tx) (adminUser, error) {
		return scanAccount(tx.QueryRow(r.Context(), `update app_user set password_hash=$2,updated_at=now()
			where id=$1 returning id,username,role,status='ACTIVE',timezone`, id, string(hash)))
	})
	if err != nil {
		accountError(w, err)
		return
	}
	w.WriteHeader(http.StatusNoContent)
}

func (i *Identity) updateUser(ctx context.Context, id pgtype.UUID, update func(pgx.Tx) (adminUser, error)) (adminUser, error) {
	var user adminUser
	err := pgx.BeginFunc(ctx, i.db, func(tx pgx.Tx) error {
		var exists bool
		if err := tx.QueryRow(ctx, "select exists(select 1 from app_user where id=$1)", id).Scan(&exists); err != nil {
			return err
		}
		if !exists {
			return pgx.ErrNoRows
		}
		if err := postgres.LockAccount(ctx, tx, id); err != nil {
			return err
		}
		var err error
		user, err = update(tx)
		if err != nil {
			return err
		}
		_, err = tx.Exec(ctx, "delete from auth_session where owner_id=$1", id)
		return err
	})
	return user, err
}

func BootstrapAdmin(ctx context.Context, db *pgxpool.Pool, username, password, zone string) error {
	if strings.TrimSpace(username) == "" && strings.TrimSpace(password) == "" {
		return nil
	}
	if zone == "" {
		zone = "UTC"
	}
	_, err := createAccount(ctx, db, username, password, zone, "ADMIN", true)
	if errors.Is(err, pgx.ErrNoRows) {
		return nil
	}
	return err
}

func createAccount(ctx context.Context, db *pgxpool.Pool, username, password, zone, role string, bootstrap bool) (adminUser, error) {
	name := strings.TrimSpace(username)
	if _, err := time.LoadLocation(zone); err != nil || zone == "" || zone == "Local" || web.TextLength(zone) > 64 ||
		name == "" || web.TextLength(username) > 120 || !validPassword(password) {
		return adminUser{}, errInvalidAccount
	}
	hash, err := bcrypt.GenerateFromPassword([]byte(password), bcrypt.DefaultCost)
	if err != nil {
		return adminUser{}, err
	}
	query := `insert into app_user(id,username,normalized_username,password_hash,timezone,role)
		values(gen_random_uuid(),$1,$2,$3,$4,$5)`
	if bootstrap {
		query += " on conflict(normalized_username) do nothing"
	}
	return scanAccount(db.QueryRow(ctx, query+" returning id,username,role,status='ACTIVE',timezone",
		name, normalize(name), string(hash), zone, role))
}

func validPassword(password string) bool {
	return strings.TrimSpace(password) != "" && len(password) >= 12 && len(password) <= 72
}

func scanAccount(row pgx.Row) (item adminUser, err error) {
	err = row.Scan(&item.ID, &item.Username, &item.Role, &item.Enabled, &item.Timezone)
	return
}

func accountError(w http.ResponseWriter, err error) {
	var pgErr *pgconn.PgError
	switch {
	case errors.Is(err, errInvalidAccount):
		web.Error(w, http.StatusBadRequest)
	case errors.Is(err, pgx.ErrNoRows):
		web.Error(w, http.StatusNotFound)
	case errors.As(err, &pgErr) && pgErr.Code == "23505":
		web.Error(w, http.StatusConflict)
	default:
		fail(w, err)
	}
}
