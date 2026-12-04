import 'dart:convert';
import 'dart:io';

import 'package:path/path.dart' as path;
import 'package:sqflite/sqflite.dart';

import 'models.dart';

class LegacyEdit {
  const LegacyEdit(this.row);

  final Json row;

  String get id => row['id'] as String;
  String get kind => row['kind'] as String;
  String get recordId => row['recordId'] as String;
  String get method => row['method'] as String;
  String get state => row['state'] as String;
  Uri get route => Uri.parse(row['path'] as String);
  Json get body => object(jsonDecode(row['body'] as String));
  bool get isTaskCreate => kind == 'tasks' && method == 'POST';
  bool get needsReceiptReview => method == 'POST' && !isTaskCreate;

  bool get canReplay {
    final target = route;
    if (target.hasScheme ||
        target.hasAuthority ||
        target.hasFragment ||
        !const {'POST', 'PUT', 'DELETE'}.contains(method)) {
      return false;
    }
    if (kind == 'settings') {
      return method == 'PUT' &&
          target.path == '/api/settings' &&
          !target.hasQuery;
    }
    if (!const {'tasks', 'calendar', 'workspaces'}.contains(kind) ||
        !_uuid.hasMatch(recordId)) {
      return false;
    }
    if (method == 'POST') {
      return target.path == '/api/$kind' && !target.hasQuery;
    }
    return kind != 'workspaces' &&
        target.path == '/api/$kind/$recordId' &&
        target.queryParameters.length == 1 &&
        (int.tryParse(target.queryParameters['baseRevision'] ?? '') ?? -1) >= 0;
  }

  String get title {
    try {
      final value = body;
      return (value['title'] ?? value['name'] ?? recordId).toString();
    } on Exception {
      return recordId;
    } on TypeError {
      return recordId;
    }
  }

  static final _uuid = RegExp(
    r'^[0-9a-fA-F]{8}(-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}$',
  );
}

Future<List<LegacyEdit>> androidLegacyEdits(String account) async {
  if (!Platform.isAndroid) return [];
  final file = path.join(await getDatabasesPath(), 'dayora.db');
  if (!await File(file).exists()) return [];
  return readLegacyEdits(databaseFactory, file, account);
}

Future<List<LegacyEdit>> readLegacyEdits(
  DatabaseFactory factory,
  String file,
  String account,
) async {
  final db = await factory.openDatabase(
    file,
    options: OpenDatabaseOptions(readOnly: true, singleInstance: false),
  );
  try {
    final rows = await db.query(
      'Operation',
      columns: ['id', 'kind', 'recordId', 'method', 'path', 'body', 'state'],
      where: 'owner = ?',
      whereArgs: [account],
      orderBy: 'rowid',
    );
    return rows.map(LegacyEdit.new).toList();
  } finally {
    await db.close();
  }
}
