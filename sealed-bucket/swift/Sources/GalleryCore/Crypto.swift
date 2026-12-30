import CryptoKit
import Foundation
import Security

/// An object or record that cannot be opened: a wrong key, a changed byte, a cut or reordered stream, or a header that is not ours. The text says which, never what was inside.
public struct CloudCryptoError: Error, Equatable, CustomStringConvertible {
    public let reason: String
    public init(_ reason: String) { self.reason = reason }
    public var description: String { "CloudCryptoError(\(reason))" }
}

/// The primitives of the format over CryptoKit (docs/IOS_APP.md section 2). Keys and outputs are `[UInt8]`.
public enum Crypto {
    public static let nonceBytes = 12
    public static let tagBytes = 16

    public static func sha256(_ data: [UInt8]) -> [UInt8] { Array(SHA256.hash(data: data)) }

    public static func sha256Hex(_ data: [UInt8]) -> String { Bytes.hex(SHA256.hash(data: data)) }

    public static func hmac(_ key: [UInt8], _ parts: [UInt8]...) -> [UInt8] {
        var mac = HMAC<SHA256>(key: SymmetricKey(data: key))
        for p in parts { mac.update(data: p) }
        return Array(mac.finalize())
    }

    /// HKDF-SHA256 (RFC 5869).
    public static func hkdf(ikm: [UInt8], salt: [UInt8], info: [UInt8], length: Int = 32) -> [UInt8] {
        let key = HKDF<SHA256>.deriveKey(inputKeyMaterial: SymmetricKey(data: ikm), salt: salt, info: info, outputByteCount: length)
        return key.withUnsafeBytes { Array($0) }
    }

    /// AES-256-GCM with a nonce the format builds: `ciphertext || tag`.
    public static func seal(key: [UInt8], nonce: [UInt8], aad: [UInt8], plain: some DataProtocol) throws -> [UInt8] {
        do {
            let box = try AES.GCM.seal(plain, using: SymmetricKey(data: key), nonce: AES.GCM.Nonce(data: nonce), authenticating: aad)
            return Array(box.ciphertext) + Array(box.tag)
        } catch {
            throw CloudCryptoError("could not seal")
        }
    }

    /// Opens `ciphertext || tag` sealed by [seal].
    public static func open(key: [UInt8], nonce: [UInt8], aad: [UInt8], sealed: ArraySlice<UInt8>) throws -> [UInt8] {
        guard sealed.count >= tagBytes else { throw CloudCryptoError("cut short") }
        do {
            let box = try AES.GCM.SealedBox(nonce: AES.GCM.Nonce(data: nonce), ciphertext: sealed.dropLast(tagBytes), tag: sealed.suffix(tagBytes))
            return Array(try AES.GCM.open(box, using: SymmetricKey(data: key), authenticating: aad))
        } catch {
            throw CloudCryptoError("does not open")
        }
    }

    /// A seal with a random nonce, written first: `nonce || ciphertext || tag` (the journal's records, as the Kotlin `Gcm.seal`).
    public static func sealWithRandomNonce(key: [UInt8], plain: [UInt8], aad: [UInt8]) throws -> [UInt8] {
        let nonce = try random(nonceBytes)
        return nonce + (try seal(key: key, nonce: nonce, aad: aad, plain: plain))
    }

    public static func openWithNonce(key: [UInt8], sealed: ArraySlice<UInt8>, aad: [UInt8]) throws -> [UInt8] {
        guard sealed.count >= nonceBytes + tagBytes else { throw CloudCryptoError("cut short") }
        return try open(key: key, nonce: Array(sealed.prefix(nonceBytes)), aad: aad, sealed: sealed.dropFirst(nonceBytes))
    }

    /// Bytes from the system's secure generator. A failure throws: there is no fallback.
    public static func random(_ count: Int) throws -> [UInt8] {
        var out = [UInt8](repeating: 0, count: count)
        guard SecRandomCopyBytes(kSecRandomDefault, count, &out) == errSecSuccess else { throw CloudCryptoError("no random bytes") }
        return out
    }
}
