import 'dart:async';
import 'dart:convert';

import 'package:material_ui/material_ui.dart';

import 'account_screens.dart';
import 'activity_screen.dart';
import 'dayora_controller.dart';
import 'device_tools.dart';
import 'feature_support.dart';
import 'focus_screen.dart';
import 'habits_screen.dart';
import 'models.dart';
import 'schedule_screen.dart';
import 'task_organization_screen.dart';
import 'workspace_records_screen.dart';
import 'workspace_settings_screen.dart';

const defaultOrigin = String.fromEnvironment(
  'DAYORA_API_URL',
  defaultValue: 'https://dayora.mocking.my.id',
);

class SignInScreen extends StatefulWidget {
  const SignInScreen({super.key, required this.controller});
  final DayoraController controller;

  @override
  State<SignInScreen> createState() => _SignInScreenState();
}

class _SignInScreenState extends State<SignInScreen> {
  final _form = GlobalKey<FormState>();
  final _origin = TextEditingController(text: defaultOrigin);
  final _username = TextEditingController();
  final _password = TextEditingController();
  bool _showPassword = false;
  bool _showServer = false;
  bool _register = false;

  @override
  void dispose() {
    _origin.dispose();
    _username.dispose();
    _password.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    final controller = widget.controller;
    final theme = Theme.of(context);
    return Scaffold(
      body: SafeArea(
        child: Center(
          child: SingleChildScrollView(
            padding: const EdgeInsets.all(24),
            child: SizedBox(
              width: 420,
              child: Form(
                key: _form,
                child: AutofillGroup(
                  child: Column(
                    crossAxisAlignment: CrossAxisAlignment.stretch,
                    children: [
                      Align(
                        alignment: Alignment.centerLeft,
                        child: DecoratedBox(
                          decoration: BoxDecoration(
                            color: theme.colorScheme.primaryContainer,
                            borderRadius: BorderRadius.circular(20),
                          ),
                          child: Padding(
                            padding: const EdgeInsets.all(16),
                            child: Icon(
                              Icons.wb_sunny_outlined,
                              color: theme.colorScheme.onPrimaryContainer,
                            ),
                          ),
                        ),
                      ),
                      const SizedBox(height: 26),
                      Text('Dayora', style: theme.textTheme.titleMedium),
                      const SizedBox(height: 6),
                      Text(
                        _register
                            ? 'Buat akun Dayora'
                            : 'Masuk ke ruang kerjamu',
                        style: theme.textTheme.headlineLarge?.copyWith(
                          fontWeight: FontWeight.w700,
                          height: 1.12,
                        ),
                      ),
                      const SizedBox(height: 28),
                      TextFormField(
                        controller: _username,
                        autofillHints: const [AutofillHints.username],
                        textInputAction: TextInputAction.next,
                        decoration: const InputDecoration(
                          labelText: 'Nama pengguna',
                        ),
                        validator: _required,
                      ),
                      const SizedBox(height: 12),
                      TextFormField(
                        controller: _password,
                        autofillHints: const [AutofillHints.password],
                        obscureText: !_showPassword,
                        validator: _required,
                        onFieldSubmitted: (_) => _submit(),
                        decoration: InputDecoration(
                          labelText: 'Kata sandi',
                          suffixIcon: IconButton(
                            tooltip: _showPassword
                                ? 'Sembunyikan kata sandi'
                                : 'Tampilkan kata sandi',
                            onPressed: () =>
                                setState(() => _showPassword = !_showPassword),
                            icon: Icon(
                              _showPassword
                                  ? Icons.visibility_off_outlined
                                  : Icons.visibility_outlined,
                            ),
                          ),
                        ),
                      ),
                      const SizedBox(height: 16),
                      if (controller.notice case final notice?) ...[
                        NoticeCard(message: notice),
                        const SizedBox(height: 12),
                      ],
                      FilledButton(
                        onPressed: controller.busy ? null : _submit,
                        child: Text(
                          controller.busy
                              ? 'Memproses…'
                              : (_register ? 'Daftar' : 'Masuk'),
                        ),
                      ),
                      TextButton(
                        onPressed: controller.busy
                            ? null
                            : () => setState(() => _register = !_register),
                        child: Text(
                          _register ? 'Sudah punya akun' : 'Buat akun',
                        ),
                      ),
                      TextButton(
                        onPressed: () =>
                            setState(() => _showServer = !_showServer),
                        child: Text(
                          _showServer ? 'Sembunyikan server' : 'Ubah server',
                        ),
                      ),
                      if (_showServer)
                        TextFormField(
                          controller: _origin,
                          keyboardType: TextInputType.url,
                          autocorrect: false,
                          decoration: const InputDecoration(
                            labelText: 'Alamat server',
                          ),
                          validator: _required,
                        ),
                    ],
                  ),
                ),
              ),
            ),
          ),
        ),
      ),
    );
  }

