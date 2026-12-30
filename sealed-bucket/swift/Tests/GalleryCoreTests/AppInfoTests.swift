import Foundation
import XCTest
@testable import GalleryCore

final class AppInfoTests: XCTestCase {
    /// The home screen's name (the build setting) and the name every word uses are one name. The setting is the host app's
    /// (ios/App in the gallery app, whose folder holds the package as sealed-bucket/); the package alone has no app to read.
    func testTheBuildSettingNamesTheAppAsAppInfoDoes() throws {
        let xcconfig = URL(fileURLWithPath: #filePath)
            .deletingLastPathComponent().deletingLastPathComponent().deletingLastPathComponent().deletingLastPathComponent()
            .deletingLastPathComponent().appendingPathComponent("ios/App/Gallery.xcconfig")
        try XCTSkipUnless(FileManager.default.fileExists(atPath: xcconfig.path), "no host app around the package")
        let text = try String(contentsOf: xcconfig, encoding: .utf8)
        let line = text.split(separator: "\n").first { $0.hasPrefix("APP_DISPLAY_NAME = ") }
        XCTAssertEqual(line.map { String($0.dropFirst("APP_DISPLAY_NAME = ".count)) }, AppInfo.name)
    }
}
