import 'dart:io';
import 'dart:math';

import 'package:flutter/services.dart';
import 'package:uuid/uuid.dart';

import 'api.dart';
import 'local_store.dart';
import 'models.dart';

class ActivityTracker {
  const ActivityTracker(this.store);

  final LocalStore store;
  static const _channel = MethodChannel('dayora/usage');
  static const _uuid = Uuid();
  static const _twoDays = 172800000;
  static const _window = 1800000;
  static final _package = RegExp(r'^[a-z0-9][a-z0-9._+\-]{0,252}$');

  static bool get supported => Platform.isAndroid || Platform.isIOS;

  Future<Json> configuration(GoApi api) async {
    final account = api.account;
    if (await store.readActivitySettings(account) == null) {
      final id = await _channel.invokeMethod<String>('deviceId', {
        'account': account,
      });
      await store.registerActivityDevice(account, id);
    }
    return (await store.readActivitySettings(account))!;
  }

  Future<bool> hasPermission() async =>
      supported && (await _channel.invokeMethod<bool>('permission') ?? false);

  static bool enabled(Json? settings) =>
      settings != null &&
      (settings['usage_cursor'] != null ||
          settings['sleep_cursor'] != null ||
          settings['rules_enabled'] == 1);

  Future<void> configure(GoApi api, String key, bool value) async {
    final settings = await configuration(api);
    final account = api.account;
    if (value && key != 'rules_enabled' && !await hasPermission()) {
      throw FormatException(
        Platform.isIOS
            ? 'Data Apple Health tidak tersedia di perangkat ini.'
            : 'Aktifkan Akses Penggunaan untuk Dayora di pengaturan Android.',
      );
    }
    if (value && Platform.isIOS && key == 'sleep_cursor') {
      if (await _channel.invokeMethod<bool>('authorizeSleep') != true) {
        throw const FormatException(
          'Izin baca tidur di Apple Health belum dapat diperiksa.',
        );
      }
    }
    if (value && (key == 'usage_cursor' || key == 'rules_enabled')) {
      // A previously registered device keeps its stable identity after upgrade.
      await api.mutate(
        'PUT',
        '/api/activity/devices/${settings['device_id']}',
        data: {
          'name': 'Dayora Android',
          'platform': 'ANDROID',
          'syncEnabled': key == 'usage_cursor'
              ? value
              : settings['usage_cursor'] != null,
        },
      );
    }
    await store.updateActivitySettings(account, {
      key: key == 'rules_enabled'
          ? (value ? 1 : 0)
          : (value ? DateTime.now().millisecondsSinceEpoch : null),
    });
    if (key == 'rules_enabled' && !value) await clearPolicy();
    if (key == 'usage_cursor' && !value) {
      try {
        await api.mutate(
          'PUT',
          '/api/activity/devices/${settings['device_id']}',
          data: {
            'name': 'Dayora Android',
            'platform': 'ANDROID',
            'syncEnabled': false,
          },
        );
      } on Exception {
        // Local consent is removed even if the server is unreachable.
      }
    }
  }

  Future<void> capture(GoApi api, {bool foreground = false}) async {
    if (!supported || api.closed) return;
    final account = api.account;
    final settings = await store.readActivitySettings(account);
    if (!enabled(settings)) return;
    final leaseAccount = 'activity|$account';
    final lease = await store.acquireSyncLease(leaseAccount);
    if (lease == null) return;
    try {
      final device = settings!['device_id'] as String;
      if (Platform.isAndroid && settings['rules_enabled'] == 1) {
        final policy = await api.record('/api/activity/devices/$device/policy');
        if (!api.closed &&
            (await store.readActivitySettings(account))?['rules_enabled'] ==
                1) {
          await _applyPolicy(account, policy);
        }
      }
      if (!await hasPermission() || api.closed) return;
      final now = DateTime.now().millisecondsSinceEpoch;
      final cursor = settings['usage_cursor'] as int?;
      if (Platform.isAndroid && cursor != null) {
        // Leave the most recent incomplete minute in Android's event stream.
        final settled = (now ~/ 60000) * 60000;
        var from = max(cursor, settled - _twoDays);
        var checkpoint = cursor;
        for (var batch = 0; batch < 8 && from < settled; batch++) {
          final until = min(settled, from + _window);
          if (!await store.renewSyncLease(leaseAccount, lease) || api.closed) {
            return;
          }
          final rows = await _samples('capture', from, until);
          if (rows == null) return;
          final events = rows.map(_event).whereType<Json>().toList();
          for (var i = 0; i < events.length; i += 250) {
            final current = await store.readActivitySettings(account);
            if (api.closed || current?['usage_cursor'] != checkpoint) return;
            await api.mutate(
              'POST',
              '/api/activity/devices/$device/events',
              data: {'events': events.sublist(i, min(i + 250, events.length))},
            );
          }
          await store.moveActivityCursor(
            account,
            'usage_cursor',
            checkpoint,
            until,
          );
          from = checkpoint = until;
        }
      }
      if (settings['sleep_cursor'] case final int since) {
        final rows = await _samples('sleep', max(since, now - _twoDays), now);
        var last = since;
        for (final row in rows ?? const <Json>[]) {
          if (api.closed ||
              (await store.readActivitySettings(account))?['sleep_cursor'] !=
                  last) {
            return;
          }
          await api.mutate(
            'POST',
            '/api/habit-counter/detected-sleep',
            data: {
              'startedAt': _utc(row['start'] as int),
              'endedAt': _utc(row['end'] as int),
              'source': Platform.isIOS
                  ? 'IOS_HEALTHKIT'
                  : 'ANDROID_SLEEP_ESTIMATE',
            },
          );
          await store.moveActivityCursor(
            account,
            'sleep_cursor',
            last,
            row['end'] as int,
          );
          last = row['end'] as int;
        }
      }
    } on ApiError catch (error) {
      if (!foreground || error.status == 401) rethrow;
      // Other accounts or devices can turn off collection without invalidating the login.
    } finally {
      await store.releaseSyncLease(leaseAccount, lease);
    }
  }

  static Future<List<Json>?> _samples(
    String method,
    int from,
    int until,
  ) async {
    if (from >= until) return [];
    final values = await _channel.invokeListMethod<Object?>(method, {
      'from': from,
      'until': until,
    });
    return values == null ? null : objects(values);
  }

  static Json? _event(Json span) {
    final target = (span['target'] as String).toLowerCase();
    final start = span['start'] as int;
    final end = span['end'] as int;
    final state = span['state'] == true;
    if (start >= end || (!state && !_package.hasMatch(target))) return null;
    return {
      'id': _uuid.v5(Namespace.url.value, '$state:$target:$start:$end'),
      'kind': state ? 'STATE' : 'USAGE',
      'targetType': state ? 'DEVICE' : 'APP',
      'target': target,
      'startedAt': _utc(start),
      'endedAt': _utc(end),
    };
  }

  static String _utc(int millis) => DateTime.fromMillisecondsSinceEpoch(
    millis,
    isUtc: true,
  ).toIso8601String();

  static Future<void> _applyPolicy(String account, Json policy) async {
    await _channel.invokeMethod('rules', {
      'account': account,
      'policy': policy,
    });
  }

  static Future<void> clearPolicy() async {
    if (!supported) return;
    try {
      await _channel.invokeMethod('clearRules');
    } on PlatformException {
      // No local policy is used if this platform adapter is unavailable.
    } on MissingPluginException {
      // Android host only.
    }
  }
}