  String? _required(String? text) =>
      text == null || text.trim().isEmpty ? 'Wajib diisi' : null;

  void _submit() {
    if (widget.controller.busy || !_form.currentState!.validate()) return;
    widget.controller.login(
      _origin.text,
      _username.text,
      _password.text,
      register: _register,
    );
  }
}

class WorkspaceScreen extends StatefulWidget {
  const WorkspaceScreen({super.key, required this.controller});
  final DayoraController controller;

  @override
  State<WorkspaceScreen> createState() => _WorkspaceScreenState();
}

class _WorkspaceScreenState extends State<WorkspaceScreen> {
  int _destination = 0;
  bool _inbox = false;

  @override
  Widget build(BuildContext context) {
    final state = widget.controller;
    final theme = Theme.of(context);
    final now = DateTime.now();
    final today = '${now.year}-${_two(now.month)}-${_two(now.day)}';
    final canEdit = !state.busy && state.workspace != null;
    final items = _destination == 0
        ? state.tasks.where((item) => item.task.dueDate == today).toList()
        : state.tasks
              .where((item) => !_inbox || item.task.dueDate == null)
              .toList();
    final needsReview = state.tasks
        .where(
          (item) =>
              item.change != null && item.change!.state != SendState.pending,
        )
        .length;
    final open = items.where((item) => !item.task.done).length;

    return Scaffold(
      appBar: AppBar(
        title: TextButton.icon(
          onPressed: state.busy ? null : () => _chooseWorkspace(context),
          icon: const Icon(Icons.layers_outlined),
          label: Text(
            state.workspace?.name ?? 'Ruang kerja',
            maxLines: 1,
            overflow: TextOverflow.ellipsis,
          ),
        ),
        actions: [
          IconButton(
            tooltip: 'Sinkronkan',
            onPressed: state.busy ? null : state.refresh,
            icon: const Icon(Icons.sync),
          ),
          PopupMenuButton<String>(
            tooltip: 'Menu akun',
            enabled: !state.busy,
            onSelected: (_) => state.logout(),
            itemBuilder: (_) => const [
              PopupMenuItem(value: 'logout', child: Text('Keluar')),
            ],
          ),
        ],
      ),
      body: _destination == 2
          ? _WorkspaceMenu(
              onOpen: canEdit ? _openCollection : null,
              onFeature: canEdit ? _openFeature : null,
              onLegacy: state.legacyEdits.isEmpty ? null : _showLegacy,
            )
          : SafeArea(
              bottom: false,
              child: RefreshIndicator(
                onRefresh: state.refresh,
                child: CustomScrollView(
                  physics: const AlwaysScrollableScrollPhysics(),
                  slivers: [
                    SliverToBoxAdapter(
                      child: Padding(
                        padding: const EdgeInsets.fromLTRB(20, 12, 20, 12),
                        child: Column(
                          crossAxisAlignment: CrossAxisAlignment.start,
                          children: [
                            if (_destination == 0)
                              Text(
                                MaterialLocalizations.of(context)
                                    .formatFullDate(now),
                                style: theme.textTheme.labelLarge?.copyWith(
                                  color: theme.colorScheme.primary,
                                ),
                              ),
                            const SizedBox(height: 4),
                            Text(
                              _destination == 0 ? 'Hari ini' : 'Tugas',
                              style: theme.textTheme.headlineLarge?.copyWith(
                                fontWeight: FontWeight.w800,
                              ),
                            ),
                            const SizedBox(height: 14),
                            if (state.busy) const LinearProgressIndicator(),
                            if (state.notice case final notice?) ...[
                              const SizedBox(height: 8),
                              NoticeCard(message: notice),
                            ],
                            if (needsReview > 0) ...[
                              const SizedBox(height: 8),
                              OutlinedButton.icon(
                                onPressed: () => setState(() {
                                  _destination = 1;
                                  _inbox = false;
                                }),
                                icon: const Icon(Icons.error_outline),
                                label: Text(
                                  '$needsReview perubahan perlu ditinjau',
                                ),
                              ),
                            ],
                            if (_destination == 0 && state.workspace != null)
                              _TodaySummary(
                                open: open,
                                hasInbox: state.tasks.any(
                                  (item) =>
                                      item.task.dueDate == null &&
                                      !item.task.done,
                                ),
                                openInbox: () => setState(() {
                                  _destination = 1;
                                  _inbox = true;
                                }),
                              ),
                            if (_destination == 0 && state.workspace != null)
                              Wrap(
                                spacing: 8,
                                children: [
                                  ActionChip(
                                    avatar: const Icon(Icons.timer_outlined),
                                    label: const Text('Fokus'),
                                    onPressed: canEdit
                                        ? () => _openFeature(_Feature.focus)
                                        : null,
                                  ),
                                  ActionChip(
                                    avatar: const Icon(Icons.calendar_today),
                                    label: const Text('Agenda'),
                                    onPressed: canEdit
                                        ? () => _openFeature(_Feature.agenda)
                                        : null,
                                  ),
                                ],
                              ),
                            if (_destination == 1)
                              Wrap(
                                spacing: 8,
                                children: [
                                  FilterChip(
                                    label: const Text('Semua tugas'),
                                    selected: !_inbox,
                                    onSelected: (_) =>
                                        setState(() => _inbox = false),
                                  ),
                                  FilterChip(
                                    label: const Text('Tanpa tanggal'),
                                    selected: _inbox,
                                    onSelected: (_) =>
                                        setState(() => _inbox = true),
                                  ),
                                ],
                              ),
                          ],
                        ),
                      ),
                    ),
                    if (items.isEmpty)
                      SliverFillRemaining(
                        hasScrollBody: false,
                        child: Center(
                          child: Padding(
                            padding: const EdgeInsets.fromLTRB(28, 12, 28, 84),
                            child: Column(
                              mainAxisSize: MainAxisSize.min,
                              children: [
                                Icon(
                                  Icons.task_alt_outlined,
                                  size: 34,
                                  color: theme.colorScheme.primary,
                                ),
                                const SizedBox(height: 12),
                                Text(
                                  state.workspace == null
                                      ? 'Ruang kerja belum tersedia'
                                      : _destination == 0
                                      ? 'Tidak ada tugas bertanggal hari ini'
                                      : 'Belum ada tugas',
                                  textAlign: TextAlign.center,
                                  style: theme.textTheme.titleMedium,
                                ),
                                if (_destination == 0 &&
                                    state.workspace != null)
                                  TextButton(
                                    onPressed: () => setState(() {
                                      _destination = 1;
                                      _inbox = false;
                                    }),
                                    child: const Text('Lihat semua tugas'),
                                  ),
                              ],
                            ),
                          ),
                        ),
                      )
                    else
                      SliverPadding(
                        padding: const EdgeInsets.fromLTRB(20, 0, 20, 92),
                        sliver: SliverList.separated(
                          itemCount: items.length,
                          separatorBuilder: (_, _) => const SizedBox(height: 8),
                          itemBuilder: (context, index) => _TaskTile(
                            item: items[index],
                            onTap: canEdit
                                ? () => _openItem(context, items[index])
                                : null,
                            onToggle: canEdit && items[index].change == null
                                ? () => state.toggle(items[index].task)
                                : null,
                          ),
                        ),
                      ),
                  ],
                ),
              ),
            ),
      floatingActionButton: state.workspace == null || _destination == 2
          ? null
          : FloatingActionButton.extended(
              onPressed: canEdit ? () => _edit(context) : null,
              icon: const Icon(Icons.add),
              label: const Text('Tambah tugas'),
            ),
      bottomNavigationBar: NavigationBar(
        selectedIndex: _destination,
        onDestinationSelected: (value) => setState(() {
          if (_destination != value) unawaited(playEffect(DayoraSound.page));
          _destination = value;
          if (value == 1) _inbox = false;
        }),
        destinations: const [
          NavigationDestination(
            icon: Icon(Icons.today_outlined),
            selectedIcon: Icon(Icons.today),
            label: 'Hari ini',
          ),
          NavigationDestination(
            icon: Icon(Icons.checklist_outlined),
            selectedIcon: Icon(Icons.checklist),
            label: 'Tugas',
          ),
          NavigationDestination(icon: Icon(Icons.more_horiz), label: 'Lainnya'),
        ],
      ),
    );
  }

