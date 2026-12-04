import 'package:material_ui/material_ui.dart';

import 'api.dart';
import 'dayora_controller.dart';
import 'feature_support.dart';
import 'models.dart';

enum ScheduleSection {
  calendar('/api/calendar', 'Agenda', 'Jadwalkan'),
  time('/api/time-entries', 'Catatan waktu', 'Tambah waktu');

  const ScheduleSection(this.path, this.title, this.create);

  final String path;
  final String title;
  final String create;
  bool get isCalendar => this == calendar;
}

Future<List<Json>> calendarRange(
  GoApi api,
  String workspace,
  DateTime start,
  DateTime end,
) async {
  // The server accepts up to 168 elapsed hours even when a local week is longer.
  var cursor = start.toUtc();
  final stop = end.toUtc();
  final records = <String, Json>{};
  while (cursor.isBefore(stop)) {
    final window = cursor.add(const Duration(days: 7));
    final next = window.isBefore(stop) ? window : stop;
    final items = await api.records(
      '/api/calendar',
      query: _range(workspace, cursor, next),
    );
    for (final item in items) {
      records[item['id'] as String] = item;
    }
    cursor = next;
  }
  return records.values.toList()..sort(
    (a, b) =>
        DateTime.parse(a['startsAt'] as String)
            .compareTo(DateTime.parse(b['startsAt'] as String)),
  );
}

Map<String, String> _range(String workspace, DateTime start, DateTime end) => {
  'workspaceId': workspace,
  'from': start.toUtc().toIso8601String(),
  'to': end.toUtc().toIso8601String(),
};

class ScheduleScreen extends StatefulWidget {
  const ScheduleScreen({
    super.key,
    required this.controller,
    required this.workspace,
    required this.section,
    this.openTask,
  });

  final DayoraController controller;
  final Workspace workspace;
  final ScheduleSection section;
  final ValueChanged<TaskItem>? openTask;

  @override
  State<ScheduleScreen> createState() => _ScheduleScreenState();
}

class _ScheduleScreenState extends State<ScheduleScreen> {
  late final GoApi _api = widget.controller.workspaceApi;
  DateTime _day = localDay(DateTime.now());
  bool _week = false;
  int _version = 0;

  Future<void> _editor([Json? existing]) async {
    final result = await Navigator.of(context).push<bool>(
      MaterialPageRoute(
        builder: (_) => _ScheduleEditor(
          api: _api,
          workspace: widget.workspace.id,
          section: widget.section,
          day: _day,
          tasks: widget.controller.tasks.map((item) => item.task).toList(),
          existing: existing,
        ),
      ),
    );
    if (mounted && result == true) setState(() => _version++);
  }

  Future<void> _chooseDay() async {
    final chosen = await showDatePicker(
      context: context,
      initialDate: _day,
      firstDate: DateTime(1900),
      lastDate: DateTime(2200, 12, 31),
    );
    if (mounted && chosen != null) setState(() => _day = chosen);
  }

