import 'dart:io';

import 'package:material_ui/material_ui.dart';

import 'api.dart';
import 'activity_controls.dart';
import 'dayora_controller.dart';
import 'device_tools.dart';
import 'feature_support.dart';
import 'models.dart';
import 'push_client.dart';
import 'timer_notices.dart';
import 'wear_relay.dart';

class SettingsScreen extends StatefulWidget {
  const SettingsScreen({super.key, required this.controller});
  final DayoraController controller;

  @override
  State<SettingsScreen> createState() => _SettingsScreenState();
}

class _SettingsScreenState extends State<SettingsScreen> {
  bool _busy = false;

  Future<void> _enablePush() async {
    if (_busy) return;
    setState(() => _busy = true);
    String? message;
    try {
      await widget.controller.push.connect(
        widget.controller.workspaceApi,
        widget.controller.refresh,
        requestPermission: true,
      );
      message = 'Izin pemberitahuan diperiksa.';
    } on PushError catch (error) {
      message = error.message;
    } on Exception catch (error) {
      message = requestError(error);
    } finally {
      if (mounted) {
        setState(() => _busy = false);
        if (message != null) {
          ScaffoldMessenger.of(context)
              .showSnackBar(SnackBar(content: Text(message)));
        }
      }
    }
  }

  Future<void> _enableTimerNotices() async {
    if (_busy) return;
    setState(() => _busy = true);
    String message;
    try {
      final granted = await TimerNotices.requestPermission();
      if (granted) await TimerNotices.refresh(widget.controller.workspaceApi);
      message = granted
          ? 'Notifikasi timer diizinkan.'
          : 'Izin notifikasi bisa diaktifkan dari pengaturan perangkat.';
    } on Exception catch (error) {
      message = requestError(error);
    }
    if (mounted) {
      setState(() => _busy = false);
      ScaffoldMessenger.of(context)
          .showSnackBar(SnackBar(content: Text(message)));
    }
  }

  @override
  Widget build(BuildContext context) => Scaffold(
    appBar: AppBar(title: const Text('Pengaturan')),
    body: ListView(
      children: [
        ListTile(
          leading: const Icon(Icons.insights_outlined),
          title: const Text('Kontrol aktivitas'),
          onTap: () => Navigator.of(context).push<void>(
            MaterialPageRoute(
              builder: (_) =>
                  ActivityControlsScreen(controller: widget.controller),
            ),
          ),
        ),
        ListenableBuilder(
          listenable: widget.controller.appLock,
          builder: (context, _) {
            final lock = widget.controller.appLock;
            return SwitchListTile(
              secondary: const Icon(Icons.fingerprint),
              title: const Text('Kunci aplikasi'),
              subtitle: Text(
                lock.message ?? 'Gunakan biometrik atau kode perangkat untuk membuka Dayora.',
              ),
              value: lock.enabled,
              onChanged: lock.busy ? null : lock.configure,
            );
          },
        ),
        ListTile(
          leading: const Icon(Icons.palette_outlined),
          title: const Text('Tampilan dan Pomodoro'),
          onTap: () => Navigator.of(context).push<void>(
            MaterialPageRoute(
              builder: (_) =>
                  _AccountPreferences(controller: widget.controller),
            ),
          ),
        ),
        if (Platform.isAndroid || Platform.isIOS) ...[
          const _DisplaySetting(
            setting: 'keepScreenOn',
            icon: Icons.screen_lock_portrait_outlined,
            title: 'Jaga layar tetap menyala',
            subtitle: 'Berlaku selama Dayora terbuka.',
          ),
          const _DisplaySetting(
            setting: 'effects',
            icon: Icons.volume_up_outlined,
            title: 'Umpan balik suara',
            subtitle:
                'Putar suara saat berpindah halaman atau menyimpan perubahan.',
          ),
        ],
        ListTile(
          leading: const Icon(Icons.devices_outlined),
          title: const Text('Perangkat yang masuk'),
          onTap: () => Navigator.of(context).push<void>(
            MaterialPageRoute(
              builder: (_) => _Devices(api: widget.controller.workspaceApi),
            ),
          ),
        ),
        ListTile(
          leading: const Icon(Icons.notifications_outlined),
          title: const Text('Pemberitahuan'),
          subtitle: widget.controller.push.configured
              ? null
              : const Text('Firebase belum dikonfigurasi untuk build ini.'),
          onTap: _busy || !widget.controller.push.configured
              ? null
              : _enablePush,
        ),
        ListTile(
          leading: const Icon(Icons.timer_outlined),
          title: const Text('Notifikasi timer'),
          onTap: _busy ? null : _enableTimerNotices,
        ),
        if (Platform.isAndroid || Platform.isIOS)
          ListTile(
            leading: const Icon(Icons.block),
            title: const Text('Aplikasi yang diblokir saat fokus'),
            onTap: () => Navigator.of(context).push<void>(
              MaterialPageRoute(
                builder: (_) => _FocusApps(api: widget.controller.workspaceApi),
              ),
            ),
          ),
        if (Platform.isAndroid)
          ListTile(
            leading: const Icon(Icons.watch_outlined),
            title: const Text('Wear OS'),
            onTap: () => Navigator.of(context).push<void>(
              MaterialPageRoute(
                builder: (_) => WearScreen(
                  api: widget.controller.workspaceApi,
                  relay: widget.controller.wear,
                ),
              ),
            ),
          ),
      ],
    ),
  );
}

