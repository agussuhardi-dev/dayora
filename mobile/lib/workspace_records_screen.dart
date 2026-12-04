import 'dart:async';

import 'package:flutter_markdown_plus/flutter_markdown_plus.dart';
import 'package:material_ui/material_ui.dart';

import 'api.dart';
import 'dayora_controller.dart';
import 'models.dart';

extension WorkspaceCollectionLabels on WorkspaceCollection {
  bool get isNotes => this == WorkspaceCollection.notes;
  String get title => isNotes ? 'Catatan' : 'Proyek';
  IconData get icon =>
      isNotes ? Icons.description_outlined : Icons.folder_outlined;
}

class WorkspaceRecordsScreen extends StatefulWidget {
  const WorkspaceRecordsScreen({
    super.key,
    required this.controller,
    required this.api,
    required this.workspace,
    required this.collection,
  });

  final DayoraController controller;
  final GoApi api;
  final Workspace workspace;
  final WorkspaceCollection collection;

  @override
  State<WorkspaceRecordsScreen> createState() => _WorkspaceRecordsScreenState();
}

class _WorkspaceRecordsScreenState extends State<WorkspaceRecordsScreen> {
  List<WorkspaceRecord> _records = [];
  String _search = '';
  String? _error;
  bool _loading = true;
  bool _archived = false;
  int _request = 0;
  Timer? _debounce;

  @override
  void initState() {
    super.initState();
    widget.controller.addListener(_sessionChanged);
    unawaited(_load());
  }

  @override
  void dispose() {
    widget.controller.removeListener(_sessionChanged);
    _debounce?.cancel();
    super.dispose();
  }

  void _sessionChanged() {
    if (!widget.controller.signedIn) {
      Navigator.of(context).popUntil((route) => route.isFirst);
    }
  }

  void _searchChanged(String query) {
    _search = query.trim();
    _request++;
    _debounce?.cancel();
    _debounce = Timer(const Duration(milliseconds: 300), _load);
  }

  Future<void> _load() async {
    _debounce?.cancel();
    final request = ++_request;
    setState(() {
      _loading = true;
      _error = null;
    });
    try {
      final records = await widget.api.workspaceRecords(
        widget.collection,
        widget.workspace.id,
        search: _search,
      );
      if (!mounted || request != _request) return;
      setState(() => _records = records);
    } on Exception catch (error) {
      if (!mounted || request != _request) return;
      setState(() => _error = _message(error));
    } finally {
      if (mounted && request == _request) setState(() => _loading = false);
    }
  }

  Future<void> _edit([WorkspaceRecord? existing]) async {
    await Navigator.of(context).push<void>(
      MaterialPageRoute(
        builder: (_) => _WorkspaceRecordEditor(
          api: widget.api,
          workspace: widget.workspace.id,
          collection: widget.collection,
          existing: existing,
        ),
      ),
    );
    if (mounted) await _load();
  }

  @override
  Widget build(BuildContext context) {
    final collection = widget.collection;
    final records = collection.isNotes
        ? _records
        : _records
              .where((record) => record.data['archived'] == _archived)
              .toList();

    return Scaffold(
      appBar: AppBar(title: Text(collection.title)),
      floatingActionButton: FloatingActionButton.extended(
        onPressed: _edit,
        icon: const Icon(Icons.add),
        label: Text('Tambah ${collection.title.toLowerCase()}'),
      ),
      body: SafeArea(
        child: RefreshIndicator(
          onRefresh: _load,
          child: ListView.builder(
            physics: const AlwaysScrollableScrollPhysics(),
            padding: const EdgeInsets.fromLTRB(20, 12, 20, 96),
            itemCount: records.length + 1,
            itemBuilder: (_, index) {
              if (index == 0) {
                return Column(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    if (collection.isNotes)
                      TextField(
                        maxLength: 240,
                        onChanged: _searchChanged,
                        decoration: const InputDecoration(
                          labelText: 'Cari catatan',
                          prefixIcon: Icon(Icons.search),
                          counterText: '',
                        ),
                      )
                    else
                      Wrap(
                        spacing: 8,
                        children: [
                          ChoiceChip(
                            label: const Text('Aktif'),
                            selected: !_archived,
                            onSelected: (_) =>
                                setState(() => _archived = false),
                          ),
                          ChoiceChip(
                            label: const Text('Arsip'),
                            selected: _archived,
                            onSelected: (_) => setState(() => _archived = true),
                          ),
                        ],
                      ),
                    const SizedBox(height: 12),
                    if (_loading) const LinearProgressIndicator(),
                    if (_error case final error?)
                      _RecordError(error, retry: _load)
                    else if (!_loading && records.isEmpty)
                      Padding(
                        padding: const EdgeInsets.all(16),
                        child: Text(
                          _search.isEmpty
                              ? '${collection.title} belum tersedia.'
                              : 'Tidak ada catatan yang cocok.',
                        ),
                      ),
                  ],
                );
              }

              final record = records[index - 1];
              final data = record.data;
              final subtitle = collection.isNotes
                  ? (data['body'] as String? ?? '').trim().split('\n').first
                  : '${data['completedTasks']} dari ${data['totalTasks']} tugas selesai';
              return Card(
                child: ListTile(
                  leading: Icon(collection.icon),
                  title: Text(_recordTitle(collection, record)),
                  subtitle: subtitle.isEmpty
                      ? null
                      : Text(
                          subtitle,
                          maxLines: 2,
                          overflow: TextOverflow.ellipsis,
                        ),
                  trailing: const Icon(Icons.chevron_right),
                  onTap: () => _edit(record),
                ),
              );
            },
          ),
        ),
      ),
    );
  }
}

