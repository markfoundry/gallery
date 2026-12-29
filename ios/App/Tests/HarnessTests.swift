import GalleryCore
import XCTest

@testable import Gallery

/// The test bundle is hosted by the app and links the core through it.
final class HarnessTests: XCTestCase {
    func testTheCoreIsLinked() {
        XCTAssertFalse(AppInfo.name.isEmpty)
    }
}
