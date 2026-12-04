import 'dart:async';

import 'api.dart';
import 'legacy_outbox.dart';
import 'local_store.dart';
import 'models.dart';

/// Serializes both Flutter engines around the same account's outbox.
class OutboxSync {
  OutboxSync(this.store);

  final LocalStore store;
  final _legacyRead = <String>{};

  Future<bool> run(
    GoApi api, {
    Future<void> Function()? afterVerified,
    Future<void> Function()? refreshCache,
  }) async {
    final account = api.account;
    final lease = await store.acquireSyncLease(account);
    if (lease == null) return false;

    Future<void> renew() async {
      if (api.closed || !await store.renewSyncLease(account, lease)) {
        throw TimeoutException('The synchronization lease expired.');
      }
    }

    try {
      if (await api.whoAmI() != api.owner) throw const ApiError(401);
      await afterVerified?.call();
      await renew();
      if (!_legacyRead.contains(account)) {
        await store.importLegacy(account, await androidLegacyEdits(account));
        _legacyRead.add(account);
      }
      await _sendLegacy(api, account, renew);
      await _sendTasks(api, account, renew);
      await renew();
      await refreshCache?.call();
      return true;
    } finally {
      await store.releaseSyncLease(account, lease);
    }
  }

  Future<void> _sendLegacy(
    GoApi api,
    String account,
    Future<void> Function() renew,
  ) async {
    final edits = await store.legacy(account);
    for (final edit in edits.where((edit) => edit.state == 'pending')) {
      await renew();
      try {
        if (edit.needsReceiptReview &&
            !await store.markLegacyUncertain(account, edit)) {
          continue;
        }
        await api.replayLegacy(edit);
        await store.markLegacy(account, edit, 'synced');
      } on FormatException {
        await store.markLegacy(account, edit, 'error');
      } on TypeError {
        await store.markLegacy(account, edit, 'error');
      } on ApiError catch (error) {
        if (error.status == 401) {
          await store.markLegacy(account, edit, 'pending');
          rethrow;
        }
        if (error.status == 409 || error.status == 404) {
          await store.markLegacy(account, edit, 'conflict');
        } else if (const {400, 403, 422}.contains(error.status)) {
          await store.markLegacy(account, edit, 'error');
        } else {
          rethrow;
        }
      }
    }
  }

  Future<void> _sendTasks(
    GoApi api,
    String account,
    Future<void> Function() renew,
  ) async {
    final queued = await store.pending(account);
    if (queued.isEmpty) return;
    await renew();
    final device = await store.device(account);
    if (!device.registered) {
      await api.bootstrap(device.id);
      await store.markRegistered(account);
    }
    var attemptedReregister = false;
    for (final edit in queued) {
      await renew();
      try {
        Task saved;
        try {
          saved = await api.push(device.id, edit);
        } on ApiError catch (error) {
          if (error.status != 400 || attemptedReregister) rethrow;
          attemptedReregister = true;
          // A removed sync device also produces HTTP 400.
          await api.bootstrap(device.id);
          saved = await api.push(device.id, edit);
        }
        await store.acknowledge(account, edit, saved);
      } on ApiError catch (error) {
        if (error.status == 409) {
          await store.mark(account, edit, SendState.conflict);
        } else if (const {400, 404, 422}.contains(error.status)) {
          await store.mark(account, edit, SendState.rejected);
        } else {
          rethrow;
        }
      }
    }
  }
}