  String _two(int value) => value.toString().padLeft(2, '0');

  Future<void> _openFeature(_Feature feature) async {
    final state = widget.controller;
    final workspace = state.workspace!;
    final api = state.workspaceApi;
    final tasks = state.tasks
        .where((item) => item.change == null)
        .map((item) => item.task)
        .toList();
    await Navigator.of(context).push<void>(
      MaterialPageRoute(
        builder: (route) {
          return ListenableBuilder(
            listenable: state,
            builder: (_, _) {
              if (!state.signedIn) {
                return const Scaffold(
                  body: Center(
                    child: Text('Sesi berakhir. Kembali untuk masuk kembali.'),
                  ),
                );
              }
              return switch (feature) {
                _Feature.agenda => ScheduleScreen(
                  controller: state,
                  workspace: workspace,
                  section: ScheduleSection.calendar,
                  openTask: (item) => _openItem(route, item),
                ),
                _Feature.time => ScheduleScreen(
                  controller: state,
                  workspace: workspace,
                  section: ScheduleSection.time,
                ),
                _Feature.habits => HabitsScreen(api: api),
                _Feature.focus => FocusScreen(
                  api: api,
                  workspace: workspace,
                  tasks: tasks,
                ),
                _Feature.sessions => FocusHistoryScreen(
                  api: api,
                  workspace: workspace,
                ),
                _Feature.analytics => AnalyticsScreen(
                  api: api,
                  workspace: workspace,
                ),
                _Feature.activity => ActivityScreen(api: api),
                _Feature.workspace => WorkspaceSettingsScreen(
                  api: api,
                  workspace: workspace,
                ),
                _Feature.settings => SettingsScreen(controller: state),
              };
            },
          );
        },
      ),
    );
    if (mounted) await state.refresh();
  }

