/**
 * The recovery code of a cloud backup (docs/CLOUD_BACKUP.md section 2, `CloudCode.kt`): 16 random bytes and a 4-byte checksum, 32 Crockford base32
 * characters in 8 groups of 4. Its checksum label is `gcb1/recovery-check`, so the Android Vault's code (label `pv1/recovery-check`, the same shape) typed
 * here is told apart ([Parsed.vaultCode]) instead of being taken for a mistyped one. "Code" in the format means the 16 bytes, never the text.
 */
public final class CloudCode: CustomStringConvertible {
    public static let rawBytes = 16
    static let alphabet = Array("0123456789ABCDEFGHJKMNPQRSTVWXYZ".utf8)
    private static let length = 32
    private static let label = Bytes.utf8("gcb1/recovery-check")

    /// The 16 bytes: the input of every key made from the code.
    public private(set) var raw: [UInt8]

    public init(raw: [UInt8]) {
        precondition(raw.count == Self.rawBytes)
        self.raw = raw
    }

    public static func generate() throws -> CloudCode { CloudCode(raw: try Crypto.random(rawBytes)) }

    public var groups: [String] { Self.groups(Self.encode(raw + Self.checksum(raw, Self.label))) }

    /// The code with dashes, for display.
    public var text: String { groups.joined(separator: "-") }

    /// The 4 characters typed to confirm the code was written down.
    public var lastFour: String { groups[groups.count - 1] }

    public func matchesLastFour(_ input: String) -> Bool { Self.normalize(input) == lastFour }

    /// Another code of the same bytes, for a step that must not be zeroed by the one it came from.
    public func copy() -> CloudCode { CloudCode(raw: raw) }

    /// Zeroes the bytes: a wiped code opens nothing. The text it was shown as is a String, which cannot be wiped.
    public func wipe() { Bytes.wipe(&raw) }

    /// Never prints the code by accident.
    public var description: String { "CloudCode(hidden)" }

    public enum Parsed: Equatable {
        case ok([UInt8])
        case wrongLength(Int)
        case badCharacter(Unicode.Scalar)
        /// Every character is of the alphabet, but one or more is mistyped.
        case badChecksum
        /// A correct code of the Vault: not the code of a cloud backup.
        case vaultCode
    }

    /**
     * What was typed or pasted, as the code spells it: **ASCII only**. `a` to `z` are made upper case letter by letter (the language's own upper case
     * turns a dotless i into an I, a long s into an S, a ligature into two letters), the separators a paste brings are dropped (space, dash, tab, `\n`
     * and `\r`), and the look-alikes O, I and L are the code's 0 and 1. Any other character stays and is refused as it is.
     */
    public static func normalize(_ input: String) -> String {
        var out = String.UnicodeScalarView()
        for c in input.unicodeScalars {
            switch c {
            case " ", "-", "\t", "\n", "\r": continue
            case "a"..."z": out.append(lookAlike(Unicode.Scalar(c.value - 32)!))
            default: out.append(lookAlike(c))
            }
        }
        return String(out)
    }

    private static func lookAlike(_ c: Unicode.Scalar) -> Unicode.Scalar {
        switch c {
        case "O": return "0"
        case "I", "L": return "1"
        default: return c
        }
    }

    public static func parse(_ input: String) -> Parsed {
        let clean = normalize(input)
        if let bad = clean.unicodeScalars.first(where: { !$0.isASCII || !alphabet.contains(UInt8($0.value)) }) { return .badCharacter(bad) }
        guard clean.unicodeScalars.count == length else { return .wrongLength(clean.unicodeScalars.count) }
        let bytes = decode(Array(clean.utf8))
        let raw = Array(bytes.prefix(rawBytes))
        if Array(bytes.suffix(4)) == checksum(raw, label) { return .ok(raw) }
        return VaultCode.isValid(input) ? .vaultCode : .badChecksum
    }

    static func checksum(_ raw: [UInt8], _ label: [UInt8]) -> [UInt8] { Array(Crypto.sha256(label + raw).prefix(4)) }

    static func groups(_ text: String) -> [String] {
        let u = Array(text.utf8)
        return stride(from: 0, to: u.count, by: 4).map { String(decoding: u[$0..<min($0 + 4, u.count)], as: UTF8.self) }
    }

    /// 20 bytes as one bit string, most significant bit first, cut into 5-bit groups.
    static func encode(_ bytes: [UInt8]) -> String {
        var out = [UInt8]()
        var buffer = 0
        var bits = 0
        for b in bytes {
            buffer = (buffer << 8 | Int(b)) & 0xFFFF
            bits += 8
            while bits >= 5 {
                out.append(alphabet[(buffer >> (bits - 5)) & 31])
                bits -= 5
            }
        }
        precondition(bits == 0)
        return String(decoding: out, as: UTF8.self)
    }

    static func decode(_ text: [UInt8]) -> [UInt8] {
        var out = [UInt8]()
        var buffer = 0
        var bits = 0
        for c in text {
            buffer = (buffer << 5 | alphabet.firstIndex(of: c)!) & 0xFFFF
            bits += 5
            if bits >= 8 {
                out.append(UInt8((buffer >> (bits - 8)) & 0xFF))
                bits -= 8
            }
        }
        return out
    }
}

/// The Android Vault's recovery code (`vault/RecoveryCode.kt`), only to tell one typed in the wrong place. Its own typing rules: the language's upper case,
/// and `\r` is not dropped (a Vault code pasted with Windows line ends is not seen as one, exactly as on Android).
enum VaultCode {
    private static let label = Bytes.utf8("pv1/recovery-check")

    static func isValid(_ input: String) -> Bool {
        var clean = String.UnicodeScalarView()
        for c in input.uppercased().unicodeScalars {
            switch c {
            case " ", "-", "\t", "\n": continue
            case "O": clean.append("0")
            case "I", "L": clean.append("1")
            default: clean.append(c)
            }
        }
        guard clean.allSatisfy({ $0.isASCII && CloudCode.alphabet.contains(UInt8($0.value)) }), clean.count == 32 else { return false }
        let bytes = CloudCode.decode(Array(String(clean).utf8))
        return Array(bytes.suffix(4)) == CloudCode.checksum(Array(bytes.prefix(16)), label)
    }

    /// The text of a Vault code of [raw] (tests make one to type in the wrong place).
    static func text(_ raw: [UInt8]) -> String {
        CloudCode.groups(CloudCode.encode(raw + CloudCode.checksum(raw, label))).joined(separator: "-")
    }
}
