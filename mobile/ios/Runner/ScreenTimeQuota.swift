import Darwin
import DeviceActivity
import FamilyControls
import Foundation
import ManagedSettings

@available(iOS 16.0, *)
struct ScreenTimeQuota: Codable {
  static let group = "group.dev.agussuhardi.dayora.usage"
  static let event = DeviceActivityEvent.Name("daily-limit")
  private static let store = ManagedSettingsStore(named: .init("dayora-daily-quota"))

  let account: String
  let identifier: String
  let selection: FamilyActivitySelection
  let minutes: Int

  static var available: Bool { container != nil }

  private static var container: URL? {
    FileManager.default.containerURL(forSecurityApplicationGroupIdentifier: group)
  }

  static func current() -> Self? {
    guard let container else { return nil }
    return read(from: container.appendingPathComponent("quota.plist"))
  }

  static func replace(with quota: Self?) throws -> Self? {
    try withLock { file in
      let previous = read(from: file)
      if let quota {
        try PropertyListEncoder().encode(quota).write(to: file, options: .atomic)
      } else if FileManager.default.fileExists(atPath: file.path) {
        try FileManager.default.removeItem(at: file)
      }
      store.clearAllSettings()
      return previous
    }
  }

  static func updateShield(_ activity: DeviceActivityName, blocked: Bool) {
    try? withLock { file in
      guard let quota = read(from: file), quota.identifier == activity.rawValue else { return }
      if blocked {
        let selected = quota.selection
        store.shield.applications = selected.applicationTokens.isEmpty ? nil : selected.applicationTokens
        store.shield.applicationCategories = selected.categoryTokens.isEmpty ? nil : .specific(selected.categoryTokens)
        store.shield.webDomains = selected.webDomainTokens.isEmpty ? nil : selected.webDomainTokens
      } else {
        store.clearAllSettings()
      }
    }
  }

  private static func read(from file: URL) -> Self? {
    guard let data = try? Data(contentsOf: file) else { return nil }
    return try? PropertyListDecoder().decode(Self.self, from: data)
  }

  // Serialize monitor callbacks with changes made by the main app.
  private static func withLock<T>(_ change: (URL) throws -> T) throws -> T {
    guard let container else { throw CocoaError(.fileNoSuchFile) }
    let lock = container.appendingPathComponent("quota.lock")
    let descriptor = open(lock.path, O_CREAT | O_RDWR, mode_t(S_IRUSR | S_IWUSR))
    guard descriptor >= 0 else { throw CocoaError(.fileWriteUnknown) }
    defer { close(descriptor) }
    guard flock(descriptor, LOCK_EX) == 0 else { throw CocoaError(.fileWriteUnknown) }
    return try change(container.appendingPathComponent("quota.plist"))
  }
}
