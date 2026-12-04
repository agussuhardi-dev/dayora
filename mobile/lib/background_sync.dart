import 'dart:io';

import 'package:flutter/widgets.dart';
import 'package:workmanager/workmanager.dart';

import 'activity_tracker.dart';
import 'api.dart';
import 'local_store.dart';
import 'outbox_sync.dart';

const _androidTask = 'dayora-flutter-outbox';
const _iosTask = 'dev.agussuhardi.dayora.outbox';
const _activityTask = 'dayora-flutter-activity';
const _iosActivityTask = 'dev.agussuhardi.dayora.activity';

class BackgroundSync {
  static bool get _supported => Platform.isAndroid || Platform.isIOS;

  static Future<void> initialize() async {
    if (!_supported) return;
    try {
      await Workmanager().initialize(dayoraBackgroundDispatcher);
      if (Platform.isAndroid) {
        await Workmanager().cancelByUniqueName('dayora-sync');
        await Workmanager().cancelByUniqueName('dayora-activity');
        await Workmanager().cancelByUniqueName('dayora-sleep-periodic');
        await Workmanager().cancelByUniqueName('dayora-sleep-on-open');
      }
    } on Exception {
      // The foreground retry remains available if the OS cannot register work.
    }
  }

  static Future<void> configureActivity(bool enabled) async {
    if (!_supported) return;
    try {
      if (enabled && Platform.isAndroid) {
        await Workmanager().registerPeriodicTask(
          _activityTask,
          _activityTask,
          frequency: const Duration(minutes: 15),
          constraints: Constraints(networkType: NetworkType.connected),
          existingWorkPolicy: ExistingPeriodicWorkPolicy.keep,
        );
      } else if (enabled) {
        await _scheduleIos(name: _iosActivityTask);
      } else {
        await Workmanager().cancelByUniqueName(
          Platform.isIOS ? _iosActivityTask : _activityTask,
        );
      }
    } on Exception {
      // The same collection routines can run when the app opens next.
    }
  }

  static Future<void> schedule() async {
    if (!_supported) return;
    try {
      if (Platform.isAndroid) {
        await Workmanager().registerOneOffTask(
          _androidTask,
          _androidTask,
          existingWorkPolicy: ExistingWorkPolicy.update,
          constraints: Constraints(networkType: NetworkType.connected),
        );
      } else {
        await _scheduleIos();
      }
    } on Exception {
      // Scheduling never changes the durable local queue.
    }
  }

  static Future<void> _scheduleIos({String name = _iosTask, Duration? delay}) =>
      Workmanager().registerProcessingTask(
        name,
        name,
        initialDelay: delay,
        constraints: Constraints(networkType: NetworkType.connected),
      );
}

@pragma('vm:entry-point')
void dayoraBackgroundDispatcher() {
  WidgetsFlutterBinding.ensureInitialized();
  Workmanager().executeTask((task, _) async {
    final activity = task == _activityTask || task == _iosActivityTask;
    if (task != _androidTask && task != _iosTask && !activity) return true;
    final outcome = await _flush(activity: activity);
    if (Platform.isIOS && (!outcome.success || outcome.repeat)) {
      // BGProcessingTask completion does not itself register another request.
      try {
        await BackgroundSync._scheduleIos(
          name: activity ? _iosActivityTask : _iosTask,
          delay: outcome.success
              ? const Duration(hours: 6)
              : const Duration(minutes: 15),
        );
      } on Exception {
        // Foreground resume can still retry this queue.
      }
    }
    return outcome.success;
  });
}

Future<({bool success, bool repeat})> _flush({required bool activity}) async {
  GoApi? api;
  LocalStore? store;
  try {
    api = await const SessionVault().load();
    if (api == null) return (success: true, repeat: false);
    store = await LocalStore.open();
    if (activity) {
      if (await api.whoAmI() != api.owner ||
          !ActivityTracker.enabled(
            await store.readActivitySettings(api.account),
          )) {
        return (success: true, repeat: false);
      }
      await ActivityTracker(store).capture(api);
      return (
        success: true,
        repeat: ActivityTracker.enabled(
          await store.readActivitySettings(api.account),
        ),
      );
    }
    if (!await store.hasPending(api.account)) {
      return (success: true, repeat: false);
    }
    final sync = await OutboxSync(store).run(api);
    return (
      success: sync && !await store.hasPending(api.account),
      repeat: false,
    );
  } on ApiError catch (error) {
    // Preserve local writes for the next explicit sign-in.
    return (
      success: error.status == 401 || (activity && error.status == 409),
      repeat: false,
    );
  } on Exception {
    return (success: false, repeat: false);
  } finally {
    api?.close();
    await store?.close();
  }
}
