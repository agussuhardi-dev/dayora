import 'dart:async';
import 'dart:convert';
import 'dart:io';

import 'package:flutter/services.dart';
import 'package:material_ui/material_ui.dart';

import 'api.dart';
import 'device_tools.dart';
import 'feature_support.dart';
import 'models.dart';

class WearRelay {
  static const _channel = MethodChannel('dayora/wear');
  GoApi? _api;
  Future<void> Function()? _refresh;
  final _pairing = <String, Json>{};

  void attach(GoApi api, Future<void> Function() refresh) {
    if (!Platform.isAndroid || _api == api) return;
    _api = api;
    _refresh = refresh;
    _pairing.clear();
    _channel.setMethodCallHandler(_receive);
    unawaited(_setReady(true));
  }

  void detach() {
    if (!Platform.isAndroid || _api == null) return;
    _api = null;
    _refresh = null;
    _pairing.clear();
    _channel.setMethodCallHandler(null);
    unawaited(_setReady(false));
  }

  Future<void> _setReady(bool ready) async {
    try {
      await _channel.invokeMethod(ready ? 'ready' : 'notReady');
    } on PlatformException {
      // The Bluetooth relay reconnects independently of the mobile session.
    } on MissingPluginException {
      // The channel is only installed on Android.
    }
  }

  Future<List<Json>> nodes() async =>
      objects(await _channel.invokeListMethod<Object?>('nodes') ?? []);

  Future<void> pair(String node) async {
    final api = _api;
    if (api == null) throw const ApiError(401);
    final pairing = object(
      await api.mutate('POST', '/api/wear/pairing', data: {'deviceId': node}),
    );
    if (_api != api) return;
    final payload = {...pairing, 'account': api.account};
    _pairing[node] = payload;
    await _send(node, '/dayora/pair', payload);
  }

  Future<void> revoke(String node) async {
    final api = _api;
    if (api == null) throw const ApiError(401);
    await api.mutate(
      'DELETE',
      '/api/wear/devices/${Uri.encodeComponent(node)}',
    );
    try {
      await _send(node, '/dayora/revoked', {});
    } on PlatformException {
      // The server revoked the pairing even if the watch is disconnected.
    }
  }

  Future<void> _receive(MethodCall call) async {
    final api = _api;
    if (call.method != 'message' || api == null) return;
    final args = object(call.arguments);
    final node = args['node'] as String;
    final path = args['path'] as String;
    final account = api.account;
    try {
      if (path == '/dayora/hello') {
        final pending = _pairing[node];
        if (pending != null &&
            DateTime.parse(pending['expiresAt'] as String)
                .isAfter(DateTime.now())) {
          await _send(node, '/dayora/pair', pending);
        }
        return;
      }
      final body = object(jsonDecode(args['body'] as String));
      if (body['account'] != account) return;
      if (path == '/dayora/pair/claim') {
        await api.mutate(
          'POST',
          '/api/wear/pairing/consume',
          data: {'deviceId': node, 'token': body['token']},
        );
        if (_api != api) return;
        _pairing.remove(node);
        await _send(node, '/dayora/paired', {'account': account});
      } else {
        final paired = await api.records('/api/wear/devices');
        if (_api != api) return;
        if (!paired.any((device) => device['deviceId'] == node)) {
          await _send(node, '/dayora/revoked', {});
          return;
        }
        if (path == '/dayora/focus') {
          try {
            final session = await api.mutate(
              'POST',
              '/api/wear/commands',
              data: {...body, 'deviceId': node},
            );
            if (_api != api) return;
            await _send(node, '/dayora/ack', {
              'account': account,
              'operationId': body['operationId'],
              'session': session,
            });
          } on ApiError catch (error) {
            if (_api == api) {
              await _send(node, '/dayora/error', {
                'account': account,
                'operationId': body['operationId'],
                'status': error.status,
                'message': requestError(error),
              });
            }
            return;
          }
        }
      }
      final timezone = await deviceTimezone();
      final state = await api.record(
        '/api/wear/state',
        query: {'timezone': timezone},
      );
      final settings = object((await api.record('/api/settings'))['settings']);
      final serverTime = await api.record('/api/focus/time');
      if (_api != api) return;
      await _send(node, '/dayora/state', {
        ...state,
        'account': account,
        'serverNow': serverTime['epochMillis'],
        'pomodoro': settings['pomodoro'] ?? {},
      });
      if (path == '/dayora/focus') await _refresh?.call();
    } on Exception {
      // The watch retains its operation ID and retries on the next connection.
    } on TypeError {
      // Ignore malformed Data Layer messages.
    }
  }