class _DisplaySetting extends StatefulWidget {
  const _DisplaySetting({
    required this.setting,
    required this.icon,
    required this.title,
    required this.subtitle,
  });

  final String setting;
  final IconData icon;
  final String title;
  final String subtitle;

  @override
  State<_DisplaySetting> createState() => _DisplaySettingState();
}

class _DisplaySettingState extends State<_DisplaySetting> {
  bool _value = false;
  bool _busy = true;

  @override
  void initState() {
    super.initState();
    _load();
  }

  Future<void> _load([bool? value]) async {
    try {
      _value = await displaySetting(widget.setting, value);
      if (widget.setting == 'effects' && value == true && _value) {
        await playEffect(DayoraSound.confirm);
      }
    } on Exception catch (error) {
      if (mounted && value != null) {
        ScaffoldMessenger.of(context)
            .showSnackBar(SnackBar(content: Text(requestError(error))));
      }
    } finally {
      if (mounted) setState(() => _busy = false);
    }
  }

  @override
  Widget build(BuildContext context) => SwitchListTile(
    secondary: Icon(widget.icon),
    title: Text(widget.title),
    subtitle: Text(widget.subtitle),
    value: _value,
    onChanged: _busy
        ? null
        : (value) {
            setState(() => _busy = true);
            _load(value);
          },
  );
}

class _AccountPreferences extends StatelessWidget {
  const _AccountPreferences({required this.controller});
  final DayoraController controller;

  @override
  Widget build(BuildContext context) => ServerData<Json>(
    load: () => controller.workspaceApi.record('/api/settings'),
    builder: (_, data, _) =>
        _PreferenceEditor(controller: controller, state: data),
  );
}

class _PreferenceEditor extends StatefulWidget {
  const _PreferenceEditor({required this.controller, required this.state});
  final DayoraController controller;
  final Json state;

  @override
  State<_PreferenceEditor> createState() => _PreferenceEditorState();
}

class _PreferenceEditorState extends State<_PreferenceEditor> {
  late final _settings = object(widget.state['settings']);
  late final _appearance = object(_settings['appearance'] ?? {});
  late final _pomodoro = object(_settings['pomodoro'] ?? {});
  late String _theme = _appearance['theme'] as String? ?? 'system';
  late final _accent = TextEditingController(
    text: _appearance['accent'] as String? ?? '#7561D8',
  );
  final _fields = <String, TextEditingController>{};
  static const _durations = {
    'focusMinutes': ('Fokus (menit)', 25, 1440),
    'shortBreakMinutes': ('Istirahat singkat (menit)', 5, 1440),
    'longBreakMinutes': ('Istirahat panjang (menit)', 15, 1440),
    'cyclesBeforeLongBreak': ('Siklus Pomodoro', 4, 12),
  };

  @override
  void initState() {
    super.initState();
    for (final entry in _durations.entries) {
      _fields[entry.key] = TextEditingController(
        text: (_pomodoro[entry.key] ?? entry.value.$2).toString(),
      );
    }
  }

  @override
  void dispose() {
    _accent.dispose();
    for (final field in _fields.values) {
      field.dispose();
    }
    super.dispose();
  }

