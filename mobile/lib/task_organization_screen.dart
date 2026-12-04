import 'package:material_ui/material_ui.dart';

import 'api.dart';
import 'feature_support.dart';
import 'models.dart';

class TaskOrganizationScreen extends StatefulWidget {
  const TaskOrganizationScreen({
    super.key,
    required this.api,
    required this.task,
  });
  final GoApi api;
  final Task task;

  @override
  State<TaskOrganizationScreen> createState() => _TaskOrganizationScreenState();
}

class _TaskOrganizationScreenState extends State<TaskOrganizationScreen> {
  late final _path = '/api/tasks/${widget.task.id}';
  late final _scope = '/api/workspaces/${widget.task.workspaceId}';
  bool _busy = false;

  Future<void> _write(
    Future<Object?> Function() action,
    Future<void> Function() reload, {
    bool close = false,
  }) async {
    if (_busy) return;
    setState(() => _busy = true);
    try {
      await action();
      if (!mounted) return;
      if (close) {
        Navigator.pop(context);
      } else {
        await reload();
      }
    } on Exception catch (error) {
      if (mounted) {
        ScaffoldMessenger.of(context)
            .showSnackBar(SnackBar(content: Text(requestError(error))));
      }
    } finally {
      if (mounted) setState(() => _busy = false);
    }
  }

  Future<String?> _select(String title, List<Json> choices, {String? empty}) =>
      showDialog<String>(
        context: context,
        builder: (dialog) => SimpleDialog(
          title: Text(title),
          children: [
            if (empty != null)
              SimpleDialogOption(
                onPressed: () => Navigator.pop(dialog, ''),
                child: Text(empty),
              ),
            for (final option in choices)
              SimpleDialogOption(
                onPressed: () => Navigator.pop(dialog, option['id'] as String),
                child: Text(option['name'] as String),
              ),
          ],
        ),
      );

  @override
  Widget build(BuildContext context) => Scaffold(
    appBar: AppBar(title: Text(widget.task.title)),
    body:
        ServerData<
          ({
            Json task,
            List<Json> projects,
            List<Json> statuses,
            List<Json> labels,
            List<Json> selected,
          })
        >(
          load: () async {
            final response = await Future.wait([
              widget.api.record(_path),
              widget.api.records('$_scope/projects'),
              widget.api.records('$_scope/task-statuses'),
              widget.api.records('$_scope/labels'),
              widget.api.records('$_path/labels'),
            ]);
            return (
              task: response[0] as Json,
              projects: response[1] as List<Json>,
              statuses: response[2] as List<Json>,
              labels: response[3] as List<Json>,
              selected: response[4] as List<Json>,
            );
          },
          builder: (context, data, reload) {
            final task = data.task;
            final revision = {'baseRevision': '${task['revision']}'};
            final project = data.projects
                .where((item) => item['id'] == task['projectId'])
                .firstOrNull;
            final status = data.statuses
                .where((item) => item['id'] == task['statusId'])
                .firstOrNull;
            final labels = {
              for (final item in data.selected) item['id'] as String,
            };
            return ListView(
              padding: const EdgeInsets.all(16),
              children: [
                ListTile(
                  title: const Text('Proyek'),
                  subtitle: Text(project?['name'] as String? ?? 'Tanpa proyek'),
                  onTap: _busy
                      ? null
                      : () async {
                          final chosen = await _select(
                            'Pilih proyek',
                            data.projects
                                .where((item) => item['archived'] != true)
                                .toList(),
                            empty: 'Tanpa proyek',
                          );
                          if (mounted && chosen != null) {
                            await _write(
                              () => widget.api.mutate(
                                'PUT',
                                '$_path/project',
                                query: revision,
                                data: {
                                  'projectId': chosen.isEmpty ? null : chosen,
                                },
                              ),
                              reload,
                            );
                          }
                        },
                ),
                ListTile(
                  title: const Text('Status'),
                  subtitle: Text(
                    status?['name'] as String? ?? '${task['status']}',
                  ),
                  onTap: _busy
                      ? null
                      : () async {
                          final chosen = await _select(
                            'Pilih status',
                            data.statuses
                                .where((item) => item['archived'] != true)
                                .toList(),
                          );
                          if (!mounted || chosen == null) return;
                          final completed =
                              data.statuses.firstWhere(
                                (item) => item['id'] == chosen,
                              )['category'] ==
                              'COMPLETED';
                          await _write(
                            () => widget.api.mutate(
                              'PUT',
                              _path,
                              query: revision,
                              data: {
                                'workspaceId': task['workspaceId'],
                                'title': task['title'],
                                'notes': task['notes'],
                                'priority': task['priority'],
                                'dueDate': task['dueDate'],
                                'statusId': chosen,
                                'completedAt': completed
                                    ? task['completedAt'] ??
                                          DateTime.now()
                                              .toUtc()
                                              .toIso8601String()
                                    : null,
                              },
                            ),
                            reload,
                          );
                        },
                ),
                const ListTile(title: Text('Label')),
                if (data.labels.isEmpty)
                  const ListTile(
                    subtitle: Text('Buat label di pengaturan ruang kerja.'),
                  ),
                for (final label in data.labels)
                  CheckboxListTile(
                    title: Text(label['name'] as String),
                    value: labels.contains(label['id']),
                    onChanged: _busy
                        ? null
                        : (selected) {
                            final id = label['id'] as String;
                            final next = {...labels};
                            if (selected == true) {
                              next.add(id);
                            } else {
                              next.remove(id);
                            }
                            _write(
                              () => widget.api.mutate(
                                'PUT',
                                '$_path/labels',
                                data: {'labelIds': next.toList()},
                              ),
                              reload,
                            );
                          },
                  ),
                TextButton(
                  onPressed: _busy
                      ? null
                      : () async {
                          if (await confirmAction(
                                context,
                                'Hapus tugas ini?',
                                'Hapus',
                              ) &&
                              mounted) {
                            await _write(
                              () => widget.api.mutate(
                                'DELETE',
                                _path,
                                query: revision,
                              ),
                              reload,
                              close: true,
                            );
                          }
                        },
                  child: const Text('Hapus tugas'),
                ),
              ],
            );
          },
        ),
  );
}
