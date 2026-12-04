import DeviceActivity
import FamilyControls
import Flutter
import ManagedSettings
import SwiftUI
import UIKit

@available(iOS 16.0, *)
@MainActor final class ScreenTimeBridge {
  private let defaults = UserDefaults.standard
  private let center = DeviceActivityCenter()
  private let activeKey = "dayora-screen-time-activity"
  private let expiryKey = "dayora-screen-time-expiry"
  private let slotKey = "dayora-screen-time-slot"

  var monitorInstalled: Bool {
    guard let plugins = Bundle.main.builtInPlugInsURL else { return false }
    return FileManager.default.fileExists(atPath: plugins.appendingPathComponent("DayoraFocusMonitor.appex").path)
  }

  private func selection(_ account: String) -> FamilyActivitySelection {
    guard let data = defaults.data(forKey: "dayora-screen-time:\(account)"),
          let selected = try? PropertyListDecoder().decode(FamilyActivitySelection.self, from: data) else {
      return FamilyActivitySelection()
    }
    return selected
  }

  func configuration(_ account: String) -> [String: Any] {
    let selected = selection(account)
    let count = selected.applicationTokens.count + selected.categoryTokens.count + selected.webDomainTokens.count
    return ["enabled": monitorInstalled && AuthorizationCenter.shared.authorizationStatus == .approved,
            "installed": monitorInstalled, "selectedCount": count,
            "quotaAvailable": ScreenTimeQuota.available,
            "dailyMinutes": dailyMinutes(account)]
  }

  private func dailyMinutes(_ account: String) -> Int {
    guard let quota = ScreenTimeQuota.current(), quota.account == account else { return 0 }
    return quota.minutes
  }

  func setDailyLimit(_ account: String, minutes: Int) throws {
    if minutes == 0 && !ScreenTimeQuota.available { return }
    let selected = selection(account)
    if minutes > 0 {
      guard (1...1439).contains(minutes), !account.isEmpty, monitorInstalled,
            AuthorizationCenter.shared.authorizationStatus == .approved,
            !selected.applicationTokens.isEmpty || !selected.categoryTokens.isEmpty || !selected.webDomainTokens.isEmpty else {
        throw NSError(domain: "DayoraScreenTime", code: 1, userInfo: [
          NSLocalizedDescriptionKey: "Pilih aplikasi di Screen Time sebelum mengatur batas harian."
        ])
      }
    }
    let quota = minutes == 0 ? nil : ScreenTimeQuota(account: account,
      identifier: "dayora-quota-\(UUID().uuidString)", selection: selected, minutes: minutes)
    if let old = try ScreenTimeQuota.replace(with: quota) {
      center.stopMonitoring([DeviceActivityName(old.identifier)])
    }
    guard let quota else { return }
    let schedule = DeviceActivitySchedule(
      intervalStart: DateComponents(hour: 0, minute: 0),
      intervalEnd: DateComponents(hour: 23, minute: 59, second: 59), repeats: true)
    let event = DeviceActivityEvent(
      applications: selected.applicationTokens, categories: selected.categoryTokens,
      webDomains: selected.webDomainTokens, threshold: DateComponents(minute: minutes))
    do {
      try center.startMonitoring(DeviceActivityName(quota.identifier), during: schedule, events: [ScreenTimeQuota.event: event])
    } catch {
      _ = try? ScreenTimeQuota.replace(with: nil)
      throw error
    }
  }

