import 'dart:convert';

import 'package:path/path.dart' as path;
import 'package:sqflite/sqflite.dart';
import 'package:uuid/uuid.dart';

import 'models.dart';
import 'legacy_outbox.dart';

class LocalStore {
  LocalStore(this._db);

  final Database _db;

  static const _uuid = Uuid();
  static const _leaseDuration = Duration(minutes: 3);

  static Future<LocalStore> open({
    DatabaseFactory? factory,
    String? filename,
  }) async {
    factory ??= databaseFactory;
    filename ??= path.join(
      await factory.getDatabasesPath(),
      'dayora_mobile.db',
    );
    final db = await factory.openDatabase(
      filename,
      options: OpenDatabaseOptions(
        version: 4,
        // Android sqflite otherwise gives separate Flutter engines the same
        // native handle. The headless worker would close the screen's database.
        singleInstance: false,
        onConfigure: (db) => db.rawQuery('PRAGMA busy_timeout = 5000'),
        onUpgrade: (db, oldVersion, _) async {
          if (oldVersion < 2) await _createLegacyOutbox(db);
          if (oldVersion < 3) await _createSyncLeases(db);
          if (oldVersion < 3) await _createDeviceLock(db);
          if (oldVersion < 4) await _createActivitySettings(db);
        },
        onCreate: (db, _) async {
          await db.execute('''
          CREATE TABLE workspace_cache (
            account TEXT PRIMARY KEY,
            json TEXT NOT NULL
          )
        ''');
          await db.execute('''
          CREATE TABLE task_cache (
            account TEXT NOT NULL,
            workspace_id TEXT NOT NULL,
            entity_id TEXT NOT NULL,
            payload TEXT NOT NULL,
            PRIMARY KEY (account, workspace_id, entity_id)
          )
        ''');
          await db.execute('''
          CREATE TABLE task_outbox (
            operation_id TEXT PRIMARY KEY,
            account TEXT NOT NULL,
            workspace_id TEXT NOT NULL,
            entity_id TEXT NOT NULL,
            payload TEXT NOT NULL,
            state TEXT NOT NULL,
            UNIQUE (account, entity_id)
          )
        ''');
          await db.execute('''
          CREATE TABLE sync_device (
            account TEXT PRIMARY KEY,
            device_id TEXT NOT NULL,
            registered INTEGER NOT NULL
          )
        ''');
          await _createLegacyOutbox(db);
          await _createSyncLeases(db);
          await _createDeviceLock(db);
          await _createActivitySettings(db);
        },
      ),
    );
    return LocalStore(db);
  }

  Future<void> close() => _db.close();

  static Future<void> _createSyncLeases(Database db) => db.execute('''
    CREATE TABLE sync_lease (
      account TEXT PRIMARY KEY,
      token TEXT NOT NULL,
      expires_at INTEGER NOT NULL
    )
  ''');

  static Future<void> _createDeviceLock(Database db) =>
      db.execute('CREATE TABLE device_app_lock (account TEXT PRIMARY KEY)');

  static Future<void> _createActivitySettings(Database db) => db.execute('''
    CREATE TABLE activity_settings (
      account TEXT PRIMARY KEY,
      device_id TEXT NOT NULL,
      usage_cursor INTEGER,
      sleep_cursor INTEGER,
      rules_enabled INTEGER NOT NULL DEFAULT 0
    )
  ''');

  Future<Json?> readActivitySettings(String account) async => (await _db.query(
    'activity_settings',
    where: 'account = ?',
    whereArgs: [account],
  )).firstOrNull;

  Future<void> registerActivityDevice(String account, String? legacyId) async {
    await _db.insert('activity_settings', {
      'account': account,
      'device_id': legacyId ?? _uuid.v4(),
    }, conflictAlgorithm: ConflictAlgorithm.ignore);
  }

  Future<void> updateActivitySettings(String account, Json values) async {
    await _db.update(
      'activity_settings',
      values,
      where: 'account = ?',
      whereArgs: [account],
    );
  }

  Future<void> moveActivityCursor(
    String account,
    String column,
    int from,
    int to,
  ) async {
    if (column != 'usage_cursor' && column != 'sleep_cursor') {
      throw ArgumentError.value(column);
    }
    await _db.update(
      'activity_settings',
      {column: to},
      where: 'account = ? AND $column = ?',
      whereArgs: [account, from],
    );
  }

