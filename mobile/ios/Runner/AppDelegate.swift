import Flutter
import AVFoundation
import UIKit
import firebase_messaging
import workmanager_apple

@main
@objc class AppDelegate: FlutterAppDelegate, FlutterImplicitEngineDelegate {
  private var player: AVAudioPlayer?

  private func playEffect(_ name: String) {
    guard UserDefaults.standard.bool(forKey: "dayora-effects"),
          ["confirm", "phase", "page"].contains(name) else { return }
    let key = FlutterDartProject.lookupKey(forAsset: "assets/sounds/\(name).wav")
    guard let path = Bundle.main.path(forResource: key, ofType: nil) else { return }
    do {
      try AVAudioSession.sharedInstance().setCategory(.ambient)
      player?.stop()
      player = try AVAudioPlayer(contentsOf: URL(fileURLWithPath: path))
      player?.volume = 0.32
      player?.play()
    } catch {
      player = nil
    }
  }

  override func application(
    _ application: UIApplication,
    didFinishLaunchingWithOptions launchOptions: [UIApplication.LaunchOptionsKey: Any]?
  ) -> Bool {
    FLTFirebaseMessagingPlugin.configureNotificationCenterDelegate()
    WorkmanagerPlugin.setPluginRegistrantCallback { registry in
      GeneratedPluginRegistrant.register(with: registry)
    }
    WorkmanagerPlugin.registerBGProcessingTask(withIdentifier: "dev.agussuhardi.dayora.outbox")
    WorkmanagerPlugin.registerBGProcessingTask(withIdentifier: "dev.agussuhardi.dayora.activity")
    return super.application(application, didFinishLaunchingWithOptions: launchOptions)
  }

  func didInitializeImplicitFlutterEngine(_ engineBridge: FlutterImplicitEngineBridge) {
    GeneratedPluginRegistrant.register(with: engineBridge.pluginRegistry)
    let keepScreenOn = "dayora-keepScreenOn"
    UIApplication.shared.isIdleTimerDisabled = UserDefaults.standard.bool(forKey: keepScreenOn)
    let notices = TimerNotices()
    let timers = FlutterMethodChannel(name: "dayora/timers", binaryMessenger: engineBridge.applicationRegistrar.messenger())
    timers.setMethodCallHandler(notices.handle)
    let channel = FlutterMethodChannel(name: "dayora/device", binaryMessenger: engineBridge.applicationRegistrar.messenger())
    if #available(iOS 16.0, *) {
      let screenTime = ScreenTimeBridge()
      channel.setMethodCallHandler { [weak self] call, result in
        let args = call.arguments as? [String: Any]
        let account = args?["account"] as? String ?? ""
        switch call.method {
        case "timezone": result(TimeZone.current.identifier)
        case "displaySetting":
          guard let key = args?["key"] as? String, key == "keepScreenOn" || key == "effects" else {
            result(FlutterMethodNotImplemented)
            return
          }
          if let enabled = args?["enabled"] as? Bool {
            UserDefaults.standard.set(enabled, forKey: "dayora-\(key)")
            if key == "keepScreenOn" { UIApplication.shared.isIdleTimerDisabled = enabled }
            if key == "effects", !enabled { self?.player?.stop() }
          }
          result(UserDefaults.standard.bool(forKey: "dayora-\(key)"))
        case "playEffect":
          self?.playEffect(args?["name"] as? String ?? "")
          result(nil)
        case "focusConfiguration": result(screenTime.configuration(account))
        case "chooseScreenTimeApps": screenTime.choose(account, result: result)
        case "screenTimeDailyLimit":
          do {
            try screenTime.setDailyLimit(account, minutes: (args?["minutes"] as? NSNumber)?.intValue ?? 0)
            result(nil)
          } catch {
            result(FlutterError(code: "daily_limit_failed", message: error.localizedDescription, details: nil))
          }
        case "focusDeadline":
          do {
            try screenTime.apply(account, milliseconds: (args?["duration"] as? NSNumber)?.int64Value ?? 0)
            result(nil)
          } catch {
            result(FlutterError(code: "monitor_failed", message: error.localizedDescription, details: nil))
          }
        default: result(FlutterMethodNotImplemented)
        }
      }
    } else {
      channel.setMethodCallHandler { call, result in
        if call.method == "timezone" { result(TimeZone.current.identifier) }
        else { result(FlutterMethodNotImplemented) }
      }
    }
  }
}
