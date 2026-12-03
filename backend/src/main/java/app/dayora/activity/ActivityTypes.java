package app.dayora.activity;

import java.net.IDN;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Locale;

final class ActivityTypes {
  enum Platform { ANDROID, MACOS, WINDOWS, LINUX, BROWSER }
  enum Kind { USAGE, BLOCKED, STATE }
  enum TargetType { APP, DOMAIN, FEATURE, DEVICE }
  enum Category { WORK, STUDY, COMMUNICATION, SOCIAL, ENTERTAINMENT, OTHER }

  record Target(TargetType type, String value) {
    static Target of(TargetType type, String value) {
      if (type == null || value == null) throw new IllegalArgumentException("activity target required");
      String key = value.strip().toLowerCase(Locale.ROOT);
      if (type == TargetType.DEVICE) {
        if (!java.util.Set.of("idle","locked","paused").contains(key)) throw new IllegalArgumentException("invalid device state");
      } else if (type == TargetType.DOMAIN) {
        if (key.endsWith(".")) key = key.substring(0, key.length() - 1);
        key = IDN.toASCII(key, IDN.USE_STD3_ASCII_RULES);
        if (!key.matches("[a-z0-9-]+(?:\\.[a-z0-9-]+)+")) throw new IllegalArgumentException("domain required");
      } else if (type == TargetType.APP) {
        if (!key.matches("[a-z0-9][a-z0-9._+-]*")) throw new IllegalArgumentException("application identifier required");
      } else if (!key.matches("[a-z0-9-]+(?:\\.[a-z0-9-]+)+/[a-z0-9_-]+")) {
        throw new IllegalArgumentException("feature must be domain/feature-id");
      }
      if (key.length() > 253) throw new IllegalArgumentException("activity target too long");
      return new Target(type, key);
    }

    boolean covers(Target other) {
      if (equals(other)) return true;
      if (type != TargetType.DOMAIN || other.type == TargetType.APP) return false;
      String domain = other.value.split("/", 2)[0];
      return domain.equals(value) || domain.endsWith("." + value);
    }
  }

  record Range(Instant from, Instant to) {
    static Range of(Instant from, Instant to) {
      if (from == null || to == null || !from.isBefore(to)
          || from.isBefore(Instant.parse("2000-01-01T00:00:00Z"))
          || to.isAfter(Instant.parse("2200-01-01T00:00:00Z"))) throw new IllegalArgumentException("invalid time range");
      return new Range(from, to);
    }

    static Range report(Instant from, Instant to) {
      Range range = of(from, to);
      if (Duration.between(from, to).compareTo(Duration.ofDays(93)) > 0) {
        throw new IllegalArgumentException("activity report accepts up to 93 days");
      }
      return range;
    }

    OffsetDateTime start() { return utc(from); }
    OffsetDateTime end() { return utc(to); }
  }

  static OffsetDateTime utc(Instant instant) {
    return instant == null ? null : instant.atOffset(ZoneOffset.UTC);
  }
}
