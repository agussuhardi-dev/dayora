import 'dart:async';

import 'package:material_ui/material_ui.dart';

import 'api.dart';
import 'feature_support.dart';
import 'models.dart';
import 'timer_notices.dart';

const _habits = '/api/habits';
const _counter = '/api/habit-counter';

class HabitsScreen extends StatefulWidget {
  const HabitsScreen({super.key, required this.api});
  final GoApi api;

  @override
  State<HabitsScreen> createState() => _HabitsScreenState();
}

class _HabitsScreenState extends State<HabitsScreen> {
  DateTime _day = localDay(DateTime.now());
  int _version = 0;
  bool _archived = false;
  bool _writing = false;

  Future<void> _navigate(Widget page) async {
    await Navigator.of(context)
        .push<void>(MaterialPageRoute(builder: (_) => page));
    if (mounted) setState(() => _version++);
  }

  Future<void> _timerAction(String path, Json data) async {
    if (_writing) return;
    setState(() => _writing = true);
    try {
      await widget.api.mutate('POST', path, data: data);
      if (mounted) setState(() => _version++);
    } on Exception catch (error) {
      if (mounted) {
        ScaffoldMessenger.of(context)
            .showSnackBar(SnackBar(content: Text(requestError(error))));
      }
    } finally {
      if (mounted) setState(() => _writing = false);
    }
  }

  @override
  Widget build(BuildContext context) => Scaffold(
    appBar: AppBar(
      title: const Text('Kebiasaan'),
      actions: [
        IconButton(
          tooltip: 'Templat kebiasaan',
          icon: const Icon(Icons.library_add_outlined),
          onPressed: () => _navigate(_HabitTemplates(api: widget.api)),
        ),
      ],
    ),
    floatingActionButton: FloatingActionButton.extended(
      onPressed: () => _navigate(_HabitEditor(api: widget.api)),
      icon: const Icon(Icons.add),
      label: const Text('Tambah kebiasaan'),
    ),
    body: SafeArea(
      child: ServerData<({List<Json> habits, List<Json> progress, Json counter})>(
        key: ValueKey((_day, _version)),
        load: () async {
          final values = await Future.wait([
            widget.api.records(_habits),
            widget.api.records(
              '$_habits/daily-progress',
              query: {'date': dayKey(_day)},
            ),
            widget.api.record(_counter),
          ]);
          final counter = values[2] as Json;
          unawaited(TimerNotices.habit(widget.api, counter));
          return (
            habits: values[0] as List<Json>,
            progress: values[1] as List<Json>,
            counter: counter,
          );
        },
        builder: (context, data, reload) {
          final current = data.counter['current'] as Json?;
          final latest = data.counter['latest'] as Json?;
          final tracked = {
            for (final row in data.progress)
              row['habitId']: row['trackedSeconds'] as int,
          };
          return RefreshIndicator(
            onRefresh: reload,
            child: ListView(
              physics: const AlwaysScrollableScrollPhysics(),
              padding: const EdgeInsets.fromLTRB(16, 8, 16, 96),
              children: [
                OutlinedButton.icon(
                  icon: const Icon(Icons.calendar_today),
                  label: Text(
                    MaterialLocalizations.of(context).formatMediumDate(_day),
                  ),
                  onPressed: () async {
                    final selected = await showDatePicker(
                      context: context,
                      initialDate: _day,
                      firstDate: DateTime(1900),
                      lastDate: localDay(DateTime.now()),
                    );
                    if (selected != null && mounted) {
                      setState(() => _day = selected);
                    }
                  },
                ),
                if (current != null)
                  Card(
                    child: ListTile(
                      leading: const Icon(Icons.timer),
                      title: Text('${current['name']} · Penghitung aktif'),
                      subtitle: Text(
                        'Mulai ${timeLabel(context, DateTime.parse(current['startedAt'] as String))}',
                      ),
                      trailing: IconButton(
                        tooltip: 'Selesaikan penghitung',
                        onPressed: _writing
                            ? null
                            : () => _timerAction(
                                '$_counter/${current['id']}/finish',
                                {},
                              ),
                        icon: const Icon(Icons.stop_circle_outlined),
                      ),
                    ),
                  ),
                if (current == null &&
                    latest?['counted'] == true &&
                    latest?['checkedIn'] != true)
                  Card(
                    child: ListTile(
                      leading: const Icon(Icons.check_circle_outline),
                      title: Text('Catat ${latest!['name']} sebagai selesai'),
                      onTap: _writing
                          ? null
                          : () => _timerAction(
                              '$_counter/${latest['id']}/check-in',
                              {},
                            ),
                    ),
                  ),
                Wrap(
                  spacing: 8,
                  children: [
                    ChoiceChip(
                      label: const Text('Aktif'),
                      selected: !_archived,
                      onSelected: (_) => setState(() => _archived = false),
                    ),
                    ChoiceChip(
                      label: const Text('Arsip'),
                      selected: _archived,
                      onSelected: (_) => setState(() => _archived = true),
                    ),
                  ],
                ),
                if (!data.habits.any((row) => row['archived'] == _archived))
                  const ListTile(
                    title: Text('Belum ada kebiasaan di daftar ini.'),
                  ),
                for (final habit in data.habits.where(
                  (row) => row['archived'] == _archived,
                ))
                  Card(
                    child: ListTile(
                      leading: Text(habit['emoji'] as String? ?? '•'),
                      title: Text(habit['name'] as String),
                      subtitle: Text(durationLabel(tracked[habit['id']] ?? 0)),
                      trailing: !(_archived || current != null)
                          ? IconButton(
                              tooltip: 'Mulai penghitung',
                              icon: const Icon(Icons.play_circle_outline),
                              onPressed: _writing
                                  ? null
                                  : () => _timerAction(_counter, {
                                      'habitId': habit['id'],
                                    }),
                            )
                          : null,
                      onTap: () => _navigate(
                        _HabitDetails(api: widget.api, habit: habit, day: _day),
                      ),
                    ),
                  ),
              ],
            ),
          );
        },
      ),
    ),
  );
}