  Future<void> _showLegacy() => showModalBottomSheet<void>(
    context: context,
    showDragHandle: true,
    builder: (sheet) => ListenableBuilder(
      listenable: widget.controller,
      builder: (context, _) {
        final controller = widget.controller;
        return SafeArea(
          child: ListView(
            padding: const EdgeInsets.all(16),
            children: [
              Text(
                'Perubahan dari Android lama',
                style: Theme.of(context).textTheme.titleLarge,
              ),
              for (final edit in controller.legacyEdits)
                ExpansionTile(
                  title: Text(edit.title),
                  subtitle: Text(switch (edit.state) {
                    'pending' => 'Menunggu sinkronisasi',
                    'conflict' => 'Versi server berubah',
                    'uncertain' => 'Hasil pengiriman perlu diperiksa',
                    _ => 'Perubahan perlu diperiksa',
                  }),
                  children: [
                    Padding(
                      padding: const EdgeInsets.all(12),
                      child: SelectableText(
                        _legacyPreview(edit.row['body'] as String),
                      ),
                    ),
                    if (edit.state != 'pending')
                      TextButton(
                        onPressed: controller.busy
                            ? null
                            : () async {
                                if (await confirmAction(
                                      sheet,
                                      'Buang salinan perubahan ini?',
                                      'Buang',
                                    ) &&
                                    sheet.mounted) {
                                  await controller.dismissLegacy(edit);
                                }
                              },
                        child: const Text('Buang salinan perubahan'),
                      ),
                  ],
                ),
            ],
          ),
        );
      },
    ),
  );

