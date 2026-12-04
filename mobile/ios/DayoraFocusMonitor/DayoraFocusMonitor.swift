import DeviceActivity
import ManagedSettings

final class DayoraFocusMonitor: DeviceActivityMonitor {
  override func intervalDidStart(for activity: DeviceActivityName) {
    super.intervalDidStart(for: activity)
    ScreenTimeQuota.updateShield(activity, blocked: false)
  }

  override func eventDidReachThreshold(_ event: DeviceActivityEvent.Name, activity: DeviceActivityName) {
    super.eventDidReachThreshold(event, activity: activity)
    guard event == ScreenTimeQuota.event else { return }
    ScreenTimeQuota.updateShield(activity, blocked: true)
  }

  override func intervalDidEnd(for activity: DeviceActivityName) {
    super.intervalDidEnd(for: activity)
    ScreenTimeQuota.updateShield(activity, blocked: false)
    guard activity.rawValue.hasPrefix("dayora-focus-"),
          let suffix = activity.rawValue.split(separator: "-").last,
          let slot = Int(suffix), (0..<8).contains(slot) else { return }
    ManagedSettingsStore(named: .init("dayora-focus-slot-\(slot)")).clearAllSettings()
  }
}
