import Foundation
import XCTest

/// The fixtures are a copy: once `web/test/fixtures` is in this tree, every file of the copy must be byte-identical to it, so a change there is seen here.
final class FixtureCopyTests: XCTestCase {
    private let repo = URL(fileURLWithPath: #filePath).deletingLastPathComponent().appendingPathComponent("../../../../").standardizedFileURL

    private func files(_ dir: URL) -> [String] {
        let all = FileManager.default.enumerator(at: dir, includingPropertiesForKeys: [.isRegularFileKey])?.compactMap { $0 as? URL } ?? []
        return all.filter { (try? $0.resourceValues(forKeys: [.isRegularFileKey]).isRegularFile) == true }
            .map { String($0.standardizedFileURL.path.dropFirst(dir.standardizedFileURL.path.count + 1)) }
            .sorted()
    }

    func testTheCopiedFixturesMatchTheWebFixturesWhenTheyAreInTheTree() throws {
        let web = repo.appendingPathComponent("web/test/fixtures")
        try XCTSkipUnless(FileManager.default.fileExists(atPath: web.path), "web/test/fixtures is not on this branch yet")
        let copied = files(Fixtures.root)
        XCTAssertFalse(copied.isEmpty)
        for rel in copied {
            // Fixtures/web/x is web/test/fixtures/x; Fixtures/share/x is web/test/fixtures/share/x.
            let there = rel.hasPrefix("web/") ? String(rel.dropFirst(4)) : rel
            XCTAssertEqual(try Data(contentsOf: Fixtures.root.appendingPathComponent(rel)), try? Data(contentsOf: web.appendingPathComponent(there)), rel)
        }
    }
}
