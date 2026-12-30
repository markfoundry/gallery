import Foundation
import GalleryCore

/**
 * When the build stops opening (docs/IOS_APP.md section 6): the `ExpirationDate` of the provisioning profile Xcode embeds (`embedded.mobileprovision`). The
 * profile is a signed CMS message and iOS offers no CMS decoder, so the XML property list between `<?xml` and `</plist>` is taken out of it and read.
 */
public enum SigningProfile {
    /// The profile's expiry, nil when the bytes hold no property list with an `ExpirationDate` (no profile: a store build).
    public static func expiry(_ profile: [UInt8]) -> Date? {
        let start = Bytes.utf8("<?xml")
        let end = Bytes.utf8("</plist>")
        guard let a = find(start, in: profile, from: 0), let b = find(end, in: profile, from: a) else { return nil }
        let xml = Data(profile[a..<(b + end.count)])
        let plist = try? PropertyListSerialization.propertyList(from: xml, format: nil)
        return (plist as? [String: Any])?["ExpirationDate"] as? Date
    }

    /// The reminder's time: 10:00 on the phone's clock, two days before the expiry.
    public static func reminder(expiry: Date, calendar: Calendar) -> Date? {
        guard let twoBefore = calendar.date(byAdding: .day, value: -2, to: expiry) else { return nil }
        return calendar.date(bySettingHour: 10, minute: 0, second: 0, of: twoBefore)
    }

    /// "Signing ends on 5 Jan 2027", the month in English with no locale's own abbreviation (some spell September "Sept").
    public static func endsOn(_ expiry: Date, calendar: Calendar) -> String {
        let months = ["Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec"]
        let c = calendar.dateComponents([.day, .month, .year], from: expiry)
        return "Signing ends on \(c.day!) \(months[c.month! - 1]) \(c.year!)"
    }

    private static func find(_ needle: [UInt8], in hay: [UInt8], from: Int) -> Int? {
        guard hay.count >= needle.count, from <= hay.count - needle.count else { return nil }
        return (from...(hay.count - needle.count)).first { hay[$0..<($0 + needle.count)].elementsEqual(needle) }
    }
}
