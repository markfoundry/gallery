/// The byte layout of every object in the bucket (spec/FORMAT.md section 4, `CloudFormat.kt`). All integers are big-endian.
public enum CloudFormat {
    public static let version: UInt8 = 1
    /// The highest `gcb` of `repo.json` and the highest index line `v` this reader knows (spec/CLOUD_DELETE.md section 4). Everything else stays version 1.
    public static let markerMax: Int32 = 2
    public static let lineMax: Int64 = 2
    public static let kindOriginal: UInt8 = 1
    public static let kindThumb: UInt8 = 2
    public static let kindIndex: UInt8 = 3
    public static let kindKey: UInt8 = 4
    /// A share manifest (spec/WEB_SHARING.md section 3): the segment container, sealed with a link's own `S`, never with the master key.
    public static let kindShare: UInt8 = 5
    /// A batch of user data, `u/<32 hex>`: the segment container under the master key. This reader lists none of them.
    public static let kindUserData: UInt8 = 6

    public static let header = 24
    public static let salt = 16
    public static let tag = 16
    public static let metaPlain = 2048
    public static let metaBlock = metaPlain + tag
    public static let idBytes = 32

    /// The `id` of the key object (kind 4): 32 zero bytes.
    public static let noId = [UInt8](repeating: 0, count: idBytes)

    /// 20 (1 MiB) for originals, 16 (64 KiB) for the rest. A reader never takes the exponent from an object.
    public static func chunkLog2(_ kind: UInt8) -> UInt8 { kind == kindOriginal ? 20 : 16 }

    public static func chunkSize(_ kind: UInt8) -> Int { 1 << Int(chunkLog2(kind)) }

    /// Where the first chunk starts: after the header, and after the metadata block for an original.
    public static func dataStart(_ kind: UInt8) -> Int { header + (kind == kindOriginal ? metaBlock : 0) }

    public static func chunkCount(_ plain: Int64, _ chunk: Int) -> Int64 { plain <= 0 ? 1 : (plain + Int64(chunk) - 1) / Int64(chunk) }

    /// What a complete object of [kind] weighs for [plain] bytes of content: `24 [+ 2064] + P + 16 n`.
    public static func objectLength(_ kind: UInt8, _ plain: Int64) -> Int64 {
        Int64(dataStart(kind)) + plain + Int64(tag) * chunkCount(plain, chunkSize(kind))
    }

    /// The content length an object of [length] bytes holds, or nil when no content has that length (the non-canonical empty last chunk included).
    public static func plainLength(_ kind: UInt8, _ length: Int64) -> Int64? {
        let data = length - Int64(dataStart(kind))
        guard data >= Int64(tag) else { return nil }
        let step = Int64(chunkSize(kind) + tag)
        let n = (data + step - 1) / step
        let plain = data - Int64(tag) * n
        return plain >= 0 && objectLength(kind, plain) == length ? plain : nil
    }

    /// Where chunk [index] of an object starts.
    public static func chunkStart(_ kind: UInt8, _ index: Int64) -> Int64 { Int64(dataStart(kind)) + index * Int64(chunkSize(kind) + tag) }

    public static func header(_ kind: UInt8, salt: [UInt8]) -> [UInt8] {
        precondition(salt.count == Self.salt)
        return [0x47, 0x43, 0x42, version, kind, chunkLog2(kind), 0, 0] + salt
    }

    /// The salt of a header read from the bucket; throws when it is not one of ours of [expectedKind].
    public static func parseHeader(_ header: ArraySlice<UInt8>, expectedKind: UInt8) throws -> [UInt8] {
        let h = Array(header.prefix(Self.header))
        guard h.count == Self.header, h[0] == 0x47, h[1] == 0x43, h[2] == 0x42 else { throw CloudCryptoError("not a backup object") }
        guard h[3] == version else { throw CloudCryptoError("a newer backup format") }
        guard h[4] == expectedKind, h[5] == chunkLog2(expectedKind), h[6] == 0, h[7] == 0 else { throw CloudCryptoError("a different kind of object") }
        return Array(h[8..<Self.header])
    }

    /// Bytes 0 to 2 zero, 3 to 10 the chunk counter, 11 the flag (1 on the last chunk).
    static func nonce(_ counter: Int64, last: Bool) -> [UInt8] { [0, 0, 0] + Bytes.u64(counter) + [last ? 1 : 0] }

    static func aad(_ header: [UInt8], _ id: [UInt8]) -> [UInt8] { Bytes.utf8("gcb1") + header + id }

    /// The key of one object, from the master key (the recovery code's bytes for the key object) and the header's salt.
    static func objectKey(_ ikm: [UInt8], _ kind: UInt8, _ id: [UInt8], _ salt: [UInt8]) -> [UInt8] {
        Crypto.hkdf(ikm: ikm, salt: salt, info: Bytes.utf8("gcb1/obj") + [kind] + id)
    }