  func choose(_ account: String, result: @escaping FlutterResult) {
    guard monitorInstalled else {
      result(FlutterError(code: "monitor_missing", message: "Screen Time monitor is unavailable", details: nil))
      return
    }
    Task { @MainActor in
      do {
        try await AuthorizationCenter.shared.requestAuthorization(for: .individual)
        guard let scene = UIApplication.shared.connectedScenes.compactMap({ $0 as? UIWindowScene })
          .first(where: { $0.activationState == .foregroundActive }),
          let root = scene.keyWindow?.rootViewController else {
          result(FlutterError(code: "window_missing", message: "The Dayora window is unavailable", details: nil))
          return
        }
        var presenter = root
        while let next = presenter.presentedViewController { presenter = next }
        let picker = DayoraFamilyPicker(initial: selection(account)) { value in
          if let value {
            do {
              try self.setDailyLimit(account, minutes: 0)
              self.defaults.set(try PropertyListEncoder().encode(value), forKey: "dayora-screen-time:\(account)")
              self.clear()
            } catch {
              presenter.dismiss(animated: true)
              result(FlutterError(code: "selection_failed", message: error.localizedDescription, details: nil))
              return
            }
          }
          presenter.dismiss(animated: true)
          result(nil)
        }
        let host = UIHostingController(rootView: picker)
        host.modalPresentationStyle = .fullScreen
        presenter.present(host, animated: true)
      } catch {
        result(FlutterError(code: "authorization_failed", message: error.localizedDescription, details: nil))
      }
    }
  }

  func apply(_ account: String, milliseconds: Int64) throws {
    if milliseconds <= 0 { clear(); return }
    guard monitorInstalled, AuthorizationCenter.shared.authorizationStatus == .approved else {
      clear()
      return
    }
    let selected = selection(account)
    guard !selected.applicationTokens.isEmpty || !selected.categoryTokens.isEmpty || !selected.webDomainTokens.isEmpty else {
      clear()
      return
    }
    let now = Date()
    let end = now.addingTimeInterval(Double(min(milliseconds, 86_400_000)) / 1000)
    if defaults.string(forKey: activeKey) != nil && abs(defaults.double(forKey: expiryKey) - end.timeIntervalSince1970) < 10 {
      return
    }
    clear()
    // Begin within an already open interval so even a short timer can have a release boundary.
    let calendar = Calendar.current
    let fields: Set<Calendar.Component> = [.year, .month, .day, .hour, .minute, .second]
    let schedule = DeviceActivitySchedule(
      intervalStart: calendar.dateComponents(fields, from: now.addingTimeInterval(-16 * 60)),
      intervalEnd: calendar.dateComponents(fields, from: end), repeats: false
    )
    let slot = (defaults.integer(forKey: slotKey) + 1) % 8
    let identifier = "dayora-focus-\(UUID().uuidString)-\(slot)"
    // Persist the identifier before starting monitoring so a restart can always clear this store.
    defaults.set(identifier, forKey: activeKey)
    defaults.set(end.timeIntervalSince1970, forKey: expiryKey)
    defaults.set(slot, forKey: slotKey)
    do {
      try center.startMonitoring(DeviceActivityName(identifier), during: schedule)
      let store = ManagedSettingsStore(named: .init("dayora-focus-slot-\(slot)"))
      store.shield.applications = selected.applicationTokens.isEmpty ? nil : selected.applicationTokens
      store.shield.applicationCategories = selected.categoryTokens.isEmpty ? nil : .specific(selected.categoryTokens)
      store.shield.webDomains = selected.webDomainTokens.isEmpty ? nil : selected.webDomainTokens
    } catch {
      clear()
      throw error
    }
  }

  private func clear() {
    guard let identifier = defaults.string(forKey: activeKey) else { return }
    ManagedSettingsStore(named: .init("dayora-focus-slot-\(defaults.integer(forKey: slotKey))")).clearAllSettings()
    center.stopMonitoring([DeviceActivityName(identifier)])
    defaults.removeObject(forKey: activeKey)
    defaults.removeObject(forKey: expiryKey)
  }
}

@available(iOS 16.0, *)
private struct DayoraFamilyPicker: View {
  @State private var value: FamilyActivitySelection
  let done: (FamilyActivitySelection?) -> Void

  init(initial: FamilyActivitySelection, done: @escaping (FamilyActivitySelection?) -> Void) {
    _value = State(initialValue: initial)
    self.done = done
  }

  var body: some View {
    NavigationStack {
      FamilyActivityPicker(selection: $value)
        .navigationTitle("Aplikasi saat fokus")
        .toolbar {
          ToolbarItem(placement: .cancellationAction) { Button("Batal") { done(nil) } }
          ToolbarItem(placement: .confirmationAction) { Button("Simpan") { done(value) } }
        }
    }
  }
}
