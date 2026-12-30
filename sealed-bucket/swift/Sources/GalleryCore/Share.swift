import Foundation

/// How a link's viewer gets the addresses: tier 1 carries presigned ones, tier 2 asks the share service.
public enum ShareTier: Int, Sendable {
    case presigned = 1
    case service = 2
}

/// The web addresses of a share (`ShareAddress.kt`), checked without opening anything.
enum ShareAddress {
    /// A DNS name with a dot, lower case, no port, path or user, not an address and not `localhost` (`BucketEndpoint.host`).
    static func isHost(_ h: String) -> Bool {
        guard h.utf8.count <= 253, h.utf8.allSatisfy({ (0x61...0x7A).contains($0) || (0x30...0x39).contains($0) || $0 == 0x2D || $0 == 0x2E }) else { return false }
        let labels = h.split(separator: ".", omittingEmptySubsequences: false)
        guard labels.count >= 2, labels.allSatisfy({ !$0.isEmpty && $0.utf8.count <= 63 && !$0.hasPrefix("-") && !$0.hasSuffix("-") }) else { return false }
        return !labels.last!.utf8.allSatisfy { (0x30...0x39).contains($0) } && h != "localhost" && !h.hasSuffix(".localhost")
    }

    /// An https address with a host, no user part and no fragment, whose path ends with `/` and [name].
    static func isObjectUrl(_ url: String, _ name: String) -> Bool {
        // Any `@` part, even an empty user before a `:`, makes `user` non-nil.
        guard let c = URLComponents(string: url), c.scheme == "https", let host = c.host, !host.isEmpty, c.user == nil, c.fragment == nil else { return false }
        return c.percentEncodedPath.hasSuffix("/" + name)
    }

    /// The fragment of a link that is exactly `https://<host>/#<fragment>`, or nil.
    static func fragment(_ link: String) -> String? {
        // The prefix leaves no room for a user, a port, a path or a query.
        guard let c = URLComponents(string: link), c.scheme == "https", let host = c.host, isHost(host), link.hasPrefix("https://\(host)/#"),
            let f = c.percentEncodedFragment, !f.isEmpty
        else { return nil }
        return f
    }
}

/// Base64url with no padding, read strictly: only the one spelling that encodes the bytes back the same.
enum ShareText {
    static func bytes(_ text: String) -> [UInt8]? { Bytes.fromBase64url(text).flatMap { Bytes.base64url($0) == text ? $0 : nil } }

    /// A 32-byte key (`S`, `K_o`, `K_t`).
    static func key(_ text: String) -> [UInt8]? { bytes(text).flatMap { $0.count == 32 ? $0 : nil } }
}

/**
 * A share link (`ShareLink.kt`): everything that opens the share is in the fragment. Tier 1 `#1.<S>.<shareId>.<base64url of the presigned address of s/<shareId>>`,
 * tier 2 `#2.<S>.<shareId>`. Its description says nothing of `S`.
 */
public struct ShareLink: CustomStringConvertible, CustomReflectable {
    public let tier: ShareTier
    let s: [UInt8]
    /// 32 lower-case hex characters.
    public let shareId: String
    public let manifestUrl: String?

    public var description: String { "ShareLink(tier \(tier.rawValue), hidden)" }
    public var customMirror: Mirror { Mirror(self, children: [:]) }

    /// The link in [text], or nil when it is not exactly one of the two forms.
    public static func parse(_ text: String) -> ShareLink? {
        guard let f = ShareAddress.fragment(text) else { return nil }
        let parts = f.split(separator: ".", omittingEmptySubsequences: false).map(String.init)
        guard let tier = parts.first.flatMap({ Int($0) }).flatMap(ShareTier.init), parts[0] == "\(tier.rawValue)", parts.count == (tier == .presigned ? 4 : 3),
            let s = ShareText.key(parts[1]), let name = Bytes.fromHex(parts[2]), name.count == 16
        else { return nil }
        guard tier == .presigned else { return ShareLink(tier: tier, s: s, shareId: parts[2], manifestUrl: nil) }
        guard let url = ShareText.bytes(parts[3]).flatMap(Utf8.strict), ShareAddress.isObjectUrl(url, "s/" + parts[2]) else { return nil }
        return ShareLink(tier: tier, s: s, shareId: parts[2], manifestUrl: url)
    }

    /// The most a manifest's plaintext may be, and the length of the object that holds it.
    public static let maxPlain = 8 << 20
    static let maxObject = CloudFormat.objectLength(CloudFormat.kindShare, Int64(maxPlain))

    /// The manifest's plaintext from the bytes of `s/<shareId>`; throws for another kind, name or `S`, any changed byte, and an object longer than a manifest can be.
    public func openManifest(_ bytes: [UInt8]) throws -> [UInt8] {
        guard Int64(bytes.count) <= Self.maxObject else { throw CloudCryptoError("longer than a share manifest can be") }
        return try CloudSeal.open(s, kind: CloudFormat.kindShare, id: IndexRead.segmentId(hex: shareId)!, bytes: bytes)
    }
}

