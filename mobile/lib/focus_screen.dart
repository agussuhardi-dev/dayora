import 'dart:async';

import 'package:material_ui/material_ui.dart';

import 'api.dart';
import 'device_tools.dart';
import 'feature_support.dart';
import 'models.dart';
import 'timer_notices.dart';

class FocusScreen extends StatefulWidget {
  const FocusScreen({
    super.key,
    required this.api,
    required this.workspace,
    required this.tasks,
  });

  final GoApi api;
  final Workspace workspace;
  final List<Task> tasks;

  @override
  State<FocusScreen> createState() => _FocusScreenState();
}

class _FocusScreenState extends State<FocusScreen> with WidgetsBindingObserver {
  final _elapsed = Stopwatch();
  Timer? _ticker;
  int _serverEpoch = 0;
  bool _loading = false;
  bool _writing = false;
  bool _background = false;
  Json? _data;
  String? _error;

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    _startTicker();
    unawaited(_load());
  }

  void _startTicker() {
    _ticker?.cancel();
    _ticker = Timer.periodic(const Duration(seconds: 1), (timer) {
      if (_data?['current'] != null) setState(() {});
      if (timer.tick % 15 == 0 && !_writing) unawaited(_load());
    });
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    _background = state != AppLifecycleState.resumed;
    if (_background) {
      _ticker?.cancel();
    } else {
      _startTicker();
      if (!_writing) unawaited(_load());
    }
  }

  @override
  void dispose() {
    _ticker?.cancel();
    WidgetsBinding.instance.removeObserver(this);
    super.dispose();
  }

  Future<void> _load() async {
    if (_loading || _background) return;
    _loading = true;
    try {
      final data = await widget.api.record('/api/focus/status');
      if (!mounted) return;
      unawaited(syncFocusBlock(widget.api, data));
      unawaited(TimerNotices.focus(widget.api, data));
      _serverEpoch = data['epochMillis'] as int;
      _elapsed
        ..reset()
        ..start();
      setState(() {
        _data = data;
        _error = null;
      });
    } on Exception catch (error) {
      if (mounted) setState(() => _error = requestError(error));
    } finally {
      _loading = false;
    }
  }

  Future<void> _change(Json session, String action) async {
    if (_loading || _writing) return;
    if (const {'complete', 'cancel'}.contains(action)) {
      final label = action == 'cancel' ? 'Batalkan' : 'Selesaikan';
      if (!await confirmAction(context, '$label sesi fokus?', label) ||
          !mounted) {
        return;
      }
    }
    if (_loading || _writing) return;
    setState(() => _writing = true);
    try {
      await widget.api.mutate(
        'POST',
        '/api/focus/${session['id']}/$action',
        data: {},
      );
      unawaited(
        playEffect(
          action == 'complete' || action == 'next'
              ? DayoraSound.phase
              : DayoraSound.page,
        ),
      );
      await _load();
    } on Exception catch (error) {
      if (mounted) setState(() => _error = requestError(error));
    } finally {
      if (mounted) setState(() => _writing = false);
    }
  }

  Future<void> _create() async {
    final result = await Navigator.of(context).push<bool>(
      MaterialPageRoute(
        builder: (_) => ServerData<({Json pomodoro, List<Json> habits})>(
          load: () async {
            final requests = await Future.wait([
              widget.api.record('/api/settings'),
              widget.api.records('/api/habits'),
            ]);
            final prefs = object((requests[0] as Json)['settings']);
            final habits = (requests[1] as List<Json>)
                .where((habit) => habit['archived'] != true)
                .toList();
            return (pomodoro: object(prefs['pomodoro'] ?? {}), habits: habits);
          },
          builder: (_, values, _) => _FocusSetup(
            api: widget.api,
            workspace: widget.workspace,
            tasks: widget.tasks,
            pomodoro: values.pomodoro,
            habits: values.habits,
          ),
        ),
      ),
    );
    if (mounted && result == true) await _load();
  }

  int _remaining(Json session) {
    final active = session['activeDurationSeconds'] as int;
    final since = session['runningSince'] as String?;
    final live = since == null
        ? 0
        : ((_serverEpoch +
                      _elapsed.elapsedMilliseconds -
                      DateTime.parse(since).millisecondsSinceEpoch) ~/
                  1000)
              .clamp(0, 86400);
    return ((session['durationSeconds'] as int) - active - live).clamp(
      0,
      86400,
    );
  }

  Future<void> _checkIn(Json session) async {
    if (_writing) return;
    setState(() => _writing = true);
    try {
      await widget.api.mutate(
        'POST',
        '/api/focus/${session['id']}/habit-check-in',
        data: {},
      );
      if (mounted) {
        ScaffoldMessenger.of(context)
            .showSnackBar(const SnackBar(content: Text('Check-in tersimpan.')));
      }
    } on Exception catch (error) {
      if (mounted) setState(() => _error = requestError(error));
    } finally {
      if (mounted) setState(() => _writing = false);
    }
  }

  @override
  Widget build(BuildContext context) {
    final current = (_data?['current'] as Map?)?.cast<String, Object?>();
    final latest = (_data?['latest'] as Map?)?.cast<String, Object?>();
    final canStart =
        _data != null && _data?['habitCounterRunning'] != true && !_writing;
    final canAdvance =
        current == null &&
        latest?['mode'] == 'POMODORO' &&
        latest?['state'] == 'COMPLETED';
    final history = IconButton(
      tooltip: 'Riwayat sesi',
      onPressed: () => Navigator.of(context).push<void>(
        MaterialPageRoute(
          builder: (_) =>
              FocusHistoryScreen(api: widget.api, workspace: widget.workspace),
        ),
      ),
      icon: const Icon(Icons.history),
    );
    return Scaffold(
      appBar: AppBar(title: const Text('Fokus'), actions: [history]),
      body: SafeArea(
        child: ListView(
          padding: const EdgeInsets.all(20),
          children: [
            if (_data == null && _error == null)
              const LinearProgressIndicator(),
            if (_error case final error?) ...[
              Text(error),
              TextButton(onPressed: _load, child: const Text('Muat ulang')),
            ],
            if (current != null) ...[
              Text(
                _phase(current),
                style: Theme.of(context).textTheme.titleLarge,
              ),
              const SizedBox(height: 16),
              Text(
                _clock(
                  current['mode'] == 'NORMAL'
                      ? (current['durationSeconds'] as int) -
                            _remaining(current)
                      : _remaining(current),
                ),
                style: Theme.of(context).textTheme.displayMedium,
              ),
              const SizedBox(height: 8),
              Text(current['state'] == 'PAUSED' ? 'Dijeda' : 'Berjalan'),
              const SizedBox(height: 20),
              Wrap(
                spacing: 8,
                runSpacing: 8,
                children: [
                  FilledButton(
                    onPressed: _writing
                        ? null
                        : () => _change(
                            current,
                            current['state'] == 'PAUSED' ? 'resume' : 'pause',
                          ),
                    child: Text(
                      current['state'] == 'PAUSED' ? 'Lanjutkan' : 'Jeda',
                    ),
                  ),
                  OutlinedButton(
                    onPressed: _writing
                        ? null
                        : () => _change(current, 'complete'),
                    child: const Text('Selesaikan'),
                  ),
                  TextButton(
                    onPressed: _writing
                        ? null
                        : () => _change(current, 'cancel'),
                    child: const Text('Batalkan'),
                  ),
                ],
              ),
            ] else if (_data != null) ...[
              if (_data?['habitCounterRunning'] == true)
                const Text(
                  'Selesaikan penghitung kebiasaan sebelum memulai fokus.',
                ),
              if (canAdvance)
                OutlinedButton(
                  onPressed: canStart ? () => _change(latest!, 'next') : null,
                  child: const Text('Lanjut ke fase Pomodoro berikutnya'),
                ),
              if (latest?['habitId'] != null &&
                  latest?['phase'] == 'FOCUS' &&
                  latest?['state'] == 'COMPLETED')
                OutlinedButton(
                  onPressed: _writing ? null : () => _checkIn(latest!),
                  child: const Text('Check-in kebiasaan'),
                ),
              FilledButton(
                onPressed: canStart ? _create : null,
                child: const Text('Mulai fokus'),
              ),
            ],
          ],
        ),
      ),
    );
  }
}

