/// One JSON value as the strict reader stores it. **A number keeps what its text was**: a whole number that fits 64 bits, one that does not, or one with a
/// fraction or an exponent. Only the first is an integer anywhere in the format (Android's parser stores `5.0` and `1e2` as a `Double`, which the format
/// calls damage), so types are told from the text, never coerced.
public indirect enum JSONValue: Equatable, Sendable {
    case object(JSONObject)
    case array([JSONValue])
    case string(String)
    case integer(Int64)
    case bigInteger(negative: Bool)
    case fraction
    case bool(Bool)
    case null
}

/// An object's fields in their order. Keys are compared as UTF-16 code units, as the Kotlin reader compares them: Swift's own `String` equality would take
/// two canonically equivalent spellings (an `é` and an `e` with a combining accent) for one key.
public struct JSONObject: Equatable, Sendable {
    public let fields: [(key: [UInt16], value: JSONValue)]

    public subscript(name: String) -> JSONValue? {
        let units = Array(name.utf16)
        return fields.first { $0.key == units }?.value
    }

    public static func == (a: JSONObject, b: JSONObject) -> Bool {
        a.fields.count == b.fields.count && zip(a.fields, b.fields).allSatisfy { $0.key == $1.key && $0.value == $1.value }
    }
}

/**
 * JSON as RFC 8259 writes it, and nothing more lenient (`StrictJson.kt`, docs/CLOUD_BACKUP.md section 5): no key twice in one object (however it is
 * spelled), at most [maxDepth] levels of nesting (the top-level object or array is level 1), no leading zero, no `+`, no bare word, no single quotes, no
 * comment, nothing before or after the value but JSON white space. It reads the text's UTF-16 code units, as the Kotlin validator does, so both accept
 * exactly the same texts. **One difference:** an escape that leaves half of a surrogate pair alone (`"\uD800"`) is accepted by Kotlin, which can hold it in a
 * string, and refused here, since a Swift `String` cannot (docs/IOS_APP.md section 2: no writer of the format makes one).
 */
public enum StrictJson {
    public static let maxDepth = 16

    public static func isValid(_ text: String) -> Bool { parse(text) != nil }

    /// The value [text] holds, or nil when it is not strict JSON.
    public static func parse(_ text: String) -> JSONValue? {
        var p = Parser(Array(text.utf16))
        do {
            p.skipSpace()
            let v = try p.value(depth: 0)
            p.skipSpace()
            return p.atEnd ? v : nil
        } catch {
            return nil
        }
    }

    /// The object [text] holds, or nil when it is not strict JSON or not an object.
    public static func object(_ text: String) -> JSONObject? {
        if case .object(let o)? = parse(text) { return o }
        return nil
    }

    private struct Bad: Error {}

    private struct Parser {
        let s: [UInt16]
        var i = 0

        init(_ s: [UInt16]) { self.s = s }

        var atEnd: Bool { i == s.count }

        mutating func skipSpace() {
            while i < s.count, s[i] == 0x20 || s[i] == 0x09 || s[i] == 0x0A || s[i] == 0x0D { i += 1 }
        }

        func peek() throws -> UInt16 {
            guard i < s.count else { throw Bad() }
            return s[i]
        }

        mutating func expect(_ c: UInt16) throws {
            guard try peek() == c else { throw Bad() }
            i += 1
        }

        /// [depth] is the number of containers this value sits in (0 at the top); an object or an array is one more level.
        mutating func value(depth: Int) throws -> JSONValue {
            switch try peek() {
            case 0x7B: return .object(try object(depth: depth))
            case 0x5B: return .array(try array(depth: depth))
            case 0x22: return .string(try text())
            case 0x74: try word("true"); return .bool(true)
            case 0x66: try word("false"); return .bool(false)
            case 0x6E: try word("null"); return .null
            default: return try number()
            }
        }

        mutating func word(_ w: String) throws {
            let u = Array(w.utf16)
            guard i + u.count <= s.count, Array(s[i..<i + u.count]) == u else { throw Bad() }
            i += u.count
        }

