import Foundation
import XCTest

/// The fixtures are a copy of the repository's `vectors/` (Fixtures/web is vectors/repo, Fixtures/share is vectors/share, Fixtures/lines2 is vectors/lines2),
/// made by hand: every file of the copy must be byte-identical to it, so a change there is seen here. A missing `vectors/` fails: a wrong path must not pass
/// by skipping.
final class FixtureCopyTests: XCTestCase {
    private func files(_ dir: URL) -> [String] {
        let all = FileManager.default.enumerator(at: dir, includingPropertiesForKeys: [.isRegularFileKey])?.compactMap { $0 as? URL } ?? []
        return all.filter { (try? $0.resourceValues(forKeys: [.isRegularFileKey]).isRegularFile) == true }
            .map { String($0.standardizedFileURL.path.dropFirst(dir.standardizedFileURL.path.count + 1)) }
            .sorted()
    }

    func testTheCopiedFixturesMatchTheVectors() throws {
        XCTAssertTrue(FileManager.default.fileExists(atPath: Vectors.root.appendingPathComponent("repo/expected.json").path), "vectors/ is not where the tests look for it")
        let copied = files(Fixtures.root)
        XCTAssertFalse(copied.isEmpty)
        for rel in copied {
            let there = rel.hasPrefix("web/") ? "repo/" + rel.dropFirst(4) : rel
            XCTAssertEqual(try Data(contentsOf: Fixtures.root.appendingPathComponent(rel)), try? Data(contentsOf: Vectors.root.appendingPathComponent(there)), rel)
        }
        let original = files(Vectors.root.appendingPathComponent("repo")).map { "web/" + $0 } + ["share", "lines2"].flatMap { d in files(Vectors.root.appendingPathComponent(d)).map { d + "/" + $0 } }
        XCTAssertEqual(copied, original.sorted(), "every repo, share and lines2 vector is in the copy")
    }
}