String _phase(Json session) => switch (session['phase']) {
  'SHORT_BREAK' => 'Istirahat singkat',
  'LONG_BREAK' => 'Istirahat panjang',
  _ => session['mode'] == 'POMODORO' ? 'Fokus Pomodoro' : 'Sesi fokus',
};

String _clock(int seconds) {
  final time = Duration(seconds: seconds);
  final mm = time.inMinutes.remainder(60).toString().padLeft(2, '0');
  final ss = time.inSeconds.remainder(60).toString().padLeft(2, '0');
  return time.inHours > 0 ? '${time.inHours}:$mm:$ss' : '$mm:$ss';
}

class _FocusSetup extends StatefulWidget {
  const _FocusSetup({
    required this.api,
    required this.workspace,
    required this.tasks,
    required this.pomodoro,
    required this.habits,
  });

  final GoApi api;
  final Workspace workspace;
  final List<Task> tasks;
  final Json pomodoro;
  final List<Json> habits;

  @override
  State<_FocusSetup> createState() => _FocusSetupState();
}

class _FocusSetupState extends State<_FocusSetup> {
  late final _minutes = TextEditingController(
    text: (widget.pomodoro['focusMinutes'] ?? 25).toString(),
  );
  late final _short = TextEditingController(
    text: (widget.pomodoro['shortBreakMinutes'] ?? 5).toString(),
  );
  late final _long = TextEditingController(
    text: (widget.pomodoro['longBreakMinutes'] ?? 15).toString(),
  );
  late final _cycles = TextEditingController(
    text: (widget.pomodoro['cyclesBeforeLongBreak'] ?? 4).toString(),
  );
  bool _pomodoro = true;
  String _task = '';
  String _habit = '';

