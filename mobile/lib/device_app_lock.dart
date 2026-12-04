import 'package:flutter/foundation.dart';
import 'package:local_auth/local_auth.dart';

import 'local_store.dart';

/// The OS verifies the person using the screen. The sync worker keeps its own
/// access to the device-bound session without requesting an interactive prompt.
class DeviceAppLock extends ChangeNotifier {
  DeviceAppLock(this.store, {Future<bool> Function()? authenticate})
    : _authenticate = authenticate ?? _authenticateDevice;

  final LocalStore store;
  final Future<bool> Function() _authenticate;
  String? _account;
  int _generation = 0;
  bool _disposed = false;
  bool enabled = false;
  bool locked = false;
  bool busy = false;
  String? message;

  static Future<bool> _authenticateDevice() =>
      LocalAuthentication().authenticate(
        localizedReason: 'Verifikasi identitas untuk membuka Dayora',
        persistAcrossBackgrounding: false,
      );

  Future<void> restore(String? account) async {
    final generation = ++_generation;
    _account = account;
    message = null;
    final saved = account != null && await store.appLockEnabled(account);
    if (_disposed || generation != _generation) return;
    enabled = saved;
    locked = enabled;
    notifyListeners();
  }

  void lock() {
    if (!enabled || locked || busy) return;
    locked = true;
    notifyListeners();
  }

  Future<void> unlock() => _verify(() async => locked = false);

  Future<void> configure(bool value) async {
    final account = _account;
    if (account == null || value == enabled) return;
    await _verify(() async {
      if (_account != account) return;
      await store.setAppLock(account, value);
      if (_disposed || _account != account) return;
      enabled = value;
      locked = false;
    });
  }

  Future<void> _verify(Future<void> Function() apply) async {
    if (busy || _account == null) return;
    final generation = _generation;
    busy = true;
    message = null;
    notifyListeners();
    try {
      final accepted = await _authenticate();
      if (_disposed || generation != _generation) return;
      if (accepted) {
        await apply();
      } else {
        message = 'Verifikasi dibatalkan atau belum berhasil.';
      }
    } on LocalAuthException {
      if (generation == _generation) {
        message = 'Verifikasi perangkat tidak tersedia. Periksa pengaturan biometrik atau kode perangkat.';
      }
    } on Exception {
      if (generation == _generation) {
        message = 'Pengaturan kunci aplikasi belum berhasil disimpan.';
      }
    } finally {
      busy = false;
      if (!_disposed) notifyListeners();
    }
  }

  @override
  void dispose() {
    _disposed = true;
    super.dispose();
  }
}
