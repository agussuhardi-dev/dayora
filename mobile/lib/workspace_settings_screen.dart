import 'package:material_ui/material_ui.dart';

import 'api.dart';
import 'feature_support.dart';
import 'models.dart';

class WorkspaceSettingsScreen extends StatefulWidget {
  const WorkspaceSettingsScreen({
    super.key,
    required this.api,
    required this.workspace,
  });
  final GoApi api;
  final Workspace workspace;

  @override
  State<WorkspaceSettingsScreen> createState() =>
      _WorkspaceSettingsScreenState();
}

class _WorkspaceSettingsScreenState extends State<WorkspaceSettingsScreen> {
  bool _statuses = false;
  bool _writing = false;
  int _version = 0;

  String get _path =>
      '/api/workspaces/${widget.workspace.id}/${_statuses ? 'task-statuses' : 'labels'}';

  Future<void> _edit([Json? existing]) async {
    final updated = await Navigator.of(context).push<bool>(
      MaterialPageRoute(
        builder: (_) => _WorkspaceValueEditor(
          api: widget.api,
          path: _path,
          status: _statuses,
          existing: existing,
        ),
      ),
    );
    if (mounted && updated == true) setState(() => _version++);
  }

  Future<void> _action(
    String method,
    String path, {
    Json? data,
    String? prompt,
  }) async {
    if (_writing) return;
    if (prompt != null && !await confirmAction(context, prompt, 'Lanjutkan')) {
      return;
    }
    if (!mounted || _writing) return;
    setState(() => _writing = true);
    try {
      await widget.api.mutate(method, path, data: data);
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
    appBar: AppBar(title: const Text('Pengaturan ruang kerja')),
    floatingActionButton: FloatingActionButton.extended(
      onPressed: _writing ? null : _edit,
      icon: const Icon(Icons.add),
      label: Text(_statuses ? 'Tambah status' : 'Tambah label'),
    ),
    body: Column(
      children: [
        Wrap(
          spacing: 8,
          children: [
            ChoiceChip(
              label: const Text('Label'),
              selected: !_statuses,
              onSelected: (_) => setState(() => _statuses = false),
            ),
            ChoiceChip(
              label: const Text('Status tugas'),
              selected: _statuses,
              onSelected: (_) => setState(() => _statuses = true),
            ),
          ],
        ),
        Expanded(
          child: ServerData<List<Json>>(
            key: ValueKey((_statuses, _version)),
            load: () => widget.api.records(_path),
            builder: (context, records, reload) => RefreshIndicator(
              onRefresh: reload,
              child: ListView.builder(
                physics: const AlwaysScrollableScrollPhysics(),
                padding: const EdgeInsets.fromLTRB(12, 8, 12, 96),
                itemCount: records.isEmpty ? 1 : records.length,
                itemBuilder: (context, index) {
                  if (records.isEmpty) {
                    return const ListTile(title: Text('Belum ada data.'));
                  }
                  final item = records[index];
                  final path = '$_path/${item['id']}';
                  final archived = item['archived'] == true;
                  final defaultStatus = item['isDefault'] == true;
                  return ListTile(
                    leading: Icon(
                      _statuses ? Icons.checklist : Icons.label_outline,
                    ),
                    title: Text(item['name'] as String),
                    subtitle: _statuses
                        ? Text(
                            [
                              statusCategory(item['category'] as String),
                              if (defaultStatus) 'Bawaan',
                              if (archived) 'Arsip',
                            ].join(' · '),
                          )
                        : null,
                    onTap: _statuses && !_writing ? () => _edit(item) : null,
                    trailing: PopupMenuButton<String>(
                      enabled: !_writing,
                      onSelected: (action) {
                        switch (action) {
                          case 'delete':
                            _action(
                              'DELETE',
                              path,
                              prompt: 'Hapus ${item['name']}?',
                            );
                          case 'restore':
                            _action('POST', '$path/restore', data: {});
                          case 'archive':
                            _archive(path, item, records);
                          case 'up':
                            final ids = records
                                .map((item) => item['id'])
                                .toList();
                            final moved = ids.removeAt(index);
                            ids.insert(index - 1, moved);
                            _action(
                              'POST',
                              '$_path/reorder',
                              data: {'statusIds': ids},
                            );
                        }
                      },
                      itemBuilder: (_) => [
                        if (_statuses && index > 0)
                          const PopupMenuItem(
                            value: 'up',
                            child: Text('Geser ke atas'),
                          ),
                        if (_statuses && archived)
                          const PopupMenuItem(
                            value: 'restore',
                            child: Text('Pulihkan'),
                          ),
                        if (_statuses && !archived && !defaultStatus)
                          const PopupMenuItem(
                            value: 'archive',
                            child: Text('Arsipkan'),
                          ),
                        if (!defaultStatus)
                          const PopupMenuItem(
                            value: 'delete',
                            child: Text('Hapus'),
                          ),
                      ],
                    ),
                  );
                },
              ),
            ),
          ),
        ),
      ],
    ),
  );

  Future<void> _archive(String path, Json item, List<Json> records) async {
    final replacement = await showDialog<String>(
      context: context,
      builder: (dialog) => SimpleDialog(
        title: const Text('Pindahkan tugas ke status'),
        children: [
          for (final option in records.where(
            (option) =>
                option['category'] == item['category'] &&
                option['id'] != item['id'] &&
                option['archived'] != true,
          ))
            SimpleDialogOption(
              onPressed: () => Navigator.pop(dialog, option['id'] as String),
              child: Text(option['name'] as String),
            ),
          SimpleDialogOption(
            onPressed: () => Navigator.pop(dialog),
            child: const Text('Batal'),
          ),
        ],
      ),
    );
    if (mounted && replacement != null) {
      await _action(
        'POST',
        '$path/archive',
        data: {'replacementStatusId': replacement},
      );
    }
  }
}

String statusCategory(String category) => switch (category) {
  'STARTED' => 'Berjalan',
  'COMPLETED' => 'Selesai',
  'CANCELED' => 'Dibatalkan',
  _ => 'Akan dikerjakan',
};

class _WorkspaceValueEditor extends StatefulWidget {
  const _WorkspaceValueEditor({
    required this.api,
    required this.path,
    required this.status,
    this.existing,
  });
  final GoApi api;
  final String path;
  final bool status;
  final Json? existing;