  @override
  void dispose() {
    for (final field in [_minutes, _short, _long, _cycles]) {
      field.dispose();
    }
    super.dispose();
  }

  @override
  Widget build(BuildContext context) => ServerForm(
    title: 'Mulai fokus',
    saveLabel: 'Mulai',
    save: () async {
      await widget.api.mutate(
        'POST',
        '/api/focus',
        data: {
          'workspaceId': widget.workspace.id,
          'taskId': _task.isEmpty ? null : _task,
          'habitId': _habit.isEmpty ? null : _habit,
          'mode': _pomodoro ? 'POMODORO' : 'NORMAL',
          'durationSeconds': int.parse(_minutes.text) * 60,
          if (_pomodoro) ...{
            'focusDurationMinutes': int.parse(_minutes.text),
            'shortBreakDurationMinutes': int.parse(_short.text),
            'longBreakDurationMinutes': int.parse(_long.text),
            'cyclesBeforeLongBreak': int.parse(_cycles.text),
          },
        },
      );
    },
    fields: [
      SwitchListTile(
        title: const Text('Pomodoro'),
        value: _pomodoro,
        onChanged: (value) => setState(() => _pomodoro = value),
      ),
      _durationField(_minutes, 'Fokus (menit)', 1440),
      if (_pomodoro) ...[
        _durationField(_short, 'Istirahat singkat (menit)', 1440),
        _durationField(_long, 'Istirahat panjang (menit)', 1440),
        _durationField(_cycles, 'Siklus sebelum istirahat panjang', 12),
      ],
      DropdownButtonFormField<String>(
        isExpanded: true,
        initialValue: _task,
        decoration: const InputDecoration(labelText: 'Tugas terkait'),
        onChanged: _habit.isNotEmpty
            ? null
            : (value) => setState(() => _task = value ?? ''),
        items: [
          const DropdownMenuItem(value: '', child: Text('Tanpa tugas')),
          for (final task in widget.tasks.where((task) => !task.done))
            DropdownMenuItem(
              value: task.id,
              child: Text(task.title, overflow: TextOverflow.ellipsis),
            ),
        ],
      ),
      if (widget.habits.isNotEmpty)
        DropdownButtonFormField<String>(
          isExpanded: true,
          initialValue: _habit,
          decoration: const InputDecoration(labelText: 'Kebiasaan terkait'),
          onChanged: _task.isNotEmpty
              ? null
              : (value) => setState(() => _habit = value ?? ''),
          items: [
            const DropdownMenuItem(value: '', child: Text('Tanpa kebiasaan')),
            for (final habit in widget.habits)
              DropdownMenuItem(
                value: habit['id'] as String,
                child: Text(
                  habit['name'] as String,
                  overflow: TextOverflow.ellipsis,
                ),
              ),
          ],
        ),
    ],
  );
}

Widget _durationField(
  TextEditingController controller,
  String label,
  int max,
) => TextFormField(
  controller: controller,
  decoration: InputDecoration(labelText: label),
  keyboardType: TextInputType.number,
  validator: (value) {
    final number = int.tryParse(value ?? '');
    return number == null || number < 1 || number > max
        ? 'Masukkan angka 1–$max'
        : null;
  },
);

class FocusHistoryScreen extends StatelessWidget {
  const FocusHistoryScreen({
    super.key,
    required this.api,
    required this.workspace,
  });

  final GoApi api;
  final Workspace workspace;

  @override
  Widget build(BuildContext context) => Scaffold(
    appBar: AppBar(title: const Text('Riwayat sesi')),
    body: ServerData<List<Json>>(
      load: () => api.records(
        '/api/focus/history',
        query: {'workspaceId': workspace.id},
      ),
      builder: (context, rows, reload) => RefreshIndicator(
        onRefresh: reload,
        child: ListView.builder(
          physics: const AlwaysScrollableScrollPhysics(),
          itemCount: rows.isEmpty ? 1 : rows.length,
          itemBuilder: (context, index) {
            if (rows.isEmpty) {
              return const ListTile(title: Text('Belum ada sesi fokus.'));
            }
            final session = rows[index];
            final state = switch (session['state']) {
              'COMPLETED' => 'Selesai',
              'CANCELLED' => 'Dibatalkan',
              'PAUSED' => 'Dijeda',
              _ => 'Berjalan',
            };
            return ListTile(
              leading: const Icon(Icons.timer_outlined),
              title: Text('${_phase(session)} · $state'),
              subtitle: Text(
                timeLabel(
                  context,
                  DateTime.parse(session['startedAt'] as String),
                ),
              ),
              trailing: Text(
                durationLabel(session['activeDurationSeconds'] as int),
              ),
            );
          },
        ),
      ),
    ),
  );
}
