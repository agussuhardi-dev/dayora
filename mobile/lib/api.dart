import 'dart:async';
import 'dart:convert';
import 'dart:io';

import 'package:flutter/foundation.dart';
import 'package:flutter_secure_storage/flutter_secure_storage.dart';

import 'device_tools.dart';
import 'models.dart';
import 'legacy_outbox.dart';

class ApiError implements Exception {
  const ApiError(this.status);
  final int status;
}

class GoApi {
  GoApi(this.origin);

  final Uri origin;
  final _client = HttpClient()..connectionTimeout = const Duration(seconds: 8);
  final Map<String, Cookie> _cookies = {};
  String? _csrfHeader;
  String? _csrfToken;
  String? owner;
  bool closed = false;

  String get account => '${origin.origin}|${owner!}';

  static Uri parseOrigin(String text, {bool allowLocalHttp = kDebugMode}) {
    final url = Uri.parse(text.trim());
    final allowedDevelopmentHost =
        url.scheme == 'http' &&
        const {'localhost', '127.0.0.1', '10.0.2.2'}.contains(url.host) &&
        allowLocalHttp;
    if ((url.scheme != 'https' && !allowedDevelopmentHost) ||
        url.host.isEmpty ||
        url.userInfo.isNotEmpty ||
        url.hasQuery ||
        url.hasFragment ||
        (url.path.isNotEmpty && url.path != '/')) {
      throw const FormatException('Use an HTTPS server origin.');
    }
    return Uri.parse(url.origin);
  }

  Future<void> login(
    String username,
    String password, {
    bool register = false,
  }) async {
    await _loadCsrf();
    if (register) {
      await _write(
        '/api/auth/register',
        method: 'POST',
        data: {
          'username': username,
          'password': password,
          'timezone': await deviceTimezone(),
        },
      );
    }
    await _request(
      '/api/auth/login',
      method: 'POST',
      form: {'username': username, 'password': password},
    );
    await _loadCsrf();
    owner = await whoAmI();
  }

  Future<String> whoAmI() async =>
      object(await _request('/api/auth/me'))['id'] as String;

  Future<void> logout() async {
    await _loadCsrf();
    await _request('/api/auth/logout', method: 'POST', data: {});
  }

  Future<List<Workspace>> workspaces() async =>
      objects(await _request('/api/workspaces'))
          .map(Workspace.fromJson)
          .toList();

  Future<Json> record(String path, {Map<String, String>? query}) async =>
      object(await _request(path, query: query));

  Future<List<Json>> records(String path, {Map<String, String>? query}) async =>
      objects(await _request(path, query: query));

  Future<Object?> mutate(
    String method,
    String path, {
    Map<String, String>? query,
    Json? data,
  }) => _write(path, method: method, query: query, data: data);

  Future<void> saveRecord(String path, Json data, [Json? existing]) async {
    await mutate(
      existing == null ? 'POST' : 'PUT',
      existing == null ? path : '$path/${existing['id']}',
      query: existing == null
          ? null
          : {'baseRevision': '${existing['revision']}'},
      data: data,
    );
  }

  Future<void> deleteRecord(String path, Json existing) async {
    await mutate(
      'DELETE',
      '$path/${existing['id']}',
      query: {'baseRevision': '${existing['revision']}'},
    );
  }

  Future<void> replayLegacy(LegacyEdit edit) async {
    if (!edit.canReplay) {
      throw const FormatException('Unrecognized legacy operation.');
    }
    await _write(
      edit.route.path,
      method: edit.method,
      query: edit.route.hasQuery ? edit.route.queryParameters : null,
      data: edit.body,
      idempotencyKey: edit.isTaskCreate ? edit.recordId : null,
    );
  }

  Future<List<WorkspaceRecord>> workspaceRecords(
    WorkspaceCollection collection,
    String workspace, {
    String search = '',
  }) async => objects(
    await _request(
      _collectionPath(collection, workspace),
      query: collection == WorkspaceCollection.notes
          ? {'workspaceId': workspace, if (search.isNotEmpty) 'q': search}
          : null,
    ),
  ).map(WorkspaceRecord.new).toList();

  Future<void> saveWorkspaceRecord(
    WorkspaceCollection collection,
    String workspace,
    Json data, {
    WorkspaceRecord? existing,
  }) => _write(
    _collectionPath(collection, workspace, existing),
    method: existing == null ? 'POST' : 'PUT',
    query: existing == null ? null : {'baseRevision': '${existing.revision}'},
    data: {
      ...data,
      if (collection == WorkspaceCollection.notes) 'workspaceId': workspace,
    },
  );

  Future<void> deleteWorkspaceRecord(
    WorkspaceCollection collection,
    String workspace,
    WorkspaceRecord record,
  ) => _write(
    _collectionPath(collection, workspace, record),
    method: 'DELETE',
    query: {'baseRevision': '${record.revision}'},
  );

  String _collectionPath(
    WorkspaceCollection collection,
    String workspace, [
    WorkspaceRecord? record,
  ]) {
    final base = switch (collection) {
      WorkspaceCollection.notes => '/api/notes',
      WorkspaceCollection.projects => '/api/workspaces/$workspace/projects',
    };
    return record == null ? base : '$base/${record.id}';
  }

  Future<List<Task>> tasks(String workspace) async {
    final result = <Task>[];
    final seen = <String>{};
    for (int page = 0; ; page++) {
      final response = object(
        await _request(
          '/api/tasks',
          query: {'workspaceId': workspace, 'size': '100', 'page': '$page'},
        ),
      );
      for (final value in objects(response['content'])) {
        final task = Task(value);
        if (seen.add(task.id)) result.add(task);
      }
      if (response['last'] == true) return result;
      if (page >= 999 || (response['content'] as List).isEmpty) {
        throw const FormatException('Invalid task pagination.');
      }
    }
  }

