import 'dart:convert';

typedef Json = Map<String, Object?>;

Json object(Object? value) => Map<String, Object?>.from(value as Map);
List<Json> objects(Object? value) => (value as List).map(object).toList();

class Workspace {
  const Workspace({required this.id, required this.name});

  factory Workspace.fromJson(Json json) =>
      Workspace(id: json['id'] as String, name: json['name'] as String);

  final String id;
  final String name;
  Json toJson() => {'id': id, 'name': name};
}

enum WorkspaceCollection { notes, projects }

class WorkspaceRecord {
  const WorkspaceRecord(this.data);

  final Json data;

  String get id => data['id'] as String;
  int get revision => data['revision'] as int;
}

class Task {
  const Task(this.data);

  final Json data;
  String get id => data['id'] as String;
  String get workspaceId => data['workspaceId'] as String;
  String get title => data['title'] as String;
  int get revision => data['revision'] as int;
  String get priority => data['priority'] as String? ?? 'NONE';
  String? get dueDate => data['dueDate'] as String?;
  String get status => data['status'] as String? ?? 'TODO';
  bool get done => status == 'DONE';

  Task withTitle(String title) => Task({...data, 'title': title});

  Task toggled() => Task({
    ...data,
    'status': done ? 'TODO' : 'DONE',
    'statusId': null,
    'completedAt': done ? null : DateTime.now().toUtc().toIso8601String(),
  });
}

enum SendState { pending, conflict, rejected }

class TaskChange {
  const TaskChange({
    required this.operationId,
    required this.task,
    required this.state,
  });

  factory TaskChange.fromRow(Json row) => TaskChange(
    operationId: row['operation_id'] as String,
    task: Task(object(jsonDecode(row['payload'] as String))),
    state: SendState.values.byName(row['state'] as String),
  );

  final String operationId;
  final Task task;
  final SendState state;

  Json toWire() => {
    'operationId': operationId,
    'entityType': 'TASK',
    'entityId': task.id,
    'baseRevision': task.revision,
    'action': 'UPSERT',
    'payload': {
      'title': task.title,
      'workspaceId': task.workspaceId,
      'notes': task.data['notes'],
      'priority': task.priority,
      'dueDate': task.dueDate,
      'completedAt': task.data['completedAt'],
      'status': task.status,
      'statusId': task.data['statusId'],
      // The project is retained by Go when this field is omitted.
    },
  };
}

class TaskItem {
  const TaskItem(this.task, this.change, this.server);

  final Task task;
  final TaskChange? change;
  final Task? server;
}
