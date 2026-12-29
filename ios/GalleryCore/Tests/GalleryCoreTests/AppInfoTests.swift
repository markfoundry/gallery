import Foundation
import XCTest
@testable import GalleryCore

final class AppInfoTests: XCTestCase {
    /// The home screen's name (the build setting) and the name every word uses are one name.
    func testTheBuildSettingNamesTheAppAsAppInfoDoes() throws {
        let xcconfig = URL(fileURLWithPath: #filePath)
            .deletingLastPathComponent().deletingLastPathComponent().deletingLastPathComponent().deletingLastPathComponent()
            .appendingPathComponent("App/Gallery.xcconfig")
        let text = try String(contentsOf: xcconfig, encoding: .utf8)
        let line = text.split(separator: "\n").first { $0.hasPrefix("APP_DISPLAY_NAME = ") }
        XCTAssertEqual(line.map { String($0.dropFirst("APP_DISPLAY_NAME = ".count)) }, AppInfo.name)
    }
}