  @override
  Widget build(BuildContext context) => ServerForm(
    title: 'Tampilan dan Pomodoro',
    save: () async {
      final settings = {
        ..._settings,
        'appearance': {
          ..._appearance,
          'theme': _theme,
          'accent': _accent.text.trim(),
        },
        'pomodoro': {
          ..._pomodoro,
          for (final entry in _fields.entries)
            entry.key: int.parse(entry.value.text),
        },
      };
      await widget.controller.workspaceApi.mutate(
        'PUT',
        '/api/settings',
        data: {'revision': widget.state['revision'], 'settings': settings},
      );
      widget.controller.applyAppearance(object(settings['appearance']));
    },
    fields: [
      DropdownButtonFormField<String>(
        initialValue: const ['system', 'light', 'dark'].contains(_theme)
            ? _theme
            : 'system',
        decoration: const InputDecoration(labelText: 'Tema'),
        items: const [
          DropdownMenuItem(value: 'system', child: Text('Ikuti perangkat')),
          DropdownMenuItem(value: 'light', child: Text('Terang')),
          DropdownMenuItem(value: 'dark', child: Text('Gelap')),
        ],
        onChanged: (value) => _theme = value ?? 'system',
      ),
      TextFormField(
        controller: _accent,
        decoration: const InputDecoration(labelText: 'Warna tema'),
        maxLength: 7,
        validator: (value) => RegExp(r'^#[0-9a-fA-F]{6}$').hasMatch(value ?? '')
            ? null
            : 'Gunakan format #RRGGBB',
      ),
      for (final entry in _durations.entries)
        TextFormField(
          controller: _fields[entry.key],
          keyboardType: TextInputType.number,
          decoration: InputDecoration(labelText: entry.value.$1),
          validator: (value) {
            final number = int.tryParse(value ?? '');
            return number != null && number > 0 && number <= entry.value.$3
                ? null
                : 'Masukkan angka 1–${entry.value.$3}';
          },
        ),
    ],
  );
}

class _FocusApps extends StatefulWidget {
  const _FocusApps({required this.api});
  final GoApi api;

  @override
  State<_FocusApps> createState() => _FocusAppsState();
}

