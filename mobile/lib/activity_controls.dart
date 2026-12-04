import 'dart:io';

import 'package:material_ui/material_ui.dart';

import 'activity_tracker.dart';
import 'api.dart';
import 'dayora_controller.dart';
import 'device_tools.dart';
import 'feature_support.dart';
import 'models.dart';

class ActivityControlsScreen extends StatefulWidget {
  const ActivityControlsScreen({super.key, required this.controller});
  final DayoraController controller;

  @override
  State<ActivityControlsScreen> createState() => _ActivityControlsScreenState();
}

class _ActivityControlsScreenState extends State<ActivityControlsScreen> {
  bool _busy = false;

  Future<void> _configure(
    String key,
    bool value,
    Future<void> Function() reload,
  ) async {
    if (_busy) return;
    final controller = widget.controller;
    final api = controller.workspaceApi;
    setState(() => _busy = true);
    try {
      await controller.activity.configure(api, key, value);
      await reload();
      await controller.refreshActivity(api);
    } on Exception catch (error) {
      if (mounted) {
        ScaffoldMessenger.of(context).showSnackBar(
          SnackBar(
            content: Text(
              error is FormatException ? error.message : requestError(error),
            ),
          ),
        );
      }
    } finally {
      if (mounted) setState(() => _busy = false);
    }
  }

  @override
  Widget build(BuildContext context) {
    final controller = widget.controller;
    final api = controller.workspaceApi;
    return Scaffold(
      appBar: AppBar(title: const Text('Kontrol aktivitas')),
      body: ServerData<Json>(
        load: () async => ActivityTracker.supported
            ? controller.activity.configuration(api)
            : <String, Object?>{},
        builder: (context, settings, reload) => ListView(
          children: [
            if (Platform.isAndroid) ...[
              ListTile(
                leading: const Icon(Icons.phonelink_setup),
                title: const Text('Akses penggunaan Android'),
                onTap: openUsageSettings,
              ),
              SwitchListTile(
                title: const Text('Sinkronkan aktivitas perangkat'),
                subtitle: const Text(
                  'Kirim durasi dan nama paket aplikasi ke akun Dayora setelah fitur diaktifkan.',
                ),
                value: settings['usage_cursor'] != null,
                onChanged: _busy
                    ? null
                    : (enabled) => _configure('usage_cursor', enabled, reload),
              ),
              SwitchListTile(
                title: const Text('Perkiraan tidur dari layar'),
                subtitle: const Text(
                  'Gunakan periode layar mati di malam hari sebagai perkiraan, jika kebiasaan Tidur aktif.',
                ),
                value: settings['sleep_cursor'] != null,
                onChanged: _busy
                    ? null
                    : (enabled) => _configure('sleep_cursor', enabled, reload),
              ),
              SwitchListTile(
                title: const Text('Terapkan aturan pada perangkat ini'),
                subtitle: const Text(
                  'Aksesibilitas diperlukan untuk memblokir aplikasi. Kuota harian juga memerlukan akses penggunaan.',
                ),
                value: settings['rules_enabled'] == 1,
                onChanged: _busy
                    ? null
                    : (enabled) => _configure('rules_enabled', enabled, reload),
              ),
            ],
            if (Platform.isIOS)
              SwitchListTile(
                title: const Text('Impor tidur dari Apple Health'),
                subtitle: const Text(
                  'Catat waktu mulai dan selesai tidur ke kebiasaan Tidur pada akun Dayora.',
                ),
                value: settings['sleep_cursor'] != null,
                onChanged: _busy
                    ? null
                    : (enabled) => _configure('sleep_cursor', enabled, reload),
              ),
            ListTile(
              leading: const Icon(Icons.block),
              title: const Text('Aturan aplikasi Android'),
              onTap: () => Navigator.of(context).push<void>(
                MaterialPageRoute(
                  builder: (_) => _ActivityRules(
                    api: api,
                    onChanged: () => controller.refreshActivity(api),
                  ),
                ),
              ),
            ),
            ListTile(
              leading: const Icon(Icons.filter_alt_off_outlined),
              title: const Text('Pengecualian laporan'),
              onTap: () => Navigator.of(context).push<void>(
                MaterialPageRoute(
                  builder: (_) => _ActivityExclusions(api: api),
                ),
              ),
            ),
          ],
        ),
      ),
    );
  }
}

class _ActivityRules extends StatefulWidget {
  const _ActivityRules({required this.api, required this.onChanged});
  final GoApi api;
  final Future<void> Function() onChanged;

  @override
  State<_ActivityRules> createState() => _ActivityRulesState();
}

class _ActivityRulesState extends State<_ActivityRules> {
  int _version = 0;

  Future<void> _edit([Json? rule]) async {
    final saved = await Navigator.of(context).push<bool>(
      MaterialPageRoute(
        builder: (_) => _ActivityRuleEditor(api: widget.api, existing: rule),
      ),
    );
    if (!mounted || saved != true) return;
    setState(() => _version++);
    try {
      await widget.onChanged();
    } on Exception {
      // A successful backend update is applied on the next device refresh.
    }
  }

