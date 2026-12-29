import CryptoKit
import Foundation
import XCTest
@testable import GalleryCore

/**
 * The Android app's own known answers, made by its format code with fixed keys, salts and ids (`WebFixturesTest.kt` on branch `feat/share-viewer`,
 * `WebShareFixturesTest.kt` on `feat/share-core`). `Fixtures/web` is a byte-for-byte copy of `web/test/fixtures` at feat/share-viewer 6ae39b5c and
 * `Fixtures/share` of `web/test/fixtures/share` at feat/share-core 5d39e298; those branches change other files too, so they were copied, not merged.
 * Once `web/test/fixtures` is in this tree, `FixtureCopyTests` holds the copy to it.
 */
enum Fixtures {
    static let root = Bundle.module.url(forResource: "Fixtures", withExtension: nil)!

    static func bytes(_ path: String) throws -> [UInt8] { [UInt8](try Data(contentsOf: root.appendingPathComponent(path))) }

    static func json(_ path: String) throws -> [String: Any] {
        try JSONSerialization.jsonObject(with: Data(contentsOf: root.appendingPathComponent(path))) as! [String: Any]
    }

    /// How the Kotlin side makes every key, salt and id: the first [n] bytes of the SHA-256 of a label.
    static func fixed(_ label: String, _ n: Int) -> [UInt8] { Array(Crypto.sha256(Bytes.utf8(label)).prefix(n)) }

    static let master = fixed("web-fixture master", 32)
    static var code: CloudCode { CloudCode(raw: fixed("web-fixture code", 16)) }
}
