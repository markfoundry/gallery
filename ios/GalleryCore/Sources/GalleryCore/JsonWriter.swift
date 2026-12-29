/// JSON text as the Android app's `org.json` writes it, so the iPhone's entries are spelled as the Samsung's are: keys in the order given, no spaces, and a
/// string escaped as AOSP's `JSONStringer` does (`"`, `\` and `/` with a backslash, the short escapes, `\u00XX` for other control characters and for U+2028
/// and U+2029). That escaping is as remembered of AOSP and not confirmed against a phone's output: every reader accepts either spelling, and only where a long
/// name is cut in the metadata block can it matter (docs/IOS_APP.md section 2, tmp/progress.md).
enum JsonWriter {
    static func string(_ s: String) -> String {
        var out = "\""
        for c in s.unicodeScalars {
            switch c {
            case "\"", "\\", "/": out.unicodeScalars.append("\\"); out.unicodeScalars.append(c)
            case "\t": out += "\\t"
            case "\u{8}": out += "\\b"
            case "\n": out += "\\n"
            case "\r": out += "\\r"
            case "\u{C}": out += "\\f"
            case "\u{2028}", "\u{2029}": out += unicodeEscape(c.value)
            default:
                if c.value <= 0x1F { out += unicodeEscape(c.value) } else { out.unicodeScalars.append(c) }
            }
        }
        return out + "\""
    }

    private static func unicodeEscape(_ v: UInt32) -> String {
        let hex = String(v, radix: 16)
        return "\\u" + String(repeating: "0", count: 4 - hex.count) + hex
    }

    /// `{"a":1,"b":"x"}` from fields already written as JSON values, in their order.
    static func object(_ fields: [(String, String)]) -> String {
        "{" + fields.map { string($0.0) + ":" + $0.1 }.joined(separator: ",") + "}"
    }
}