    static func metaKey(_ ikm: [UInt8], _ kind: UInt8, _ id: [UInt8], _ salt: [UInt8]) -> [UInt8] {
        Crypto.hkdf(ikm: ikm, salt: salt, info: Bytes.utf8("gcb1/meta") + [kind] + id)
    }

    /// A header and the key that goes with it, made together so a header is never paired with a key of another salt.
    public struct Fresh {
        public let header: [UInt8]
        public fileprivate(set) var key: [UInt8]
        public mutating func wipe() { Bytes.wipe(&key) }
    }

    /// The only way an object gets its header and key: **a fresh random salt every time**, even for the same id, so a file uploaded again never reuses a key
    /// with a counter nonce (CryptoKit, like the JCA, does not refuse a repeated key and nonce). Tests that need a fixed salt use [withSalt].
    public static func fresh(_ ikm: [UInt8], kind: UInt8, id: [UInt8]) throws -> Fresh { withSalt(ikm, kind: kind, id: id, salt: try Crypto.random(salt)) }

    static func withSalt(_ ikm: [UInt8], kind: UInt8, id: [UInt8], salt: [UInt8]) -> Fresh {
        Fresh(header: header(kind, salt: salt), key: objectKey(ikm, kind, id, salt))
    }

    /// The original's one metadata block: `u16 length || JSON || zero padding` to 2048 bytes, sealed under its own key with a zero nonce (the key is used once).
    static func sealMeta(_ ikm: [UInt8], id: [UInt8], header: [UInt8], json: [UInt8]) throws -> [UInt8] {
        precondition(json.count <= metaPlain - 2, "metadata too long")
        var plain = Bytes.u16(json.count) + json
        plain += [UInt8](repeating: 0, count: metaPlain - plain.count)
        var key = metaKey(ikm, kindOriginal, id, Array(header[8..<Self.header]))
        defer { Bytes.wipe(&key); Bytes.wipe(&plain) }
        return try Crypto.seal(key: key, nonce: [UInt8](repeating: 0, count: 12), aad: Bytes.utf8("gcb1/meta") + aad(header, id), plain: plain)
    }

    /// The JSON bytes of an original's metadata block, read from its first [dataStart] bytes. A length above 2046 or padding that is not all zero is refused.
    static func openMeta(_ ikm: [UInt8], id: [UInt8], headerAndMeta: ArraySlice<UInt8>) throws -> [UInt8] {
        let start = headerAndMeta.startIndex
        guard headerAndMeta.count >= dataStart(kindOriginal) else { throw CloudCryptoError("metadata block cut short") }
        let header = Array(headerAndMeta[start..<start + Self.header])
        let salt = try parseHeader(header[...], expectedKind: kindOriginal)
        var key = metaKey(ikm, kindOriginal, id, salt)
        defer { Bytes.wipe(&key) }
        let block = headerAndMeta[start + Self.header..<start + dataStart(kindOriginal)]
        var plain: [UInt8]
        do {
            plain = try Crypto.open(key: key, nonce: [UInt8](repeating: 0, count: 12), aad: Bytes.utf8("gcb1/meta") + aad(header, id), sealed: block)
        } catch {
            throw CloudCryptoError("metadata block does not open")
        }
        defer { Bytes.wipe(&plain) }
        let n = Int(plain[0]) << 8 | Int(plain[1])
        guard n <= metaPlain - 2, plain[(2 + n)...].allSatisfy({ $0 == 0 }) else { throw CloudCryptoError("metadata block damaged") }
        return Array(plain[2..<2 + n])
    }
}

/**
 * Encrypts what is written to it, chunk by chunk, into [sink]: the header, the metadata block (originals only), then the chunks (`SealingOutputStream`).
 * **One chunk is held back**, so the last one can carry the "last" flag. [finish] refuses a stream that is not the promised length; [close] before [finish]
 * poisons it, so a stream cut short by an error never comes out as a valid, authenticated short object.
 */
public final class SealingStream {
    private let sink: ([UInt8]) throws -> Void
    private var key: [UInt8]
    private let header: [UInt8]
    private let metaBlock: [UInt8]?
    private let aad: [UInt8]
    private let chunk: Int
    private let expectedPlain: Int64?
    private var hold: [UInt8] = []
    private var counter: Int64 = 0
    private var started = false
    private var finished = false
    private var poisoned = false

    public private(set) var plainBytes: Int64 = 0

    public init(key: [UInt8], header: [UInt8], id: [UInt8], metaBlock: [UInt8]?, chunk: Int, expectedPlain: Int64?, sink: @escaping ([UInt8]) throws -> Void) {
        self.key = key
        self.header = header
        self.metaBlock = metaBlock
        self.aad = CloudFormat.aad(header, id)
        self.chunk = chunk
        self.expectedPlain = expectedPlain
        self.sink = sink
        hold.reserveCapacity(chunk)
    }

    private func start() throws {
        guard !started else { return }
        started = true
        try sink(header)
        if let metaBlock { try sink(metaBlock) }
    }

