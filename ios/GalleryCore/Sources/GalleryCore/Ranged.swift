/// What a ranged request came back with: the status, the `Content-Range` header and the bytes.
public struct RangedAnswer {
    public let status: Int
    public let contentRange: String?
    public let bytes: [UInt8]

    public init(status: Int, contentRange: String?, bytes: [UInt8]) {
        self.status = status
        self.contentRange = contentRange
        self.bytes = bytes
    }
}

/**
 * Reads bytes `[start, end]` of an original's content with **one** ranged request of whole chunks (docs/CLOUD_BACKUP.md section 4, `CloudRanged`). The
 * content length comes from the **authenticated** metadata block in [headAndMeta], never from a server; the answer must be a `206` whose `Content-Range` says
 * exactly the range asked and the total the metadata implies, with exactly that many bytes.
 */
public enum CloudRanged {
    public static func read(keys: CloudKeys, id: [UInt8], headAndMeta: [UInt8], start: Int64, end: Int64, fetch: (Int64, Int64) throws -> RangedAnswer) throws -> [UInt8] {
        let kind = CloudFormat.kindOriginal
        guard headAndMeta.count >= CloudFormat.dataStart(kind) else { throw CloudCryptoError("the object's start is cut short") }
        let header = Array(headAndMeta[0..<CloudFormat.header])
        let salt = try CloudFormat.parseHeader(header[...], expectedKind: kind)
        var master = keys.masterCopy()
        let json = try { defer { Bytes.wipe(&master) }; return try CloudFormat.openMeta(master, id: id, headerAndMeta: headAndMeta[...]) }()
        guard let text = Utf8.strict(json), let entry = CloudEntry.fromJson(text) else { throw CloudCryptoError("the metadata block is not readable") }
        guard entry.id == Bytes.hex(id) else { throw CloudCryptoError("the metadata is for another object") }
        let plain = entry.size
        let length = CloudFormat.objectLength(kind, plain)
        guard start >= 0, end >= start, end < plain else { throw CloudCryptoError("the range is outside the file") }
        let chunk = Int64(CloudFormat.chunkSize(kind))
        let first = start / chunk
        let last = end / chunk
        let total = CloudFormat.chunkCount(plain, Int(chunk))
        let from = CloudFormat.chunkStart(kind, first)
        let to = min(length, CloudFormat.chunkStart(kind, last) + chunk + Int64(CloudFormat.tag)) - 1
        let answer = try fetch(from, to)
        guard answer.status == 206, ContentRange.isExactly(answer.contentRange, from: from, to: to, total: length) else {
            throw CloudCryptoError("the server did not answer the range that was asked")
        }
        guard Int64(answer.bytes.count) == to - from + 1 else { throw CloudCryptoError("the range came back cut short") }
        var key = keys.objectKey(kind: kind, id: id, salt: salt)
        defer { Bytes.wipe(&key) }
        let aad = CloudFormat.aad(header, id)
        var out: [UInt8] = []
        for i in first...last {
            let at = Int(CloudFormat.chunkStart(kind, i) - from)
            let size = Int(min(length, CloudFormat.chunkStart(kind, i) + chunk + Int64(CloudFormat.tag)) - CloudFormat.chunkStart(kind, i))
            let body: [UInt8]
            do {
                body = try Crypto.open(key: key, nonce: CloudFormat.nonce(i, last: i == total - 1), aad: aad, sealed: answer.bytes[at..<at + size])
            } catch {
                throw CloudCryptoError("a chunk does not open")
            }
            let chunkFrom = i * chunk
            let a = Int(max(start, chunkFrom) - chunkFrom)
            let b = Int(min(end, chunkFrom + Int64(body.count) - 1) - chunkFrom)
            out += body[a...b]
        }
        return out
    }
}

/// `Content-Range: bytes a-b/N` (docs/CLOUD_BACKUP.md section 12): the unit in any case (ASCII), one or more ASCII spaces after it, ASCII spaces around the
/// value (a tab or a no-break space is not trimmed), numbers in ASCII digits with no leading zero, and an unknown total (`*`) refused.
public enum ContentRange {
    public static func isExactly(_ header: String?, from: Int64, to: Int64, total: Int64) -> Bool {
        guard let p = parse(header) else { return false }
        return p.0 == from && p.1 == to && p.2 == total
    }

    /// Bytes 0 to [count] - 1, and when [total] is given (an object the listing named) that total.
    public static func starts(_ header: String?, count: Int, total: Int64?) -> Bool {
        guard let p = parse(header) else { return false }
        return p.0 == 0 && p.1 == Int64(count) - 1 && (total == nil || p.2 == total)
    }

    static func parse(_ header: String?) -> (Int64, Int64, Int64)? {
        guard let header else { return nil }
        var u = Array(header.utf8)[...]
        while u.first == 0x20 { u = u.dropFirst() }
        while u.last == 0x20 { u = u.dropLast() }
        guard u.count > 5, String(decoding: u.prefix(5), as: UTF8.self).lowercased() == "bytes", u.allSatisfy({ $0 < 0x80 }) else { return nil }
        u = u.dropFirst(5)
        guard u.first == 0x20 else { return nil }
        while u.first == 0x20 { u = u.dropFirst() }
        guard let a = number(&u), u.popFirst() == UInt8(ascii: "-"), let b = number(&u), u.popFirst() == UInt8(ascii: "/"), let n = number(&u), u.isEmpty else { return nil }
        return (a, b, n)
    }

    /// `0` or `[1-9][0-9]*`, as a number (nil past 64 bits).
    private static func number(_ u: inout ArraySlice<UInt8>) -> Int64? {
        let digits = u.prefix { $0 >= 0x30 && $0 <= 0x39 }
        guard !digits.isEmpty, digits.first != 0x30 || digits.count == 1 else { return nil }
        u = u.dropFirst(digits.count)
        return Int64(String(decoding: digits, as: UTF8.self))
    }
}
