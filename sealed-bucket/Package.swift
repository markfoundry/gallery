// swift-tools-version: 6.0
import PackageDescription

// Every rule of the iPhone app that a test can check without a phone (docs/IOS_APP.md section 1). No UIKit, no SwiftUI, no dependency.
let package = Package(
    name: "GalleryCore",
    platforms: [.iOS(.v17), .macOS(.v14)],
    products: [.library(name: "GalleryCore", targets: ["GalleryCore"])],
    targets: [
        .target(name: "GalleryCore", path: "swift/Sources/GalleryCore"),
        .testTarget(name: "GalleryCoreTests", dependencies: ["GalleryCore"], path: "swift/Tests/GalleryCoreTests", resources: [.copy("Fixtures")]),
    ]
)
