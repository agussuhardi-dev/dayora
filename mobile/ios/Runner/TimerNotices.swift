import Flutter
import Foundation
import UserNotifications

final class TimerNotices {
  private let center = UNUserNotificationCenter.current()
  private let defaults = UserDefaults.standard

  func handle(_ call: FlutterMethodCall, result: @escaping FlutterResult) {
    switch call.method {
    case "permission":
      center.requestAuthorization(options: [.alert, .sound]) { granted, _ in
        DispatchQueue.main.async { result(granted) }
      }
    case "updateTimer":
      guard let data = call.arguments as? [String: Any], let kind = data["kind"] as? String,
            kind == "focus" || kind == "habit" else {
        result(FlutterError(code: "invalid_timer", message: nil, details: nil))
        return
      }
      update(kind: kind, data: data)
      result(nil)
    default:
      result(FlutterMethodNotImplemented)
    }
  }

  private func update(kind: String, data: [String: Any]) {
    let key = "dayora-timer-\(kind)"
    if data["clearDelivered"] as? Bool == true {
      center.removeDeliveredNotifications(withIdentifiers: [key])
    }
    let deadline = (data["deadline"] as? NSNumber)?.doubleValue ?? 0
    let remaining = deadline / 1000 - Date().timeIntervalSince1970
    guard let id = data["id"] as? String, data["localAlert"] as? Bool == true,
          remaining > 0, remaining <= 86_400 else {
      defaults.removeObject(forKey: key)
      center.removePendingNotificationRequests(withIdentifiers: [key])
      return
    }
    if let old = defaults.dictionary(forKey: key), old["id"] as? String == id,
       let priorDeadline = old["deadline"] as? Double, abs(priorDeadline - deadline) < 2000 {
      return
    }
    defaults.set(["id": id, "deadline": deadline], forKey: key)
    center.removePendingNotificationRequests(withIdentifiers: [key])
    let content = UNMutableNotificationContent()
    content.title = kind == "focus" ? "Sesi timer selesai" : "Target waktu kebiasaan tercapai"
    content.body = data["title"] as? String ?? "Dayora"
    content.sound = .default
    let trigger = UNTimeIntervalNotificationTrigger(timeInterval: max(1, remaining), repeats: false)
    center.add(UNNotificationRequest(identifier: key, content: content, trigger: trigger)) { error in
      if error != nil {
        DispatchQueue.main.async {
          if let current = self.defaults.dictionary(forKey: key), current["deadline"] as? Double == deadline {
            self.defaults.removeObject(forKey: key)
          }
        }
      }
    }
  }
}
