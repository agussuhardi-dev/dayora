// swift-tools-version: 5.9
import PackageDescription

let package = Package(
  name: "dayora_device",
  platforms: [.iOS(.v16)],
  products: [.library(name: "dayora-device", targets: ["dayora_device"])],
  dependencies: [.package(name: "FlutterFramework", path: "../FlutterFramework")],
  targets: [.target(name: "dayora_device", dependencies: [.product(name: "FlutterFramework", package: "FlutterFramework")])]
)