        mutating func object(depth: Int) throws -> JSONObject {
            guard depth + 1 <= StrictJson.maxDepth else { throw Bad() }
            try expect(0x7B)
            skipSpace()
            var fields: [(key: [UInt16], value: JSONValue)] = []
            var keys = Set<[UInt16]>()
            if try peek() == 0x7D {
                i += 1
                return JSONObject(fields: fields)
            }
            while true {
                skipSpace()
                guard try peek() == 0x22 else { throw Bad() }
                let key = try units()
                guard keys.insert(key).inserted, Utf16.strict(key) != nil else { throw Bad() }
                skipSpace()
                try expect(0x3A)
                skipSpace()
                fields.append((key, try value(depth: depth + 1)))
                skipSpace()
                switch try peek() {
                case 0x2C: i += 1
                case 0x7D:
                    i += 1
                    return JSONObject(fields: fields)
                default: throw Bad()
                }
            }
        }

        mutating func array(depth: Int) throws -> [JSONValue] {
            guard depth + 1 <= StrictJson.maxDepth else { throw Bad() }
            try expect(0x5B)
            skipSpace()
            var out: [JSONValue] = []
            if try peek() == 0x5D {
                i += 1
                return out
            }
            while true {
                skipSpace()
                out.append(try value(depth: depth + 1))
                skipSpace()
                switch try peek() {
                case 0x2C: i += 1
                case 0x5D:
                    i += 1
                    return out
                default: throw Bad()
                }
            }
        }

        mutating func text() throws -> String {
            guard let t = Utf16.strict(try units()) else { throw Bad() }
            return t
        }

        /// A string's code units with its escapes resolved: what a key is compared by.
        mutating func units() throws -> [UInt16] {
            try expect(0x22)
            var out: [UInt16] = []
            while true {
                let c = try peek()
                i += 1
                if c == 0x22 { return out }
                if c < 0x20 { throw Bad() }
                if c != 0x5C {
                    out.append(c)
                    continue
                }
                let e = try peek()
                switch e {
                case 0x22, 0x5C, 0x2F: out.append(e)
                case 0x62: out.append(0x08)
                case 0x66: out.append(0x0C)
                case 0x6E: out.append(0x0A)
                case 0x72: out.append(0x0D)
                case 0x74: out.append(0x09)
                case 0x75:
                    guard i + 5 <= s.count else { throw Bad() }
                    var v: UInt16 = 0
                    for k in 1...4 {
                        guard let d = hexValue(s[i + k]) else { throw Bad() }
                        v = v << 4 | d
                    }
                    out.append(v)
                    i += 4
                default: throw Bad()
                }
                i += 1
            }
        }

        func hexValue(_ c: UInt16) -> UInt16? {
            switch c {
            case 0x30...0x39: return c - 0x30
            case 0x61...0x66: return c - 0x61 + 10
            case 0x41...0x46: return c - 0x41 + 10
            default: return nil
            }
        }

        /// `-?(0|[1-9][0-9]*)(\.[0-9]+)?([eE][+-]?[0-9]+)?` and nothing else.
        mutating func number() throws -> JSONValue {
            let start = i
            var whole = true
            if try peek() == 0x2D { i += 1 }
            switch try peek() {
            case 0x30: i += 1
            case 0x31...0x39: digits()
            default: throw Bad()
            }
            if i < s.count, s[i] == 0x2E {
                whole = false
                i += 1
                guard (0x30...0x39).contains(try peek()) else { throw Bad() }
                digits()
            }
            if i < s.count, s[i] == 0x65 || s[i] == 0x45 {
                whole = false
                i += 1
                if i < s.count, s[i] == 0x2B || s[i] == 0x2D { i += 1 }
                guard (0x30...0x39).contains(try peek()) else { throw Bad() }
                digits()
            }
            guard whole else { return .fraction }
            let lexeme = String(decoding: s[start..<i], as: UTF16.self)
            if let v = Int64(lexeme) { return .integer(v) }
            return .bigInteger(negative: s[start] == 0x2D)
        }

        mutating func digits() {
            while i < s.count, (0x30...0x39).contains(s[i]) { i += 1 }
        }
    }
}