  @override
  Widget build(BuildContext context) => Scaffold(
    appBar: AppBar(title: const Text('Aturan aplikasi Android')),
    floatingActionButton: FloatingActionButton.extended(
      onPressed: _edit,
      icon: const Icon(Icons.add),
      label: const Text('Tambah aturan'),
    ),
    body: ServerData<List<Json>>(
      key: ValueKey(_version),
      load: () => widget.api.records('/api/activity/rules'),
      builder: (context, rows, reload) => RefreshIndicator(
        onRefresh: reload,
        child: ListView(
          physics: const AlwaysScrollableScrollPhysics(),
          padding: const EdgeInsets.fromLTRB(12, 8, 12, 96),
          children: [
            if (rows.isEmpty)
              const ListTile(title: Text('Belum ada aturan aplikasi.')),
            for (final row in rows)
              ListTile(
                leading: Icon(
                  row['enabled'] == true
                      ? Icons.block
                      : Icons.pause_circle_outline,
                ),
                title: Text(row['target'] as String),
                subtitle: Text(_modes[row['mode']] ?? '${row['mode']}'),
                onTap: () => _edit(row),
              ),
          ],
        ),
      ),
    ),
  );
}

const _modes = {
  'BLOCK_NOW': 'Blokir sekarang',
  'FOCUS': 'Saat fokus',
  'DAILY_LIMIT': 'Kuota harian',
  'SESSION_LIMIT': 'Kuota per sesi',
  'SCHEDULE': 'Sesuai jadwal',
};

class _ActivityRuleEditor extends StatefulWidget {
  const _ActivityRuleEditor({required this.api, this.existing});
  final GoApi api;
  final Json? existing;

  @override
  State<_ActivityRuleEditor> createState() => _ActivityRuleEditorState();
}

class _ActivityRuleEditorState extends State<_ActivityRuleEditor> {
  late final _target = TextEditingController(
    text: widget.existing?['target'] as String?,
  );
  late final _minutes = TextEditingController(
    text: (((widget.existing?['limitSeconds'] as int?) ?? 1800) / 60)
        .ceil()
        .toString(),
  );
  late final _schedule = (widget.existing?['schedule'] as Json?) ?? {};
  late final _days =
      (_schedule['weekdays'] as List?)?.cast<int>().toSet() ??
      {1, 2, 3, 4, 5, 6, 7};
  late TimeOfDay _start = _clock(_schedule['startsAt'], 9);
  late TimeOfDay _end = _clock(_schedule['endsAt'], 17);
  late String _mode = widget.existing?['mode'] as String? ?? 'DAILY_LIMIT';
  late bool _enabled = widget.existing?['enabled'] != false;
  bool get isLimit => _mode == 'DAILY_LIMIT' || _mode == 'SESSION_LIMIT';

  static TimeOfDay _clock(Object? value, int fallback) {
    final parts = (value as String?)?.split(':');
    return parts == null
        ? TimeOfDay(hour: fallback, minute: 0)
        : TimeOfDay(hour: int.parse(parts[0]), minute: int.parse(parts[1]));
  }

  static String _wall(TimeOfDay value) =>
      '${value.hour.toString().padLeft(2, '0')}:${value.minute.toString().padLeft(2, '0')}';

  @override
  void dispose() {
    _target.dispose();
    _minutes.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) => ServerForm(
    title: 'Aturan aplikasi',
    save: () async {
      if (_mode == 'SCHEDULE' &&
          (_days.isEmpty || _wall(_start) == _wall(_end))) {
        throw const FormatException(
          'Pilih hari dan rentang waktu yang berbeda.',
        );
      }
      final timezone = await deviceTimezone();
      await widget.api.saveRecord('/api/activity/rules', {
        'deviceId': widget.existing?['deviceId'],
        'targetType': widget.existing?['targetType'] ?? 'APP',
        'target': _target.text.trim().toLowerCase(),
        'mode': _mode,
        'enabled': _enabled,
        if (_mode == 'BLOCK_NOW') 'until': widget.existing?['until'],
        if (isLimit) 'limitSeconds': int.parse(_minutes.text) * 60,
        if (_mode == 'DAILY_LIMIT')
          'limitTimezone': widget.existing?['limitTimezone'] ?? timezone,
        if (_mode == 'SCHEDULE')
          'schedule': {
            'timezone': _schedule['timezone'] ?? timezone,
            'startsAt': _wall(_start),
            'endsAt': _wall(_end),
            'weekdays': _days.toList()..sort(),
          },
      }, widget.existing);
    },
    delete: widget.existing == null
        ? null
        : () =>
              widget.api.deleteRecord('/api/activity/rules', widget.existing!),
    fields: [
      TextFormField(
        controller: _target,
        maxLength: 253,
        decoration: InputDecoration(
          labelText: widget.existing?['targetType'] == 'DOMAIN'
              ? 'Domain'
              : 'Nama paket Android',
          hintText: 'id.aplikasi.contoh',
        ),
        validator: (value) => value!.trim().isEmpty ? 'Wajib diisi' : null,
      ),
      DropdownButtonFormField<String>(
        initialValue: _mode,
        decoration: const InputDecoration(labelText: 'Aturan'),
        items: [
          for (final rule in _modes.entries)
            DropdownMenuItem(value: rule.key, child: Text(rule.value)),
        ],
        onChanged: (value) => setState(() => _mode = value!),
      ),
      if (isLimit)
        TextFormField(
          controller: _minutes,
          keyboardType: TextInputType.number,
          decoration: const InputDecoration(labelText: 'Batas waktu (menit)'),
          validator: (value) {
            final minutes = int.tryParse(value ?? '');
            return minutes == null || minutes < 1 || minutes > 1440
                ? 'Masukkan angka 1–1440'
                : null;
          },
        ),
      if (_mode == 'SCHEDULE') ...[
        OutlinedButton(
          onPressed: () => _pick(true),
          child: Text('Mulai ${_wall(_start)}'),
        ),
        OutlinedButton(
          onPressed: () => _pick(false),
          child: Text('Selesai ${_wall(_end)}'),
        ),
        Wrap(
          spacing: 8,
          children: [
            for (var day = 1; day <= 7; day++)
              FilterChip(
                label: Text(
                  const ['Sen', 'Sel', 'Rab', 'Kam', 'Jum', 'Sab', 'Min'][day -
                      1],
                ),
                selected: _days.contains(day),
                onSelected: (selected) => setState(
                  () => selected ? _days.add(day) : _days.remove(day),
                ),
              ),
          ],
        ),
      ],
      SwitchListTile(
        title: const Text('Aktif'),
        value: _enabled,
        onChanged: (value) => setState(() => _enabled = value),
      ),
    ],
  );

