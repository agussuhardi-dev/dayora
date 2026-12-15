package activity

// ExcludedEventSQL matches the account's privacy rules against an event aliased as e.
const ExcludedEventSQL = `exists (
          select 1 from activity_exclusion x where x.owner_id=e.owner_id and (
            (x.target_type=e.target_type and x.target=e.target) or
            (x.target_type='APP' and x.target=e.application))
        )`

const contextSQL = `with query as (
        select $1::uuid owner, $2::uuid[] devices, $3::text category, tstzrange($4,$5,'[)') bounds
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
        where e.owner_id=q.owner and (q.devices is null or e.device_id=any(q.devices))
          and (q.category is null or e.category=q.category or e.kind='STATE') and e.span && q.bounds
      ), inactive as (
        select device_id,range_agg(clipped) spans from selected where kind='STATE' group by device_id
      ), prepared as (
        select e.*, case when e.kind='USAGE' then tstzmultirange(e.clipped)-coalesce(i.spans,'{}'::tstzmultirange)
          else '{}'::tstzmultirange end usage
        from selected e left join inactive i using(device_id)
      )`

const timelineSQL = contextSQL + `
select e.id,e.device_id,e.kind,e.target_type,e.target,e.application,e.category,e.started_at,e.ended_at,e.app_name,e.page_title, activity_millis(spans) total_ms,
      activity_millis(spans * c.focus) focus_ms,
      activity_millis((spans * c.habit) - c.focus) habit_ms,
      activity_millis(spans - (c.focus + c.habit)) outside_ms,
      attempts
        from prepared e cross join context c
        cross join lateral (select e.usage spans, case when e.kind='BLOCKED' then 1 else 0 end attempts) totals
        where ($6::timestamptz is null or (e.started_at,e.device_id,e.id)<($6,$7,$8))
          and (not $10::boolean or not ` + ExcludedEventSQL + `)
        order by e.started_at desc,e.device_id desc,e.id desc limit $9`

const reportSQL = contextSQL + `
, days(day,bounds) as (select day,tstzrange(lo,hi,'[)') from unnest($6::text[],$7::timestamptz[],$8::timestamptz[]) d(day,lo,hi)),
        visible as (select e.* from prepared e where not $9::boolean or not ` + ExcludedEventSQL + `),
        latest_titles as (
          select distinct on (target_type,target) target_type,target,page_title from visible
          where target_type in ('APP','DOMAIN') and page_title is not null and kind='USAGE'
          order by target_type,target,started_at desc,id desc
        ),
        rollup as (
          select 'TOTAL' type, '' key, range_agg(usage) spans, count(*) filter(where kind='BLOCKED') attempts, null::text label
          from visible
          union all
          select 'DEVICE',device_id::text,range_agg(usage),count(*) filter(where kind='BLOCKED'),null
          from visible where kind<>'STATE' group by device_id
          union all
          select 'DEVICE_GROUP',m.group_id::text,range_agg(e.usage),count(*) filter(where e.kind='BLOCKED'),null
          from visible e join activity_device_group_member m using(owner_id,device_id)
          where e.kind<>'STATE' group by m.group_id
          union all
          select target_type,target,range_agg(usage),count(*) filter(where kind='BLOCKED'),max(app_name) filter(where target_type in ('APP','ACTIVITY'))
          from visible where kind<>'STATE' group by target_type,target
          union all
          select 'CATEGORY',category,range_agg(usage),count(*) filter(where kind='BLOCKED'),null
          from visible where kind<>'STATE' group by category
          union all
          select 'STATE',target,range_agg(clipped),0,null from selected where kind='STATE' group by target
          union all
          select 'DAY',d.day,range_agg(e.usage*tstzmultirange(d.bounds)),
            count(*) filter(where e.kind='BLOCKED'),null from days d left join visible e on e.clipped && d.bounds group by d.day
        )
        select type,key,label,latest_titles.page_title,activity_millis(spans) total_ms,
      activity_millis(spans * c.focus) focus_ms,
      activity_millis((spans * c.habit) - c.focus) habit_ms,
      activity_millis(spans - (c.focus + c.habit)) outside_ms,
      attempts from rollup cross join context c left join latest_titles
        on rollup.type=latest_titles.target_type and rollup.key=latest_titles.target order by type,total_ms desc,key`