class _WorkspaceRecordEditor extends StatefulWidget {
  const _WorkspaceRecordEditor({
    required this.api,
    required this.workspace,
    required this.collection,
    required this.existing,
  });

  final GoApi api;
  final String workspace;
  final WorkspaceCollection collection;
  final WorkspaceRecord? existing;

  @override
  State<_WorkspaceRecordEditor> createState() => _WorkspaceRecordEditorState();
}

class _WorkspaceRecordEditorState extends State<_WorkspaceRecordEditor> {
  final _form = GlobalKey<FormState>();
  late final _title = TextEditingController(
    text: _recordTitle(widget.collection, widget.existing),
  );
  late final _body = TextEditingController(
    text: widget.existing?.data['body'] as String?,
  );
  late final _color = TextEditingController(
    text: widget.existing?.data['color'] as String?,
  );
  late bool _markdown = widget.existing?.data['bodyFormat'] != 'PLAIN_TEXT';
  late bool _archived = widget.existing?.data['archived'] == true;
  bool _preview = false;
  bool _busy = false;
  String? _error;

  @override
  void dispose() {
    _title.dispose();
    _body.dispose();
    _color.dispose();
    super.dispose();
  }

  Future<void> _submit() async {
    if (_busy || !_form.currentState!.validate()) return;
    final data = widget.collection.isNotes
        ? <String, Object?>{
            'title': _title.text.trim(),
            'body': _body.text,
            'bodyFormat': _markdown ? 'MARKDOWN' : 'PLAIN_TEXT',
          }
        : <String, Object?>{
            'name': _title.text.trim(),
            'color': _color.text.trim().isEmpty ? null : _color.text.trim(),
            'archived': _archived,
          };
    await _mutate(
      () => widget.api.saveWorkspaceRecord(
        widget.collection,
        widget.workspace,
        data,
        existing: widget.existing,
      ),
    );
  }

  Future<void> _delete(WorkspaceRecord record) async {
    final confirmed = await showDialog<bool>(
      context: context,
      builder: (dialog) => AlertDialog(
        title: Text('Hapus ${widget.collection.title.toLowerCase()}?'),
        content: Text(_recordTitle(widget.collection, record)),
        actions: [
          TextButton(
            onPressed: () => Navigator.pop(dialog),
            child: const Text('Batal'),
          ),
          FilledButton(
            onPressed: () => Navigator.pop(dialog, true),
            child: const Text('Hapus'),
          ),
        ],
      ),
    );
    if (confirmed != true || !mounted) return;
    await _mutate(
      () => widget.api.deleteWorkspaceRecord(
        widget.collection,
        widget.workspace,
        record,
      ),
    );
  }

  Future<void> _mutate(Future<void> Function() write) async {
    if (_busy) return;
    FocusScope.of(context).unfocus();
    setState(() {
      _busy = true;
      _error = null;
    });
    try {
      await write();
      if (mounted) Navigator.pop(context);
    } on Exception catch (error) {
      if (!mounted) return;
      setState(() {
        _busy = false;
        _error = _message(error);
      });
    }
  }

