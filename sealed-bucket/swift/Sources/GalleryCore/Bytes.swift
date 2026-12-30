import Foundation

/// Byte helpers the format needs: hex, base64url without padding, big-endian integers. Every byte string in the core is a `[UInt8]`.
public enum Bytes {
    private static let hexDigits = Array("0123456789abcdef".utf8)

    /// Lower-case hex, as every id and hash of the format is written.
    public static func hex<S: Sequence>(_ bytes: S) -> String where S.Element == UInt8 {
        var out = [UInt8]()
        for b in bytes {
            out.append(hexDigits[Int(b >> 4)])
            out.append(hexDigits[Int(b & 15)])
        }
        return String(decoding: out, as: UTF8.self)
    }

    /// The bytes of lower-case hex text, or nil for anything else (upper case, an odd length, another character), as `CloudKeys.fromHex`.
    public static func fromHex(_ text: String) -> [UInt8]? {
        let u = Array(text.utf8)
        guard u.count % 2 == 0 else { return nil }
        var out = [UInt8]()
        out.reserveCapacity(u.count / 2)
        var i = 0
        while i < u.count {
            guard let hi = nibble(u[i]), let lo = nibble(u[i + 1]) else { return nil }
            out.append(hi << 4 | lo)
            i += 2
        }
        return out
    }

    private static func nibble(_ c: UInt8) -> UInt8? {
        switch c {
        case UInt8(ascii: "0")...UInt8(ascii: "9"): return c - UInt8(ascii: "0")
        case UInt8(ascii: "a")...UInt8(ascii: "f"): return c - UInt8(ascii: "a") + 10
        default: return nil
        }
    }

    /// Base64url without padding (`repo.json`'s check, the keyed tag, a share's keys).
    public static func base64url(_ bytes: [UInt8]) -> String {
        var s = Data(bytes).base64EncodedString()
        s = s.replacingOccurrences(of: "+", with: "-").replacingOccurrences(of: "/", with: "_")
        while s.hasSuffix("=") { s.removeLast() }
        return s
    }

    /// The bytes of base64url text without padding, or nil when it is not that.
    public static func fromBase64url(_ text: String) -> [UInt8]? {
        guard text.utf8.allSatisfy({ isBase64url($0) }), text.utf8.count % 4 != 1 else { return nil }
        var s = text.replacingOccurrences(of: "-", with: "+").replacingOccurrences(of: "_", with: "/")
        while s.utf8.count % 4 != 0 { s += "=" }
        return Data(base64Encoded: s).map { [UInt8]($0) }
    }

    private static func isBase64url(_ c: UInt8) -> Bool {
        (c >= UInt8(ascii: "A") && c <= UInt8(ascii: "Z")) || (c >= UInt8(ascii: "a") && c <= UInt8(ascii: "z"))
            || (c >= UInt8(ascii: "0") && c <= UInt8(ascii: "9")) || c == UInt8(ascii: "-") || c == UInt8(ascii: "_")
    }

    public static func u16(_ v: Int) -> [UInt8] { [UInt8(truncatingIfNeeded: v >> 8), UInt8(truncatingIfNeeded: v)] }

    public static func u32(_ v: UInt32) -> [UInt8] { (0..<4).map { UInt8(truncatingIfNeeded: v >> (24 - 8 * $0)) } }

    public static func u64(_ v: Int64) -> [UInt8] { (0..<8).map { UInt8(truncatingIfNeeded: UInt64(bitPattern: v) >> (56 - 8 * UInt64($0))) } }

    /// The big-endian 32-bit number at [at].
    public static func readU32<C: RandomAccessCollection>(_ bytes: C, at: C.Index) -> UInt32 where C.Element == UInt8 {
        var v: UInt32 = 0
        var i = at
        for _ in 0..<4 {
            v = v << 8 | UInt32(bytes[i])
            i = bytes.index(after: i)
        }
        return v
    }

    /// Equal in length and content, looking at every byte (for keys and tags).
    public static func constantTimeEqual(_ a: [UInt8], _ b: [UInt8]) -> Bool {
        guard a.count == b.count else { return false }
        var diff: UInt8 = 0
        for i in 0..<a.count { diff |= a[i] ^ b[i] }
        return diff == 0
    }

    /// Zeroes [bytes] in place: best effort, a copy made elsewhere is not reached (docs/IOS_APP.md section 2).
    public static func wipe(_ bytes: inout [UInt8]) {
        for i in bytes.indices { bytes[i] = 0 }
    }

    /// The UTF-8 bytes of ASCII or any text, no normalisation.
    public static func utf8(_ text: String) -> [UInt8] { Array(text.utf8) }
}
