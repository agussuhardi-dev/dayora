package app.dayora.activity;

import static app.dayora.activity.ActivityTypes.*;

import app.dayora.push.AccountEvents;
import app.dayora.sync.SyncConflict;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional
class ActivityAppIcons {
  static final int BATCH_SIZE = 40;
  private static final int PNG_LIMIT = 16_384;
  private static final int ICON_SIZE = 48;
  private static final String APP_TARGET = "coalesce(e.application, case when e.target_type='APP' then e.target end)";
  record Icon(@NotBlank @Size(max=253) String target, @NotBlank @Size(max=21848) String png) {}
  record Batch(@NotNull @Size(min=1, max=BATCH_SIZE) List<@NotNull @Valid Icon> icons) {}

  private final JdbcTemplate jdbc;
  private final ActivityRecords records;
  private final AccountEvents events;

  ActivityAppIcons(JdbcTemplate jdbc, ActivityRecords records, AccountEvents events) {
    this.jdbc = jdbc;
    this.records = records;
    this.events = events;
  }

  @Transactional(readOnly=true)
  public List<Icon> list(UUID owner, List<String> targets) {
    if (targets.isEmpty() || targets.size() > BATCH_SIZE) throw new IllegalArgumentException("invalid icon targets");
    var keys = targets.stream().map(ActivityAppIcons::app).distinct().toArray(String[]::new);
    return jdbc.query("select target,png from activity_app_icon where owner_id=? and target=any(?::text[])",
        (row, index) -> new Icon(row.getString(1), Base64.getEncoder().encodeToString(row.getBytes(2))), owner, keys);
  }

  @Transactional(readOnly=true)
  public List<String> missing(UUID owner, UUID device, String after) {
    requireSync(owner, device);
    String cursor = after == null ? "" : app(after);
    return jdbc.queryForList("""
        select distinct %1$s as target from activity_event e
        where e.owner_id=? and e.device_id=? and %1$s>?
          and not exists (select 1 from activity_app_icon i where i.owner_id=e.owner_id and i.target=%1$s)
        order by target limit 100
        """.formatted(APP_TARGET), String.class, owner, device, cursor);
  }

  public void save(UUID owner, UUID device, Batch batch) {
    events.lock(owner);
    requireSync(owner, device);
    for (Icon icon : batch.icons()) {
      String target = app(icon.target());
      boolean recorded = Boolean.TRUE.equals(jdbc.queryForObject("""
          select exists(select 1 from activity_event e where e.owner_id=? and e.device_id=? and %s=?)
          """.formatted(APP_TARGET), Boolean.class, owner, device, target));
      if (!recorded) continue;
      jdbc.update("""
          insert into activity_app_icon(owner_id,target,png) values (?,?,?)
          on conflict (owner_id,target) do update set png=excluded.png
          where activity_app_icon.png is distinct from excluded.png
          """, owner, target, validatedPng(icon.png()));
    }
  }

  static void prune(JdbcTemplate jdbc, UUID owner) {
    jdbc.update("""
        delete from activity_app_icon i where i.owner_id=? and not exists (
          select 1 from activity_event e where e.owner_id=i.owner_id and %s=i.target)
        """.formatted(APP_TARGET), owner);
  }

  private void requireSync(UUID owner, UUID deviceId) {
    var device = records.device(owner, deviceId);
    if (!device.syncEnabled() || device.platform() != Platform.ANDROID) throw new SyncConflict();
  }

  private static String app(String value) {
    return Target.of(TargetType.APP, value).value();
  }

  private static byte[] validatedPng(String base64) {
    byte[] bytes = Base64.getDecoder().decode(base64);
    if (bytes.length > PNG_LIMIT) throw new IllegalArgumentException("icon too large");
    var reader = ImageIO.getImageReadersByFormatName("PNG").next();
    try (var input = new MemoryCacheImageInputStream(new ByteArrayInputStream(bytes))) {
      reader.setInput(input, true, true);
      if (reader.getWidth(0) != ICON_SIZE || reader.getHeight(0) != ICON_SIZE) {
        throw new IllegalArgumentException("icon must be 48 by 48 pixels");
      }
      var clean = new ByteArrayOutputStream();
      ImageIO.write(reader.read(0), "PNG", clean);
      return clean.toByteArray();
    } catch (IOException e) {
      throw new IllegalArgumentException("invalid PNG icon", e);
    } finally {
      reader.dispose();
    }
  }
}