  String _legacyPreview(String body) {
    try {
      return const JsonEncoder.withIndent('  ').convert(jsonDecode(body));
    } on FormatException {
      return body;
    }
  }

  void _openCollection(WorkspaceCollection collection) {
    final controller = widget.controller;
    final workspace = controller.workspace!;
    final api = controller.workspaceApi;
    Navigator.of(context).push<void>(
      MaterialPageRoute(
        builder: (_) => WorkspaceRecordsScreen(
          controller: controller,
          api: api,
          workspace: workspace,
          collection: collection,
        ),
      ),
    );
  }

  Future<void> _chooseWorkspace(BuildContext context) async {
    final state = widget.controller;
    final selected = await showModalBottomSheet<Object>(
      context: context,
      showDragHandle: true,
      builder: (sheet) => SafeArea(
        child: ListView(
          shrinkWrap: true,
          padding: const EdgeInsets.fromLTRB(12, 0, 12, 12),
          children: [
            const ListTile(title: Text('Pilih ruang kerja')),
            for (final workspace in state.workspaces)
              ListTile(
                title: Text(workspace.name),
                trailing: workspace.id == state.workspace?.id
                    ? const Icon(Icons.check)
                    : null,
                onTap: () => Navigator.pop(sheet, workspace),
              ),
            ListTile(
              leading: const Icon(Icons.add),
              title: const Text('Buat ruang kerja'),
              onTap: () => Navigator.pop(sheet, 'create'),
            ),
          ],
        ),
      ),
    );
    if (!mounted) return;
    if (selected is Workspace) await state.select(selected);
    if (selected == 'create' && context.mounted) {
      final name = TextEditingController();
      try {
        await Navigator.of(context).push<bool>(
          MaterialPageRoute(
            builder: (_) => ServerForm(
              title: 'Buat ruang kerja',
              fields: [
                TextFormField(
                  controller: name,
                  maxLength: 120,
                  decoration: const InputDecoration(
                    labelText: 'Nama ruang kerja',
                  ),
                  validator: (value) =>
                      value!.trim().isEmpty ? 'Wajib diisi' : null,
                ),
              ],
              save: () => state.createWorkspace(name.text),
            ),
          ),
        );
      } finally {
        name.dispose();
      }
    }
  }