  Future<bool> appLockEnabled(String account) async => (await _db.query(
    'device_app_lock',
    where: 'account = ?',
    whereArgs: [account],
  )).isNotEmpty;

  Future<void> setAppLock(String account, bool enabled) async {
    if (enabled) {
      await _db.insert('device_app_lock', {
        'account': account,
      }, conflictAlgorithm: ConflictAlgorithm.ignore);
    } else {
      await _db.delete(
        'device_app_lock',
        where: 'account = ?',
        whereArgs: [account],
      );
    }
  }

  Future<String?> acquireSyncLease(String account) async {
    final now = DateTime.now().millisecondsSinceEpoch;
    final expiry = now + _leaseDuration.inMilliseconds;
    final token = _uuid.v4();
    // An expiry beyond the full lease duration can follow a backward clock change.
    final changed = await _db.rawUpdate(
      '''
      INSERT OR REPLACE INTO sync_lease (account, token, expires_at)
      SELECT ?, ?, ?
      WHERE NOT EXISTS (
        SELECT 1 FROM sync_lease
        WHERE account = ? AND expires_at > ? AND expires_at <= ?
      )
      ''',
      [account, token, expiry, account, now, expiry],
    );
    return changed == 1 ? token : null;
  }

  Future<bool> renewSyncLease(String account, String token) async {
    final now = DateTime.now().millisecondsSinceEpoch;
    final changed = await _db.update(
      'sync_lease',
      {'expires_at': now + _leaseDuration.inMilliseconds},
      where: 'account = ? AND token = ? AND expires_at > ?',
      whereArgs: [account, token, now],
    );
    return changed == 1;
  }

  Future<void> releaseSyncLease(String account, String token) async {
    await _db.delete(
      'sync_lease',
      where: 'account = ? AND token = ?',
      whereArgs: [account, token],
    );
  }

  Future<bool> hasPending(String account) async {
    final rows = await _db.rawQuery(
      '''
      SELECT EXISTS (SELECT 1 FROM task_outbox WHERE account = ? AND state = 'pending')
          OR EXISTS (SELECT 1 FROM legacy_outbox WHERE account = ? AND state = 'pending') AS pending
    ''',
      [account, account],
    );
    return rows.single['pending'] == 1;
  }

  static Future<void> _createLegacyOutbox(Database db) => db.execute('''
    CREATE TABLE legacy_outbox (
      account TEXT NOT NULL,
      id TEXT NOT NULL,
      kind TEXT NOT NULL,
      recordId TEXT NOT NULL,
      method TEXT NOT NULL,
      path TEXT NOT NULL,
      body TEXT NOT NULL,
      state TEXT NOT NULL,
      PRIMARY KEY (account, id)
    )
  ''');

  Future<void> importLegacy(String account, List<LegacyEdit> edits) async {
    if (edits.isEmpty) return;
    final batch = _db.batch();
    for (final edit in edits) {
      batch.insert('legacy_outbox', {
        'account': account,
        ...edit.row,
      }, conflictAlgorithm: ConflictAlgorithm.ignore);
    }
    await batch.commit(noResult: true);
  }

  Future<List<LegacyEdit>> legacy(String account) async {
    final rows = await _db.query(
      'legacy_outbox',
      where: "account = ? AND state NOT IN ('synced', 'discarded')",
      whereArgs: [account],
      orderBy: 'rowid',
    );
    return rows.map(LegacyEdit.new).toList();
  }

  Future<void> markLegacy(String account, LegacyEdit edit, String state) async {
    await _db.update(
      'legacy_outbox',
      {
        'state': state,
        if (state == 'synced' || state == 'discarded') 'body': '{}',
      },
      where: 'account = ? AND id = ?',
      whereArgs: [account, edit.id],
    );
  }

  Future<bool> markLegacyUncertain(String account, LegacyEdit edit) async =>
      await _db.update(
        'legacy_outbox',
        {'state': 'uncertain'},
        where: "account = ? AND id = ? AND state = 'pending'",
        whereArgs: [account, edit.id],
      ) ==
      1;

  Future<List<Workspace>> workspaces(String account) async {
    final rows = await _db.query(
      'workspace_cache',
      where: 'account=?',
      whereArgs: [account],
    );
    if (rows.isEmpty) return [];
    return objects(jsonDecode(rows.single['json'] as String))
        .map(Workspace.fromJson)
        .toList();
  }