  @override
  Widget build(BuildContext context) {
    final calendar = widget.section.isCalendar;
    final span = _week || !calendar ? 7 : 1;
    final start = span == 7 ? localDay(_day, 1 - _day.weekday) : _day;
    final end = localDay(start, span);
    final locale = MaterialLocalizations.of(context);
    final label = span == 1
        ? locale.formatMediumDate(start)
        : '${locale.formatShortDate(start)} – ${locale.formatShortDate(localDay(end, -1))}';

    return Scaffold(
      appBar: AppBar(title: Text(widget.section.title)),
      floatingActionButton: FloatingActionButton.extended(
        onPressed: _editor,
        icon: const Icon(Icons.add),
        label: Text(widget.section.create),
      ),
      body: SafeArea(
        child: Column(
          children: [
            Padding(
              padding: const EdgeInsets.fromLTRB(12, 4, 12, 8),
              child: Row(
                children: [
                  IconButton(
                    tooltip: 'Periode sebelumnya',
                    onPressed: () =>
                        setState(() => _day = localDay(_day, -span)),
                    icon: const Icon(Icons.chevron_left),
                  ),
                  Expanded(
                    child: TextButton(
                      onPressed: _chooseDay,
                      child: Text(label, textAlign: TextAlign.center),
                    ),
                  ),
                  IconButton(
                    tooltip: 'Periode berikutnya',
                    onPressed: () =>
                        setState(() => _day = localDay(_day, span)),
                    icon: const Icon(Icons.chevron_right),
                  ),
                ],
              ),
            ),
            if (calendar)
              Padding(
                padding: const EdgeInsets.symmetric(horizontal: 16),
                child: Wrap(
                  spacing: 8,
                  children: [
                    ChoiceChip(
                      label: const Text('Hari'),
                      selected: !_week,
                      onSelected: (_) => setState(() => _week = false),
                    ),
                    ChoiceChip(
                      label: const Text('Minggu'),
                      selected: _week,
                      onSelected: (_) => setState(() => _week = true),
                    ),
                    ActionChip(
                      label: const Text('Hari ini'),
                      onPressed: () =>
                          setState(() => _day = localDay(DateTime.now())),
                    ),
                  ],
                ),
              ),
            Expanded(
              child: ServerData<List<Json>>(
                key: ValueKey((start, end, _version)),
                load: () => calendar
                    ? calendarRange(_api, widget.workspace.id, start, end)
                    : _api.records(
                        widget.section.path,
                        query: _range(widget.workspace.id, start, end),
                      ),
                builder: (context, records, reload) => ListenableBuilder(
                  listenable: widget.controller,
                  builder: (context, _) {
                    final tasks = widget.controller.tasks.where((item) {
                      final due = item.task.dueDate;
                      return calendar &&
                          item.task.workspaceId == widget.workspace.id &&
                          due != null &&
                          due.compareTo(dayKey(start)) >= 0 &&
                          due.compareTo(dayKey(end)) < 0;
                    }).toList();
                    final names = {
                      for (final item in widget.controller.tasks)
                        item.task.id: item.task.title,
                    };
                    return RefreshIndicator(
                      onRefresh: reload,
                      child: ListView(
                        physics: const AlwaysScrollableScrollPhysics(),
                        padding: const EdgeInsets.fromLTRB(16, 8, 16, 96),
                        children: [
                          if (records.isEmpty && tasks.isEmpty)
                            const ListTile(
                              title: Text('Belum ada jadwal pada periode ini.'),
                            ),
                          for (final record in records)
                            _ScheduleTile(
                              record: record,
                              calendar: calendar,
                              task: names[record['taskId']],
                              onTap: () => _editor(record),
                            ),
                          for (final item in tasks)
                            ListTile(
                              leading: Icon(
                                item.task.done
                                    ? Icons.task_alt
                                    : Icons.checklist_outlined,
                              ),
                              title: Text(item.task.title),
                              subtitle: Text('Tenggat ${item.task.dueDate}'),
                              onTap: widget.openTask == null
                                  ? null
                                  : () => widget.openTask!(item),
                            ),
                        ],
                      ),
                    );
                  },
                ),
              ),
            ),
          ],
        ),
      ),
    );
  }
}

class _ScheduleTile extends StatelessWidget {
  const _ScheduleTile({
    required this.record,
    required this.calendar,
    required this.task,
    required this.onTap,
  });

  final Json record;
  final bool calendar;
  final String? task;
  final VoidCallback onTap;

  @override
  Widget build(BuildContext context) {
    final block = record['kind'] == 'TIME_BLOCK';
    final start = DateTime.parse(
      record[calendar ? 'startsAt' : 'startedAt'] as String,
    );
    final end = DateTime.parse(
      record[calendar ? 'endsAt' : 'endedAt'] as String,
    );
    final manual = record['source'] == 'MANUAL';
    return Card(
      child: ListTile(
        leading: Icon(
          calendar
              ? (block ? Icons.timelapse : Icons.event_outlined)
              : Icons.schedule,
        ),
        title: Text(
          calendar
              ? record['title'] as String
              : task ?? (manual ? 'Waktu manual' : 'Sesi fokus'),
        ),
        subtitle: Text(
          [
            '${timeLabel(context, start)} – ${timeLabel(context, end)}',
            if (block) 'Blok waktu',
            if (calendar && task != null) task!,
            if (!calendar) durationLabel(record['durationSeconds'] as int),
          ].join('\n'),
        ),
        onTap: calendar || manual ? onTap : null,
      ),
    );
  }
}

class _ScheduleEditor extends StatefulWidget {
  const _ScheduleEditor({
    required this.api,
    required this.workspace,
    required this.section,
    required this.day,
    required this.tasks,
    this.existing,
  });

  final GoApi api;
  final String workspace;
  final ScheduleSection section;
  final DateTime day;
  final List<Task> tasks;
  final Json? existing;