  Future<void> _send(String node, String path, Json data) =>
      _channel.invokeMethod('send', {
        'node': node,
        'path': path,
        'body': jsonEncode(data),
      });
}

@pragma('vm:entry-point')
Future<void> wearBackgroundMain() async {
  WidgetsFlutterBinding.ensureInitialized();
  final relay = WearRelay();
  try {
    final api = await const SessionVault().load();
    if (api != null) {
      if (await api.whoAmI() == api.owner) {
        relay.attach(api, () => syncFocusBlock(api));
        return;
      }
      api.close();
    }
  } on Exception {
    // A disconnected phone leaves the command queued on the watch.
  }
  await relay._setReady(true);
}

class WearScreen extends StatefulWidget {
  const WearScreen({super.key, required this.api, required this.relay});
  final GoApi api;
  final WearRelay relay;

  @override
  State<WearScreen> createState() => _WearScreenState();
}

class _WearScreenState extends State<WearScreen> {
  bool _busy = false;

  Future<void> _action(
    Future<void> Function() action,
    Future<void> Function() reload,
  ) async {
    if (_busy) return;
    setState(() => _busy = true);
    try {
      await action();
      await reload();
    } on Exception catch (error) {
      if (mounted) {
        ScaffoldMessenger.of(context)
            .showSnackBar(SnackBar(content: Text(requestError(error))));
      }
    } finally {
      if (mounted) setState(() => _busy = false);
    }
  }

  @override
  Widget build(BuildContext context) => Scaffold(
    appBar: AppBar(title: const Text('Wear OS')),
    body: ServerData<({List<Json> nearby, List<Json> devices})>(
      load: () async {
        final devices = await widget.api.records('/api/wear/devices');
        try {
          return (nearby: await widget.relay.nodes(), devices: devices);
        } on PlatformException {
          return (nearby: <Json>[], devices: devices);
        }
      },
      builder: (context, data, reload) => RefreshIndicator(
        onRefresh: reload,
        child: ListView(
          padding: const EdgeInsets.all(16),
          physics: const AlwaysScrollableScrollPhysics(),
          children: [
            if (data.nearby.isEmpty && data.devices.isEmpty)
              const ListTile(title: Text('Belum ada jam yang terhubung.')),
            for (final node in data.nearby.where(
              (node) => !data.devices.any(
                (device) => device['deviceId'] == node['id'],
              ),
            ))
              ListTile(
                leading: const Icon(Icons.watch),
                title: Text(node['name'] as String),
                trailing: TextButton(
                  onPressed: _busy
                      ? null
                      : () => _action(
                          () => widget.relay.pair(node['id'] as String),
                          reload,
                        ),
                  child: const Text('Pasangkan'),
                ),
              ),
            for (final device in data.devices)
              ListTile(
                leading: const Icon(Icons.watch),
                title: Text(
                  data.nearby
                              .where((row) => row['id'] == device['deviceId'])
                              .firstOrNull?['name']
                          as String? ??
                      'Jam terpasang',
                ),
                trailing: TextButton(
                  onPressed: _busy
                      ? null
                      : () async {
                          if (await confirmAction(
                                context,
                                'Lepas pasangan jam ini?',
                                'Lepas',
                              ) &&
                              mounted) {
                            await _action(
                              () => widget.relay.revoke(
                                device['deviceId'] as String,
                              ),
                              reload,
                            );
                          }
                        },
                  child: const Text('Lepas'),
                ),
              ),
          ],
        ),
      ),
    ),
  );
}
