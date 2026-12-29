import Security
import XCTest

@testable import Gallery

/// A Keychain in memory, keyed by service and account, that keeps the attributes it was given.
final class FakeKeychain: KeychainItems {
    var items: [String: [String: Any]] = [:]
    var adds = 0
    var updates = 0
    /// The attributes each update was given, so a test sees that the accessibility is set again on an update too.
    var updated: [[String: Any]] = []

    private func key(_ q: [String: Any]) -> String { "\(q[kSecAttrService as String] ?? "")/\(q[kSecAttrAccount as String] ?? "")" }

    func copy(_ query: [String: Any]) -> (OSStatus, Data?) {
        guard let item = items[key(query)] else { return (errSecItemNotFound, nil) }
        return (errSecSuccess, item[kSecValueData as String] as? Data)
    }

    func add(_ attributes: [String: Any]) -> OSStatus {
        adds += 1
        if items[key(attributes)] != nil { return errSecDuplicateItem }
        items[key(attributes)] = attributes
        return errSecSuccess
    }

    func update(_ query: [String: Any], _ attributes: [String: Any]) -> OSStatus {
        updates += 1
        updated.append(attributes)
        guard let item = items[key(query)] else { return errSecItemNotFound }
        items[key(query)] = item.merging(attributes) { _, new in new }
        return errSecSuccess
    }

    func delete(_ query: [String: Any]) -> OSStatus { items.removeValue(forKey: key(query)) == nil ? errSecItemNotFound : errSecSuccess }
}

final class KeychainStoreTests: XCTestCase {
    /// Built at run time: nothing key-shaped is written in the tree.
    static func sample(_ seed: UInt8 = 1) -> CloudSecrets {
        CloudSecrets(
            keyId: String(repeating: "k", count: 12), appKey: String(repeating: "a", count: 20), code: [UInt8](repeating: seed, count: 16),
            master: [UInt8](repeating: seed &+ 1, count: 32), target: "cloud:s3.example.invalid/bucket/"
        )
    }

    func testSavedSecretsLoadBack() throws {
        let fake = FakeKeychain()
        let store = KeychainStore(items: fake)
        XCTAssertNil(try store.load())
        try store.save(Self.sample())
        XCTAssertEqual(try store.load(), Self.sample())
    }

    func testTheItemIsAfterFirstUnlockOnThisDeviceAndNotSynchronised() throws {
        let fake = FakeKeychain()
        try KeychainStore(items: fake).save(Self.sample())
        let item = try XCTUnwrap(fake.items.values.first)
        XCTAssertEqual(item[kSecClass as String] as? String, kSecClassGenericPassword as String)
        XCTAssertEqual(item[kSecAttrService as String] as? String, "com.markfoundry.gallery.cloud")
        XCTAssertEqual(item[kSecAttrAccessible as String] as? String, kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly as String)
        XCTAssertEqual(item[kSecAttrSynchronizable as String] as? Bool, false)
    }

    func testSavingAgainUpdatesTheOneItem() throws {
        let fake = FakeKeychain()
        let store = KeychainStore(items: fake)
        try store.save(Self.sample(1))
        try store.save(Self.sample(5))
        XCTAssertEqual(fake.items.count, 1)
        XCTAssertEqual(fake.updates, 1)
        XCTAssertEqual(try store.load(), Self.sample(5))
        XCTAssertEqual(fake.updated.first?[kSecAttrAccessible as String] as? String, kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly as String,
                       "an update sets the accessibility again: an item first made by another build keeps no weaker one")
    }

    func testAStoreOfAnotherServiceNeverTouchesTheSavedItem() throws {
        let fake = FakeKeychain()
        try KeychainStore(items: fake).save(Self.sample(1))
        let other = KeychainStore(items: fake, service: KeychainStore.service + ".test")
        try other.save(Self.sample(2))
        try other.delete()
        XCTAssertEqual(try KeychainStore(items: fake).load(), Self.sample(1))
    }

    func testDeleteRemovesAndNothingSavedIsFine() throws {
        let fake = FakeKeychain()
        let store = KeychainStore(items: fake)
        XCTAssertNoThrow(try store.delete())
        try store.save(Self.sample())
        try store.delete()
        XCTAssertNil(try store.load())
    }

    func testAnItemThatDoesNotDecodeIsUnreadableNotMissing() throws {
        let fake = FakeKeychain()
        fake.items["com.markfoundry.gallery.cloud/destination"] = [kSecValueData as String: Data("{}".utf8)]
        XCTAssertThrowsError(try KeychainStore(items: fake).load()) { XCTAssertEqual($0 as? KeychainError, .unreadable) }
    }

    func testAShortCodeOrKeyDoesNotDecode() throws {
        var s = Self.sample()
        s.master = [1, 2, 3]
        XCTAssertNil(CloudSecrets.decoded(try s.encoded()))
        s = Self.sample()
        s.code = [1]
        XCTAssertNil(CloudSecrets.decoded(try s.encoded()))
    }

    func testSecretsNeverPrint() {
        let s = Self.sample()
        XCTAssertEqual("\(s)", "CloudSecrets(hidden)")
        XCTAssertEqual(String(reflecting: s), "CloudSecrets(hidden)")
    }

    /// The real Keychain, under a throwaway service of its own (run on the iPhone it never touches the saved key and code). An unsigned build on the simulator
    /// has no Keychain entitlement (-34018), so the round trip is seen only on a signed build.
    func testTheRealKeychainRoundTripWhenTheBuildIsSigned() throws {
        let store = KeychainStore(service: KeychainStore.service + ".test")
        do {
            try store.save(Self.sample(3))
        } catch KeychainError.status(errSecMissingEntitlement) {
            throw XCTSkip("no Keychain entitlement in an unsigned build: not seen, needs a signed build")
        }
        defer { try? store.delete() }
        XCTAssertEqual(try store.load(), Self.sample(3))
    }
}