  @override
  State<_ScheduleEditor> createState() => _ScheduleEditorState();
}

class _ScheduleEditorState extends State<_ScheduleEditor> {
  late final _title = TextEditingController(
    text: widget.existing?['title'] as String?,
  );
  late final _category = TextEditingController(
    text: widget.existing?['category'] as String?,
  );
  late bool _block = widget.existing?['kind'] == 'TIME_BLOCK';
  late String? _task = widget.existing?['taskId'] as String?;
  late DateTime _start = _initial(
    'startsAt',
    'startedAt',
    DateTime(widget.day.year, widget.day.month, widget.day.day, 9),
  );
  late DateTime _end = _initial(
    'endsAt',
    'endedAt',
    _start.add(const Duration(hours: 1)),
  );

  DateTime _initial(String calendar, String time, DateTime fallback) {
    final value =
        widget.existing?[widget.section.isCalendar ? calendar : time]
            as String?;
    return value == null ? fallback : DateTime.parse(value).toLocal();
  }

  @override
  void dispose() {
    _title.dispose();
    _category.dispose();
    super.dispose();
  }

  Future<void> _save() async {
    if (!_end.isAfter(_start)) {
      throw const FormatException('Waktu selesai harus setelah waktu mulai.');
    }
    final calendar = widget.section.isCalendar;
    await widget.api.saveRecord(widget.section.path, {
      'workspaceId': widget.workspace,
      'taskId': _task,
      if (calendar) ...{
        'title': _title.text.trim(),
        'kind': _block ? 'TIME_BLOCK' : 'EVENT',
        'timezone': widget.existing?['timezone'] ?? 'UTC',
        'category': _category.text.trim().isEmpty
            ? null
            : _category.text.trim(),
        'color': widget.existing?['color'],
        'projectId': widget.existing?['projectId'],
      },
      (calendar ? 'startsAt' : 'startedAt'): _start.toUtc().toIso8601String(),
      (calendar ? 'endsAt' : 'endedAt'): _end.toUtc().toIso8601String(),
    }, widget.existing);
  }

  @override
  Widget build(BuildContext context) => ServerForm(
    title: widget.existing == null
        ? widget.section.create
        : 'Edit ${widget.section.title.toLowerCase()}',
    save: _save,
    delete: widget.existing == null
        ? null
        : () => widget.api.deleteRecord(widget.section.path, widget.existing!),
    fields: [
      if (widget.section.isCalendar) ...[
        TextFormField(
          controller: _title,
          maxLength: 240,
          decoration: const InputDecoration(labelText: 'Judul'),
          validator: (value) => value!.trim().isEmpty ? 'Wajib diisi' : null,
        ),
        TextFormField(
          controller: _category,
          maxLength: 120,
          decoration: const InputDecoration(labelText: 'Kategori'),
        ),
        SwitchListTile(
          title: const Text('Blok waktu'),
          value: _block,
          onChanged: (value) => setState(() => _block = value),
        ),
      ],
      OutlinedButton.icon(
        onPressed: () async {
          final value = await pickLocalTime(context, _start);
          if (!mounted || value == null) return;
          setState(() {
            _end = value.add(_end.difference(_start));
            _start = value;
          });
        },
        icon: const Icon(Icons.schedule),
        label: Text('Mulai · ${timeLabel(context, _start)}'),
      ),
      OutlinedButton.icon(
        onPressed: () async {
          final value = await pickLocalTime(context, _end);
          if (mounted && value != null) setState(() => _end = value);
        },
        icon: const Icon(Icons.schedule),
        label: Text('Selesai · ${timeLabel(context, _end)}'),
      ),
      DropdownButtonFormField<String>(
        isExpanded: true,
        initialValue: _task ?? '',
        decoration: const InputDecoration(labelText: 'Tugas terkait'),
        items: [
          const DropdownMenuItem(value: '', child: Text('Tanpa tugas')),
          if (_task != null && !widget.tasks.any((task) => task.id == _task))
            DropdownMenuItem(value: _task, child: const Text('Tugas tertaut')),
          for (final task in widget.tasks)
            DropdownMenuItem(
              value: task.id,
              child: Text(task.title, overflow: TextOverflow.ellipsis),
            ),
        ],
        onChanged: (value) =>
            setState(() => _task = value == '' ? null : value),
      ),
    ],
  );
}
