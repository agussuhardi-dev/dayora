import 'dart:async';

import 'package:material_ui/material_ui.dart';

import 'api.dart';
import 'device_tools.dart';

String dayKey(DateTime date) =>
    '${date.year.toString().padLeft(4, '0')}-${date.month.toString().padLeft(2, '0')}-${date.day.toString().padLeft(2, '0')}';

DateTime localDay(DateTime date, [int offset = 0]) =>
    DateTime(date.year, date.month, date.day + offset);

String requestError(Object? error) => switch (error) {
  ApiError(status: 401) => 'Sesi berakhir. Masuk kembali untuk melanjutkan.',
  ApiError(status: 400) => 'Periksa kembali isian dan pengaturan.',
  ApiError(status: 404) => 'Data sudah tidak tersedia.',
  ApiError(status: 409) => 'Data sudah berubah atau ada sesi aktif. Muat ulang sebelum mencoba kembali.',
  ApiError(status: 429) => 'Terlalu banyak permintaan. Coba lagi sebentar.',
  _ => 'Permintaan belum selesai. Periksa koneksi dan coba lagi.',
};

String durationLabel(int seconds) {
  final duration = Duration(seconds: seconds);
  return '${duration.inHours} j ${duration.inMinutes.remainder(60)} m';
}

class ServerData<T> extends StatefulWidget {
  const ServerData({super.key, required this.load, required this.builder});

  final Future<T> Function() load;
  final Widget Function(BuildContext, T, Future<void> Function()) builder;

  @override
  State<ServerData<T>> createState() => _ServerDataState<T>();
}

class _ServerDataState<T> extends State<ServerData<T>> {
  late Future<T> _future = widget.load();

  Future<void> _reload() async {
    if (!mounted) return;
    setState(() => _future = widget.load());
    try {
      await _future;
    } on Exception {
      // FutureBuilder displays the error with a retry action.
    }
  }

  @override
  Widget build(BuildContext context) => FutureBuilder<T>(
    future: _future,
    builder: (context, snapshot) {
      if (snapshot.connectionState == ConnectionState.waiting) {
        return const Center(child: CircularProgressIndicator());
      }
      if (snapshot.hasError) {
        return Center(
          child: Padding(
            padding: const EdgeInsets.all(24),
            child: Column(
              mainAxisSize: MainAxisSize.min,
              children: [
                Text(requestError(snapshot.error), textAlign: TextAlign.center),
                TextButton(onPressed: _reload, child: const Text('Muat ulang')),
              ],
            ),
          ),
        );
      }
      return widget.builder(context, snapshot.requireData, _reload);
    },
  );
}

Future<bool> confirmAction(
  BuildContext context,
  String title,
  String action,
) async =>
    await showDialog<bool>(
      context: context,
      builder: (dialog) => AlertDialog(
        title: Text(title),
        actions: [
          TextButton(
            onPressed: () => Navigator.pop(dialog),
            child: const Text('Batal'),
          ),
          FilledButton(
            onPressed: () => Navigator.pop(dialog, true),
            child: Text(action),
          ),
        ],
      ),
    ) ??
    false;

Future<DateTime?> pickLocalTime(BuildContext context, DateTime value) async {
  final date = await showDatePicker(
    context: context,
    initialDate: value,
    firstDate: DateTime(1900),
    lastDate: DateTime(2200, 12, 31),
  );
  if (date == null || !context.mounted) return null;
  final time = await showTimePicker(
    context: context,
    initialTime: TimeOfDay.fromDateTime(value),
  );
  return time == null
      ? null
      : DateTime(date.year, date.month, date.day, time.hour, time.minute);
}

String timeLabel(BuildContext context, DateTime value) {
  final local = value.toLocal();
  final dates = MaterialLocalizations.of(context);
  return '${dates.formatCompactDate(local)} · ${dates.formatTimeOfDay(TimeOfDay.fromDateTime(local))}';
}

class ServerForm extends StatefulWidget {
  const ServerForm({
    super.key,
    required this.title,
    required this.fields,
    required this.save,
    this.delete,
    this.saveLabel = 'Simpan',
  });

  final String title;
  final List<Widget> fields;
  final Future<void> Function() save;
  final Future<void> Function()? delete;
  final String saveLabel;

  @override
  State<ServerForm> createState() => _ServerFormState();
}

class _ServerFormState extends State<ServerForm> {
  final _form = GlobalKey<FormState>();
  bool _saving = false;
  String? _error;

  Future<void> _write(Future<void> Function() action) async {
    if (_saving) return;
    setState(() {
      _saving = true;
      _error = null;
    });
    try {
      await action();
      if (mounted) {
        unawaited(playEffect(DayoraSound.confirm));
        Navigator.pop(context, true);
      }
    } on FormatException catch (error) {
      if (mounted) setState(() => _error = error.message);
    } on Exception catch (error) {
      if (mounted) setState(() => _error = requestError(error));
    } finally {
      if (mounted) setState(() => _saving = false);
    }
  }

  @override
  Widget build(BuildContext context) => PopScope(
    canPop: !_saving,
    child: Scaffold(
      appBar: AppBar(title: Text(widget.title)),
      body: SafeArea(
        child: Form(
          key: _form,
          child: ListView(
            padding: const EdgeInsets.all(20),
            children: [
              IgnorePointer(
                ignoring: _saving,
                child: Column(
                  crossAxisAlignment: CrossAxisAlignment.stretch,
                  spacing: 12,
                  children: widget.fields,
                ),
              ),
              const SizedBox(height: 16),
              if (_error case final error?)
                Semantics(
                  liveRegion: true,
                  child: Text(
                    error,
                    style: TextStyle(
                      color: Theme.of(context).colorScheme.error,
                    ),
                  ),
                ),
              FilledButton(
                onPressed: _saving
                    ? null
                    : () {
                        if (_form.currentState!.validate()) _write(widget.save);
                      },
                child: Text(_saving ? 'Memproses…' : widget.saveLabel),
              ),
              if (widget.delete case final delete?)
                TextButton(
                  onPressed: _saving
                      ? null
                      : () async {
                          final confirmed = await confirmAction(
                            context,
                            'Hapus data ini?',
                            'Hapus',
                          );
                          if (confirmed && mounted) _write(delete);
                        },
                  child: const Text('Hapus'),
                ),
            ],
          ),
        ),
      ),
    ),
  );
}
