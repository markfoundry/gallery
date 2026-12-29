// Drives the generated Swift bindings: opens the fixture key object with the recovery code, then the thumbnail with M, seals
// and re-opens a thumbnail, refuses a changed byte, derives a key and signs one request. Argument: the fixture folder
// (vectors/repo). Run by checks/toolchain.sh.
import CryptoKit
import Foundation

let dir = CommandLine.arguments[1]
func file(_ rel: String) -> Data { FileManager.default.contents(atPath: "\(dir)/\(rel)")! }
let expected = try! JSONSerialization.jsonObject(with: file("expected.json")) as! [String: Any]
let thumb = expected["thumbnail"] as! [String: Any]

// The code's 16 bytes: Crockford base32 of the canonical text, the secret first (CLOUD_BACKUP.md section 2).
let alphabet = Array("0123456789ABCDEFGHJKMNPQRSTVWXYZ")
var bits = [UInt8]()
for c in (expected["code"] as! String) where c != "-" {
    let v = alphabet.firstIndex(of: c)!
    for i in (0..<5).reversed() { bits.append(UInt8((v >> i) & 1)) }
}
let secret = Data((0..<16).map { b in (0..<8).reduce(UInt8(0)) { $0 << 1 | bits[b * 8 + $1] } })

func hex(_ d: Data) -> String { d.map { String(format: "%02x", $0) }.joined() }
func unhex(_ s: String) -> Data { Data(stride(from: 0, to: s.count, by: 2).map { UInt8(s.dropFirst($0).prefix(2), radix: 16)! }) }

let k = try openObject(ikm: secret, kind: 4, id: Data(count: 32), sealed: file("bucket/k"))
precondition(k.count == 33 && k.first == 1)
let m = k.dropFirst()
let id = unhex(thumb["id"] as! String)
let plain = try openObject(ikm: Data(m), kind: 2, id: id, sealed: file("bucket/t/\(thumb["id"] as! String)"))
precondition(hex(Data(SHA256.hash(data: plain))) == thumb["sha256"] as! String, "thumbnail hash")
let again = try sealObject(ikm: Data(m), kind: 2, id: id, plain: plain, metaJson: nil)
let reopened = try openObject(ikm: Data(m), kind: 2, id: id, sealed: again)
precondition(reopened == plain)
var bad = again
bad[bad.count - 1] ^= 1
do { _ = try openObject(ikm: Data(m), kind: 2, id: id, sealed: bad); preconditionFailure("a changed byte opened") } catch FfiError.Tag {} catch { preconditionFailure("another error: \(error)") }
let key = try deriveKey(ikm: Data(m), kind: 2, id: id, header: again.prefix(24))
precondition(key.count == 32)
let signed = try signRequest(keyId: "id", applicationKey: "value", region: "us-west-004",
    request: HttpRequest(method: "GET", path: "/b/k", query: [], headers: [Field(name: "host", value: "h.example")], payloadSha256: "UNSIGNED-PAYLOAD"),
    unixMs: 1_798_540_200_000)
precondition(signed.map { $0.name } == ["x-amz-date", "x-amz-content-sha256", "Authorization"] && signed[0].value == "20261229T103000Z")
print("swift: k, thumbnail, seal and reopen, tamper refused, derive_key, sign_request: ok")
