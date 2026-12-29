// Drives the iPhone core (GalleryCore's sources, compiled with this file as one module by tools/vectors/check.sh): one JSON request a line on
// stdin, one JSON answer a line on stdout (the protocol is in matrix.mjs). Keys arrive on stdin, made at runtime by the caller.

import Foundation

func reply(_ o: [String: Any]) {
    let d = try! JSONSerialization.data(withJSONObject: o, options: [.sortedKeys])
    print(String(decoding: d, as: UTF8.self))
}

struct DriverError: Error {}

func bytes(_ path: String) throws -> [UInt8] {
    guard let d = FileManager.default.contents(atPath: path) else { throw DriverError() }
    return [UInt8](d)
}

func sign(_ c: [String: Any]) -> [String: Any] {
    let who = BucketCredentials(keyId: c["keyId"] as! String, appKey: c["secret"] as! String)
    if let expires = c["expires"] as? Int {
        let p = SigV4.presign(who, region: c["region"] as! String, host: c["host"] as! String, path: c["path"] as! String, amzDate: c["date"] as! String, expiresSeconds: Int64(expires))
        return ["signature": p.signature, "url": p.url]
    }
    let pairs = { (k: String) -> [(String, String)] in ((c[k] as? [[String]]) ?? []).map { ($0[0], $0[1]) } }
    let s = SigV4.sign(who, region: c["region"] as! String, method: c["method"] as! String, path: c["path"] as! String, query: pairs("query"), headers: pairs("headers"),
                       payloadSha256: c["payload"] as! String, amzDate: c["date"] as! String)
    return ["signature": s.signature]
}

func run(_ r: [String: Any]) throws -> [String: Any] {
    let op = r["op"] as! String
    if op == "sign" { return sign(r["case"] as! [String: Any]) }
    let kind = UInt8(r["kind"] as! Int)
    guard let ikm = Bytes.fromBase64url(r["ikm"] as! String), let id = Bytes.fromHex(r["id"] as! String) else { throw DriverError() }
    if op == "seal" {
        let plain = try bytes(r["in"] as! String)
        var sealed: [UInt8]
        if kind == CloudFormat.kindOriginal {
            var fresh = try CloudFormat.fresh(ikm, kind: kind, id: id)
            defer { fresh.wipe() }
            let block = try CloudFormat.sealMeta(ikm, id: id, header: fresh.header, json: Array((r["meta"] as! String).utf8))
            sealed = try CloudSeal.sealWith(fresh, kind: kind, id: id, metaBlock: block, plain: plain)
        } else {
            sealed = try CloudSeal.seal(ikm, kind: kind, id: id, plain: plain)
        }
        guard FileManager.default.createFile(atPath: r["out"] as! String, contents: Data(sealed)) else { throw DriverError() }
        return ["length": sealed.count]
    }
    let all = try bytes(r["in"] as! String)
    var out: [String: Any] = [:]
    if kind == CloudFormat.kindOriginal {
        guard all.count >= CloudFormat.dataStart(kind) else { throw DriverError() }
        let json = try CloudFormat.openMeta(ikm, id: id, headerAndMeta: all[0..<CloudFormat.dataStart(kind)])
        guard let e = CloudEntry.fromJson(String(decoding: json, as: UTF8.self)), e.id == r["id"] as! String else { throw DriverError() }
        out["metaSize"] = e.size
    }
    let plain = try CloudSeal.open(ikm, kind: kind, id: id, bytes: all)
    if kind == CloudFormat.kindIndex {
        if let s = CloudEntry.parseSegment(plain) {
            out["segment"] = ["seq": Int(s.seq), "entries": s.entries.count, "damaged": s.malformed]
        } else {
            out["segment"] = NSNull()
        }
    }
    out["size"] = plain.count
    out["sha256"] = Crypto.sha256Hex(plain)
    return out
}

while let line = readLine() {
    let r = try! JSONSerialization.jsonObject(with: Data(line.utf8)) as! [String: Any]
    do {
        var o = try run(r)
        o["ok"] = true
        reply(o)
    } catch {
        reply(["ok": false, "error": String(describing: type(of: error))])
    }
}