  Future<void> bootstrap(String id) async {
    await _request(
      '/api/sync/bootstrap',
      query: {'deviceId': id},
      readBody: false,
    );
  }

  Future<Task> push(String device, TaskChange change) async {
    final response = await _write(
      '/api/sync/push',
      method: 'POST',
      data: {
        'deviceId': device,
        'operations': [change.toWire()],
      },
    );
    final result = objects(object(response)['results']).single;
    final task = Task(object(result['payload']));
    if (result['operationId'] != change.operationId ||
        result['entityType'] != 'TASK' ||
        result['deleted'] != false ||
        task.id != change.task.id ||
        task.workspaceId != change.task.workspaceId) {
      throw const FormatException('Invalid task receipt.');
    }
    return task;
  }

  Future<Object?> _write(
    String endpoint, {
    required String method,
    Map<String, String>? query,
    Json? data,
    String? idempotencyKey,
  }) async {
    if (_csrfToken == null) await _loadCsrf();
    try {
      return await _request(
        endpoint,
        method: method,
        query: query,
        data: data,
        idempotencyKey: idempotencyKey,
      );
    } on ApiError catch (error) {
      if (error.status != 403) rethrow;
      await _loadCsrf();
      return _request(
        endpoint,
        method: method,
        query: query,
        data: data,
        idempotencyKey: idempotencyKey,
      );
    }
  }

  Future<void> _loadCsrf() async {
    final csrf = object(await _request('/api/auth/csrf'));
    _csrfHeader = csrf['headerName'] as String;
    _csrfToken = csrf['token'] as String;
  }

  Future<Object?> _request(
    String endpoint, {
    String method = 'GET',
    Map<String, String>? query,
    Json? data,
    Map<String, String>? form,
    String? idempotencyKey,
    bool readBody = true,
  }) async {
    final url = origin.replace(path: endpoint, queryParameters: query);
    final request = await _client
        .openUrl(method, url)
        .timeout(const Duration(seconds: 10));
    request.followRedirects = false;
    request.headers.set(HttpHeaders.acceptHeader, 'application/json');
    if (idempotencyKey != null) {
      request.headers.set('Idempotency-Key', idempotencyKey);
    }
    _cookies.removeWhere((_, cookie) => !_valid(cookie, url));
    request.cookies.addAll(_cookies.values);
    if (method != 'GET' && _csrfHeader != null && _csrfToken != null) {
      request.headers.set(_csrfHeader!, _csrfToken!);
    }
    if (form != null) {
      request.headers.contentType = ContentType(
        'application',
        'x-www-form-urlencoded',
      );
      request.write(Uri(queryParameters: form).query);
    } else if (data != null) {
      request.headers.contentType = ContentType.json;
      request.write(jsonEncode(data));
    }
    final response = await request.close().timeout(const Duration(seconds: 15));
    for (final cookie in response.cookies) {
      if (cookie.maxAge case final age? when age > 0) {
        cookie.expires = DateTime.now().add(Duration(seconds: age));
      }
      if (_valid(cookie, url)) {
        _cookies[cookie.name] = cookie;
      } else {
        _cookies.remove(cookie.name);
      }
    }
    final success = response.statusCode >= 200 && response.statusCode < 300;
    if (!success || !readBody) {
      await response.drain<void>().timeout(const Duration(seconds: 15));
      if (!success) throw ApiError(response.statusCode);
      return null;
    }
    final body = await response
        .transform(utf8.decoder)
        .join()
        .timeout(const Duration(seconds: 15));
    return body.isEmpty ? null : jsonDecode(body);
  }

  static bool _valid(Cookie cookie, Uri url) =>
      (cookie.domain == null || cookie.domain == url.host) &&
      (cookie.path == null || cookie.path == '/') &&
      (!cookie.secure || url.scheme == 'https') &&
      (cookie.maxAge == null || cookie.maxAge! > 0) &&
      (cookie.expires == null || cookie.expires!.isAfter(DateTime.now()));

  bool get hasLoginCookie {
    final cookie = _cookies['SESSION'];
    return cookie != null && _valid(cookie, origin);
  }

  Json toJson() => {
    'origin': origin.origin,
    'owner': owner,
    'cookies': _cookies.values.map((cookie) => cookie.toString()).toList(),
  };

  static GoApi fromJson(Json json) {
    final api = GoApi(parseOrigin(json['origin'] as String));
    api.owner = json['owner'] as String;
    for (final value in json['cookies'] as List) {
      final cookie = Cookie.fromSetCookieValue(value as String);
      if (_valid(cookie, api.origin)) api._cookies[cookie.name] = cookie;
    }
    return api;
  }

  void close() {
    closed = true;
    _client.close(force: true);
  }
}

class SessionVault {
  const SessionVault();

  static const _key = 'dayora.mobile.session.v1';
  static const _store = FlutterSecureStorage(
    iOptions: IOSOptions(
      accessibility: KeychainAccessibility.first_unlock_this_device,
    ),
  );

  Future<GoApi?> load() async {
    final raw = await _store.read(key: _key);
    if (raw == null) return null;
    final api = GoApi.fromJson(object(jsonDecode(raw)));
    if (api.hasLoginCookie) return api;
    api.close();
    return null;
  }

  Future<void> write(GoApi api) =>
      _store.write(key: _key, value: jsonEncode(api.toJson()));

  Future<void> clear() => _store.delete(key: _key);
}