  Future<void> _edit(BuildContext context, [Task? task]) async {
    final value = await showModalBottomSheet<_TaskEditResult>(
      context: context,
      showDragHandle: true,
      isScrollControlled: true,
      builder: (_) => ListenableBuilder(
        listenable: widget.controller,
        builder: (_, _) => _EditTask(
          initial: task?.title,
          initialDate: task?.dueDate,
          initialNotes: task?.data['notes'] as String?,
          initialPriority: task?.priority ?? 'NONE',
          enabled: !widget.controller.busy,
        ),
      ),
    );
    if (value == null || !mounted) return;
    if (value.organize && task != null && context.mounted) {
      final state = widget.controller;
      await Navigator.of(context).push<void>(
        MaterialPageRoute(
          builder: (_) =>
              TaskOrganizationScreen(api: state.workspaceApi, task: task),
        ),
      );
      if (mounted) await state.refresh();
      return;
    }
    if (task == null) {
      setState(() {
        _destination = 1;
        _inbox = value.dueDate == null;
      });
    }
    await widget.controller.saveTask(
      value.title,
      dueDate: value.dueDate,
      notes: value.notes,
      priority: value.priority,
      existing: task,
    );
  }

  Future<void> _openItem(BuildContext context, TaskItem item) async {
    final change = item.change;
    if (change == null) return _edit(context, item.task);
    final discard = await showModalBottomSheet<bool>(
      context: context,
      showDragHandle: true,
      builder: (sheet) => SafeArea(
        child: SingleChildScrollView(
          padding: const EdgeInsets.fromLTRB(24, 0, 24, 24),
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.stretch,
            mainAxisSize: MainAxisSize.min,
            children: [
              Text(
                _sendLabel(change.state),
                style: Theme.of(sheet).textTheme.titleLarge,
              ),
              const SizedBox(height: 12),
              SelectableText('Edit di perangkat · ${item.task.title}'),
              if (item.server case final server?)
                Text('Versi server terakhir · ${server.title}'),
              const SizedBox(height: 16),
              if (change.state == SendState.pending)
                const Text('Edit ini akan dikirim saat koneksi kembali.'),
              if (change.state != SendState.pending)
                OutlinedButton(
                  onPressed: () => Navigator.pop(sheet, true),
                  child: const Text('Buang edit lokal ini'),
                ),
            ],
          ),
        ),
      ),
    );
    if (discard == true && mounted) await widget.controller.discard(change);
  }
}

enum _Feature {
  agenda('Agenda', Icons.event_outlined),
  habits('Kebiasaan', Icons.repeat),
  focus('Fokus', Icons.timer_outlined),
  sessions('Riwayat sesi', Icons.history),
  time('Catatan waktu', Icons.schedule),
  analytics('Analitik', Icons.insights),
  activity('Aktivitas', Icons.bar_chart),
  workspace('Pengaturan ruang kerja', Icons.layers_outlined),
  settings('Pengaturan', Icons.settings_outlined);

  const _Feature(this.title, this.icon);
  final String title;
  final IconData icon;
}

class _WorkspaceMenu extends StatelessWidget {
  const _WorkspaceMenu({
    required this.onOpen,
    required this.onFeature,
    required this.onLegacy,
  });

  final ValueChanged<WorkspaceCollection>? onOpen;
  final ValueChanged<_Feature>? onFeature;
  final VoidCallback? onLegacy;

  @override
  Widget build(BuildContext context) => SafeArea(
    child: ListView(
      padding: const EdgeInsets.all(20),
      children: [
        for (final collection in WorkspaceCollection.values)
          ListTile(
            leading: Icon(collection.icon),
            title: Text(collection.title),
            trailing: const Icon(Icons.chevron_right),
            enabled: onOpen != null,
            onTap: onOpen == null ? null : () => onOpen!(collection),
          ),
        for (final feature in _Feature.values)
          ListTile(
            leading: Icon(feature.icon),
            title: Text(feature.title),
            trailing: const Icon(Icons.chevron_right),
            enabled: onFeature != null,
            onTap: onFeature == null ? null : () => onFeature!(feature),
          ),
        if (onLegacy != null)
          ListTile(
            leading: const Icon(Icons.sync_problem),
            title: const Text('Perubahan dari Android lama'),
            onTap: onLegacy,
          ),
      ],
    ),
  );
}

