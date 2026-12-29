import Foundation
import GalleryCore
import Security

/// What the Keychain holds for the destination (docs/IOS_APP.md section 5): the bucket's key, the recovery code's 16 bytes, the master key and the place they are for.
struct CloudSecrets: Equatable, CustomStringConvertible, CustomDebugStringConvertible {
    var keyId: String
    var appKey: String
    var code: [UInt8]
    var master: [UInt8]
    /// `CloudKeys.targetId` of the destination: a run whose saved place is another one is refused.
    var target: String

    var description: String { "CloudSecrets(hidden)" }
    var debugDescription: String { description }

    private struct Stored: Codable {
        let v: Int
        let keyId: String
        let appKey: String
        let code: String
        let master: String
        let target: String
    }

    func encoded() throws -> Data {
        try JSONEncoder().encode(Stored(v: 1, keyId: keyId, appKey: appKey, code: Bytes.base64url(code), master: Bytes.base64url(master), target: target))
    }

    static func decoded(_ data: Data) -> CloudSecrets? {
        guard let s = try? JSONDecoder().decode(Stored.self, from: data), s.v == 1, let code = Bytes.fromBase64url(s.code), code.count == CloudCode.rawBytes,
            let master = Bytes.fromBase64url(s.master), master.count == 32
        else { return nil }
        return CloudSecrets(keyId: s.keyId, appKey: s.appKey, code: code, master: master, target: s.target)
    }
}

/// The four SecItem calls, so the store is tested without the Keychain (an unsigned build has no Keychain entitlement on the simulator).
protocol KeychainItems {
    func copy(_ query: [String: Any]) -> (OSStatus, Data?)
    func add(_ attributes: [String: Any]) -> OSStatus
    func update(_ query: [String: Any], _ attributes: [String: Any]) -> OSStatus
    func delete(_ query: [String: Any]) -> OSStatus
}

struct SystemKeychain: KeychainItems {
    func copy(_ query: [String: Any]) -> (OSStatus, Data?) {
        var out: CFTypeRef?
        let status = SecItemCopyMatching(query as CFDictionary, &out)
        return (status, out as? Data)
    }

    func add(_ attributes: [String: Any]) -> OSStatus { SecItemAdd(attributes as CFDictionary, nil) }

    func update(_ query: [String: Any], _ attributes: [String: Any]) -> OSStatus { SecItemUpdate(query as CFDictionary, attributes as CFDictionary) }

    func delete(_ query: [String: Any]) -> OSStatus { SecItemDelete(query as CFDictionary) }
}

enum KeychainError: Error, Equatable {
    /// The item is there and cannot be read as this app's (another build's, or damaged): set up again.
    case unreadable
    case status(OSStatus)
}

/**
 * One generic password item, readable after the first unlock so a background run can use it, kept on this iPhone only (`SecItem.h`: "will never migrate to a new
 * device") and never synchronised to iCloud Keychain.
 */
final class KeychainStore {
    static let service = "com.markfoundry.gallery.cloud"
    static let account = "destination"
    private let items: KeychainItems
    private let service: String

    /// [service]: the app's own, or a throwaway one for a test, which can then never touch the saved key and code.
    init(items: KeychainItems = SystemKeychain(), service: String = KeychainStore.service) {
        self.items = items
        self.service = service
    }

    private var query: [String: Any] {
        [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: service,
            kSecAttrAccount as String: Self.account,
            kSecAttrSynchronizable as String: false,
        ]
    }

    /// The saved secrets, nil when none are saved.
    func load() throws -> CloudSecrets? {
        var q = query
        q[kSecReturnData as String] = true
        q[kSecMatchLimit as String] = kSecMatchLimitOne
        let (status, data) = items.copy(q)
        if status == errSecItemNotFound { return nil }
        guard status == errSecSuccess else { throw KeychainError.status(status) }
        guard var data, let secrets = CloudSecrets.decoded(data) else { throw KeychainError.unreadable }
        data.resetBytes(in: 0..<data.count)
        return secrets
    }

    func save(_ secrets: CloudSecrets) throws {
        var data = try secrets.encoded()
        defer { data.resetBytes(in: 0..<data.count) }
        let attributes: [String: Any] = [
            kSecValueData as String: data,
            kSecAttrAccessible as String: kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly,
        ]
        var status = items.add(query.merging(attributes) { _, new in new })
        if status == errSecDuplicateItem { status = items.update(query, attributes) }
        guard status == errSecSuccess else { throw KeychainError.status(status) }
    }

    func delete() throws {
        let status = items.delete(query)
        guard status == errSecSuccess || status == errSecItemNotFound else { throw KeychainError.status(status) }
    }
}