  Future<void> saveWorkspaces(String account, List<Workspace> data) async {
    await _db.insert('workspace_cache', {
      'account': account,
      'json': jsonEncode(data.map((item) => item.toJson()).toList()),
    }, conflictAlgorithm: ConflictAlgorithm.replace);
  }

  Future<List<TaskItem>> tasks(String account, String workspace) async {
    final rows = await _db.rawQuery(
      '''
      SELECT payload, NULL AS operation_id, NULL AS state, 0 AS edited, rowid AS position
      FROM task_cache WHERE account=? AND workspace_id=?
      UNION ALL
      SELECT payload, operation_id, state, 1 AS edited, rowid AS position
      FROM task_outbox WHERE account=? AND workspace_id=?
      ORDER BY edited, position
      ''',
      [account, workspace, account, workspace],
    );
    final merged = <String, TaskItem>{};
    for (final row in rows) {
      if (row['operation_id'] == null) {
        final task = Task(object(jsonDecode(row['payload'] as String)));
        merged[task.id] = TaskItem(task, null, task);
      } else {
        final change = TaskChange.fromRow(row);
        merged[change.task.id] = TaskItem(
          change.task,
          change,
          merged[change.task.id]?.server,
        );
      }
    }
    return merged.values.toList()..sort((a, b) {
      if (a.task.done != b.task.done) return a.task.done ? 1 : -1;
      return a.task.title.toLowerCase().compareTo(b.task.title.toLowerCase());
    });
  }

  Future<void> saveTasks(String account, String workspace, List<Task> tasks) {
    return _db.transaction((tx) async {
      final batch = tx.batch();
      batch.delete(
        'task_cache',
        where: 'account=? AND workspace_id=?',
        whereArgs: [account, workspace],
      );
      for (final task in tasks) {
        batch.insert('task_cache', _cacheRow(account, task));
      }
      await batch.commit(noResult: true);
    });
  }

  Future<void> enqueue(String account, Task task) async {
    await _db.insert('task_outbox', {
      'operation_id': _uuid.v4(),
      'account': account,
      'workspace_id': task.workspaceId,
      'entity_id': task.id,
      'payload': jsonEncode(task.data),
      'state': SendState.pending.name,
    });
  }

  Future<List<TaskChange>> pending(String account) async {
    final rows = await _db.query(
      'task_outbox',
      where: 'account=? AND state=?',
      whereArgs: [account, SendState.pending.name],
      orderBy: 'rowid',
    );
    return rows.map(TaskChange.fromRow).toList();
  }

  Future<void> mark(String account, TaskChange change, SendState state) async {
    await _db.update(
      'task_outbox',
      {'state': state.name},
      where: 'account=? AND operation_id=?',
      whereArgs: [account, change.operationId],
    );
  }

  Future<void> discard(String account, TaskChange change) async {
    await _db.delete(
      'task_outbox',
      where: 'account=? AND operation_id=? AND state<>?',
      whereArgs: [account, change.operationId, SendState.pending.name],
    );
  }

  Future<void> acknowledge(String account, TaskChange change, Task task) {
    return _db.transaction((tx) async {
      await tx.insert(
        'task_cache',
        _cacheRow(account, task),
        conflictAlgorithm: ConflictAlgorithm.replace,
      );
      await tx.delete(
        'task_outbox',
        where: 'account=? AND operation_id=?',
        whereArgs: [account, change.operationId],
      );
    });
  }

  Future<({String id, bool registered})> device(String account) {
    return _db.transaction((tx) async {
      final rows = await tx.query(
        'sync_device',
        where: 'account=?',
        whereArgs: [account],
      );
      if (rows.isNotEmpty) {
        return (
          id: rows.single['device_id'] as String,
          registered: rows.single['registered'] == 1,
        );
      }
      final id = _uuid.v4();
      await tx.insert('sync_device', {
        'account': account,
        'device_id': id,
        'registered': 0,
      });
      return (id: id, registered: false);
    });
  }

  Future<void> markRegistered(String account) async {
    await _db.update(
      'sync_device',
      {'registered': 1},
      where: 'account=?',
      whereArgs: [account],
    );
  }

  Json _cacheRow(String account, Task task) => {
    'account': account,
    'entity_id': task.id,
    'workspace_id': task.workspaceId,
    'payload': jsonEncode(task.data),
  };
}
