package app.dayora.analytics;

import java.security.Principal;
import java.time.LocalDate;
import java.time.DateTimeException;
import java.time.ZoneId;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/analytics")
public class AnalyticsController {
  private final JdbcTemplate jdbc;
  public AnalyticsController(JdbcTemplate jdbc) { this.jdbc = jdbc; }

  public record Summary(long focusSeconds, long completedSessions, long completedTasks, long completedHabits,
                        long manualSeconds, long habitSeconds, long habitHistorySeconds,
                        long focusHistorySeconds, long breakSeconds) {}

  @GetMapping("/summary")
  Summary summary(@RequestParam LocalDate from, @RequestParam LocalDate to,
                  @RequestParam(defaultValue = "UTC") String timezone,
                  @RequestParam(required = false) UUID workspaceId, Principal principal) {
    UUID owner = UUID.fromString(principal.getName());
    ZoneId zone = validate(from,to,timezone,workspaceId,owner);
    var start = from.atStartOfDay(zone).toInstant();
    var end = to.plusDays(1).atStartOfDay(zone).toInstant();
    String scope = workspaceId == null ? "" : " and workspace_id=?";
    Timestamp startAt = Timestamp.from(start), endAt = Timestamp.from(end);
    Object[] args = workspaceId == null ? new Object[] {owner, startAt, endAt} : new Object[] {owner, workspaceId, startAt, endAt};
    long[] focus = jdbc.queryForObject("select coalesce(sum(duration_seconds),0),count(*) from time_entry where owner_id=? and source='FOCUS' and deleted_at is null" + scope + " and started_at>=? and started_at<?", (r,n) -> new long[] {r.getLong(1),r.getLong(2)}, args);
    long tasks = jdbc.queryForObject("select count(*) from task where owner_id=?" + scope + " and deleted_at is null and completed_at>=? and completed_at<?", Long.class, args);
    long habits = jdbc.queryForObject(
        "select count(*) from habit_log where owner_id=? and completed_date between ? and ?",
        Long.class, owner, from, to);
    long[] habitTime = jdbc.queryForObject("""
        select coalesce(sum(elapsed.seconds) filter (where ended_at-started_at > interval '3 minutes'),0),
               coalesce(sum(elapsed.seconds),0)
        from habit_timer cross join (select cast(? as timestamptz) start_at, cast(? as timestamptz) end_at) report
        cross join lateral (select
          floor(extract(epoch from least(coalesce(ended_at,now()),report.end_at) - started_at))
          - floor(extract(epoch from greatest(started_at,report.start_at) - started_at)) seconds) elapsed
        where owner_id=? and started_at < least(report.end_at,coalesce(ended_at,now()))
          and coalesce(ended_at,now()) > report.start_at
        """, (r,n) -> new long[] {r.getLong(1),r.getLong(2)}, startAt, endAt, owner);
    Object[] manualArgs = workspaceId == null ? new Object[] {startAt, endAt, owner} : new Object[] {startAt, endAt, owner, workspaceId};
    long manualSeconds = jdbc.queryForObject("""
        select coalesce(sum(floor(extract(epoch from least(ended_at, report.end_at) - started_at))
            - floor(extract(epoch from greatest(started_at, report.start_at) - started_at))), 0)
        from time_entry cross join (select cast(? as timestamptz) start_at, cast(? as timestamptz) end_at) report
        where owner_id=? and source='MANUAL' and deleted_at is null
            and started_at < report.end_at and ended_at > report.start_at
        """ + scope, Long.class, manualArgs);
    long[] history = jdbc.queryForObject("""
        select coalesce(sum(elapsed.seconds) filter (where session.phase='FOCUS'),0),
               coalesce(sum(elapsed.seconds) filter (where session.phase in ('SHORT_BREAK','LONG_BREAK')),0)
        from focus_session session
        cross join lateral (select session.active_duration_seconds
          + coalesce(least(greatest(session.duration_seconds-session.active_duration_seconds,0),
            greatest(floor(extract(epoch from now()-session.running_since)),0)),0) seconds) elapsed
        where owner_id=?
        """ + scope + " and started_at>=? and started_at<?",
        (r,n) -> new long[] {r.getLong(1),r.getLong(2)}, args);
    return new Summary(focus[0], focus[1], tasks, habits, manualSeconds, habitTime[0], habitTime[1], history[0], history[1]);
  }

  public record Daily(LocalDate date, long focusSeconds, long completedSessions, long completedTasks,
                      long completedHabits, long manualSeconds, long habitSeconds, long habitHistorySeconds,
                      long focusHistorySeconds, long breakSeconds, long usageMillis) {}

