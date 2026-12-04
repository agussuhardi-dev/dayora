import Flutter
import Foundation
import HealthKit

public final class DayoraDevicePlugin: NSObject, FlutterPlugin {
  private let store = HKHealthStore()
  private let sleepType = HKCategoryType(.sleepAnalysis)

  public static func register(with registrar: FlutterPluginRegistrar) {
    let channel = FlutterMethodChannel(name: "dayora/usage", binaryMessenger: registrar.messenger())
    registrar.addMethodCallDelegate(DayoraDevicePlugin(), channel: channel)
  }

  public func handle(_ call: FlutterMethodCall, result: @escaping FlutterResult) {
    switch call.method {
    case "deviceId": result(nil)
    case "permission": result(HKHealthStore.isHealthDataAvailable())
    case "authorizeSleep":
      guard HKHealthStore.isHealthDataAvailable() else { result(false); return }
      store.requestAuthorization(toShare: [], read: [sleepType]) { success, _ in
        DispatchQueue.main.async { result(success) }
      }
    case "sleep":
      guard HKHealthStore.isHealthDataAvailable(),
            let args = call.arguments as? [String: Any],
            let from = (args["from"] as? NSNumber)?.doubleValue,
            let until = (args["until"] as? NSNumber)?.doubleValue,
            from < until, until - from <= 172_800_000 else { result(nil); return }
      samples(from: Date(timeIntervalSince1970: from / 1000), until: Date(timeIntervalSince1970: until / 1000), result: result)
    default: result(FlutterMethodNotImplemented)
    }
  }

  private func samples(from: Date, until: Date, result: @escaping FlutterResult) {
    // Avoid sending the current night's partial data before HealthKit finishes importing it.
    let to = min(until, Date().addingTimeInterval(-30 * 60))
    guard from < to else { result([]); return }
    let predicate = HKQuery.predicateForSamples(withStart: from, end: to, options: [.strictStartDate, .strictEndDate])
    let sort = NSSortDescriptor(key: HKSampleSortIdentifierStartDate, ascending: true)
    let query = HKSampleQuery(sampleType: sleepType, predicate: predicate, limit: HKObjectQueryNoLimit, sortDescriptors: [sort]) { _, rows, error in
      if error != nil {
        DispatchQueue.main.async { result(nil) }
        return
      }
      let sleep = (rows as? [HKCategorySample] ?? [])
        .filter { [HKCategoryValueSleepAnalysis.asleepUnspecified.rawValue,
                   HKCategoryValueSleepAnalysis.asleepCore.rawValue,
                   HKCategoryValueSleepAnalysis.asleepDeep.rawValue,
                   HKCategoryValueSleepAnalysis.asleepREM.rawValue].contains($0.value) }
      var merged: [(start: Date, end: Date)] = []
      for sample in sleep {
        if let last = merged.last, sample.startDate <= last.end.addingTimeInterval(10 * 60) {
          merged[merged.count - 1].end = max(last.end, sample.endDate)
        } else {
          merged.append((sample.startDate, sample.endDate))
        }
      }
      let resultRows = merged
        .filter { (3 * 3600...12 * 3600).contains($0.end.timeIntervalSince($0.start)) }
        .map { ["start": Int64($0.start.timeIntervalSince1970 * 1000), "end": Int64($0.end.timeIntervalSince1970 * 1000)] }
      DispatchQueue.main.async { result(resultRows) }
    }
    store.execute(query)
  }
}
