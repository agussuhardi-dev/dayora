import 'dart:io';

import 'package:flutter/services.dart';

import 'api.dart';
import 'device_tools.dart';
import 'models.dart';
import 'push_client.dart';

class TimerNotices {
  static const _channel = MethodChannel('dayora/timers');
  static bool get _supported => Platform.isAndroid || Platform.isIOS;

  static Future<bool> requestPermission() async {
    if (!_supported) return false;
    return await _channel.invokeMethod<bool>('permission') ?? false;
  }

  static Future<void> refresh(GoApi api) async {
    if (!_supported) return;
    try {
      await Future.wait([
        api
            .record('/api/focus/status')
            .then(
              (status) => Future.wait([
                focus(api, status),
                syncFocusBlock(api, status),
              ]),
            ),
        api.record('/api/habit-counter').then((status) => habit(api, status)),
      ]);
    } on Exception {
      // A pending notification retains its original expiry during an outage.
    }
  }

  static Future<void> focus(GoApi api, Json status) async {
    if (!_supported || api.closed) return;
    final current = status['current'] as Json?;
    if (current == null) return _update('focus');

    final started = _instant(current['runningSince']);
    final duration =
        (current['durationSeconds'] as int) -
        (current['activeDurationSeconds'] as int);
    final now = DateTime.now().millisecondsSinceEpoch;
    final server = status['epochMillis'] as int;
    final remaining = started == null
        ? null
        : (started + duration * 1000 - server);
    if (remaining != null && remaining <= 0) return _update('focus');

    final title = switch (current['phase']) {
      'SHORT_BREAK' => 'Istirahat singkat',
      'LONG_BREAK' => 'Istirahat panjang',
      _ => 'Sesi fokus Dayora',
    };
    return _update('focus', {
      'id': current['id'],
      'title': title,
      'detail': current['state'] == 'PAUSED'
          ? 'Dijeda'
          : 'Sesi sedang berjalan',
      if (remaining != null) 'deadline': now + remaining,
      if (current['mode'] == 'NORMAL' && started != null)
        'started':
            now +
            (started - server) -
            (current['activeDurationSeconds'] as int) * 1000,
      'localAlert': !PushClient().configured || current['mode'] == 'NORMAL',
    });
  }

  static Future<void> habit(GoApi api, Json status) async {
    if (!_supported || api.closed) return;
    final current = status['current'] as Json?;
    if (current == null) return _update('habit');
    final now = DateTime.now().millisecondsSinceEpoch;
    final server = status['epochMillis'] as int;
    final goal = _instant(current['goalAlarmAt']);
    final started = _instant(current['startedAt']);
    return _update('habit', {
      'id': current['id'],
      'title': current['name'] ?? 'Penghitung kebiasaan',
      'detail': 'Penghitung kebiasaan Dayora',
      if (goal != null && goal > server) 'deadline': now + (goal - server),
      if (started != null) 'started': now + (started - server),
      'localAlert': !PushClient().configured,
    });
  }

  static Future<void> clear() => Future.wait([
    _update('focus', {'clearDelivered': true}),
    _update('habit', {'clearDelivered': true}),
  ]);

  static int? _instant(Object? value) => value == null
      ? null
      : DateTime.tryParse(value as String)?.millisecondsSinceEpoch;

  static Future<void> _update(String kind, [Json? data]) async {
    if (!_supported) return;
    try {
      await _channel.invokeMethod('updateTimer', {'kind': kind, ...?data});
    } on PlatformException {
      // A denied notification permission doesn't affect the server timer.
    } on MissingPluginException {
      // Headless engines do not install the activity's timer channel.
    }
  }
}
