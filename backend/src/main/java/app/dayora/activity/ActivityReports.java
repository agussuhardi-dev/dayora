package app.dayora.activity;

import static app.dayora.activity.ActivityTypes.*;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional(readOnly=true)
class ActivityReports {
  record Time(long totalMillis, long focusMillis, long habitMillis, long outsideTimerMillis, long blockedAttempts) {}
  record Bucket(String type, String key, Time time) {}
  record Report(LocalDate from, LocalDate to, String timezone, Time total,
                List<Bucket> devices, List<Bucket> targets, List<Bucket> categories, List<Bucket> days, List<Bucket> states) {}
  record Item(UUID id, UUID deviceId, Kind kind, TargetType targetType, String target, String application, Category category,
              Instant startedAt, Instant endedAt, Time time) {}
  record TimerContext(String context, UUID id, UUID workspaceId, Instant from, Instant to) {}
  record Timeline(List<Item> items, String nextCursor) {}

  private record Cursor(Instant started, UUID device, UUID id) {
    static Cursor read(String value) {
      if (value == null) return new Cursor(null, null, null);
      if (value.length() > 220) throw new IllegalArgumentException("invalid activity cursor");
      String[] fields = new String(Base64.getUrlDecoder().decode(value), StandardCharsets.UTF_8).split(",");
      if (fields.length != 3) throw new IllegalArgumentException("invalid activity cursor");
      Instant instant = Instant.parse(fields[0]);
      Range.of(instant,instant.plusSeconds(1));
      return new Cursor(instant, UUID.fromString(fields[1]), UUID.fromString(fields[2]));
    }

    static String after(Item item) {
      String raw = item.startedAt() + "," + item.deviceId() + "," + item.id();
      return Base64.getUrlEncoder().withoutPadding().encodeToString(raw.getBytes(StandardCharsets.UTF_8));
    }
  }

  private static final String CONTEXT = """
      with query as (
        select ?::uuid owner, ?::uuid device, ?::text category, tstzrange(?,?,'[)') bounds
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
      )
      """;
  private static final String METRICS = """
      activity_millis(spans) total_ms,
      activity_millis(spans * c.focus) focus_ms,
      activity_millis((spans * c.habit) - c.focus) habit_ms,
      activity_millis(spans - (c.focus + c.habit)) outside_ms,
      attempts
      """;
  private static final RowMapper<Item> ITEM = (row, index) -> {
    var end = row.getObject("ended_at", OffsetDateTime.class);
    return new Item(row.getObject("id", UUID.class), row.getObject("device_id", UUID.class),
        Kind.valueOf(row.getString("kind")), TargetType.valueOf(row.getString("target_type")), row.getString("target"), row.getString("application"),
        Category.valueOf(row.getString("category")), row.getObject("started_at", OffsetDateTime.class).toInstant(),
        end == null ? null : end.toInstant(), time(row));
  };

  private final JdbcTemplate jdbc;
  private final ActivityRecords records;

  ActivityReports(JdbcTemplate jdbc, ActivityRecords records) {
    this.jdbc = jdbc;
    this.records = records;
  }

  public Timeline timeline(UUID owner, UUID device, Category category, Range range, String after, int size) {
    if (size < 1 || size > 200) throw new IllegalArgumentException("invalid timeline page size");
    if (device != null) records.device(owner, device);
    Cursor cursor = Cursor.read(after);
    var rows = jdbc.query(CONTEXT + """
        select e.*, %s
        from prepared e cross join context c
        cross join lateral (select e.usage spans, case when e.kind='BLOCKED' then 1 else 0 end attempts) totals
        where (?::timestamptz is null or (e.started_at,e.device_id,e.id)<(?,?,?))
        order by e.started_at desc,e.device_id desc,e.id desc limit ?
        """.formatted(METRICS), ITEM, owner, device, category == null ? null : category.name(), range.start(), range.end(),
        utc(cursor.started()), utc(cursor.started()), cursor.device(), cursor.id(), size+1);
    if (rows.size() <= size) return new Timeline(rows, null);
    return new Timeline(rows.subList(0,size), Cursor.after(rows.get(size-1)));
  }

