import Foundation
@testable import GalleryCore

struct Killed: Error {}

/// One log and one kill switch for a fake bucket and a fake store: from operation [killAt] on, every call throws, as if the process had died there.
final class World {
    var log: [String] = []
    var ops = 0
    var killAt: Int?

    func step(_ what: String) throws {
        ops += 1
        if let killAt, ops >= killAt { throw Killed() }
        log.append(what)
    }
}

/// Files in memory with the durability a real store promises: an append that a kill cuts leaves half its bytes; a replace is all or nothing.
final class MemoryStore: FileStore {
    let world: World
    var files: [String: [UInt8]] = [:]

    init(_ world: World = World()) { self.world = world }

    func read(_ name: String) throws -> [UInt8]? {
        try world.step("READ \(name)")
        return files[name]
    }

    func append(_ name: String, _ bytes: [UInt8]) throws {
        do {
            try world.step("APPEND \(name)")
        } catch {
            files[name, default: []] += bytes.prefix(bytes.count / 2)
            throw error
        }
        files[name, default: []] += bytes
    }

    func replace(_ name: String, _ bytes: [UInt8]) throws {
        try world.step("REPLACE \(name)")
        files[name] = bytes
    }
}

/// A bucket in memory that keeps a log of its requests and refuses what a real one must never be sent (a metadata tag outside `o/`).
final class FakeBucket: Bucket {
    let world: World
    var objects: [String: [UInt8]] = [:]
    var tags: [String: String] = [:]
    var uploads: [String: (key: String, parts: [Int: [UInt8]])] = [:]
    var failPut: ((String) -> Bool)?
    /// An error to answer a request with, by its log line (`PUT o/<id>`).
    var fail: ((String) -> Error?)?
    /// Objects whose ranged answers say a total one byte longer than the object.
    var lieTotal: Set<String> = []
    /// Objects whose `HEAD` answers a length one byte short, as a store that kept less than it was sent.
    var shortHead: Set<String> = []
    var initiated: [String: Int64] = [:]
    private var next = 0

    private func step(_ what: String) throws {
        try world.step(what)
        if let e = fail?(what) { throw e }
    }

    init(_ world: World) { self.world = world }

    struct Refused: Error {}

    func get(_ key: String) throws -> [UInt8]? {
        try step("GET \(key)")
        return objects[key]
    }

    func head(_ key: String) throws -> Int64? {
        try step("HEAD \(key)")
        return objects[key].map { Int64($0.count) - (shortHead.contains(key) ? 1 : 0) }
    }

    func rangedGet(_ key: String, from: Int64, to: Int64) throws -> RangedAnswer? {
        try step("RANGE \(key)")
        guard let o = objects[key] else { return nil }
        let end = min(Int(to), o.count - 1)
        return RangedAnswer(status: 206, contentRange: "bytes \(from)-\(end)/\(o.count + (lieTotal.contains(key) ? 1 : 0))", bytes: Array(o[Int(from)...end]))
    }

    func put(_ key: String, _ bytes: [UInt8], tag: String?) throws {
        guard tag == nil || key.hasPrefix("o/") else { throw Refused() }
        try step("PUT \(key)")
        if failPut?(key) == true { throw Refused() }
        objects[key] = bytes
        tags[key] = tag
    }

    func list(_ prefix: String) throws -> [ListedObject] {
        try step("LIST \(prefix)")
        return objects.keys.filter { $0.hasPrefix(prefix) }.sorted().map { ListedObject(key: $0, size: Int64(objects[$0]!.count)) }
    }

    func createMultipart(_ key: String, tag: String?) throws -> String {
        guard key.hasPrefix("o/") else { throw Refused() }
        try step("CREATE \(key)")
        next += 1
        let id = "upload-\(next)"
        uploads[id] = (key, [:])
        tags[key] = tag
        return id
    }

    func uploadPart(_ key: String, uploadId: String, number: Int, _ bytes: [UInt8]) throws -> String {
        try step("PART \(key) \(number)")
        guard uploads[uploadId]?.key == key else { throw Refused() }
        uploads[uploadId]!.parts[number] = bytes
        return Crypto.sha256Hex(bytes)
    }

    func complete(_ key: String, uploadId: String, etags: [String]) throws {
        try step("COMPLETE \(key)")
        guard let u = uploads[uploadId], u.key == key, u.parts.count == etags.count else { throw Refused() }
        let parts = (1...etags.count).map { u.parts[$0]! }
        guard parts.map(Crypto.sha256Hex) == etags else { throw Refused() }
        objects[key] = parts.flatMap { $0 }
        uploads[uploadId] = nil
    }

    func abort(_ key: String, uploadId: String) throws {
        try step("ABORT \(key)")
        uploads[uploadId] = nil
    }

    func listUploads(_ prefix: String) throws -> [OpenUpload] {
        try step("UPLOADS \(prefix)")
        return uploads.filter { $0.value.key.hasPrefix(prefix) }.sorted { $0.key < $1.key }.map { OpenUpload(key: $0.value.key, uploadId: $0.key, initiatedMs: initiated[$0.key] ?? 0) }
    }
}

final class FakeClock: Clock {
    var now: Int64 = 1_798_540_200_000
    func nowMs() -> Int64 { now }
}

final class FakeFile: ExportedFile {
    let bytes: [UInt8]
    var at = 0
    var onRead: ((Int) -> Void)?
    init(_ bytes: [UInt8]) { self.bytes = bytes }
    var size: Int64 { Int64(bytes.count) }

    func read(max: Int) throws -> [UInt8] {
        onRead?(at)
        let piece = Array(bytes[at..<min(bytes.count, at + max)])
        at += piece.count
        return piece
    }

    func close() {}
}

final class FakeSource: PhotoSource {
    var list: [PhotoItem] = []
    var data: [String: [UInt8]] = [:]
    var thumbs: [String: [UInt8]] = [:]
    var notLocal: Set<String> = []
    /// Keys whose export finds too little free space, with the space each needs.
    var noRoom: [String: Int64] = [:]
    var onRead: [String: (Int) -> Void] = [:]

    @discardableResult
    func add(_ key: String, size: Int, added: Int64 = 1_700_000_000_000, mod: Int64 = 0, version: String = "1", thumb: Bool = true) -> PhotoItem {
        let item = PhotoItem(key: key, name: "IMG_\(list.count + 1).jpg", mime: "image/jpeg", takenMs: added - 1000, addedMs: added, modifiedMs: mod, width: 4032, height: 3024,
                             version: version)
        list.append(item)
        data[key] = (0..<size).map { UInt8(truncatingIfNeeded: $0 &* 31 &+ key.utf8.count) }
        if thumb { thumbs[key] = Array(repeating: 0xD8, count: 300) }
        return item
    }

    func items() throws -> [PhotoItem] { list }

    func export(_ item: PhotoItem) throws -> ExportedFile {
        if notLocal.contains(item.key) { throw PhotoSourceError.notOnThisPhone }
        if let needs = noRoom[item.key] { throw PhotoSourceError.needsRoom(needs: needs) }
        let f = FakeFile(data[item.key]!)
        f.onRead = onRead[item.key]
        return f
    }

    func thumbnail(_ item: PhotoItem) -> [UInt8]? { thumbs[item.key] }
}
