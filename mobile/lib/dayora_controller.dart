import 'dart:async';
import 'dart:io';

import 'package:flutter/foundation.dart';
import 'package:uuid/uuid.dart';

import 'activity_tracker.dart';
import 'api.dart';
import 'background_sync.dart';
import 'device_app_lock.dart';
import 'device_tools.dart';
import 'legacy_outbox.dart';
import 'local_store.dart';
import 'models.dart';
import 'outbox_sync.dart';
import 'push_client.dart';
import 'timer_notices.dart';
import 'wear_relay.dart';

class DayoraController extends ChangeNotifier {
  DayoraController(this.store);

  final LocalStore store;
  final push = PushClient();
  final wear = WearRelay();
  late final appLock = DeviceAppLock(store);
  late final activity = ActivityTracker(store);
  static const _vault = SessionVault();
  GoApi? _api;
  bool busy = false;
  bool initialized = false;
  bool offline = false;
  String? notice;
  List<Workspace> workspaces = [];
  Workspace? workspace;
  List<TaskItem> tasks = [];
  List<LegacyEdit> legacyEdits = [];
  late final _outbox = OutboxSync(store);
  String appearanceTheme = 'system';
  int appearanceAccent = 0xff5949a6;
  String? _appearanceAccount;

  bool get signedIn => _api?.owner != null;

  GoApi get workspaceApi => _api ?? (throw const ApiError(401));

  Future<void> initialize() async {
    try {
      _api = await _vault.load();
      await appLock.restore(_api?.account);
      await _loadCached();
    } on Exception {
      notice = 'Sesi lokal tidak dapat dibuka. Silakan masuk kembali.';
      _api?.close();
      _api = null;
    }
    initialized = true;
    notifyListeners();
    if (signedIn) unawaited(refresh());
  }

  Future<void> login(
    String origin,
    String username,
    String password, {
    bool register = false,
  }) {
    return _run(() async {
      final candidate = GoApi(GoApi.parseOrigin(origin));
      try {
        await candidate.login(username, password, register: register);
        await _vault.write(candidate);
      } on Object {
        candidate.close();
        rethrow;
      }
      _api?.close();
      _api = candidate;
      await appLock.restore(candidate.account);
      await _loadCached();
      await _sync();
    });
  }

  Future<void> logout() {
    return _run(() async {
      final api = _api;
      if (api == null) return;
      try {
        await api.logout();
      } on Exception {
        // The local sign-out works even when the server cannot be reached.
      }
      await _forgetSession();
    });
  }

  Future<void> select(Workspace value) {
    return _run(() async {
      workspace = value;
      await _readTasks();
      notifyListeners();
      await _sync();
    });
  }

  Future<void> createWorkspace(String name) async {
    final api = workspaceApi;
    final created = object(
      await api.mutate('POST', '/api/workspaces', data: {'name': name.trim()}),
    );
    if (_api != api) throw const ApiError(401);
    final value = Workspace.fromJson(created);
    workspaces = [...workspaces, value];
    await select(value);
  }

  void applyAppearance(Json values) {
    final theme = values['theme'] as String? ?? 'system';
    final accent = int.tryParse(
      (values['accent'] as String? ?? '').replaceFirst('#', ''),
      radix: 16,
    );
    final color = accent == null ? 0xff5949a6 : (0xff000000 | accent);
    if (appearanceTheme == theme && appearanceAccent == color) return;
    appearanceTheme = theme;
    appearanceAccent = color;
    notifyListeners();
  }

  Future<void> _loadAppearance(GoApi api) async {
    if (_appearanceAccount == api.account) return;
    try {
      final result = await api.record('/api/settings');
      final appearance = object(result['settings'])['appearance'];
      if (_api == api && appearance is Map) {
        _appearanceAccount = api.account;
        applyAppearance(object(appearance));
      }
    } on Exception {
      // Theme preferences can be retried independently of synchronization.
    }
  }

  Future<void> refresh() {
    if (!signedIn) return Future.value();
    return _run(_sync);
  }

  Future<void> saveTask(
    String title, {
    String? dueDate,
    String? notes,
    String? priority,
    Task? existing,
  }) {
    return _run(() async {
      final api = _api!;
      final scope = workspace!;
      final cleanTitle = title.trim();
      if (cleanTitle.isEmpty || cleanTitle.length > 240) {
        throw const FormatException('Invalid task title.');
      }
      final task = Task({
        if (existing != null)
          ...existing.data
        else ...{
          'id': const Uuid().v4(),
          'workspaceId': scope.id,
          'revision': 0,
          'status': 'TODO',
          'priority': 'NONE',
        },
        'title': cleanTitle,
        'dueDate': dueDate,
        'notes': ?notes,
        'priority': ?priority,
      });
      await _queue(api.account, task, confirm: true);
    });
  }

  Future<void> toggle(Task item) {
    return _run(
      () => _queue(_api!.account, item.toggled(), confirm: !item.done),
    );
  }

