package activity

const contextSQL = `with query as (
        select $1::uuid owner, $2::uuid device, $3::text category, tstzrange($4,$5,'[)') bounds
      ), context as (
        select
          coalesce((select range_agg(tstzrange(p.started_at,least(p.expires_at,coalesce(p.ended_at,now())), '[)')
            * q.bounds) from activity_focus_period p
            where p.owner_id=q.owner and p.started_at<upper(q.bounds)
              and least(p.expires_at,coalesce(p.ended_at,now()))>greatest(p.started_at,lower(q.bounds))), '{}'::tstzmultirange) focus,
          coalesce((select range_agg(tstzrange(h.started_at,coalesce(h.ended_at,now()), '[)') * q.bounds)
            from habit_timer h where h.owner_id=q.owner and h.started_at<upper(q.bounds)
              and coalesce(h.ended_at,now())>greatest(h.started_at,lower(q.bounds))), '{}'::tstzmultirange) habit
        from query q
      ), selected as (
        select e.*, e.span * q.bounds clipped
        from activity_event e cross join query q
        where e.owner_id=q.owner and (q.device is null or e.device_id=q.device)
          and (q.category is null or e.category=q.category or e.kind='STATE') and e.span && q.bounds
      ), inactive as (
        select device_id,range_agg(clipped) spans from selected where kind='STATE' group by device_id
      ), prepared as (
        select e.*, case when e.kind='USAGE' then tstzmultirange(e.clipped)-coalesce(i.spans,'{}'::tstzmultirange)
          else '{}'::tstzmultirange end usage
        from selected e left join inactive i using(device_id)
      )`

const timelineSQL = contextSQL + `
select e.id,e.device_id,e.kind,e.target_type,e.target,e.application,e.category,e.started_at,e.ended_at, activity_millis(spans) total_ms,
      activity_millis(spans * c.focus) focus_ms,
      activity_millis((spans * c.habit) - c.focus) habit_ms,
      activity_millis(spans - (c.focus + c.habit)) outside_ms,
      attempts
        from prepared e cross join context c
        cross join lateral (select e.usage spans, case when e.kind='BLOCKED' then 1 else 0 end attempts) totals
        where ($6::timestamptz is null or (e.started_at,e.device_id,e.id)<($6,$7,$8))
        order by e.started_at desc,e.device_id desc,e.id desc limit $9`

const reportSQL = contextSQL + `
, days(day,bounds) as (select day,tstzrange(lo,hi,'[)') from unnest($6::text[],$7::timestamptz[],$8::timestamptz[]) d(day,lo,hi)), rollup as (
          select 'TOTAL' type, '' key, range_agg(usage) spans, count(*) filter(where kind='BLOCKED') attempts
          from prepared
          union all
          select 'DEVICE',device_id::text,range_agg(usage),count(*) filter(where kind='BLOCKED')
          from prepared where kind<>'STATE' group by device_id
          union all
          select target_type,target,range_agg(usage),count(*) filter(where kind='BLOCKED')
          from prepared where kind<>'STATE' group by target_type,target
          union all
          select 'CATEGORY',category,range_agg(usage),count(*) filter(where kind='BLOCKED')
          from prepared where kind<>'STATE' group by category
          union all
          select 'STATE',target,range_agg(clipped),0 from selected where kind='STATE' group by target
          union all
          select 'DAY',d.day,range_agg(e.usage*tstzmultirange(d.bounds)),
            count(*) filter(where e.kind='BLOCKED') from days d left join prepared e on e.clipped && d.bounds group by d.day
        )
        select type,key,activity_millis(spans) total_ms,
      activity_millis(spans * c.focus) focus_ms,
      activity_millis((spans * c.habit) - c.focus) habit_ms,
      activity_millis(spans - (c.focus + c.habit)) outside_ms,
      attempts from rollup cross join context c order by type,total_ms desc,key`

const contextsSQL = `with scope as (select $1::uuid owner, $2::timestamptz lo, $3::timestamptz hi), spans as (
          select 'FOCUS' context,p.session_id id,p.workspace_id,greatest(p.started_at,s.lo) starts,
            least(p.expires_at,coalesce(p.ended_at,now()),s.hi) ends
          from activity_focus_period p cross join scope s where p.owner_id=s.owner
            and p.started_at<s.hi and least(p.expires_at,coalesce(p.ended_at,now()))>s.lo
          union all
          select 'HABIT',h.id,null::uuid,greatest(h.started_at,s.lo),least(coalesce(h.ended_at,now()),s.hi)
          from habit_timer h cross join scope s where h.owner_id=s.owner
            and h.started_at<s.hi and coalesce(h.ended_at,now())>s.lo
        )
        select * from spans where starts<ends order by starts,id`