class _TodaySummary extends StatelessWidget {
  const _TodaySummary({
    required this.open,
    required this.hasInbox,
    required this.openInbox,
  });
  final int open;
  final bool hasInbox;
  final VoidCallback openInbox;

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    final colors = theme.colorScheme;
    return Container(
      margin: const EdgeInsets.only(top: 10, bottom: 8),
      padding: const EdgeInsets.all(18),
      decoration: BoxDecoration(
        color: colors.primaryContainer,
        borderRadius: BorderRadius.circular(24),
      ),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Text(
            '$open tugas tersisa',
            style: theme.textTheme.titleLarge?.copyWith(
              color: colors.onPrimaryContainer,
              fontWeight: FontWeight.w700,
            ),
          ),
          if (hasInbox)
            TextButton.icon(
              onPressed: openInbox,
              icon: const Icon(Icons.inbox_outlined),
              label: const Text('Buka tugas tanpa tanggal'),
            ),
        ],
      ),
    );
  }
}

String _sendLabel(SendState state) => switch (state) {
  SendState.pending => 'Menunggu sinkronisasi',
  SendState.conflict => 'Perubahan perlu ditinjau',
  SendState.rejected => 'Server menolak perubahan',
};

class _TaskTile extends StatelessWidget {
  const _TaskTile({required this.item, this.onTap, this.onToggle});
  final TaskItem item;
  final VoidCallback? onTap;
  final VoidCallback? onToggle;

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    final task = item.task;
    final change = item.change;
    return Material(
      color: theme.colorScheme.surfaceContainerLow,
      borderRadius: BorderRadius.circular(16),
      clipBehavior: Clip.antiAlias,
      child: ListTile(
        minTileHeight: 64,
        onTap: onTap,
        leading: IconButton(
          tooltip: task.done ? 'Buka kembali tugas' : 'Selesaikan tugas',
          onPressed: onToggle,
          icon: Icon(
            task.done ? Icons.check_circle_outline : Icons.circle_outlined,
          ),
        ),
        title: Text(
          task.title,
          style: theme.textTheme.titleMedium?.copyWith(
            decoration: task.done ? TextDecoration.lineThrough : null,
          ),
        ),
        subtitle: change == null
            ? (task.dueDate == null
                  ? const Text('Tanpa tanggal')
                  : Text(task.dueDate!))
            : Text(
                _sendLabel(change.state),
                style: TextStyle(
                  color: change.state == SendState.pending
                      ? theme.colorScheme.onSurfaceVariant
                      : theme.colorScheme.error,
                ),
              ),
        trailing: const Icon(Icons.chevron_right),
      ),
    );
  }
}

typedef _TaskEditResult = ({
  String title,
  String? dueDate,
  String notes,
  String priority,
  bool organize,
});

class _EditTask extends StatefulWidget {
  const _EditTask({
    this.initial,
    this.initialDate,
    this.initialNotes,
    required this.initialPriority,
    required this.enabled,
  });
  final String? initial;
  final String? initialDate;
  final String? initialNotes;
  final String initialPriority;
  final bool enabled;

  @override
  State<_EditTask> createState() => _EditTaskState();
}

class _EditTaskState extends State<_EditTask> {
  late final _title = TextEditingController(text: widget.initial);
  late final _notes = TextEditingController(text: widget.initialNotes);
  late String _priority = widget.initialPriority;
  late DateTime? _date = DateTime.tryParse(widget.initialDate ?? "");

