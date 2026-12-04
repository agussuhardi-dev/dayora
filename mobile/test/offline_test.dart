import 'dart:io';

import 'package:dayora_mobile/api.dart';
import 'package:dayora_mobile/device_app_lock.dart';
import 'package:dayora_mobile/local_store.dart';
import 'package:dayora_mobile/models.dart';
import 'package:dayora_mobile/outbox_sync.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:path/path.dart' as path;
import 'package:sqflite_common_ffi/sqflite_ffi.dart';
import 'package:uuid/uuid.dart';

const apiOrigin = String.fromEnvironment('DAYORA_TEST_ORIGIN');
const username = String.fromEnvironment('DAYORA_TEST_USERNAME');
const password = String.fromEnvironment('DAYORA_TEST_PASSWORD');

Task draft(String workspace, String title) => Task({
  'id': const Uuid().v4(),
  'workspaceId': workspace,
  'title': title,
  'revision': 0,
  'status': 'TODO',
});

void main() {
  sqfliteFfiInit();

  test('Foreground and background synchronize only once per account', () async {
    final foreground = GoApi(GoApi.parseOrigin(apiOrigin));
    addTearDown(foreground.close);
    await foreground.login(username, password);
    final background = GoApi.fromJson(foreground.toJson());
    addTearDown(background.close);
    final workspace = (await foreground.workspaces()).first;
    final directory = await Directory.systemTemp.createTemp('dayora-workers-');
    addTearDown(() => directory.delete(recursive: true));
    final filename = path.join(directory.path, 'shared.db');
    final store = await LocalStore.open(
      factory: databaseFactoryFfi,
      filename: filename,
    );
    addTearDown(store.close);
    final workerStore = await LocalStore.open(
      factory: databaseFactoryFfi,
      filename: filename,
    );
    final task = draft(workspace.id, 'Shared worker operation');
    await store.enqueue(foreground.account, task);
    final List<bool> sent;
    try {
      sent = await Future.wait([
        OutboxSync(store).run(foreground),
        OutboxSync(workerStore).run(background),
      ]);
    } finally {
      await workerStore.close();
    }
    expect(sent.where((value) => value), hasLength(1));
    expect(await store.hasPending(foreground.account), isFalse);
    expect(
      (await foreground.tasks(workspace.id)).where((row) => row.id == task.id),
      hasLength(1),
    );
  }, skip: apiOrigin.isEmpty);

  test(
    'Device lock requires verification and stays scoped to the account',
    () async {
      final store = await LocalStore.open(
        factory: databaseFactoryFfi,
        filename: inMemoryDatabasePath,
      );
      addTearDown(store.close);
      var accepted = false;
      final lock = DeviceAppLock(store, authenticate: () async => accepted);
      addTearDown(lock.dispose);
      await lock.restore('alice');
      await lock.configure(true);
      expect(lock.enabled, isFalse);
      accepted = true;
      await lock.configure(true);
      lock.lock();
      expect(lock.locked, isTrue);
      await lock.restore('bob');
      expect(lock.enabled, isFalse);
      await lock.restore('alice');
      expect(lock.locked, isTrue);
      await lock.unlock();
      expect(lock.locked, isFalse);
    },
  );

  test('Queue survives restart and stays isolated by account', () async {
    final directory = await Directory.systemTemp.createTemp('dayora-test-');
    addTearDown(() => directory.delete(recursive: true));
    final filename = path.join(directory.path, 'test.db');
    Future<LocalStore> open() =>
        LocalStore.open(factory: databaseFactoryFfi, filename: filename);

    final task = draft('workspace', 'Edit offline');
    final before = await open();
    await before.enqueue('origin|alice', task);
    final first = (await before.pending('origin|alice')).single;
    await before.close();

    final after = await open();
    addTearDown(after.close);
    final restored = (await after.pending('origin|alice')).single;
    expect(restored.operationId, first.operationId);
    expect(restored.toWire(), first.toWire());
    expect(await after.pending('origin|bob'), isEmpty);
    expect(
      (await after.tasks('origin|alice', 'workspace')).single.task.title,
      'Edit offline',
    );

    await after.mark('origin|alice', restored, SendState.conflict);
    expect(await after.pending('origin|alice'), isEmpty);
    expect(
      (await after.tasks('origin|alice', 'workspace')).single.change?.state,
      SendState.conflict,
    );
  });

  test('Go accepts queued Tasks once and reports a stale edit', () async {
    final api = GoApi(GoApi.parseOrigin(apiOrigin));
    addTearDown(api.close);
    await api.login(username, password);
    expect(await api.whoAmI(), api.owner);
    final restoredSession = GoApi.fromJson(api.toJson());
    addTearDown(restoredSession.close);
    expect(restoredSession.hasLoginCookie, isTrue);
    expect(await restoredSession.whoAmI(), api.owner);

    final workspace = (await api.workspaces()).first;
    final store = await LocalStore.open(
      factory: databaseFactoryFfi,
      filename: inMemoryDatabasePath,
    );
    addTearDown(store.close);
    final task = draft(workspace.id, 'Flutter offline fixture');
    await store.enqueue(api.account, task);
    final change = (await store.pending(api.account)).single;
    final device = await store.device(api.account);
    await api.bootstrap(device.id);

    final first = await api.push(device.id, change);
    final retry = await api.push(device.id, change);
    expect(first.id, retry.id);
    expect(first.revision, retry.revision);
    await store.acknowledge(api.account, change, retry);
    expect(await store.pending(api.account), isEmpty);
    final onServer = (await api.tasks(workspace.id))
        .where((task) => task.id == first.id)
        .single;
    expect(onServer.title, task.title);

    // An edit made from the same base revision after a different device saves.
    final elsewhere = TaskChange(
      operationId: const Uuid().v4(),
      task: first.withTitle('Changed from another device'),
      state: SendState.pending,
    );
    await api.push(device.id, elsewhere);
    await store.enqueue(api.account, first.withTitle('Edit offline'));
    final stale = (await store.pending(api.account)).single;
    await expectLater(
      api.push(device.id, stale),
      throwsA(isA<ApiError>().having((e) => e.status, 'status', 409)),
    );
    final latest = (await api.tasks(workspace.id))
        .singleWhere((task) => task.id == first.id);
    final completed = await api.push(
      device.id,
      TaskChange(
        operationId: const Uuid().v4(),
        task: latest.toggled(),
        state: SendState.pending,
      ),
    );
    expect(completed.done, isTrue);
    expect(completed.data['completedAt'], isNotNull);
  }, skip: apiOrigin.isEmpty);

  test('Go persists Notes and Projects with revision checks', () async {
    final api = GoApi(GoApi.parseOrigin(apiOrigin));
    addTearDown(api.close);
    await api.login(username, password);
    final workspace = (await api.workspaces()).first.id;
    const notes = WorkspaceCollection.notes;
    const projects = WorkspaceCollection.projects;
    const noteData = {
      'title': 'Flutter planning fixture',
      'body': '# Checklist\n- Example',
      'bodyFormat': 'MARKDOWN',
    };
    final projectName = 'Flutter ${const Uuid().v4()}';

    await api.saveWorkspaceRecord(notes, workspace, noteData);
    final note = (await api.workspaceRecords(
      notes,
      workspace,
      search: 'Checklist',
    )).single;
    expect(note.data['bodyFormat'], 'MARKDOWN');
    await api.saveWorkspaceRecord(notes, workspace, {
      ...noteData,
      'body': 'Second version',
      'bodyFormat': 'PLAIN_TEXT',
    }, existing: note);
    await expectLater(
      api.deleteWorkspaceRecord(notes, workspace, note),
      throwsA(isA<ApiError>().having((error) => error.status, 'status', 409)),
    );
    final editedNote = (await api.workspaceRecords(
      notes,
      workspace,
      search: 'Second version',
    )).single;
    expect(editedNote.data['body'], 'Second version');
    expect(editedNote.data['bodyFormat'], 'PLAIN_TEXT');
    await api.deleteWorkspaceRecord(notes, workspace, editedNote);
    expect(
      await api.workspaceRecords(notes, workspace, search: 'Second version'),
      isEmpty,
    );

    await api.saveWorkspaceRecord(projects, workspace, {
      'name': projectName,
      'color': '#7561D8',
    });
    final project = (await api.workspaceRecords(
      projects,
      workspace,
    )).singleWhere((record) => record.data['name'] == projectName);
    expect(project.data['color'], '#7561D8');
    expect(project.data['totalTasks'], 0);
    await api.saveWorkspaceRecord(projects, workspace, {
      'name': projectName,
      'color': null,
      'archived': true,
    }, existing: project);
    final archived = (await api.workspaceRecords(
      projects,
      workspace,
    )).singleWhere((record) => record.id == project.id);
    expect(archived.data['archived'], isTrue);
    expect(archived.data['color'], isNull);
    await api.deleteWorkspaceRecord(projects, workspace, archived);
    expect(
      (await api.workspaceRecords(
        projects,
        workspace,
      )).any((record) => record.id == project.id),
      isFalse,
    );
  }, skip: apiOrigin.isEmpty);
}
