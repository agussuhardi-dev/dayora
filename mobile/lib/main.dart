import 'dart:async';

import 'package:material_ui/material_ui.dart';

import 'background_sync.dart';
import 'dayora_controller.dart';
import 'local_store.dart';
import 'models.dart';
import 'screens.dart';

Future<void> main() async {
  WidgetsFlutterBinding.ensureInitialized();
  try {
    final controller = DayoraController(await LocalStore.open());
    runApp(DayoraApp(controller: controller));
    await BackgroundSync.initialize();
    unawaited(controller.initialize());
  } on Exception {
    runApp(
      const MaterialApp(
        home: Scaffold(
          body: Center(child: Text('Penyimpanan Dayora tidak dapat dibuka.')),
        ),
      ),
    );
  }
}

class DayoraApp extends StatefulWidget {
  const DayoraApp({super.key, required this.controller});

  final DayoraController controller;

  @override
  State<DayoraApp> createState() => _DayoraAppState();
}

class _DayoraAppState extends State<DayoraApp> with WidgetsBindingObserver {
  Timer? _poll;

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    _resume();
  }

  void _resume() {
    _poll?.cancel();
    _poll = Timer.periodic(const Duration(seconds: 25), (_) {
      final controller = widget.controller;
      if (controller.offline ||
          controller.legacyEdits.any((edit) => edit.state == 'pending') ||
          controller.tasks.any(
            (item) => item.change?.state == SendState.pending,
          )) {
        unawaited(controller.refresh());
      }
    });
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    if (state == AppLifecycleState.resumed) {
      _resume();
      unawaited(widget.controller.refresh());
    } else {
      _poll?.cancel();
      widget.controller.appLock.lock();
    }
  }

  @override
  void dispose() {
    _poll?.cancel();
    WidgetsBinding.instance.removeObserver(this);
    widget.controller.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) => ListenableBuilder(
    listenable: Listenable.merge([
      widget.controller,
      widget.controller.appLock,
    ]),
    builder: (context, _) => _buildApp(widget.controller),
  );

  Widget _buildApp(DayoraController controller) {
    final seed = Color(controller.appearanceAccent);
    ThemeData theme(Brightness brightness) {
      final scheme = ColorScheme.fromSeed(
        seedColor: seed,
        brightness: brightness,
      );
      return ThemeData(
        colorScheme: scheme,
        scaffoldBackgroundColor: scheme.surface,
        inputDecorationTheme: InputDecorationTheme(
          filled: true,
          fillColor: scheme.surfaceContainerLow,
          border: OutlineInputBorder(borderRadius: BorderRadius.circular(16)),
        ),
        filledButtonTheme: FilledButtonThemeData(
          style: FilledButton.styleFrom(
            minimumSize: const Size(48, 52),
            shape: RoundedRectangleBorder(
              borderRadius: BorderRadius.circular(16),
            ),
          ),
        ),
      );
    }

    return MaterialApp(
      title: 'Dayora',
      locale: const Locale('id'),
      supportedLocales: const [Locale('id')],
      localizationsDelegates: GlobalMaterialLocalizations.delegates,
      debugShowCheckedModeBanner: false,
      theme: theme(Brightness.light),
      darkTheme: theme(Brightness.dark),
      builder: (context, child) =>
          _AppLockGate(controller: controller, contents: child!),
      themeMode: switch (controller.appearanceTheme) {
        'light' => ThemeMode.light,
        'dark' => ThemeMode.dark,
        _ => ThemeMode.system,
      },
      home: !controller.initialized
          ? const Scaffold(body: Center(child: CircularProgressIndicator()))
          : controller.signedIn
          ? WorkspaceScreen(controller: controller)
          : SignInScreen(controller: controller),
    );
  }
}

class _AppLockGate extends StatelessWidget {
  const _AppLockGate({required this.controller, required this.contents});

  final DayoraController controller;
  final Widget contents;

  @override
  Widget build(BuildContext context) {
    final lock = controller.appLock;
    final covered =
        controller.initialized && controller.signedIn && lock.locked;
    return Stack(
      fit: StackFit.expand,
      children: [
        Offstage(
          offstage: covered,
          child: ExcludeFocus(excluding: covered, child: contents),
        ),
        if (covered)
          Material(
            color: Theme.of(context).colorScheme.surface,
            child: SafeArea(
              child: Center(
                child: SingleChildScrollView(
                  padding: const EdgeInsets.all(28),
                  child: Column(
                    mainAxisSize: MainAxisSize.min,
                    children: [
                      const Icon(Icons.lock_outline, size: 36),
                      const SizedBox(height: 16),
                      Text(
                        'Dayora terkunci',
                        style: Theme.of(context).textTheme.headlineSmall,
                      ),
                      if (lock.message case final message?) ...[
                        const SizedBox(height: 12),
                        Semantics(
                          liveRegion: true,
                          child: Text(message, textAlign: TextAlign.center),
                        ),
                      ],
                      const SizedBox(height: 18),
                      FilledButton(
                        onPressed: lock.busy ? null : lock.unlock,
                        child: Text(
                          lock.busy ? 'Memverifikasi…' : 'Buka Dayora',
                        ),
                      ),
                      TextButton(
                        onPressed: lock.busy || controller.busy
                            ? null
                            : controller.logout,
                        child: const Text('Keluar dari akun'),
                      ),
                    ],
                  ),
                ),
              ),
            ),
          ),
      ],
    );
  }
}
