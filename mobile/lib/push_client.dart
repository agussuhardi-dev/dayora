import 'dart:async';
import 'dart:io';

import 'package:firebase_core/firebase_core.dart';
import 'package:firebase_messaging/firebase_messaging.dart';

import 'api.dart';

class PushClient {
  static const _appId = String.fromEnvironment('DAYORA_FIREBASE_APP_ID');
  static const _apiKey = String.fromEnvironment('DAYORA_FIREBASE_API_KEY');
  static const _project = String.fromEnvironment('DAYORA_FIREBASE_PROJECT_ID');
  static const _sender = String.fromEnvironment('DAYORA_FIREBASE_SENDER_ID');
  static const _bundle = String.fromEnvironment(
    'DAYORA_FIREBASE_IOS_BUNDLE_ID',
    defaultValue: 'dev.agussuhardi.dayora',
  );

  bool get configured =>
      (Platform.isAndroid || Platform.isIOS) &&
      [_appId, _apiKey, _project, _sender].every((value) => value.isNotEmpty);

  FirebaseMessaging? _messaging;
  GoApi? _api;
  String? _registeredToken;
  String? _platform;
  bool _refreshing = false;
  StreamSubscription<RemoteMessage>? _messages;
  StreamSubscription<RemoteMessage>? _opened;
  StreamSubscription<String>? _tokenUpdates;

  Future<void> connect(
    GoApi api,
    Future<void> Function() refresh, {
    bool requestPermission = false,
  }) async {
    if (!configured || _refreshing) return;
    _refreshing = true;
    if (_api != api) _registeredToken = null;
    _api = api;
    try {
      if (_messaging == null) {
        await Firebase.initializeApp(
          options: const FirebaseOptions(
            appId: _appId,
            apiKey: _apiKey,
            projectId: _project,
            messagingSenderId: _sender,
            iosBundleId: _bundle,
          ),
        );
        _messaging = FirebaseMessaging.instance;
        _platform = Platform.isIOS ? 'IOS' : 'ANDROID_FLUTTER';
        _messages = FirebaseMessaging.onMessage.listen(
          (_) => unawaited(refresh()),
        );
        _opened = FirebaseMessaging.onMessageOpenedApp.listen(
          (_) => unawaited(refresh()),
        );
        // Go registers FCM tokens for compatibility with existing devices.
        // ignore: deprecated_member_use
        _tokenUpdates = _messaging!.onTokenRefresh.listen(
          (_) => unawaited(_refreshToken()),
        );
      }
      final messaging = _messaging!;
      final permissions = requestPermission
          ? await messaging.requestPermission()
          : await messaging.getNotificationSettings();
      if (permissions.authorizationStatus != AuthorizationStatus.authorized &&
          permissions.authorizationStatus != AuthorizationStatus.provisional) {
        if (requestPermission) {
          throw const PushError('Izin pemberitahuan belum diberikan.');
        }
        return;
      }
      if (Platform.isIOS && await messaging.getAPNSToken() == null) {
        if (requestPermission) {
          throw const PushError(
            'APNs belum siap. Coba lagi setelah perangkat terhubung.',
          );
        }
        return;
      }
      await _refreshToken(reportError: true);
    } finally {
      _refreshing = false;
    }
  }

  Future<void> _refreshToken({bool reportError = false}) async {
    final api = _api;
    if (api == null || _messaging == null) return;
    try {
      final permission = await _messaging!.getNotificationSettings();
      if (permission.authorizationStatus != AuthorizationStatus.authorized &&
          permission.authorizationStatus != AuthorizationStatus.provisional) {
        return;
      }
      // Token registration stays compatible with the Go push API.
      // ignore: deprecated_member_use
      final token = await _messaging!.getToken();
      if (token == null || token == _registeredToken || _api != api) return;
      await api.mutate(
        'PUT',
        '/api/push/token',
        data: {'token': token, 'platform': _platform},
      );
      if (_api == api) _registeredToken = token;
    } on Exception {
      if (reportError) rethrow;
      // An active session retries registration on resume or refresh.
    }
  }

  void detach() {
    _api = null;
    _registeredToken = null;
  }

  void dispose() {
    detach();
    unawaited(_messages?.cancel());
    unawaited(_opened?.cancel());
    unawaited(_tokenUpdates?.cancel());
  }
}

class PushError implements Exception {
  const PushError(this.message);
  final String message;
}
