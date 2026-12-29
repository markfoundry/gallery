import XCTest

@testable import Gallery

final class ProtectedFileStoreTests: XCTestCase {
    private var folder: URL!
    private var store: ProtectedFileStore!

    override func setUpWithError() throws {
        folder = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString, isDirectory: true)
        store = try ProtectedFileStore(folder: folder)
    }

    override func tearDownWithError() throws {
        try? FileManager.default.removeItem(at: folder)
    }

    func testAMissingFileReadsAsNil() throws {
        XCTAssertNil(try store.read("ledger.jsonl"))
    }

    func testAppendAddsAtTheEnd() throws {
        try store.append("journal", [1, 2])
        try store.append("journal", [3])
        XCTAssertEqual(try store.read("journal"), [1, 2, 3])
    }

    func testReplacePutsTheWholeFileInPlaceAndLeavesNothingBeside() throws {
        try store.append("state.json", [9, 9, 9, 9])
        try store.replace("state.json", [1])
        XCTAssertEqual(try store.read("state.json"), [1])
        XCTAssertEqual(try FileManager.default.contentsOfDirectory(atPath: folder.path), ["state.json"])
    }

    /// A kill after the file beside was written and before the rename leaves the old file whole; the next replace writes over the leftover.
    func testAKilledReplaceLeavesTheOldFile() throws {
        try store.replace("state.json", [1, 2])
        try Data([7, 7, 7]).write(to: folder.appendingPathComponent("state.json.new"))
        XCTAssertEqual(try store.read("state.json"), [1, 2])
        try store.replace("state.json", [3])
        XCTAssertEqual(try store.read("state.json"), [3])
    }

    func testRemoveDeletesAndAMissingFileIsFine() throws {
        try store.append("journal", [1])
        try store.remove("journal")
        XCTAssertNil(try store.read("journal"))
        XCTAssertNoThrow(try store.remove("journal"))
    }

    func testNamesAreFlat() {
        for bad in ["", ".", "..", "a/b", "../x", "a\0b"] {
            XCTAssertThrowsError(try store.append(bad, [1]), bad)
            XCTAssertThrowsError(try store.read(bad), bad)
        }
    }

    func testTheFolderAndItsFilesAreLeftOutOfBackups() throws {
        try store.replace("ledger.jsonl", [1])
        try store.append("journal", [1])
        for url in [folder!, folder.appendingPathComponent("ledger.jsonl"), folder.appendingPathComponent("journal")] {
            XCTAssertEqual(try url.resourceValues(forKeys: [.isExcludedFromBackupKey]).isExcludedFromBackup, true, url.lastPathComponent)
        }
    }

    /// The protection class is asked for on every write; whether the simulator's disk keeps it is what this test finds out.
    func testFilesAskForProtectionUntilFirstUnlock() throws {
        try store.replace("ledger.jsonl", [1])
        let url = folder.appendingPathComponent("ledger.jsonl")
        let read = try FileManager.default.attributesOfItem(atPath: url.path)[.protectionKey] as? FileProtectionType
        guard let read else { throw XCTSkip("the simulator does not report a protection class: unconfirmed, needs the real phone") }
        XCTAssertEqual(read, .completeUntilFirstUserAuthentication)
    }
}
