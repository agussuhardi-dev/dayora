import 'dart:io';

import 'package:flutter/services.dart';

import 'api.dart';
import 'models.dart';

const _channel = MethodChannel('dayora/device');

Future<String> deviceTimezone() async {
  try {
    return await _channel.invokeMethod<String>('timezone') ?? 'UTC';
  } on MissingPluginException {
    return 'UTC';
  } on PlatformException {
    return 'UTC';
  }
}

Future<void> openUsageSettings() => _channel.invokeMethod('openUsageSettings');

Future<bool> displaySetting(String key, [bool? value]) async =>
    await _channel.invokeMethod<bool>('displaySetting', {
      'key': key,
      'enabled': value,
    }) ??
    false;

enum DayoraSound { confirm, phase, page }

Future<void> playEffect(DayoraSound sound) async {
  if (!Platform.isAndroid && !Platform.isIOS) return;
  try {
    await _channel.invokeMethod('playEffect', {'name': sound.name});
  } on PlatformException {
    // Optional feedback never interrupts a completed action.
  } on MissingPluginException {
    // The host may be unavailable during teardown.
  }
}

Future<void> openAccessibilitySettings() =>
    _channel.invokeMethod('openAccessibility');

Future<void> openExactAlarmSettings() =>
    _channel.invokeMethod('openExactAlarmSettings');

Future<void> setDeviceOwnerFocus(String account, bool enabled) =>
    _channel.invokeMethod('setDeviceOwnerFocus', {
      'account': account,
      'enabled': enabled,
    });

Future<Json> focusConfiguration(String account) async => object(
  await _channel.invokeMapMethod<String, Object?>('focusConfiguration', {
    'account': account,
  }),
);

Future<void> setFocusApps(String account, List<String> apps) =>
    _channel.invokeMethod('saveFocusApps', {'account': account, 'apps': apps});

Future<void> chooseScreenTimeApps(String account) =>
    _channel.invokeMethod('chooseScreenTimeApps', {'account': account});

Future<void> setScreenTimeLimit(String account, int minutes) =>
    _channel.invokeMethod('screenTimeDailyLimit', {
      'account': account,
      'minutes': minutes,
    });

Future<void> clearScreenTimeLimit() async {
  if (!Platform.isIOS) return;
  try {
    await setScreenTimeLimit('', 0);
  } on PlatformException {
    // Screen Time may have been revoked in Settings.
  } on MissingPluginException {
    // The channel is unavailable before iOS 16.
  }
}

Future<void> clearFocusBlock() => _setFocusDeadline('', 0);

Future<void> syncFocusBlock(GoApi api, [Json? state]) async {
  if (!Platform.isAndroid && !Platform.isIOS) return;
  try {
    final configuration = await focusConfiguration(api.account);
    if (api.closed) return;
    final hasSelection = Platform.isIOS
        ? (configuration['selectedCount'] as int? ?? 0) > 0
        : (configuration['selected'] as List).isNotEmpty;
    if (configuration['enabled'] != true || !hasSelection) {
      await clearFocusBlock();
      return;
    }
    final status = state ?? await api.record('/api/focus/status');
    if (api.closed) return;
    final current = status['current'] as Json?;
    final since = current?['runningSince'] as String?;
    if (current == null ||
        current['state'] != 'RUNNING' ||
        current['phase'] != 'FOCUS' ||
        since == null) {
      await clearFocusBlock();
      return;
    }
    final elapsed =
        (status['epochMillis'] as int) -
        DateTime.parse(since).millisecondsSinceEpoch;
    final remaining =
        ((current['durationSeconds'] as int) -
                (current['activeDurationSeconds'] as int)) *
            1000 -
        elapsed;
    await _setFocusDeadline(api.account, remaining);
  } on Exception {
    // The existing deadline expires independently if the server is unavailable.
  }
}

Future<void> _setFocusDeadline(String account, int duration) async {
  if (!Platform.isAndroid && !Platform.isIOS) return;
  try {
    await _channel.invokeMethod('focusDeadline', {
      'account': account,
      'duration': duration,
    });
  } on PlatformException {
    // Platform support is optional for desktop tests and unconfigured builds.
  } on MissingPluginException {
    // Device channels are absent on desktop and iOS versions below 16.
  }
}

Future<List<Map<String, Object?>>?> androidUsage(
  DateTime start,
  DateTime end,
) async {
  final data = await _channel.invokeListMethod<Map<Object?, Object?>>(
    'usageSummary',
    {'from': start.millisecondsSinceEpoch, 'to': end.millisecondsSinceEpoch},
  );
  return data?.map((row) => row.cast<String, Object?>()).toList();
}