  @override
  Widget build(BuildContext context) {
    final collection = widget.collection;
    final existing = widget.existing;
    final theme = Theme.of(context);
    return PopScope(
      canPop: !_busy,
      child: Scaffold(
        appBar: AppBar(
          title: Text(
            '${existing == null ? 'Tambah' : 'Edit'} ${collection.title.toLowerCase()}',
          ),
        ),
        body: SafeArea(
          child: Form(
            key: _form,
            child: ListView(
              padding: const EdgeInsets.all(20),
              children: [
                TextFormField(
                  controller: _title,
                  maxLength: collection.isNotes ? 240 : 160,
                  enabled: !_busy,
                  decoration: InputDecoration(
                    labelText: collection.isNotes ? 'Judul' : 'Nama proyek',
                  ),
                  validator: (value) =>
                      value!.trim().isEmpty ? 'Wajib diisi' : null,
                ),
                const SizedBox(height: 8),
                if (collection.isNotes) ...[
                  Wrap(
                    spacing: 8,
                    children: [
                      FilterChip(
                        label: const Text('Markdown'),
                        selected: _markdown,
                        onSelected: _busy
                            ? null
                            : (value) => setState(() {
                                _markdown = value;
                                _preview = false;
                              }),
                      ),
                      if (_markdown)
                        FilterChip(
                          label: const Text('Pratinjau'),
                          selected: _preview,
                          onSelected: _busy
                              ? null
                              : (value) => setState(() => _preview = value),
                        ),
                    ],
                  ),
                  const SizedBox(height: 8),
                  if (_preview)
                    MarkdownBody(
                      data: _body.text,
                      styleSheet: MarkdownStyleSheet(
                        p: theme.textTheme.bodyLarge,
                        h1: theme.textTheme.headlineMedium,
                        h2: theme.textTheme.headlineSmall,
                      ),
                      imageBuilder: (_, _, alt) => Text(alt ?? ''),
                    )
                  else
                    TextFormField(
                      controller: _body,
                      enabled: !_busy,
                      keyboardType: TextInputType.multiline,
                      minLines: 6,
                      maxLines: 14,
                      decoration: const InputDecoration(
                        labelText: 'Isi catatan',
                        alignLabelWithHint: true,
                      ),
                    ),
                ] else ...[
                  TextFormField(
                    controller: _color,
                    enabled: !_busy,
                    maxLength: 7,
                    decoration: const InputDecoration(
                      labelText: 'Warna (opsional)',
                      hintText: '#7561D8',
                    ),
                    validator: (value) =>
                        value!.trim().isEmpty ||
                            RegExp(r'^#[0-9a-fA-F]{6}$').hasMatch(value.trim())
                        ? null
                        : 'Gunakan format #RRGGBB',
                  ),
                  if (existing != null)
                    SwitchListTile(
                      title: const Text('Arsipkan proyek'),
                      value: _archived,
                      onChanged: _busy
                          ? null
                          : (value) => setState(() => _archived = value),
                    ),
                ],
                const SizedBox(height: 16),
                if (_error case final error?) _RecordError(error),
                FilledButton(
                  onPressed: _busy ? null : _submit,
                  child: Text(_busy ? 'Memproses…' : 'Simpan'),
                ),
                if (existing != null)
                  TextButton(
                    onPressed: _busy ? null : () => _delete(existing),
                    child: const Text('Hapus'),
                  ),
              ],
            ),
          ),
        ),
      ),
    );
  }
}

String _recordTitle(WorkspaceCollection collection, WorkspaceRecord? record) =>
    record?.data[collection.isNotes ? 'title' : 'name'] as String? ?? '';

String _message(Exception error) => switch (error) {
  ApiError(status: 401) => 'Sesi berakhir. Kembali untuk masuk lagi.',
  ApiError(status: 409) => 'Server menolak perubahan karena revisi atau data berbenturan. Periksa versi terbaru sebelum menyimpan kembali.',
  ApiError(status: 404) => 'Data sudah tidak tersedia. Muat ulang daftar.',
  ApiError(status: 400) => 'Server menolak data. Periksa kembali isian.',
  _ => 'Permintaan belum selesai. Periksa koneksi dan muat ulang daftar.',
};

class _RecordError extends StatelessWidget {
  const _RecordError(this.message, {this.retry});

  final String message;
  final VoidCallback? retry;

  @override
  Widget build(BuildContext context) => Semantics(
    liveRegion: true,
    child: Column(
      crossAxisAlignment: CrossAxisAlignment.start,
      children: [
        Text(
          message,
          style: TextStyle(color: Theme.of(context).colorScheme.error),
        ),
        if (retry != null)
          TextButton(onPressed: retry, child: const Text('Muat ulang')),
      ],
    ),
  );
}
