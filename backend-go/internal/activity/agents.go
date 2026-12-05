package activity

import (
	"crypto/rand"
	"crypto/sha256"
	"encoding/base64"
	"errors"
	"net/http"
	"strings"
	"time"

	"dev.agussuhardi.dayora/internal/identity"
	"dev.agussuhardi.dayora/internal/web"
	"github.com/jackc/pgx/v5"
	"github.com/jackc/pgx/v5/pgtype"
)

func (s Service) agentRoutes(mux *http.ServeMux, auth *identity.Identity) {
	mux.HandleFunc("GET /api/activity/agents", auth.Require(s.listAgents))
	mux.HandleFunc("POST /api/activity/agents", auth.Require(s.createAgent))
	mux.HandleFunc("DELETE /api/activity/agents/{id}", auth.Require(s.revokeAgent))
	mux.HandleFunc("POST /api/activity/agents/{id}/events", s.agentAuth(s.ingestAgent))
	mux.HandleFunc("PUT /api/activity/agents/{id}/icons", s.agentAuth(s.saveAgentIcons))
	mux.HandleFunc("GET /api/activity/agents/{id}/exclusions", s.agentAuth(s.exclusions))
	mux.HandleFunc("DELETE /api/activity/agents/{id}/connection", s.agentAuth(s.revokeAgent))
	mux.HandleFunc("GET /api/activity/agents/{id}/connection", s.agentAuth(func(w http.ResponseWriter, _ *http.Request, _ identity.Session) {
		w.Header().Set("Cache-Control", "no-store")
		w.WriteHeader(http.StatusNoContent)
	}))
}

type desktopAgent struct {
	ID         pgtype.UUID `json:"id"`
	Name       string      `json:"name"`
	Platform   string      `json:"platform"`
	LastSeenAt *time.Time  `json:"lastSeenAt"`
	Online     bool        `json:"online"`
}

func (s Service) listAgents(w http.ResponseWriter, r *http.Request, a identity.Session) {
	rows, err := s.DB.Query(r.Context(), `select d.id,d.name,d.platform,t.last_seen_at,
		d.sync_enabled and coalesce(t.last_seen_at > now()-interval '75 seconds',false)
		from activity_agent_token t join activity_device d on d.owner_id=t.owner_id and d.id=t.device_id
		where t.owner_id=$1 order by d.created_at,d.id`, a.Owner)
	if err != nil {
		reply(w, 0, nil, err)
		return
	}
	agents, err := pgx.CollectRows(rows, pgx.RowToStructByPos[desktopAgent])
	w.Header().Set("Cache-Control", "no-store")
	reply(w, http.StatusOK, agents, err)
}

func (s Service) createAgent(w http.ResponseWriter, r *http.Request, a identity.Session) {
	var input struct{ Name, Platform string }
	if web.Decode(w, r, &input, 8192) != nil {
		reply(w, 0, nil, invalid)
		return
	}
	name := strings.TrimSpace(input.Name)
	if name == "" || web.TextLength(name) > 100 ||
		(input.Platform != "MACOS" && input.Platform != "WINDOWS" && input.Platform != "LINUX") {
		reply(w, 0, nil, invalid)
		return
	}
	var secret [32]byte
	rand.Read(secret[:])
	token := base64.RawURLEncoding.EncodeToString(secret[:])
	hash := sha256.Sum256([]byte(token))
	var id pgtype.UUID
	err := s.lock(r.Context(), a.Owner, func(tx pgx.Tx) error {
		if err := tx.QueryRow(r.Context(), `insert into activity_device(owner_id,id,name,platform,sync_enabled)
			values($1,gen_random_uuid(),$2,$3,true) returning id`, a.Owner, name, input.Platform).Scan(&id); err != nil {
			return err
		}
		_, err := tx.Exec(r.Context(), `insert into activity_agent_token(owner_id,device_id,token_hash)
			values($1,$2,$3)`, a.Owner, id, hash[:])
		return err
	})
	w.Header().Set("Cache-Control", "no-store")
	reply(w, http.StatusCreated, map[string]any{"deviceId": id, "token": token}, err)
}

func (s Service) revokeAgent(w http.ResponseWriter, r *http.Request, a identity.Session) {
	id, err := pathID(r)
	if err != nil {
		reply(w, 0, nil, invalid)
		return
	}
	err = s.lock(r.Context(), a.Owner, func(tx pgx.Tx) error {
		_, err := tx.Exec(r.Context(), `with revoked as (
			delete from activity_agent_token where owner_id=$1 and device_id=$2 returning owner_id,device_id
		) update activity_device d set sync_enabled=false,updated_at=now()
		from revoked t where d.owner_id=t.owner_id and d.id=t.device_id`, a.Owner, id)
		return err
	})
	reply(w, http.StatusNoContent, nil, err)
}

func (s Service) agentAuth(next func(http.ResponseWriter, *http.Request, identity.Session)) http.HandlerFunc {
	return func(w http.ResponseWriter, r *http.Request) {
		id, err := pathID(r)
		token, ok := strings.CutPrefix(r.Header.Get("Authorization"), "Bearer ")
		if err != nil || !ok || len(token) != 43 {
			web.Error(w, http.StatusUnauthorized)
			return
		}
		hash := sha256.Sum256([]byte(token))
		var session identity.Session
		err = s.DB.QueryRow(r.Context(), `update activity_agent_token t set last_seen_at=now()
			from app_user u, activity_device d
			where t.device_id=$1 and t.token_hash=$2 and u.id=t.owner_id and u.status='ACTIVE'
			  and d.owner_id=t.owner_id and d.id=t.device_id and d.sync_enabled
			returning t.owner_id`,
			id, hash[:]).Scan(&session.Owner)
		if errors.Is(err, pgx.ErrNoRows) {
			web.Error(w, http.StatusUnauthorized)
			return
		}
		if err != nil {
			reply(w, 0, nil, err)
			return
		}
		next(w, r, session)
	}
}