class _FocusAppsState extends State<_FocusApps> with WidgetsBindingObserver {
  int _version = 0;
  bool _busy = false;

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
  }

  @override
  void dispose() {
    WidgetsBinding.instance.removeObserver(this);
    super.dispose();
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    if (state == AppLifecycleState.resumed) setState(() => _version++);
  }

  Future<void> _editDailyLimit(
    int current,
    Future<void> Function() reload,
  ) async {
    final changed = await Navigator.of(context).push<bool>(
      MaterialPageRoute(
        builder: (_) =>
            _ScreenTimeLimit(account: widget.api.account, minutes: current),
      ),
    );
    if (changed == true && mounted) await reload();
  }

  Future<void> _change(
    Set<String> selected,
    String app,
    bool enabled,
    Future<void> Function() reload,
  ) async {
    if (_busy) return;
    setState(() => _busy = true);
    try {
      if (enabled) {
        selected.add(app);
      } else {
        selected.remove(app);
      }
      await setFocusApps(widget.api.account, selected.toList());
      await syncFocusBlock(widget.api);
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

  Future<void> _changeDeviceOwner(
    bool enabled,
    Future<void> Function() reload,
  ) async {
    if (_busy) return;
    setState(() => _busy = true);
    try {
      await setDeviceOwnerFocus(widget.api.account, enabled);
      await syncFocusBlock(widget.api);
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
    appBar: AppBar(title: const Text('Aplikasi saat fokus')),
    body: ServerData<Json>(
      key: ValueKey(_version),
      load: () => focusConfiguration(widget.api.account),
      builder: (context, data, reload) {
        if (Platform.isIOS) {
          return ListView(
            padding: const EdgeInsets.all(16),
            children: [
              if (data['installed'] != true)
                const ListTile(
                  title: Text(
                    'Ekstensi Screen Time belum tersedia pada build ini.',
                  ),
                )
              else ...[
                ListTile(
                  title: const Text('Pilihan Screen Time'),
                  subtitle: Text('${data['selectedCount'] ?? 0} pilihan'),
                ),
                FilledButton(
                  onPressed: _busy
                      ? null
                      : () async {
                          setState(() => _busy = true);
                          try {
                            await chooseScreenTimeApps(widget.api.account);
                            await syncFocusBlock(widget.api);
                            await reload();
                          } on Exception catch (error) {
                            if (mounted) {
                              ScaffoldMessenger.of(this.context).showSnackBar(
                                SnackBar(content: Text(requestError(error))),
                              );
                            }
                          } finally {
                            if (mounted) setState(() => _busy = false);
                          }
                        },
                  child: const Text('Pilih aplikasi dan kategori'),
                ),
                if (data['quotaAvailable'] == true)
                  ListTile(
                    title: const Text('Batas harian Screen Time'),
                    subtitle: Text(
                      (data['dailyMinutes'] as int? ?? 0) > 0
                          ? '${data['dailyMinutes']} menit total untuk pilihan ini'
                          : 'Belum diaktifkan',
                    ),
                    trailing: const Icon(Icons.chevron_right),
                    enabled:
                        !_busy &&
                        ((data['dailyMinutes'] as int? ?? 0) > 0 ||
                            (data['enabled'] == true &&
                                (data['selectedCount'] as int? ?? 0) > 0)),
                    onTap: () => _editDailyLimit(
                      data['dailyMinutes'] as int? ?? 0,
                      reload,
                    ),
                  ),
              ],
            ],
          );
        }
        final apps = objects(data['apps']);
        final selected = (data['selected'] as List).cast<String>().toSet();
        return ListView(
          padding: const EdgeInsets.all(16),
          children: [
            if (data['enabled'] != true)
              OutlinedButton(
                onPressed: openAccessibilitySettings,
                child: const Text('Aktifkan Dayora Focus di Aksesibilitas'),
              ),
            const ListTile(
              subtitle: Text(
                'Saat fokus berjalan, Dayora mengembalikan perangkat ke layar utama jika aplikasi yang dipilih dibuka.',
              ),
            ),
            if (data['deviceOwner'] == true) ...[
              if (data['exactAlarm'] != true)
                OutlinedButton(
                  onPressed: _busy ? null : openExactAlarmSettings,
                  child: const Text('Izinkan alarm pelepasan blokir'),
                ),
              SwitchListTile(
                title: const Text('Pemblokiran Device Owner'),
                subtitle: const Text(
                  'Android menangguhkan aplikasi yang dipilih selama sesi fokus.',
                ),
                value: data['deviceOwnerEnabled'] == true,
                onChanged:
                    _busy ||
                        (data['exactAlarm'] != true &&
                            data['deviceOwnerEnabled'] != true)
                    ? null
                    : (enabled) => _changeDeviceOwner(enabled, reload),
              ),
            ],
            if (apps.isEmpty)
              const ListTile(
                title: Text('Tidak ada aplikasi yang bisa dipilih.'),
              ),
            for (final row in apps)
              CheckboxListTile(
                title: Text(row['name'] as String),
                value: selected.contains(row['package']),
                onChanged: _busy
                    ? null
                    : (enabled) => _change(
                        selected,
                        row['package'] as String,
                        enabled ?? false,
                        reload,
                      ),
              ),
          ],
        );
      },
    ),
  );
}

class _ScreenTimeLimit extends StatefulWidget {
  const _ScreenTimeLimit({required this.account, required this.minutes});

  final String account;
  final int minutes;

  @override
  State<_ScreenTimeLimit> createState() => _ScreenTimeLimitState();
}

class _ScreenTimeLimitState extends State<_ScreenTimeLimit> {
  late final _minutes = TextEditingController(text: widget.minutes.toString());

  @override
  void dispose() {
    _minutes.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) => ServerForm(
    title: 'Batas harian Screen Time',
    save: () =>
        setScreenTimeLimit(widget.account, int.parse(_minutes.text.trim())),
    fields: [
      const Text(
        'Batas berlaku untuk total penggunaan aplikasi, kategori, dan situs yang dipilih di iPhone ini.',
      ),
      TextFormField(
        controller: _minutes,
        keyboardType: TextInputType.number,
        decoration: const InputDecoration(
          labelText: 'Menit per hari',
          helperText: 'Isi 0 untuk menonaktifkan',
        ),
        validator: (value) {
          final minutes = int.tryParse(value?.trim() ?? '');
          return minutes != null && minutes >= 0 && minutes < 1440
              ? null
              : 'Masukkan angka 0–1439';
        },
      ),
    ],
  );
}

class _Devices extends StatelessWidget {
  const _Devices({required this.api});
  final GoApi api;

  Future<void> _revoke(
    BuildContext context,
    String id,
    Future<void> Function() reload,
  ) async {
    final confirmed = await confirmAction(
      context,
      id == 'others'
          ? 'Keluar dari perangkat lain?'
          : 'Cabut sesi perangkat ini?',
      'Cabut sesi',
    );
    if (!confirmed || !context.mounted) return;
    try {
      await api.mutate('DELETE', '/api/auth/sessions/$id');
      await reload();
    } on Exception catch (error) {
      if (context.mounted) {
        ScaffoldMessenger.of(context)
            .showSnackBar(SnackBar(content: Text(requestError(error))));
      }
    }
  }

  @override
  Widget build(BuildContext context) => Scaffold(
    appBar: AppBar(title: const Text('Perangkat yang masuk')),
    body: ServerData<List<Json>>(
      load: () => api.records('/api/auth/sessions'),
      builder: (context, devices, reload) => ListView(
        children: [
          for (final device in devices)
            ListTile(
              leading: const Icon(Icons.devices),
              title: Text(device['name'] as String),
              subtitle: Text(
                device['current'] == true
                    ? 'Perangkat ini'
                    : timeLabel(
                        context,
                        DateTime.parse(device['lastActivityAt'] as String),
                      ),
              ),
              trailing: device['current'] == true
                  ? null
                  : IconButton(
                      icon: const Icon(Icons.logout),
                      tooltip: 'Cabut sesi',
                      onPressed: () =>
                          _revoke(context, device['id'] as String, reload),
                    ),
            ),
          if (devices.any((device) => device['current'] != true))
            TextButton(
              onPressed: () => _revoke(context, 'others', reload),
              child: const Text('Keluar dari perangkat lain'),
            ),
        ],
      ),
    ),
  );
}

class AnalyticsScreen extends StatefulWidget {
  const AnalyticsScreen({
    super.key,
    required this.api,
    required this.workspace,
  });
  final GoApi api;
  final Workspace workspace;

  @override
  State<AnalyticsScreen> createState() => _AnalyticsScreenState();
}

class _AnalyticsScreenState extends State<AnalyticsScreen> {
  int _days = 7;

  @override
  Widget build(BuildContext context) {
    final today = localDay(DateTime.now());
    final offset = DateTime.now().timeZoneOffset;
    final zone =
        'UTC${offset.isNegative ? '-' : '+'}${offset.inHours.abs().toString().padLeft(2, '0')}:${offset.inMinutes.abs().remainder(60).toString().padLeft(2, '0')}';
    final params = {
      'workspaceId': widget.workspace.id,
      'timezone': zone,
      'from': dayKey(localDay(today, 1 - _days)),
      'to': dayKey(today),
    };
    return Scaffold(
      appBar: AppBar(title: const Text('Analitik')),
      body: Column(
        children: [
          Wrap(
            spacing: 8,
            children: [
              for (final days in [7, 30, 90])
                ChoiceChip(
                  label: Text('$days hari'),
                  selected: days == _days,
                  onSelected: (_) => setState(() => _days = days),
                ),
            ],
          ),
          Expanded(
            child: ServerData<({Json summary, List<Json> daily})>(
              key: ValueKey(_days),
              load: () async {
                final values = await Future.wait([
                  widget.api.record('/api/analytics/summary', query: params),
                  widget.api.records('/api/analytics/daily', query: params),
                ]);
                return (
                  summary: values[0] as Json,
                  daily: values[1] as List<Json>,
                );
              },
              builder: (context, data, reload) => RefreshIndicator(
                onRefresh: reload,
                child: ListView(
                  physics: const AlwaysScrollableScrollPhysics(),
                  padding: const EdgeInsets.all(12),
                  children: [
                    ListTile(
                      title: const Text('Fokus'),
                      trailing: Text(
                        durationLabel(data.summary['focusSeconds'] as int),
                      ),
                    ),
                    ListTile(
                      title: const Text('Waktu manual'),
                      trailing: Text(
                        durationLabel(data.summary['manualSeconds'] as int),
                      ),
                    ),
                    ListTile(
                      title: const Text('Sesi selesai'),
                      trailing: Text('${data.summary['completedSessions']}'),
                    ),
                    ListTile(
                      title: const Text('Tugas selesai'),
                      trailing: Text('${data.summary['completedTasks']}'),
                    ),
                    ListTile(
                      title: const Text('Kebiasaan selesai'),
                      trailing: Text('${data.summary['completedHabits']}'),
                    ),
                    const Divider(),
                    for (final day in data.daily.reversed)
                      ListTile(
                        title: Text(day['date'] as String),
                        subtitle: Text(
                          '${day['completedTasks']} tugas · ${day['completedHabits']} kebiasaan',
                        ),
                        trailing: Text(
                          durationLabel(day['focusSeconds'] as int),
                        ),
                      ),
                  ],
                ),
              ),
            ),
          ),
        ],
      ),
    );
  }
}