class _HabitTemplates extends StatelessWidget {
  const _HabitTemplates({required this.api});
  final GoApi api;

  @override
  Widget build(BuildContext context) => Scaffold(
    appBar: AppBar(title: const Text('Templat kebiasaan')),
    body: ServerData<List<Json>>(
      load: () => api.records('$_habits/templates'),
      builder: (context, templates, _) => ListView(
        children: [
          for (final template in templates)
            ListTile(
              leading: Text(template['emoji'] as String? ?? '•'),
              title: Text((template['nameId'] ?? template['name']) as String),
              onTap: () async {
                final saved = await Navigator.of(context).push<bool>(
                  MaterialPageRoute(
                    builder: (_) => _HabitEditor(api: api, template: template),
                  ),
                );
                if (context.mounted && saved == true) Navigator.pop(context);
              },
            ),
        ],
      ),
    ),
  );
}

class _HabitDetails extends StatefulWidget {
  const _HabitDetails({
    required this.api,
    required this.habit,
    required this.day,
  });

  final GoApi api;
  final Json habit;
  final DateTime day;

  @override
  State<_HabitDetails> createState() => _HabitDetailsState();
}

class _HabitDetailsState extends State<_HabitDetails> {
  late final _path = '$_habits/${widget.habit['id']}';
  bool _busy = false;

  Future<Json?> _reminder() async {
    try {
      return await widget.api.record('$_path/reminder');
    } on ApiError catch (error) {
      if (error.status == 404) return null;
      rethrow;
    }
  }

