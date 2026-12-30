import CryptoKit
import Foundation
import XCTest
@testable import GalleryCore

/**
 * The Android app's own known answers, made by its format code with fixed keys, salts and ids (`WebFixturesTest.kt`, `WebShareFixturesTest.kt`).
 * `Fixtures/web` is a byte-for-byte copy of the repository's `vectors/repo`, `Fixtures/share` of `vectors/share` and `Fixtures/lines2` of `vectors/lines2`,
 * bundled so the tests also run where the source tree is not at hand; `FixtureCopyTests` holds the copy to `vectors/`.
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

/// The package's `vectors/` folder itself (see its README), read from the source tree (this file is in swift/Tests/GalleryCoreTests).
enum Vectors {
    static let root = URL(fileURLWithPath: #filePath).deletingLastPathComponent().appendingPathComponent("../../../vectors").standardizedFileURL

    static func json(_ path: String) throws -> [String: Any] {
        try JSONSerialization.jsonObject(with: Data(contentsOf: root.appendingPathComponent(path))) as! [String: Any]
    }
}