  @override
  void dispose() {
    _title.dispose();
    _notes.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    return SafeArea(
      child: SingleChildScrollView(
        padding: EdgeInsets.fromLTRB(
          24,
          0,
          24,
          24 + MediaQuery.viewInsetsOf(context).bottom,
        ),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.stretch,
          mainAxisSize: MainAxisSize.min,
          children: [
            Text(
              widget.initial == null ? 'Tambah tugas' : 'Edit tugas',
              style: Theme.of(context).textTheme.titleLarge,
            ),
            const SizedBox(height: 14),
            TextField(
              controller: _title,
              autofocus: true,
              maxLength: 240,
              textInputAction: TextInputAction.done,
              decoration: const InputDecoration(
                labelText: 'Judul tugas',
                counterText: '',
              ),
              onSubmitted: (_) => _submit(),
              onChanged: (_) => setState(() {}),
            ),
            const SizedBox(height: 10),
            TextField(
              controller: _notes,
              maxLines: 4,
              minLines: 1,
              maxLength: 8192,
              decoration: const InputDecoration(
                labelText: 'Catatan tugas',
                counterText: '',
              ),
            ),
            const SizedBox(height: 8),
            DropdownButtonFormField<String>(
              initialValue: _priority,
              decoration: const InputDecoration(labelText: 'Prioritas'),
              items: const [
                DropdownMenuItem(value: 'NONE', child: Text('Biasa')),
                DropdownMenuItem(value: 'LOW', child: Text('Rendah')),
                DropdownMenuItem(value: 'MEDIUM', child: Text('Sedang')),
                DropdownMenuItem(value: 'HIGH', child: Text('Tinggi')),
              ],
              onChanged: (value) => _priority = value ?? 'NONE',
            ),
            Wrap(
              spacing: 8,
              children: [
                ActionChip(
                  avatar: const Icon(Icons.event_outlined, size: 18),
                  label: Text(
                    _date == null
                        ? 'Atur tanggal'
                        : MaterialLocalizations.of(context)
                              .formatCompactDate(_date!),
                  ),
                  onPressed: _chooseDate,
                ),
                if (_date != null)
                  TextButton(
                    onPressed: () => setState(() => _date = null),
                    child: const Text('Hapus tanggal'),
                  ),
              ],
            ),
            const SizedBox(height: 16),
            FilledButton(
              onPressed: !widget.enabled || _title.text.trim().isEmpty
                  ? null
                  : _submit,
              child: const Text('Simpan'),
            ),
            if (widget.initial != null)
              TextButton(
                onPressed: !widget.enabled
                    ? null
                    : () => Navigator.pop(context, (
                        title: '',
                        dueDate: null as String?,
                        notes: '',
                        priority: 'NONE',
                        organize: true,
                      )),
                child: const Text('Proyek, label, dan status'),
              ),
          ],
        ),
      ),
    );
  }

  void _submit() {
    final title = _title.text.trim();
    if (widget.enabled && title.isNotEmpty) {
      final formatted = _date?.toIso8601String().split('T').first;
      Navigator.pop(context, (
        title: title,
        dueDate: formatted,
        notes: _notes.text,
        priority: _priority,
        organize: false,
      ));
    }
  }

  Future<void> _chooseDate() async {
    final min = DateTime(1900);
    final max = DateTime(2200, 12, 31);
    final value = _date;
    final picked = await showDatePicker(
      context: context,
      initialDate: value != null && !value.isBefore(min) && !value.isAfter(max)
          ? value
          : DateTime.now(),
      firstDate: min,
      lastDate: max,
    );
    if (picked != null && mounted) setState(() => _date = picked);
  }
}

class NoticeCard extends StatelessWidget {
  const NoticeCard({super.key, required this.message});
  final String message;

  @override
  Widget build(BuildContext context) {
    final colors = Theme.of(context).colorScheme;
    return Semantics(
      liveRegion: true,
      child: DecoratedBox(
        decoration: BoxDecoration(
          color: colors.secondaryContainer,
          borderRadius: BorderRadius.circular(16),
        ),
        child: Padding(
          padding: const EdgeInsets.all(12),
          child: Text(
            message,
            style: TextStyle(color: colors.onSecondaryContainer),
          ),
        ),
      ),
    );
  }
}