  Future<void> _action(
    Future<Object?> Function() write,
    Future<void> Function() reload,
  ) async {
    if (_busy) return;
    setState(() => _busy = true);
    try {
      await write();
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
    appBar: AppBar(
      title: Text(widget.habit['name'] as String),
      actions: [
        IconButton(
          tooltip: 'Edit kebiasaan',
          icon: const Icon(Icons.edit),
          onPressed: () async {
            final saved = await Navigator.of(context).push<bool>(
              MaterialPageRoute(
                builder: (_) =>
                    _HabitEditor(api: widget.api, existing: widget.habit),
              ),
            );
            if (mounted && saved == true) Navigator.of(this.context).pop();
          },
        ),
      ],
    ),
    body: ServerData<({List<Json> logs, Json streak, Json goal, Json? reminder})>(
      load: () async {
        final results = await Future.wait([
          widget.api.records(
            '$_path/logs',
            query: {
              'from': dayKey(localDay(widget.day, -29)),
              'to': dayKey(widget.day),
            },
          ),
          widget.api.record(
            '$_path/streak',
            query: {'date': dayKey(widget.day)},
          ),
          widget.api.record('$_path/goal'),
          _reminder(),
        ]);
        return (
          logs: results[0] as List<Json>,
          streak: results[1] as Json,
          goal: results[2] as Json,
          reminder: results[3] as Json?,
        );
      },
      builder: (context, data, reload) {
        final date = dayKey(widget.day);
        final checked = data.logs.any((log) => log['date'] == date);
        final goal = data.goal['targetCount'] as int?;
        return ListView(
          padding: const EdgeInsets.all(16),
          children: [
            CheckboxListTile(
              title: Text('Selesai · $date'),
              value: checked,
              onChanged: _busy || widget.habit['archived'] == true
                  ? null
                  : (value) => _action(
                      () => widget.api.mutate(
                        value == true ? 'POST' : 'DELETE',
                        '$_path/logs/$date',
                        data: value == true ? {} : null,
                      ),
                      reload,
                    ),
            ),
            ListTile(
              title: const Text('Target mingguan'),
              subtitle: Text(
                goal == null
                    ? 'Belum diatur'
                    : '${data.goal['completedCount']} dari $goal hari',
              ),
              onTap: _busy
                  ? null
                  : () async {
                      final chosen = await showDialog<int>(
                        context: context,
                        builder: (dialog) => SimpleDialog(
                          title: const Text('Target dalam seminggu'),
                          children: [
                            for (var days = 1; days <= 7; days++)
                              SimpleDialogOption(
                                onPressed: () => Navigator.pop(dialog, days),
                                child: Text('$days hari'),
                              ),
                          ],
                        ),
                      );
                      if (mounted && chosen != null) {
                        await _action(
                          () => widget.api.mutate(
                            'PUT',
                            '$_path/goal',
                            data: {'targetCount': chosen},
                          ),
                          reload,
                        );
                      }
                    },
              trailing: goal == null
                  ? null
                  : IconButton(
                      tooltip: 'Hapus target',
                      onPressed: _busy
                          ? null
                          : () => _action(
                              () => widget.api.mutate('DELETE', '$_path/goal'),
                              reload,
                            ),
                      icon: const Icon(Icons.close),
                    ),
            ),
            ListTile(
              title: const Text('Pengingat'),
              subtitle: Text(
                data.reminder == null
                    ? 'Belum diatur'
                    : '${data.reminder!['localTime']} · ${data.reminder!['timezone']}',
              ),
              onTap: _busy
                  ? null
                  : () async {
                      final picked = await showTimePicker(
                        context: context,
                        initialTime: const TimeOfDay(hour: 8, minute: 0),
                      );
                      if (!mounted || picked == null) return;
                      final time =
                          '${picked.hour.toString().padLeft(2, '0')}:${picked.minute.toString().padLeft(2, '0')}';
                      await _action(
                        () => widget.api.mutate(
                          'PUT',
                          '$_path/reminder',
                          data: {'localTime': time},
                        ),
                        reload,
                      );
                    },
              trailing: data.reminder == null
                  ? null
                  : IconButton(
                      tooltip: 'Hapus pengingat',
                      onPressed: _busy
                          ? null
                          : () => _action(
                              () => widget.api.mutate(
                                'DELETE',
                                '$_path/reminder',
                              ),
                              reload,
                            ),
                      icon: const Icon(Icons.close),
                    ),
            ),
            ListTile(
              title: const Text('Riwayat 30 hari'),
              subtitle: Text('${data.logs.length} hari selesai'),
            ),
            for (final log in data.logs.reversed)
              ListTile(
                leading: const Icon(Icons.check),
                title: Text(log['date'] as String),
              ),
          ],
        );
      },
    ),
  );
}

class _HabitEditor extends StatefulWidget {
  const _HabitEditor({required this.api, this.existing, this.template});
  final GoApi api;
  final Json? existing;
  final Json? template;