  Future<void> _queue(
    String account,
    Task task, {
    required bool confirm,
  }) async {
    await store.enqueue(account, task);
    if (confirm) unawaited(playEffect(DayoraSound.confirm));
    unawaited(BackgroundSync.schedule());
    await _readTasks();
    notifyListeners();
    await _sync();
  }

  Future<void> discard(TaskChange change) {
    return _run(() async {
      await store.discard(_api!.account, change);
      await _readTasks();
    });
  }

  Future<void> dismissLegacy(LegacyEdit change) => _run(() async {
    final account = workspaceApi.account;
    if (change.state == 'pending') return;
    await store.markLegacy(account, change, 'discarded');
    legacyEdits = await store.legacy(account);
  });

  Future<void> _loadCached() async {
    final api = _api;
    if (api == null) return;
    workspaces = await store.workspaces(api.account);
    legacyEdits = await store.legacy(api.account);
    workspace = workspaces.firstOrNull;
    await _readTasks();
  }

  Future<void> _readTasks() async {
    final scope = workspace;
    final api = _api;
    tasks = scope == null || api == null
        ? []
        : await store.tasks(api.account, scope.id);
  }

  Future<void> _sync() async {
    final api = _api;
    if (api == null) return;
    final account = api.account;
    try {
      final sent = await _outbox.run(
        api,
        afterVerified: () async {
          wear.attach(api, refresh);
          unawaited(TimerNotices.refresh(api));
          if (ActivityTracker.supported) {
            unawaited(refreshActivity(api).onError<Exception>((_, _) {}));
          }
          unawaited(push.connect(api, refresh).onError<Exception>((_, _) {}));
          unawaited(_loadAppearance(api));
        },
        refreshCache: () async {
          final selectedId = workspace?.id;
          final updated = await api.workspaces();
          await store.saveWorkspaces(account, updated);
          workspaces = updated;
          workspace =
              updated.where((entry) => entry.id == selectedId).firstOrNull ??
              updated.firstOrNull;
          if (workspace case final scope?) {
            await store.saveTasks(account, scope.id, await api.tasks(scope.id));
          }
        },
      );
      if (sent) offline = false;
    } finally {
      legacyEdits = await store.legacy(account);
      if (await store.hasPending(account)) unawaited(BackgroundSync.schedule());
    }
  }

  Future<void> refreshActivity(GoApi api) async {
    if (!ActivityTracker.supported || api.closed) return;
    final settings = await store.readActivitySettings(api.account);
    if (api.closed) return;
    await BackgroundSync.configureActivity(ActivityTracker.enabled(settings));
    if (ActivityTracker.enabled(settings)) {
      await activity.capture(api, foreground: true);
    }
  }

  Future<void> _run(Future<void> Function() action) async {
    if (busy) return;
    busy = true;
    notice = null;
    notifyListeners();
    try {
      await action();
    } on ApiError catch (error) {
      if (error.status == 401 && signedIn) {
        await _forgetSession();
        notice = 'Sesi berakhir. Masuk untuk melanjutkan sinkronisasi.';
      } else {
        notice = switch (error.status) {
          401 => 'Nama pengguna atau kata sandi tidak cocok.',
          409 => 'Data berbenturan dengan data yang sudah ada.',
          429 => 'Terlalu banyak percobaan. Coba lagi sebentar.',
          _ => 'Server belum bisa memproses permintaan.',
        };
      }
    } on SocketException {
      _connectionFailed();
    } on TimeoutException {
      _connectionFailed();
    } on HttpException {
      _connectionFailed();
    } on FormatException {
      notice = 'Periksa data atau alamat server Dayora.';
    } on Exception {
      notice = 'Operasi belum selesai. Coba lagi.';
    } finally {
      try {
        if (signedIn) await _readTasks();
      } on Exception {
        notice = 'Data lokal belum dapat dibaca.';
      }
      busy = false;
      notifyListeners();
    }
  }

  void _connectionFailed() {
    offline = true;
    notice = signedIn
        ? 'Koneksi terputus. Perubahan lokal tetap tersimpan.'
        : 'Tidak dapat terhubung ke server Dayora.';
  }

  Future<void> _forgetSession() async {
    wear.detach();
    push.detach();
    _api?.close();
    _api = null;
    await _vault.clear();
    await appLock.restore(null);
    await clearFocusBlock();
    await clearScreenTimeLimit();
    await TimerNotices.clear();
    await ActivityTracker.clearPolicy();
    await BackgroundSync.configureActivity(false);
    workspace = null;
    workspaces = [];
    tasks = [];
    legacyEdits = [];
    appearanceTheme = 'system';
    appearanceAccent = 0xff5949a6;
    _appearanceAccount = null;
    offline = false;
  }

  @override
  void dispose() {
    wear.detach();
    push.dispose();
    _api?.close();
    _api = null;
    appLock.dispose();
    super.dispose();
  }
}