const coverageSQL = contextSQL + `
      , visible as (
        select e.* from prepared e
        where not ` + ExcludedEventSQL + `
      ), usage_spans as (
        select e.owner_id,e.device_id,e.target_type,e.target,e.application,e.category,e.app_name,e.page_title,p.span
        from visible e cross join lateral unnest(e.usage) p(span)
        where e.kind='USAGE'
      ), source as (
        select tstzmultirange(q.bounds) elapsed,
          coalesce((select range_agg(usage) from visible), '{}'::tstzmultirange) screen,
          c.focus + c.habit timers,
          coalesce((select range_agg(tstzrange(e.started_at,e.ended_at,'[)') * q.bounds)
            from time_entry e where e.owner_id=q.owner and e.source='MANUAL' and e.deleted_at is null
              and e.started_at<upper(q.bounds) and e.ended_at>lower(q.bounds)), '{}'::tstzmultirange) manual
        from query q cross join context c
      ), ordered_usage as (
        select u.*,max(upper(span)) over (
          partition by owner_id,device_id,target_type,target,application,category,app_name,page_title
          order by lower(span),upper(span) rows between unbounded preceding and 1 preceding
        ) previous_end
        from usage_spans u
      ), ordered_app_usage as (
        select u.*,coalesce(application,target) app_identity,
          max(upper(span)) over (
            partition by owner_id,device_id,coalesce(application,target)
            order by lower(span),upper(span) rows between unbounded preceding and 1 preceding
          ) app_previous_end,
          lag(target_type) over (
            partition by owner_id,device_id,coalesce(application,target) order by lower(span),upper(span)
          ) app_previous_type,
          lag(target) over (
            partition by owner_id,device_id,coalesce(application,target) order by lower(span),upper(span)
          ) app_previous_target
        from usage_spans u
      ), ordered_device_usage as (
        select u.*,max(upper(span)) over (
          partition by owner_id,device_id order by lower(span),upper(span)
          rows between unbounded preceding and 1 preceding
        ) device_previous_end
        from usage_spans u
      -- Ignore very short sampling gaps between two foreground records as app-switch transitions.
      ), bridged_transition_gaps as (
        select o.owner_id,o.device_id,o.target_type,o.target,o.application,o.category,o.app_name,o.page_title,
          tstzrange(o.device_previous_end,lower(o.span),'[)') gap
        from ordered_device_usage o cross join source s
        where o.device_previous_end<lower(o.span)
          and lower(o.span)-o.device_previous_end<interval '50 seconds'
          and not exists (
            select 1 from activity_event e
            where e.owner_id=o.owner_id and e.device_id=o.device_id and e.kind='USAGE'
              and e.span && tstzrange(o.device_previous_end,lower(o.span),'[)')
          )
          and not exists (
            select 1 from selected state
            where state.device_id=o.device_id and state.kind='STATE'
              and state.clipped && tstzrange(o.device_previous_end,lower(o.span),'[)')
          )
          and not exists (
            select 1 from unnest(s.timers+s.manual) busy(span)
            where busy.span && tstzrange(o.device_previous_end,lower(o.span),'[)')
          )
      ), bridged_gaps as (
        select o.owner_id,o.device_id,o.target_type,o.target,o.application,o.category,o.app_name,o.page_title,
          tstzrange(o.previous_end,lower(o.span),'[)') gap
        from ordered_usage o cross join source s
        where o.previous_end<lower(o.span)
          and lower(o.span)-o.previous_end<=interval '5 minutes'
          and not exists (
            select 1 from prepared e cross join lateral unnest(e.usage) other(span)
            where e.kind='USAGE' and e.device_id=o.device_id
              and row(e.target_type,e.target,e.application,e.category,e.app_name,e.page_title)
                  is distinct from row(o.target_type,o.target,o.application,o.category,o.app_name,o.page_title)
              and other.span && tstzrange(o.previous_end,lower(o.span),'[)')
          )
          and not exists (
            select 1 from selected state
            where state.device_id=o.device_id and state.kind='STATE'
              and state.clipped && tstzrange(o.previous_end,lower(o.span),'[)')
          )
          and not exists (
            select 1 from unnest(s.timers+s.manual) busy(span)
            where busy.span && tstzrange(o.previous_end,lower(o.span),'[)')
          )
      ), bridged_app_gaps as (
        select o.owner_id,o.device_id,o.app_identity target,o.category,o.app_name,
          tstzrange(o.app_previous_end,lower(o.span),'[)') gap
        from ordered_app_usage o cross join source s
        where o.app_previous_end<lower(o.span)
          and lower(o.span)-o.app_previous_end<=interval '6 minutes'
          and row(o.app_previous_type,o.app_previous_target) is distinct from row(o.target_type,o.target)
          and not exists (
            select 1 from prepared e cross join lateral unnest(e.usage) other(span)
            where e.kind='USAGE' and e.device_id=o.device_id
              and coalesce(e.application,e.target) is distinct from o.app_identity
              and other.span && tstzrange(o.app_previous_end,lower(o.span),'[)')
          )
          and not exists (
            select 1 from prepared e
            where e.device_id=o.device_id and e.kind='USAGE' and ` + ExcludedEventSQL + `
              and e.clipped && tstzrange(o.app_previous_end,lower(o.span),'[)')
          )
          and not exists (
            select 1 from selected state
            where state.device_id=o.device_id and state.kind='STATE'
              and state.clipped && tstzrange(o.app_previous_end,lower(o.span),'[)')
          )
          and not exists (
            select 1 from unnest(s.timers+s.manual) busy(span)
            where busy.span && tstzrange(o.app_previous_end,lower(o.span),'[)')
          )
      ), bridged_by_activity as (
        select owner_id,device_id,target_type,target,application,category,app_name,page_title,range_agg(gap) gaps
        from (
          select owner_id,device_id,target_type,target,application,category,app_name,page_title,gap from bridged_gaps
          union all
          select owner_id,device_id,target_type,target,application,category,app_name,page_title,gap from bridged_transition_gaps
        ) gaps
        group by owner_id,device_id,target_type,target,application,category,app_name,page_title
      ), adjusted_source as (
        select s.elapsed,s.screen+coalesce(g.gaps,'{}'::tstzmultirange)+coalesce(a.gaps,'{}'::tstzmultirange)
          +coalesce(t.gaps,'{}'::tstzmultirange) screen,s.timers,s.manual
        from source s
        cross join (select coalesce(range_agg(gap),'{}'::tstzmultirange) gaps from bridged_gaps) g
        cross join (select coalesce(range_agg(gap),'{}'::tstzmultirange) gaps from bridged_app_gaps) a
        cross join (select coalesce(range_agg(gap),'{}'::tstzmultirange) gaps from bridged_transition_gaps) t
      ), detail as (
        select e.target_type kind,e.target key,coalesce(case when e.target_type in ('APP','ACTIVITY') then e.app_name end,e.target) label,
          d.name device,lower(p.span) starts,upper(p.span) ends,null::text mode,e.page_title,d.id::text device_id,e.application
        from (
          select u.owner_id,u.device_id,u.target_type,u.target,u.application,u.category,u.app_name,u.page_title,
            range_agg(u.span)+coalesce(g.gaps,'{}'::tstzmultirange) spans
          from usage_spans u left join bridged_by_activity g using(owner_id,device_id,target_type,target,application,category,app_name,page_title)
          group by u.owner_id,u.device_id,u.target_type,u.target,u.application,u.category,u.app_name,u.page_title,g.gaps
        ) e join activity_device d on d.owner_id=e.owner_id and d.id=e.device_id
        cross join lateral unnest(e.spans) p(span)
        where $6::boolean
        union all
        select 'APP',g.target,coalesce(g.app_name,g.target),d.name,lower(g.gap),upper(g.gap),null,null,d.id::text,null
        from bridged_app_gaps g join activity_device d on d.owner_id=g.owner_id and d.id=g.device_id
        where $6::boolean
        union all
        select 'HABIT',t.habit_id::text,h.name,null,lower(p.span),upper(p.span),null,null,null,null
        from query q join habit_timer t on t.owner_id=q.owner
        join habit h on h.owner_id=t.owner_id and h.id=t.habit_id
        cross join lateral (select tstzrange(t.started_at,coalesce(t.ended_at,now()),'[)') * q.bounds span) p
        where $6::boolean and t.started_at<upper(q.bounds)
          and coalesce(t.ended_at,now())>greatest(t.started_at,lower(q.bounds)) and not isempty(p.span)
        union all
        select 'FOCUS',case when f.task_id is not null then 'task:' || f.task_id::text
          when f.habit_id is not null then 'habit:' || f.habit_id::text else 'unnamed' end,
          coalesce('Focus · ' || t.title,'Focus · ' || h.name,'Focus without a linked activity'),
          null,lower(p.span),upper(p.span),f.mode,null,null,null
        from query q join activity_focus_period fp on fp.owner_id=q.owner
        join focus_session f on f.owner_id=fp.owner_id and f.id=fp.session_id
        left join task t on t.owner_id=f.owner_id and t.id=f.task_id
        left join habit h on h.owner_id=f.owner_id and h.id=f.habit_id
        cross join lateral (select tstzrange(fp.started_at,least(fp.expires_at,coalesce(fp.ended_at,now())),'[)') * q.bounds span) p
        where $6::boolean and fp.started_at<upper(q.bounds)
          and least(fp.expires_at,coalesce(fp.ended_at,now()))>greatest(fp.started_at,lower(q.bounds)) and not isempty(p.span)
        union all
        select part.kind,part.kind,part.label,null,lower(p.span),upper(p.span),null,null,null,null
        from adjusted_source s cross join lateral (values
          ('MANUAL','Manual time',s.manual-(s.screen+s.timers)),
          ('UNKNOWN','Past time without records',s.elapsed-(s.screen+s.timers+s.manual))
        ) part(kind,label,spans) cross join lateral unnest(part.spans) p(span)
        where $6::boolean and (part.kind<>'UNKNOWN' or upper(p.span)-lower(p.span)>=interval '1 second')
      )
      select activity_millis(screen), activity_millis(timers-screen), activity_millis(manual-(screen+timers)),
        coalesce((select jsonb_agg(jsonb_build_object('from',lower(gap),'to',upper(gap)) order by lower(gap))
          from unnest(elapsed-(screen+timers+manual)) g(gap)), '[]'::jsonb),
        coalesce((select jsonb_agg(jsonb_build_object('kind',kind,'key',key,'label',label,'device',device,'deviceId',device_id,'application',application,
          'from',starts,'to',ends,'mode',mode,'pageTitle',page_title) order by starts,ends,kind,key,device,device_id) from detail), '[]'::jsonb)
      from adjusted_source`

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
