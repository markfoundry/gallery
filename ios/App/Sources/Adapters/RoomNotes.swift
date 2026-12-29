import Foundation
import GalleryCore

/**
 * Files left for later for want of room, with the free space each needs (docs/IOS_APP.md section 4.1). The size of a file is known only after its export, so
 * without these notes a 5 GB video would be written out and thrown away again at every press while the iPhone stays as full. Kept in the file store
 * (`room.json`), forgotten for a file once it fits or leaves the library.
 */
final class RoomNotes {
    static let name = "room.json"

    struct Note: Codable, Equatable {
        /// The free space the file needs before its export.
        var needs: Int64
        /// False when the disk filled during the export: the file is bigger than what was written, so [needs] is the least it needs.
        var exact: Bool
    }

    private let store: FileStore
    private var notes: [String: Note]

    init(store: FileStore) {
        self.store = store
        notes = (try? store.read(Self.name)).flatMap { $0 }.flatMap { try? JSONDecoder().decode([String: Note].self, from: Data($0)) } ?? [:]
    }

    func note(_ key: String) -> Note? { notes[key] }

    func set(_ key: String, _ note: Note) {
        guard notes[key] != note else { return }
        notes[key] = note
        save()
    }

    func clear(_ key: String) {
        guard notes.removeValue(forKey: key) != nil else { return }
        save()
    }

    /// Keeps only the notes of files still in the library.
    func keep(_ keys: Set<String>) {
        let before = notes.count
        notes = notes.filter { keys.contains($0.key) }
        if notes.count != before { save() }
    }

    /// A note that cannot be written only costs one more export later.
    private func save() {
        guard let bytes = try? JSONEncoder().encode(notes) else { return }
        try? store.replace(Self.name, [UInt8](bytes))
    }
}
