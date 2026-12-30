import Foundation
import GalleryCore
import XCTest
@testable import Gallery

/// The signing expiry read from a made-up profile: binary bytes around an XML property list, as a CMS message has.
final class SigningProfileTests: XCTestCase {
    private func profile(_ dict: String) -> [UInt8] {
        let xml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
            <plist version="1.0"><dict><key>Name</key><string>Gallery</string>\(dict)</dict></plist>
            """
        return [0x30, 0x82, 0x0F, 0x3C, 0x06, 0x09, 0x2A, 0x86, 0x48, 0x86, 0xF7, 0x0D, 0x01, 0x07, 0x02, 0xA0] + Bytes.utf8(xml) + [0xA0, 0x82, 0x0B, 0x00, 0xFF, 0x00]
    }

    private var london: Calendar {
        var c = Calendar(identifier: .gregorian)
        c.timeZone = TimeZone(identifier: "Europe/London")!
        return c
    }

    func testTheExpiryIsReadFromThePropertyListInsideTheProfile() throws {
        let expiry = try XCTUnwrap(SigningProfile.expiry(profile("<key>ExpirationDate</key><date>2027-01-05T09:30:00Z</date>")))
        XCTAssertEqual(expiry, Date(timeIntervalSince1970: 1_799_141_400))
        XCTAssertEqual(SigningProfile.endsOn(expiry, calendar: london), "Signing ends on 5 Jan 2027")
    }

    func testNoProfileOrNoDateIsNoExpiry() {
        XCTAssertNil(SigningProfile.expiry([]))
        XCTAssertNil(SigningProfile.expiry(profile("")))
        XCTAssertNil(SigningProfile.expiry(profile("<key>ExpirationDate</key><string>soon</string>")))
        XCTAssertNil(SigningProfile.expiry(Bytes.utf8("<?xml version=\"1.0\"?><plist><dict>")), "a list that never ends")
        XCTAssertNil(SigningProfile.expiry(Bytes.utf8("</plist><?xml version=\"1.0\"?>")))
    }

    func testTheReminderIsAtTenTwoDaysBefore() throws {
        let expiry = Date(timeIntervalSince1970: 1_799_141_400)
        let reminder = try XCTUnwrap(SigningProfile.reminder(expiry: expiry, calendar: london))
        let c = london.dateComponents([.year, .month, .day, .hour, .minute], from: reminder)
        XCTAssertEqual([c.year, c.month, c.day, c.hour, c.minute], [2027, 1, 3, 10, 0])
    }

    func testSeptemberIsSpelledSep() {
        XCTAssertEqual(SigningProfile.endsOn(Date(timeIntervalSince1970: 1_820_000_000), calendar: london), "Signing ends on 3 Sep 2027")
    }
}
