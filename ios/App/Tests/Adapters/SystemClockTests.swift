import XCTest

@testable import Gallery

final class SystemClockTests: XCTestCase {
    func testMillisecondsSince1970() {
        let before = Int64(Date().timeIntervalSince1970 * 1000)
        let now = SystemClock().nowMs()
        let after = Int64(Date().timeIntervalSince1970 * 1000)
        XCTAssert((before - 1...after + 1).contains(now))
    }
}