  Future<void> _pick(bool start) async {
    final time = await showTimePicker(
      context: context,
      initialTime: start ? _start : _end,
    );
    if (mounted && time != null) {
      setState(() => start ? _start = time : _end = time);
    }
  }
}

class _ActivityExclusions extends StatefulWidget {
  const _ActivityExclusions({required this.api});
  final GoApi api;

  @override
  State<_ActivityExclusions> createState() => _ActivityExclusionsState();
}

class _ActivityExclusionsState extends State<_ActivityExclusions> {
  int _version = 0;

  Future<void> _create() async {
    final value = TextEditingController();
    var type = 'APP';
    try {
      final changed = await Navigator.of(context).push<bool>(
        MaterialPageRoute(
          builder: (_) => ServerForm(
            title: 'Tambah pengecualian',
            save: () async => widget.api.mutate(
              'POST',
              '/api/activity/exclusions',
              data: {'targetType': type, 'target': value.text.trim()},
            ),
            fields: [
              DropdownButtonFormField<String>(
                initialValue: type,
                decoration: const InputDecoration(labelText: 'Jenis'),
                items: const [
                  DropdownMenuItem(value: 'APP', child: Text('Aplikasi')),
                  DropdownMenuItem(value: 'DOMAIN', child: Text('Domain')),
                  DropdownMenuItem(value: 'FEATURE', child: Text('Fitur')),
                ],
                onChanged: (selected) => type = selected!,
              ),
              TextFormField(
                controller: value,
                decoration: const InputDecoration(
                  labelText: 'Nama paket, domain, atau fitur',
                ),
                validator: (text) =>
                    text!.trim().isEmpty ? 'Wajib diisi' : null,
              ),
            ],
          ),
        ),
      );
      if (mounted && changed == true) setState(() => _version++);
    } finally {
      value.dispose();
    }
  }

  @override
  Widget build(BuildContext context) => Scaffold(
    appBar: AppBar(title: const Text('Pengecualian laporan')),
    floatingActionButton: FloatingActionButton(
      onPressed: _create,
      tooltip: 'Tambah pengecualian',
      child: const Icon(Icons.add),
    ),
    body: ServerData<List<Json>>(
      key: ValueKey(_version),
      load: () => widget.api.records('/api/activity/exclusions'),
      builder: (context, rows, reload) => ListView(
        children: [
          if (rows.isEmpty)
            const ListTile(title: Text('Belum ada pengecualian.')),
          for (final row in rows)
            ListTile(
              title: Text(row['target'] as String),
              subtitle: Text(row['targetType'] as String),
              trailing: IconButton(
                tooltip: 'Hapus pengecualian',
                icon: const Icon(Icons.delete_outline),
                onPressed: () async {
                  if (!await confirmAction(
                        context,
                        'Hapus pengecualian ini?',
                        'Hapus',
                      ) ||
                      !mounted) {
                    return;
                  }
                  try {
                    await widget.api.mutate(
                      'DELETE',
                      '/api/activity/exclusions',
                      query: {
                        'targetType': row['targetType'] as String,
                        'target': row['target'] as String,
                      },
                    );
                    await reload();
                  } on Exception catch (error) {
                    if (mounted) {
                      ScaffoldMessenger.of(this.context).showSnackBar(
                        SnackBar(content: Text(requestError(error))),
                      );
                    }
                  }
                },
              ),
            ),
        ],
      ),
    ),
  );
}
