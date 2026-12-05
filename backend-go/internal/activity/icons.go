package activity

import (
	"bytes"
	"context"
	"image/png"
	"net/http"
	"strings"

	"dev.agussuhardi.dayora/internal/identity"
	"dev.agussuhardi.dayora/internal/web"
	"github.com/jackc/pgx/v5"
	"github.com/jackc/pgx/v5/pgtype"
)

const appTarget = "coalesce(e.application,case when e.target_type='APP' then e.target end)"

type icon struct {
	Target string `json:"target"`
	PNG    []byte `json:"png"`
}

func (s Service) icons(w http.ResponseWriter, r *http.Request, a identity.Session) {
	keys := []string{}
	for _, item := range r.URL.Query()["targets"] {
		for _, value := range strings.Split(item, ",") {
			key, err := cleanTarget("APP", value)
			if err != nil {
				reply(w, 0, nil, err)
				return
			}
			keys = append(keys, key)
		}
	}
	if len(keys) < 1 || len(keys) > 40 {
		reply(w, 0, nil, invalid)
		return
	}
	w.Header().Set("Cache-Control", "no-store")
	rows, err := s.DB.Query(r.Context(), "select target,png from activity_app_icon where owner_id=$1 and target=any($2::text[])", a.Owner, keys)
	if err != nil {
		reply(w, 0, nil, err)
		return
	}
	items, err := pgx.CollectRows(rows, pgx.RowToStructByPos[icon])
	reply(w, 200, items, err)
}

func requireIconDevice(ctx context.Context, db queryer, owner, id pgtype.UUID, platform string) error {
	d, err := findDevice(ctx, db, owner, id)
	if err == nil && (!d.SyncEnabled || d.Platform != platform) {
		return conflict
	}
	return err
}
func (s Service) missingIcons(w http.ResponseWriter, r *http.Request, a identity.Session) {
	id, err := pathID(r)
	if err != nil {
		reply(w, 0, nil, err)
		return
	}
	after := r.URL.Query().Get("after")
	if after != "" {
		after, err = cleanTarget("APP", after)
		if err != nil {
			reply(w, 0, nil, err)
			return
		}
	}
	ctx := r.Context()
	if err := requireIconDevice(ctx, s.DB, a.Owner, id, "ANDROID"); err != nil {
		reply(w, 0, nil, err)
		return
	}
	rows, err := s.DB.Query(ctx, `select distinct `+appTarget+` as target from activity_event e where e.owner_id=$1 and e.device_id=$2
		and `+appTarget+`>$3 and not exists(select 1 from activity_app_icon i where i.owner_id=e.owner_id and i.target=`+appTarget+`)
		order by target limit 100`, a.Owner, id, after)
	if err != nil {
		reply(w, 0, nil, err)
		return
	}
	items, err := pgx.CollectRows(rows, pgx.RowTo[string])
	reply(w, 200, items, err)
}
func (s Service) saveIcons(w http.ResponseWriter, r *http.Request, a identity.Session) {
	s.saveDeviceIcons(w, r, a, "ANDROID")
}

func (s Service) saveAgentIcons(w http.ResponseWriter, r *http.Request, a identity.Session) {
	s.saveDeviceIcons(w, r, a, "MACOS")
}

func (s Service) saveDeviceIcons(w http.ResponseWriter, r *http.Request, a identity.Session, platform string) {
	id, err := pathID(r)
	var in struct{ Icons []icon }
	if err != nil || web.Decode(w, r, &in, 1<<20) != nil || len(in.Icons) < 1 || len(in.Icons) > 40 {
		reply(w, 0, nil, invalid)
		return
	}
	ctx := r.Context()
	err = s.lock(ctx, a.Owner, func(tx pgx.Tx) error {
		if err := requireIconDevice(ctx, tx, a.Owner, id, platform); err != nil {
			return err
		}
		for _, i := range in.Icons {
			key, err := cleanTarget("APP", i.Target)
			if err != nil {
				return err
			}
			var recorded bool
			err = tx.QueryRow(ctx, `select exists(select 1 from activity_event e where owner_id=$1 and device_id=$2 and `+appTarget+`=$3)`, a.Owner, id, key).Scan(&recorded)
			if err != nil {
				return err
			}
			if !recorded {
				continue
			}
			if len(i.PNG) < 1 || len(i.PNG) > 16384 {
				return invalid
			}
			cfg, err := png.DecodeConfig(bytes.NewReader(i.PNG))
			if err != nil || cfg.Width != 48 || cfg.Height != 48 {
				return invalid
			}
			img, err := png.Decode(bytes.NewReader(i.PNG))
			if err != nil {
				return invalid
			}
			var clean bytes.Buffer
			if err := png.Encode(&clean, img); err != nil {
				return err
			}
			if clean.Len() > 16384 {
				return invalid
			}
			if _, err := tx.Exec(ctx, `insert into activity_app_icon(owner_id,target,png) values($1,$2,$3)
				on conflict(owner_id,target) do update set png=excluded.png where activity_app_icon.png is distinct from excluded.png`,
				a.Owner, key, clean.Bytes()); err != nil {
				return err
			}
		}
		return nil
	})
	reply(w, 204, nil, err)
}