  public Report report(UUID owner, UUID device, Category category, LocalDate from, LocalDate to, String timezone) {
    if (from.isAfter(to) || ChronoUnit.DAYS.between(from,to) >= 92) throw new IllegalArgumentException("invalid report dates");
    if (device != null) records.device(owner, device);
    ZoneId zone = ZoneId.of(timezone == null
        ? jdbc.queryForObject("select timezone from app_user where id=?", String.class, owner) : timezone);
    Range range = Range.report(from.atStartOfDay(zone).toInstant(), to.plusDays(1).atStartOfDay(zone).toInstant());
    int days = (int)ChronoUnit.DAYS.between(from,to)+1;
    String values = String.join(",", Collections.nCopies(days,"(?::text,tstzrange(?,?,'[)'))"));
    List<Object> args = new ArrayList<>();
    Collections.addAll(args, owner, device, category == null ? null : category.name(), range.start(), range.end());
    for (int i=0;i<days;i++) {
      LocalDate day = from.plusDays(i);
      args.add(day.toString());
      args.add(day.atStartOfDay(zone).toOffsetDateTime());
      args.add(day.plusDays(1).atStartOfDay(zone).toOffsetDateTime());
    }

    List<Bucket> buckets = jdbc.query(CONTEXT + """
        , days(day,bounds) as (values %s), rollup as (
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
        select type,key,%s from rollup cross join context c order by type,total_ms desc,key
        """.formatted(values,METRICS),
        (row,i) -> new Bucket(row.getString("type"),row.getString("key"),time(row)), args.toArray());
    Time total = buckets.stream().filter(bucket -> bucket.type().equals("TOTAL")).findFirst().orElseThrow().time();
    return new Report(from,to,zone.getId(),total,
        buckets.stream().filter(bucket -> bucket.type().equals("DEVICE")).toList(),
        buckets.stream().filter(bucket -> switch (bucket.type()) {
          case "APP","DOMAIN","FEATURE" -> true;
          default -> false;
        }).toList(),
        buckets.stream().filter(bucket -> bucket.type().equals("CATEGORY")).toList(),
        buckets.stream().filter(bucket -> bucket.type().equals("DAY")).sorted(java.util.Comparator.comparing(Bucket::key)).toList(),
        buckets.stream().filter(bucket -> bucket.type().equals("STATE")).toList());
  }

  public List<TimerContext> contexts(UUID owner, Range range) {
    return jdbc.query("""
        with scope as (select ?::uuid owner, ?::timestamptz lo, ?::timestamptz hi), spans as (
          select 'FOCUS' context,p.session_id id,p.workspace_id,greatest(p.started_at,s.lo) starts,
            least(p.expires_at,coalesce(p.ended_at,now()),s.hi) ends
          from activity_focus_period p cross join scope s where p.owner_id=s.owner
            and p.started_at<s.hi and least(p.expires_at,coalesce(p.ended_at,now()))>s.lo
          union all
          select 'HABIT',h.id,null::uuid,greatest(h.started_at,s.lo),least(coalesce(h.ended_at,now()),s.hi)
          from habit_timer h cross join scope s where h.owner_id=s.owner
            and h.started_at<s.hi and coalesce(h.ended_at,now())>s.lo
        )
        select * from spans where starts<ends order by starts,id
        """, (row,i) -> new TimerContext(row.getString("context"),row.getObject("id",UUID.class),
            row.getObject("workspace_id",UUID.class),row.getObject("starts",OffsetDateTime.class).toInstant(),
            row.getObject("ends",OffsetDateTime.class).toInstant()),owner,range.start(),range.end());
  }

  private static Time time(java.sql.ResultSet row) throws java.sql.SQLException {
    return new Time(row.getLong("total_ms"),row.getLong("focus_ms"),row.getLong("habit_ms"),row.getLong("outside_ms"),
        row.getLong("attempts"));
  }
}
