package activity

import (
	"context"
	"net/http"
	"strings"

	"dev.agussuhardi.dayora/internal/identity"
	"dev.agussuhardi.dayora/internal/web"
	"github.com/jackc/pgx/v5"
	"github.com/jackc/pgx/v5/pgtype"
)

type deviceGroup struct {
	ID        pgtype.UUID   `json:"id"`
	Name      string        `json:"name"`
	DeviceIDs []pgtype.UUID `json:"deviceIds"`
}

func (s Service) deviceGroups(w http.ResponseWriter, r *http.Request, a identity.Session) {
	rows, err := s.DB.Query(r.Context(), `select g.id,g.name,array(
		select m.device_id from activity_device_group_member m
		where m.owner_id=g.owner_id and m.group_id=g.id order by m.device_id
	) from activity_device_group g where g.owner_id=$1 order by lower(g.name),g.id`, a.Owner)
	if err != nil {
		reply(w, 0, nil, err)
		return
	}
	groups, err := pgx.CollectRows(rows, pgx.RowToStructByPos[deviceGroup])
	reply(w, 200, groups, err)
}

func (s Service) saveDeviceGroup(w http.ResponseWriter, r *http.Request, a identity.Session) {
	var group deviceGroup
	if web.Decode(w, r, &group, 8192) != nil {
		reply(w, 0, nil, invalid)
		return
	}
	group.Name = strings.TrimSpace(group.Name)
	if group.Name == "" || web.TextLength(group.Name) > 100 || strings.ContainsAny(group.Name, "\x00\r\n") || len(group.DeviceIDs) < 2 {
		reply(w, 0, nil, invalid)
		return
	}
	status := http.StatusCreated
	group.ID = pgtype.UUID{}
	if r.Method == http.MethodPut {
		var err error
		group.ID, err = pathID(r)
		if err != nil {
			reply(w, 0, nil, err)
			return
		}
		status = http.StatusOK
	}
	err := s.lock(r.Context(), a.Owner, func(tx pgx.Tx) error {
		ctx := r.Context()
		var owned int
		var alreadyGrouped bool
		err := tx.QueryRow(ctx, `select count(*), coalesce(bool_or(m.group_id is not null
			and m.group_id is distinct from $3::uuid),false)
			from activity_device d left join activity_device_group_member m on m.owner_id=d.owner_id and m.device_id=d.id
			where d.owner_id=$1 and d.id=any($2::uuid[])`, a.Owner, group.DeviceIDs, group.ID).Scan(&owned, &alreadyGrouped)
		if err != nil {
			return err
		}
		if owned != len(group.DeviceIDs) {
			return invalid
		}
		if alreadyGrouped {
			return conflict
		}
		if group.ID.Valid {
			tag, err := tx.Exec(ctx, `update activity_device_group set name=$3 where owner_id=$1 and id=$2`, a.Owner, group.ID, group.Name)
			if err != nil {
				return err
			}
			if tag.RowsAffected() == 0 {
				return pgx.ErrNoRows
			}
			if _, err := tx.Exec(ctx, `delete from activity_device_group_member where owner_id=$1 and group_id=$2`, a.Owner, group.ID); err != nil {
				return err
			}
		} else if err := tx.QueryRow(ctx, `insert into activity_device_group(owner_id,name) values($1,$2) returning id`, a.Owner, group.Name).Scan(&group.ID); err != nil {
			return err
		}
		_, err = tx.Exec(ctx, `insert into activity_device_group_member(owner_id,group_id,device_id)
			select $1,$2,device_id from unnest($3::uuid[]) members(device_id)`, a.Owner, group.ID, group.DeviceIDs)
		return err
	})
	reply(w, status, group, err)
}

func (s Service) deleteDeviceGroup(w http.ResponseWriter, r *http.Request, a identity.Session) {
	id, err := pathID(r)
	if err != nil {
		reply(w, 0, nil, err)
		return
	}
	err = s.lock(r.Context(), a.Owner, func(tx pgx.Tx) error {
		tag, err := tx.Exec(r.Context(), `delete from activity_device_group where owner_id=$1 and id=$2`, a.Owner, id)
		if err == nil && tag.RowsAffected() == 0 {
			return pgx.ErrNoRows
		}
		return err
	})
	reply(w, 204, nil, err)
}

func groupDeviceIDs(ctx context.Context, db queryer, owner, group pgtype.UUID) ([]pgtype.UUID, error) {
	var ids []pgtype.UUID
	err := db.QueryRow(ctx, `select array(
		select device_id from activity_device_group_member where owner_id=$1 and group_id=$2
	) from activity_device_group where owner_id=$1 and id=$2`, owner, group).Scan(&ids)
	return ids, err
}