  @override
  State<_WorkspaceValueEditor> createState() => _WorkspaceValueEditorState();
}

class _WorkspaceValueEditorState extends State<_WorkspaceValueEditor> {
  late final _name = TextEditingController(
    text: widget.existing?['name'] as String?,
  );
  late final _color = TextEditingController(
    text: widget.existing?['color'] as String? ?? '#7561D8',
  );
  late String _category =
      widget.existing?['category'] as String? ?? 'UNSTARTED';
  late bool _default = widget.existing?['isDefault'] == true;

  @override
  void dispose() {
    _name.dispose();
    _color.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) => ServerForm(
    title: widget.status ? 'Status tugas' : 'Label',
    save: () async {
      final existing = widget.existing;
      await widget.api.mutate(
        existing == null ? 'POST' : 'PATCH',
        existing == null ? widget.path : '${widget.path}/${existing['id']}',
        data: {
          'name': _name.text.trim(),
          'color': _color.text.trim(),
          if (widget.status) ...{'category': _category, 'isDefault': _default},
        },
      );
    },
    fields: [
      TextFormField(
        controller: _name,
        maxLength: widget.status ? 80 : 120,
        decoration: const InputDecoration(labelText: 'Nama'),
        validator: (value) => value!.trim().isEmpty ? 'Wajib diisi' : null,
      ),
      TextFormField(
        controller: _color,
        maxLength: 7,
        decoration: const InputDecoration(labelText: 'Warna'),
        validator: (value) => RegExp(r'^#[0-9a-fA-F]{6}$').hasMatch(value ?? '')
            ? null
            : 'Gunakan format #RRGGBB',
      ),
      if (widget.status) ...[
        DropdownButtonFormField<String>(
          initialValue: _category,
          decoration: const InputDecoration(labelText: 'Kategori'),
          items: [
            for (final category in [
              'UNSTARTED',
              'STARTED',
              'COMPLETED',
              'CANCELED',
            ])
              DropdownMenuItem(
                value: category,
                child: Text(statusCategory(category)),
              ),
          ],
          onChanged: widget.existing?['isDefault'] == true
              ? null
              : (value) => _category = value ?? 'UNSTARTED',
        ),
        SwitchListTile(
          title: const Text('Jadikan status bawaan'),
          value: _default,
          onChanged: widget.existing?['isDefault'] == true
              ? null
              : (value) => setState(() => _default = value),
        ),
      ],
    ],
  );
}
