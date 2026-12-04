import 'dart:io';

import 'package:material_ui/material_ui.dart';

import 'api.dart';
import 'device_tools.dart';
import 'feature_support.dart';
import 'models.dart';

class ActivityScreen extends StatefulWidget {
  const ActivityScreen({super.key, required this.api});
  final GoApi api;

  @override
  State<ActivityScreen> createState() => _ActivityScreenState();
}

class _ActivityScreenState extends State<ActivityScreen> {
  DateTime _day = localDay(DateTime.now());

  @override
  Widget build(BuildContext context) => Scaffold(
    appBar: AppBar(title: const Text('Aktivitas')),
    body: Column(
      children: [
        ListTile(
          leading: const Icon(Icons.calendar_today),
          title: Text(MaterialLocalizations.of(context).formatMediumDate(_day)),
          onTap: () async {
            final date = await showDatePicker(
              context: context,
              initialDate: _day,
              firstDate: DateTime(2000),
              lastDate: localDay(DateTime.now()),
            );
            if (mounted && date != null) setState(() => _day = date);
          },
        ),
        if (Platform.isAndroid)
          ListTile(
            leading: const Icon(Icons.phone_android),
            title: const Text('Penggunaan perangkat Android ini'),
            onTap: () => Navigator.of(context).push<void>(
              MaterialPageRoute(builder: (_) => _LocalUsage(day: _day)),
            ),
          ),
        Expanded(
          child: ServerData<({Json report, Json timeline})>(
            key: ValueKey(_day),
            load: () async {
              final from = _day.toUtc().toIso8601String();
              final to = localDay(_day, 1).toUtc().toIso8601String();
              final timezone = await deviceTimezone();
              final values = await Future.wait([
                widget.api.record(
                  '/api/activity/report',
                  query: {
                    'from': dayKey(_day),
                    'to': dayKey(_day),
                    'timezone': timezone,
                  },
                ),
                widget.api.record(
                  '/api/activity/timeline',
                  query: {'from': from, 'to': to, 'size': '25'},
                ),
              ]);
              return (report: values[0], timeline: values[1]);
            },
            builder: (context, data, reload) {
              final total = object(data.report['total']);
              final targets = objects(data.report['targets']);
              final timeline = objects(data.timeline['items']);
              return RefreshIndicator(
                onRefresh: reload,
                child: ListView(
                  physics: const AlwaysScrollableScrollPhysics(),
                  padding: const EdgeInsets.all(12),
                  children: [
                    ListTile(
                      title: const Text('Waktu layar tersinkron'),
                      trailing: Text(_millis(total['totalMillis'])),
                    ),
                    ListTile(
                      title: const Text('Saat fokus'),
                      trailing: Text(_millis(total['focusMillis'])),
                    ),
                    ListTile(
                      title: const Text('Percobaan aplikasi diblokir'),
                      trailing: Text('${total['blockedAttempts']}'),
                    ),
                    for (final row in targets.take(15))
                      ListTile(
                        leading: const Icon(Icons.apps),
                        title: Text(row['key'] as String),
                        trailing: Text(
                          _millis(object(row['time'])['totalMillis']),
                        ),
                      ),
                    const Divider(),
                    if (timeline.isEmpty)
                      const ListTile(
                        title: Text('Belum ada aktivitas tersinkron.'),
                      ),
                    for (final event in timeline)
                      ListTile(
                        title: Text(event['target'] as String),
                        subtitle: Text(
                          timeLabel(
                            context,
                            DateTime.parse(event['startedAt'] as String),
                          ),
                        ),
                        trailing: Text(
                          _millis(object(event['time'])['totalMillis']),
                        ),
                      ),
                  ],
                ),
              );
            },
          ),
        ),
      ],
    ),
  );
}

String _millis(Object? millis) =>
    durationLabel(((millis as int?) ?? 0) ~/ 1000);

class _LocalUsage extends StatefulWidget {
  const _LocalUsage({required this.day});
  final DateTime day;

  @override
  State<_LocalUsage> createState() => _LocalUsageState();
}

class _LocalUsageState extends State<_LocalUsage> with WidgetsBindingObserver {
  int _revision = 0;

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
    if (state == AppLifecycleState.resumed) setState(() => _revision++);
  }

  @override
  Widget build(BuildContext context) => Scaffold(
    appBar: AppBar(title: const Text('Penggunaan perangkat ini')),
    body: ServerData<({List<Json>? rows})>(
      key: ValueKey(_revision),
      load: () async =>
          (rows: await androidUsage(widget.day, localDay(widget.day, 1))),
      builder: (context, data, reload) => RefreshIndicator(
        onRefresh: reload,
        child: ListView(
          physics: const AlwaysScrollableScrollPhysics(),
          padding: const EdgeInsets.all(16),
          children: [
            if (data.rows == null)
              FilledButton(
                onPressed: openUsageSettings,
                child: const Text('Berikan akses penggunaan'),
              )
            else if (data.rows!.isEmpty)
              const ListTile(
                title: Text('Belum ada statistik penggunaan untuk hari ini.'),
              )
            else
              for (final row in data.rows!)
                ListTile(
                  title: Text(row['package'] as String),
                  trailing: Text(_millis(row['milliseconds'])),
                ),
          ],
        ),
      ),
    ),
  );
}
