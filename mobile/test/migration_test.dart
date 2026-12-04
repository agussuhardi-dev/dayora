import 'dart:convert';
import 'dart:io';

import 'package:dayora_mobile/api.dart';
import 'package:dayora_mobile/legacy_outbox.dart';
import 'package:dayora_mobile/local_store.dart';
import 'package:dayora_mobile/models.dart';
import 'package:dayora_mobile/schedule_screen.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:path/path.dart' as path;
import 'package:sqflite_common_ffi/sqflite_ffi.dart';
import 'package:uuid/uuid.dart';

const _origin = String.fromEnvironment('DAYORA_TEST_ORIGIN');
const _username = String.fromEnvironment('DAYORA_TEST_USERNAME');
const _password = String.fromEnvironment('DAYORA_TEST_PASSWORD');

void main() {
  sqfliteFfiInit();

  test(
    'Room operations survive import without cross-account reads or resends',
    () async {
      final directory = await Directory.systemTemp.createTemp(
        'dayora-upgrade-',
      );
      addTearDown(() => directory.delete(recursive: true));
      final legacyFile = path.join(directory.path, 'dayora.db');
      final db = await databaseFactoryFfi.openDatabase(legacyFile);
      await db.execute(
        'CREATE TABLE Operation (id TEXT PRIMARY KEY, owner TEXT, kind TEXT, recordId TEXT, method TEXT, path TEXT, body TEXT, state TEXT)',
      );
      final recordId = const Uuid().v4();
      for (final (id, owner, status) in [
        ('one', 'origin|alice', 'pending'),
        ('two', 'origin|alice', 'uncertain'),
        ('three', 'origin|bob', 'error'),
      ]) {
        await db.insert('Operation', {
          'id': id,
          'owner': owner,
          'kind': 'tasks',
          'recordId': recordId,
          'method': 'POST',
          'path': '/api/tasks',
          'body': '{"title":"Local edit"}',
          'state': status,
        });
      }
      await db.close();
      final edits = await readLegacyEdits(
        databaseFactoryFfi,
        legacyFile,
        'origin|alice',
      );
      expect(edits.map((edit) => edit.id), ['one', 'two']);
      expect(edits.first.canReplay, isTrue);
      expect(edits.first.isTaskCreate, isTrue);
      final store = await LocalStore.open(
        factory: databaseFactoryFfi,
        filename: path.join(directory.path, 'flutter.db'),
      );
      addTearDown(store.close);
      await store.importLegacy('origin|alice', edits);
      await store.markLegacy('origin|alice', edits.first, 'synced');
      await store.importLegacy('origin|alice', edits);
      final restored = (await store.legacy('origin|alice')).single;
      expect(restored.id, 'two');
      expect(restored.state, 'uncertain');
      expect(restored.title, 'Local edit');
      expect(await store.legacy('origin|bob'), isEmpty);
    },
  );

  test('Go replays legacy task idempotently and supports agenda, time, labels, and iOS tokens', () async {
    final api = GoApi(GoApi.parseOrigin(_origin));
    addTearDown(api.close);
    await api.login(_username, _password);
    final workspace = (await api.workspaces()).first.id;
    final id = const Uuid().v4();
    final legacy = LegacyEdit({
      'id': const Uuid().v4(),
      'kind': 'tasks',
      'recordId': id,
      'method': 'POST',
      'path': '/api/tasks',
      'state': 'pending',
      'body': jsonEncode({
        'workspaceId': workspace,
        'title': 'Imported Flutter task',
        'status': 'TODO',
        'priority': 'NONE',
      }),
    });
    await api.replayLegacy(legacy);
    await api.replayLegacy(legacy);
    expect(
      (await api.tasks(workspace)).where((task) => task.id == id),
      hasLength(1),
    );
    expect(
      await api.records('/api/workspaces/$workspace/task-statuses'),
      isNotEmpty,
    );

    final from = DateTime.utc(2026, 11, 1, 9);
    final to = DateTime.utc(2026, 11, 1, 10);
    await api.saveRecord('/api/calendar', {
      'workspaceId': workspace,
      'taskId': id,
      'title': 'Flutter time block',
      'kind': 'TIME_BLOCK',
      'timezone': 'UTC',
      'startsAt': from.toIso8601String(),
      'endsAt': to.toIso8601String(),
    });
    final calendar = await calendarRange(
      api,
      workspace,
      from.subtract(const Duration(days: 7)),
      to,
    );
    expect(calendar.single['kind'], 'TIME_BLOCK');
    expect(calendar.single['taskId'], id);
    await api.deleteRecord('/api/calendar', calendar.single);

    await api.saveRecord('/api/time-entries', {
      'workspaceId': workspace,
      'taskId': id,
      'startedAt': from.toIso8601String(),
      'endedAt': to.toIso8601String(),
    });
    final times = await api.records(
      '/api/time-entries',
      query: {
        'workspaceId': workspace,
        'from': from.toIso8601String(),
        'to': to.toIso8601String(),
      },
    );
    expect(times.single['durationSeconds'], 3600);
    await api.deleteRecord('/api/time-entries', times.single);

    final token = 'fixture-${const Uuid().v4()}';
    await api.mutate(
      'PUT',
      '/api/push/token',
      data: {'platform': 'IOS', 'token': token},
    );
    expect(
      (await api.record('/api/push/status'))['tokenCount'],
      greaterThan(0),
    );
    await api.mutate(
      'DELETE',
      '/api/push/token',
      data: {'platform': 'IOS', 'token': token},
    );
  }, skip: _origin.isEmpty);

  test('Go habit check-in and focus transitions use server state', () async {
    final api = GoApi(GoApi.parseOrigin(_origin));
    addTearDown(api.close);
    await api.login(_username, _password);
    final workspace = (await api.workspaces()).first.id;
    final sleep = (await api.records('/api/habits'))
        .singleWhere((entry) => entry['presetKey'] == 'SLEEP');
    final wake = DateTime.now().toUtc().subtract(const Duration(hours: 1));
    final range = {
      'startedAt': wake.subtract(const Duration(hours: 7)).toIso8601String(),
      'endedAt': wake.toIso8601String(),
    };
    await api.mutate(
      'POST',
      '/api/habit-counter/detected-sleep',
      data: {...range, 'source': 'IOS_HEALTHKIT'},
    );
    final recorded = object((await api.record('/api/habit-counter'))['latest']);
    expect(recorded['source'], 'IOS_HEALTHKIT');
    expect(recorded['habitId'], sleep['id']);
    await api.mutate('POST', '/api/habit-counter/detected-sleep', data: range);
    final retained = object((await api.record('/api/habit-counter'))['latest']);
    expect(retained['id'], recorded['id']);
    final habit = await api.mutate(
      'POST',
      '/api/habits',
      data: {'name': 'Flutter habit fixture', 'frequency': 'DAILY'},
    ) as Map;
    final id = habit['id'];
    const day = '2026-11-01';
    await api.mutate('POST', '/api/habits/$id/logs/$day', data: {});
    expect(
      await api.records(
        '/api/habits/$id/logs',
        query: {'from': day, 'to': day},
      ),
      hasLength(1),
    );
    final timer = await api.mutate(
      'POST',
      '/api/habit-counter',
      data: {'habitId': id},
    ) as Map;
    await api.mutate(
      'POST',
      '/api/habit-counter/${timer['id']}/finish',
      data: {},
    );
    await api.deleteRecord('/api/habits', habit.cast<String, Object?>());

    final focus = await api.mutate(
      'POST',
      '/api/focus',
      data: {
        'workspaceId': workspace,
        'mode': 'POMODORO',
        'focusDurationMinutes': 1,
      },
    ) as Map;
    final route = '/api/focus/${focus['id']}';
    await api.mutate('POST', '$route/pause', data: {});
    expect((await api.record(route))['state'], 'PAUSED');
    await api.mutate('POST', '$route/resume', data: {});
    expect((await api.record(route))['state'], 'RUNNING');
    await api.mutate('POST', '$route/cancel', data: {});
    expect((await api.record('/api/focus/status'))['current'], isNull);
  }, skip: _origin.isEmpty);
}
