// swift-tools-version: 6.0
import PackageDescription
let package = Package(name: "LumiCore", platforms: [.macOS(.v14)], products: [.library(name: "LumiCore", targets: ["LumiCore"])], targets: [.target(name: "LumiCore", path: "Lumi/Core"), .testTarget(name: "LumiCoreTests", dependencies: ["LumiCore"], path: "LumiTests")], swiftLanguageModes: [.v5])