    public func write<C: Collection>(_ bytes: C) throws where C.Element == UInt8 {
        guard !finished, !poisoned else { throw CloudCryptoError("the stream is finished") }
        try start()
        var at = bytes.startIndex
        while at != bytes.endIndex {
            // A full chunk is sealed only once more data follows: the last chunk must be able to say it is the last.
            if hold.count == chunk { try emit(last: false) }
            let take = min(bytes.distance(from: at, to: bytes.endIndex), chunk - hold.count)
            let end = bytes.index(at, offsetBy: take)
            hold.append(contentsOf: bytes[at..<end])
            at = end
            plainBytes += Int64(take)
        }
    }

    /// Seals the held chunk as the last one.
    public func finish() throws {
        guard !finished else { return }
        guard !poisoned else { throw CloudCryptoError("the stream was closed before it was finished") }
        if let expectedPlain, plainBytes != expectedPlain {
            poisoned = true
            throw CloudCryptoError("the content is not the length it was said to be")
        }
        try start()
        try emit(last: true)
        finished = true
        Bytes.wipe(&key)
    }

    /// Closing is not finishing: an unfinished stream is poisoned and its key and held chunk are zeroed.
    public func close() {
        guard !finished else { return }
        poisoned = true
        Bytes.wipe(&hold)
        Bytes.wipe(&key)
    }

    private func emit(last: Bool) throws {
        let sealed = try Crypto.seal(key: key, nonce: CloudFormat.nonce(counter, last: last), aad: aad, plain: hold)
        try sink(sealed)
        counter += 1
        Bytes.wipe(&hold)
        hold.removeAll(keepingCapacity: true)
    }
}

/// Seals and opens whole objects held in memory (thumbnails, index segments, the key object; an original too, in tests).
public enum CloudSeal {
    /// A complete small object of [kind]: header, then chunks, under a fresh salt. [ikm] is the master key (the recovery code's bytes for the key object).
    public static func seal(_ ikm: [UInt8], kind: UInt8, id: [UInt8], plain: [UInt8]) throws -> [UInt8] {
        var fresh = try CloudFormat.fresh(ikm, kind: kind, id: id)
        defer { fresh.wipe() }
        return try sealWith(fresh, kind: kind, id: id, metaBlock: nil, plain: plain)
    }

    static func sealWith(_ fresh: CloudFormat.Fresh, kind: UInt8, id: [UInt8], metaBlock: [UInt8]?, plain: [UInt8]) throws -> [UInt8] {
        var out: [UInt8] = []
        out.reserveCapacity(Int(CloudFormat.objectLength(kind, Int64(plain.count))))
        let stream = SealingStream(key: fresh.key, header: fresh.header, id: id, metaBlock: metaBlock, chunk: CloudFormat.chunkSize(kind), expectedPlain: Int64(plain.count)) { out += $0 }
        try stream.write(plain)
        try stream.finish()
        return out
    }

    /**
     * The content of a whole object of [kind]. The chunk count comes from the object's length (`n = ceil(body / step)`); every chunk must be at least a tag,
     * and **an empty last chunk after a full one is refused** (no writer makes it). Each chunk opens only with its own counter and the flag its place says.
     */
    public static func open(_ ikm: [UInt8], kind: UInt8, id: [UInt8], bytes: [UInt8]) throws -> [UInt8] {
        guard bytes.count >= CloudFormat.header else { throw CloudCryptoError("the object is cut short") }
        var key = CloudFormat.objectKey(ikm, kind, id, try CloudFormat.parseHeader(bytes[0..<CloudFormat.header], expectedKind: kind))
        defer { Bytes.wipe(&key) }
        return try open(objectKey: key, kind: kind, id: id, bytes: bytes)
    }

    /// The same with the object's own key given (a share link's `K_o` or `K_t`, which opens that one object and nothing else).
    public static func open(objectKey key: [UInt8], kind: UInt8, id: [UInt8], bytes: [UInt8]) throws -> [UInt8] {
        guard bytes.count >= CloudFormat.header else { throw CloudCryptoError("the object is cut short") }
        let header = Array(bytes[0..<CloudFormat.header])
        _ = try CloudFormat.parseHeader(header[...], expectedKind: kind)
        guard bytes.count >= CloudFormat.dataStart(kind) else { throw CloudCryptoError("the object is cut short") }
        let aad = CloudFormat.aad(header, id)
        let start = CloudFormat.dataStart(kind)
        let body = bytes.count - start
        let step = CloudFormat.chunkSize(kind) + CloudFormat.tag
        let n = max(1, (body + step - 1) / step)
        var out: [UInt8] = []
        for i in 0..<n {
            let from = start + i * step
            let size = min(step, bytes.count - from)
            let last = i == n - 1
            guard size >= CloudFormat.tag else { throw CloudCryptoError("the object is cut short") }
            if last, size == CloudFormat.tag, i > 0 { throw CloudCryptoError("the last chunk is empty") }
            do {
                out += try Crypto.open(key: key, nonce: CloudFormat.nonce(Int64(i), last: last), aad: aad, sealed: bytes[from..<from + size])
            } catch {
                throw CloudCryptoError("a chunk does not open")
            }
        }
        return out
    }
}