  @override
  State<_HabitEditor> createState() => _HabitEditorState();
}

class _HabitEditorState extends State<_HabitEditor> {
  late final _data = widget.existing ?? widget.template ?? <String, Object?>{};
  late final _name = TextEditingController(
    text: (_data['nameId'] ?? _data['name']) as String?,
  );
  late final _emoji = TextEditingController(text: _data['emoji'] as String?);
  late final _minutes = TextEditingController(
    text: _data['dailyTargetMinutes']?.toString(),
  );
  late bool _daily = _data['frequency'] != 'WEEKLY';
  late bool _archived = _data['archived'] == true;
  late final _days = (_data['weekdays'] as String? ?? '')
      .split(',')
      .map(int.tryParse)
      .whereType<int>()
      .toSet();

  @override
  void dispose() {
    _name.dispose();
    _emoji.dispose();
    _minutes.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) => ServerForm(
    title: widget.existing == null ? 'Tambah kebiasaan' : 'Edit kebiasaan',
    save: () async {
      if (!_daily && _days.isEmpty) {
        throw const FormatException('Pilih setidaknya satu hari.');
      }
      await widget.api.saveRecord(_habits, {
        'name': _name.text.trim(),
        'emoji': _emoji.text.trim(),
        'color': _data['color'],
        'archived': _archived,
        'frequency': _daily ? 'DAILY' : 'WEEKLY',
        'weekdays': _daily ? null : (_days.toList()..sort()).join(','),
        'dailyTargetMinutes': int.tryParse(_minutes.text) ?? 0,
      }, widget.existing);
    },
    delete: widget.existing == null
        ? null
        : () => widget.api.deleteRecord(_habits, widget.existing!),
    fields: [
      TextFormField(
        controller: _name,
        maxLength: 200,
        decoration: const InputDecoration(labelText: 'Nama'),
        validator: (value) => value!.trim().isEmpty ? 'Wajib diisi' : null,
      ),
      TextFormField(
        controller: _emoji,
        maxLength: 16,
        decoration: const InputDecoration(labelText: 'Emoji'),
      ),
      TextFormField(
        controller: _minutes,
        keyboardType: TextInputType.number,
        decoration: const InputDecoration(labelText: 'Target harian (menit)'),
        validator: (value) {
          if (value == null || value.isEmpty) return null;
          final minutes = int.tryParse(value);
          return minutes == null || minutes < 0 || minutes > 1440
              ? 'Masukkan angka 0–1440'
              : null;
        },
      ),
      SwitchListTile(
        title: const Text('Setiap hari'),
        value: _daily,
        onChanged: (value) => setState(() => _daily = value),
      ),
      if (!_daily)
        Wrap(
          spacing: 8,
          children: [
            for (var i = 1; i <= 7; i++)
              FilterChip(
                label: Text(
                  const ['Sen', 'Sel', 'Rab', 'Kam', 'Jum', 'Sab', 'Min'][i -
                      1],
                ),
                selected: _days.contains(i),
                onSelected: (selected) =>
                    setState(() => selected ? _days.add(i) : _days.remove(i)),
              ),
          ],
        ),
      if (widget.existing != null)
        SwitchListTile(
          title: const Text('Arsipkan'),
          value: _archived,
          onChanged: (value) => setState(() => _archived = value),
        ),
    ],
  );
}
