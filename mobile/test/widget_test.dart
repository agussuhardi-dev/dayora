import 'package:dayora_mobile/api.dart';
import 'package:dayora_mobile/dayora_controller.dart';
import 'package:dayora_mobile/local_store.dart';
import 'package:dayora_mobile/main.dart';
import 'package:dayora_mobile/models.dart';
import 'package:dayora_mobile/screens.dart';
import 'package:dayora_mobile/workspace_records_screen.dart';
import 'package:flutter_markdown_plus/flutter_markdown_plus.dart';
import 'package:material_ui/material_ui.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:sqflite_common_ffi/sqflite_ffi.dart';

void main() {
  sqfliteFfiInit();

  testWidgets('Task without a date is accessible from Today', (tester) async {
    tester.view.devicePixelRatio = 1;
    tester.view.physicalSize = const Size(360, 640);
    addTearDown(tester.view.resetPhysicalSize);
    addTearDown(tester.view.resetDevicePixelRatio);
    final store = await tester.runAsync(
      () => LocalStore.open(
        factory: databaseFactoryFfi,
        filename: inMemoryDatabasePath,
      ),
    );
    addTearDown(store!.close);
    final controller = DayoraController(store)
      ..initialized = true
      ..workspace = const Workspace(id: 'test', name: 'Pribadi')
      ..tasks = [
        TaskItem(
          const Task({
            'id': '1',
            'title': 'Catatan tanpa tanggal',
            'workspaceId': 'test',
            'revision': 1,
          }),
          null,
          null,
        ),
      ];
    await tester.pumpWidget(
      MaterialApp(
        builder: (context, child) => MediaQuery(
          data: MediaQuery.of(context)
              .copyWith(textScaler: const TextScaler.linear(1.6)),
          child: child!,
        ),
        home: WorkspaceScreen(controller: controller),
      ),
    );
    await tester.tap(find.text('Buka tugas tanpa tanggal'));
    await tester.pumpAndSettle();
    expect(find.text('Catatan tanpa tanggal'), findsOneWidget);
    await tester.tap(find.text('Lainnya'));
    await tester.pumpAndSettle();
    expect(find.text('Catatan'), findsOneWidget);
    expect(find.text('Proyek'), findsOneWidget);
  });

  testWidgets('Restored app with no session offers sign-in', (tester) async {
    final store = await tester.runAsync(
      () => LocalStore.open(
        factory: databaseFactoryFfi,
        filename: inMemoryDatabasePath,
      ),
    );
    addTearDown(store!.close);
    final controller = DayoraController(store)..initialized = true;
    await tester.pumpWidget(DayoraApp(controller: controller));
    await tester.pumpAndSettle();
    expect(find.text('Masuk ke ruang kerjamu'), findsOneWidget);
    expect(find.text('Nama pengguna'), findsOneWidget);
  });

  testWidgets('Existing Markdown note can be previewed on a narrow screen', (
    tester,
  ) async {
    tester.view.devicePixelRatio = 1;
    tester.view.physicalSize = const Size(360, 640);
    addTearDown(tester.view.resetPhysicalSize);
    addTearDown(tester.view.resetDevicePixelRatio);
    final store = await tester.runAsync(
      () => LocalStore.open(
        factory: databaseFactoryFfi,
        filename: inMemoryDatabasePath,
      ),
    );
    addTearDown(store!.close);
    final controller = DayoraController(store);
    addTearDown(controller.dispose);
    final api = _NoteApi();
    addTearDown(api.close);
    await tester.pumpWidget(
      MaterialApp(
        home: WorkspaceRecordsScreen(
          controller: controller,
          api: api,
          workspace: const Workspace(id: 'test', name: 'Pribadi'),
          collection: WorkspaceCollection.notes,
        ),
      ),
    );
    await tester.pumpAndSettle();
    await tester.tap(find.text('Catatan kerja'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('Pratinjau'));
    await tester.pumpAndSettle();
    final preview = tester.widget<MarkdownBody>(find.byType(MarkdownBody));
    expect(preview.data, '# Agenda\n- Bahas rancangan');
    expect(find.text('Agenda', findRichText: true), findsOneWidget);
    expect(tester.takeException(), isNull);
  });
}

class _NoteApi extends GoApi {
  _NoteApi() : super(Uri.parse('https://example.test'));

  @override
  Future<List<WorkspaceRecord>> workspaceRecords(
    WorkspaceCollection collection,
    String workspace, {
    String search = '',
  }) async => const [
    WorkspaceRecord({
      'id': 'existing-note',
      'title': 'Catatan kerja',
      'body': '# Agenda\n- Bahas rancangan',
      'bodyFormat': 'MARKDOWN',
      'revision': 1,
    }),
  ];
}