/// The plaintext of a share manifest (`ShareManifest.kt`): read with the strict rules of `CLOUD_BACKUP.md` section 5, types checked and never coerced.
public struct ShareManifest: Equatable {
    public static let maxItems = 500

    public struct Item: Equatable, CustomStringConvertible, CustomReflectable {
        public let id: String
        public let name: String
        public let mime: String
        public let size: Int64
        public let width: Int32
        public let height: Int32
        public let takenMs: Int64
        let original: [UInt8]
        let thumb: [UInt8]?
        /// Tier 1 only: the presigned addresses of `o/<id>` and, with a thumbnail, `t/<id>`.
        public let originalUrl: String?
        public let thumbUrl: String?

        public var hasThumbnail: Bool { thumb != nil }
        public var description: String { "Item(hidden)" }
        public var customMirror: Mirror { Mirror(self, children: [:]) }

        /// The file's bytes from the bytes of `o/<id>`: opened with `K_o`, the metadata block skipped, and the object exactly the length its size implies.
        public func open(original bytes: [UInt8]) throws -> [UInt8] {
            guard Int64(bytes.count) == CloudFormat.objectLength(CloudFormat.kindOriginal, size) else { throw CloudCryptoError("not the length the link says") }
            return try CloudSeal.open(objectKey: original, kind: CloudFormat.kindOriginal, id: Bytes.fromHex(id)!, bytes: bytes)
        }

        public func open(thumbnail bytes: [UInt8]) throws -> [UInt8] {
            guard let thumb else { throw CloudCryptoError("the link has no thumbnail for this item") }
            return try CloudSeal.open(objectKey: thumb, kind: CloudFormat.kindThumb, id: Bytes.fromHex(id)!, bytes: bytes)
        }
    }

    public let createdMs: Int64
    /// 0: no end.
    public let endMs: Int64
    public let title: String?
    public let items: [Item]

    public enum Read: Equatable {
        case ok(ShareManifest)
        /// `sv` above 1: "this link was made by a newer version".
        case newer
        /// Not strict JSON or UTF-8, a field missing or of the wrong type, over the caps, or not of the link's tier.
        case damaged
    }

    private struct Bad: Error {}

    public static func read(_ plain: [UInt8], tier: ShareTier) -> Read {
        guard plain.count <= ShareLink.maxPlain, let json = Utf8.strict(plain), let o = StrictJson.object(json) else { return .damaged }
        guard case .integer(let sv)? = o["sv"] else { return .damaged }
        if sv > 1 { return .newer }
        guard sv == 1, case .array(let list)? = o["i"], (1...maxItems).contains(list.count) else { return .damaged }
        do {
            let items = try list.map { v -> Item in
                guard case .object(let i) = v else { throw Bad() }
                return try item(i, tier)
            }
            guard Set(items.map(\.id)).count == items.count, let c = try whole(o, "c"), let e = try whole(o, "e"), e >= 0 else { return .damaged }
            return .ok(ShareManifest(createdMs: c, endMs: e, title: try text(o, "title"), items: items))
        } catch {
            return .damaged
        }
    }

    private static func item(_ o: JSONObject, _ tier: ShareTier) throws -> Item {
        guard let id = try text(o, "id"), CloudEntry.isId(id), let name = try text(o, "n"), let size = try whole(o, "s"), size >= 0,
            let original = try text(o, "k").flatMap(ShareText.key)
        else { throw Bad() }
        let thumb = try text(o, "tk").map { t -> [UInt8] in
            guard let k = ShareText.key(t) else { throw Bad() }
            return k
        }
        var urls: (String, String?)?
        switch o["u"] {
        case nil: urls = nil
        case .object(let u)?:
            guard let ou = try text(u, "o"), ShareAddress.isObjectUrl(ou, "o/" + id) else { throw Bad() }
            let tu = try text(u, "th")
            if let tu, !ShareAddress.isObjectUrl(tu, "t/" + id) { throw Bad() }
            urls = (ou, tu)
        default: throw Bad()
        }
        // Tier 1 carries the addresses on every item and tier 2 on none; a thumbnail's address goes with a thumbnail's key.
        guard (urls != nil) == (tier == .presigned), urls.map({ ($0.1 != nil) == (thumb != nil) }) ?? true else { throw Bad() }
        let w = try whole(o, "w") ?? 0
        let h = try whole(o, "h") ?? 0
        guard let width = Int32(exactly: w), let height = Int32(exactly: h) else { throw Bad() }
        return Item(id: id, name: name, mime: try text(o, "m") ?? "", size: size, width: width, height: height, takenMs: try whole(o, "dt") ?? 0, original: original, thumb: thumb,
                    originalUrl: urls?.0, thumbUrl: urls?.1)
    }

    private static func text(_ o: JSONObject, _ key: String) throws -> String? {
        switch o[key] {
        case nil: return nil
        case .string(let s)?: return s
        default: throw Bad()
        }
    }

    private static func whole(_ o: JSONObject, _ key: String) throws -> Int64? {
        switch o[key] {
        case nil: return nil
        case .integer(let v)?: return v
        default: throw Bad()
        }
    }
}