  @GetMapping("/daily")
  List<Daily> daily(@RequestParam LocalDate from, @RequestParam LocalDate to,
                    @RequestParam(defaultValue = "UTC") String timezone,
                    @RequestParam(required = false) UUID workspaceId, Principal principal) {
    UUID owner = UUID.fromString(principal.getName());
    ZoneId zone = validate(from,to,timezone,workspaceId,owner);
    List<Object> args = new ArrayList<>();
    args.add(owner);
    args.add(workspaceId);
    int days = (int)(to.toEpochDay() - from.toEpochDay()) + 1;
    String values = String.join(",", Collections.nCopies(days,
        "(cast(? as date), cast(? as timestamptz), cast(? as timestamptz))"));
    for (int index = 0; index < days; index++) {
      LocalDate day = from.plusDays(index);
      args.add(day);
      args.add(day.atStartOfDay(zone).toOffsetDateTime());
      args.add(day.plusDays(1).atStartOfDay(zone).toOffsetDateTime());
    }
    return jdbc.query(("""
        with scope as (select cast(? as uuid) owner_id, cast(? as uuid) workspace_id),
             days(day, start_at, end_at) as (values %s),
             bounds as (select tstzrange(min(start_at),max(end_at),'[)') span from days),
             activity as (
               select e.kind,e.device_id,e.span * b.span span
               from activity_event e cross join scope s cross join bounds b
               where e.owner_id=s.owner_id and e.kind in ('USAGE','STATE') and e.span && b.span
             ),
             inactive as (select device_id,range_agg(span) spans from activity where kind='STATE' group by device_id),
             usage as (
               select coalesce(range_agg(tstzmultirange(a.span)-coalesce(i.spans,'{}'::tstzmultirange)), '{}') spans
               from activity a left join inactive i using(device_id) where a.kind='USAGE'
             )
        select d.day, focus.seconds, focus.sessions, tasks.completed, habits.completed, manual.seconds, habit_time.seconds,
               habit_time.history_seconds, history.focus_seconds, history.break_seconds,
               activity_millis(usage.spans * tstzmultirange(tstzrange(d.start_at,d.end_at,'[)')))
        from days d cross join scope s cross join usage
        cross join lateral (
          select coalesce(sum(e.duration_seconds),0) seconds, count(*) sessions
          from time_entry e where e.owner_id=s.owner_id and e.deleted_at is null and e.source='FOCUS'
            and (s.workspace_id is null or e.workspace_id=s.workspace_id)
            and e.started_at>=d.start_at and e.started_at<d.end_at
        ) focus
        cross join lateral (
          select count(*) completed from task t
          where t.owner_id=s.owner_id and t.deleted_at is null
            and (s.workspace_id is null or t.workspace_id=s.workspace_id)
            and t.completed_at>=d.start_at and t.completed_at<d.end_at
        ) tasks
        cross join lateral (
          select count(*) completed from habit_log l
          where l.owner_id=s.owner_id and l.completed_date=d.day
        ) habits
        cross join lateral (
          select coalesce(sum(floor(extract(epoch from least(e.ended_at,d.end_at)-e.started_at))
              - floor(extract(epoch from greatest(e.started_at,d.start_at)-e.started_at))),0) seconds
          from time_entry e where e.owner_id=s.owner_id and e.deleted_at is null and e.source='MANUAL'
            and (s.workspace_id is null or e.workspace_id=s.workspace_id)
            and e.started_at<d.end_at and e.ended_at>d.start_at
        ) manual
        cross join lateral (
          select coalesce(sum(elapsed.seconds) filter (where h.ended_at-h.started_at > interval '3 minutes'),0) seconds,
                 coalesce(sum(elapsed.seconds),0) history_seconds
          from habit_timer h
          cross join lateral (select
            floor(extract(epoch from least(coalesce(h.ended_at,now()),d.end_at)-h.started_at))
            - floor(extract(epoch from greatest(h.started_at,d.start_at)-h.started_at)) seconds) elapsed
          where h.owner_id=s.owner_id and h.started_at<least(d.end_at,coalesce(h.ended_at,now()))
            and coalesce(h.ended_at,now())>d.start_at
        ) habit_time
        cross join lateral (
          select coalesce(sum(elapsed.seconds) filter (where f.phase='FOCUS'),0) focus_seconds,
                 coalesce(sum(elapsed.seconds) filter (where f.phase in ('SHORT_BREAK','LONG_BREAK')),0) break_seconds
          from focus_session f
          cross join lateral (select f.active_duration_seconds
            + least(greatest(f.duration_seconds-f.active_duration_seconds,0),
              greatest(floor(extract(epoch from now()-f.running_since)),0)) seconds) elapsed
          where f.owner_id=s.owner_id and (s.workspace_id is null or f.workspace_id=s.workspace_id)
            and f.started_at>=d.start_at and f.started_at<d.end_at
        ) history
        order by d.day
        """).formatted(values), (row,index) -> new Daily(row.getObject(1,LocalDate.class),row.getLong(2),
        row.getLong(3),row.getLong(4),row.getLong(5),row.getLong(6),row.getLong(7),row.getLong(8),
        row.getLong(9),row.getLong(10),row.getLong(11)),args.toArray());
  }

  private ZoneId validate(LocalDate from, LocalDate to, String timezone, UUID workspaceId, UUID owner) {
    final ZoneId zone;
    try { zone = ZoneId.of(timezone); }
    catch (DateTimeException e) { throw new IllegalArgumentException("invalid timezone", e); }
    if (to.isBefore(from) || to.toEpochDay() - from.toEpochDay() > 365) {
      throw new IllegalArgumentException("date range must be 1-366 days");
    }
    if (workspaceId != null && !Boolean.TRUE.equals(jdbc.queryForObject(
        "select exists(select 1 from workspace where owner_id=? and id=?)", Boolean.class, owner, workspaceId))) {
      throw new IllegalArgumentException("workspace unavailable");
    }
    return zone;
  }
}
