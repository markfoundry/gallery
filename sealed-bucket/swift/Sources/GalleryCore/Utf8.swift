/// Text from the bucket is read as **strict UTF-8** (docs/CLOUD_BACKUP.md section 5): a lone continuation byte, an overlong form, an encoded surrogate, a
/// character cut short or a byte that starts nothing makes the whole text damage, never a U+FFFD in its place. A byte order mark is kept (it is a character,
/// and the JSON reader then refuses it), as the Kotlin decoder keeps it. Checked by hand against the Unicode table of well-formed sequences (the standard
/// library's validating initialiser needs iOS 18), then decoded, which on valid input replaces nothing.
public enum Utf8 {
    public static func strict<C: Collection>(_ bytes: C) -> String? where C.Element == UInt8 {
        isValid(bytes) ? String(decoding: bytes, as: UTF8.self) : nil
    }

    public static func isValid<C: Collection>(_ bytes: C) -> Bool where C.Element == UInt8 {
        var it = bytes.makeIterator()
        while let b = it.next() {
            let (count, low, high): (Int, UInt8, UInt8)
            switch b {
            case 0x00...0x7F: continue
            case 0xC2...0xDF: (count, low, high) = (1, 0x80, 0xBF)
            case 0xE0: (count, low, high) = (2, 0xA0, 0xBF)
            case 0xE1...0xEC, 0xEE...0xEF: (count, low, high) = (2, 0x80, 0xBF)
            case 0xED: (count, low, high) = (2, 0x80, 0x9F)
            case 0xF0: (count, low, high) = (3, 0x90, 0xBF)
            case 0xF1...0xF3: (count, low, high) = (3, 0x80, 0xBF)
            case 0xF4: (count, low, high) = (3, 0x80, 0x8F)
            default: return false
            }
            // Only the first continuation byte has a narrower range; the others are 80 to BF.
            guard let first = it.next(), first >= low, first <= high else { return false }
            for _ in 1..<count {
                guard let c = it.next(), c >= 0x80, c <= 0xBF else { return false }
            }
        }
        return true
    }
}

/// UTF-16 code units that make a whole text: every high surrogate followed by a low one, and no low one alone.
enum Utf16 {
    static func strict(_ units: [UInt16]) -> String? {
        var i = 0
        while i < units.count {
            let u = units[i]
            if (0xD800...0xDBFF).contains(u) {
                guard i + 1 < units.count, (0xDC00...0xDFFF).contains(units[i + 1]) else { return nil }
                i += 2
            } else if (0xDC00...0xDFFF).contains(u) {
                return nil
            } else {
                i += 1
            }
        }
        return String(decoding: units, as: UTF16.self)
    }
}
