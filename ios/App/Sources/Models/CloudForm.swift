import Foundation
import GalleryCore

/// The setup form's fields, in their order on the screen (the order a problem is looked at).
enum CloudField: Int, CaseIterable, Comparable {
    case host, region, bucket, prefix, keyId, appKey

    static func < (a: CloudField, b: CloudField) -> Bool { a.rawValue < b.rawValue }
}

/**
 * What the setup form holds, checked on the iPhone before anything is saved or any connection is made (`BucketEndpoint.kt`, `CloudFormCheck` in
 * `CloudSetupFlow.kt`). A message names a field, never what was typed in it.
 */
struct CloudForm: Equatable {
    static let defaultRegion = "us-east-1"
    /// The backup's own names inside its folder: no part of a folder name may be one of them.
    static let ownNames = ["o", "t", "x", "k", "repo.json"]

    var host = ""
    var region = ""
    var bucket = ""
    var prefix = ""
    var keyId = ""
    var appKey = ""

    struct Checked: Equatable {
        let address: BucketAddress
        let keyId: String
        let appKey: String
    }

    enum Outcome: Equatable {
        case ok(Checked)
        case problems([CloudField: String])
    }

    func check() -> Outcome {
        var problems: [CloudField: String] = [:]
        var okHost: String?
        switch Self.host(host) {
        case let .success(h): okHost = h
        case let .failure(p): problems[.host] = p.words
        }
        let okBucket = Self.bucket(bucket)
        if okBucket == nil { problems[.bucket] = "A bucket name has 3 to 63 letters, digits, dots or dashes" }
        let okPrefix = Self.prefix(prefix)
        if let p = okPrefix {
            if p.split(separator: "/").contains(where: { Self.ownNames.contains(String($0)) }) {
                problems[.prefix] = "The names \(Self.ownNames.joined(separator: ", ")) are used by the backup itself inside its folder, so no part of a folder name can be one of them. Choose another folder name."
            }
        } else {
            problems[.prefix] = "A folder name cannot hold .. or a backslash"
        }
        var okRegion: String?
        if region.trimmingCharacters(in: .whitespaces).isEmpty {
            okRegion = okHost.map { Self.regionIn($0) ?? Self.defaultRegion }
        } else {
            okRegion = Self.region(region)
            if okRegion == nil { problems[.region] = "A region is letters, digits and dashes, like us-west-004" }
        }
        let id = keyId.trimmingCharacters(in: .whitespacesAndNewlines)
        let key = appKey.trimmingCharacters(in: .whitespacesAndNewlines)
        if let p = Self.keyProblem(id, noun: "key ID") { problems[.keyId] = p }
        if let p = Self.keyProblem(key, noun: "application key") { problems[.appKey] = p }
        guard problems.isEmpty, let okHost, let okBucket, let okPrefix, let okRegion else { return .problems(problems) }
        return .ok(Checked(address: BucketAddress(host: okHost, bucket: okBucket, prefix: okPrefix, region: okRegion), keyId: id, appKey: key))
    }

    /// The field to scroll to: the first from the top that has a problem.
    static func firstProblem(_ problems: [CloudField: String]) -> CloudField? { problems.keys.min() }

    private static func keyProblem(_ trimmed: String, noun: String) -> String? {
        if trimmed.isEmpty { return "Type the \(noun)" }
        if trimmed.unicodeScalars.contains(where: { CharacterSet.whitespacesAndNewlines.contains($0) || $0.value < 32 }) { return "The \(noun) cannot have a space or a line break in it" }
        return nil
    }

    enum HostProblem: Error, Equatable {
        case empty, notHttps, hasPortPathOrUser, notAName, anAddress

        var words: String {
            switch self {
            case .empty: return "Type the endpoint, for example \(Words.Setup.endpointHint)"
            case .notHttps: return "Only secure (https) addresses work"
            case .hasPortPathOrUser: return "Type the host name only, with no port, path or user name"
            case .notAName: return "That is not a host name"
            case .anAddress: return "A number address cannot be used. Use the host name."
            }
        }
    }

    /// A bare DNS name with a dot, or one with `https://` before it and a slash after. No other scheme, port, path, user, address or `localhost`.
    static func host(_ text: String) -> Result<String, HostProblem> {
        var t = text.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        if t.isEmpty { return .failure(.empty) }
        if t.hasPrefix("https://") {
            t.removeFirst("https://".count)
        } else if t.contains("://") {
            return .failure(.notHttps)
        }
        if t.hasSuffix("/") { t.removeLast() }
        if t.isEmpty { return .failure(.empty) }
        if t.contains(where: { ":/@?#[]\\".contains($0) }) { return .failure(.hasPortPathOrUser) }
        if t.count > 253 || t.unicodeScalars.contains(where: { !(("a"..."z").contains($0) || ("0"..."9").contains($0) || $0 == "-" || $0 == ".") }) { return .failure(.notAName) }
        let labels = t.split(separator: ".", omittingEmptySubsequences: false)
        if labels.count < 2 || labels.contains(where: { $0.isEmpty || $0.count > 63 || $0.hasPrefix("-") || $0.hasSuffix("-") }) { return .failure(.notAName) }
        if labels.last!.allSatisfy(\.isNumber) { return .failure(.anAddress) }
        if t == "localhost" || t.hasSuffix(".localhost") { return .failure(.notAName) }
        return .success(t)
    }

    static func bucket(_ text: String) -> String? {
        let t = text.trimmingCharacters(in: .whitespaces)
        guard (3...63).contains(t.count), !t.unicodeScalars.contains(where: { !(("a"..."z").contains($0) || ("0"..."9").contains($0) || $0 == "-" || $0 == ".") }),
            t.first!.isLetter || t.first!.isNumber, t.last!.isLetter || t.last!.isNumber, !t.contains("..")
        else { return nil }
        let parts = t.split(separator: ".", omittingEmptySubsequences: false)
        if parts.count == 4, parts.allSatisfy({ !$0.isEmpty && $0.allSatisfy(\.isNumber) }) { return nil }
        return t
    }

    /// Empty, or `name/` or `a/b/`: no leading slash, no `.` or `..` part, no control character or backslash, 100 characters at most.
    static func prefix(_ text: String) -> String? {
        let t = text.trimmingCharacters(in: .whitespaces).trimmingCharacters(in: CharacterSet(charactersIn: "/"))
        if t.isEmpty { return "" }
        if t.count > 100 || t.unicodeScalars.contains(where: { $0.value < 32 || $0.value == 127 || $0 == "\\" }) { return nil }
        if t.split(separator: "/", omittingEmptySubsequences: false).contains(where: { $0.isEmpty || $0 == "." || $0 == ".." }) { return nil }
        return t + "/"
    }

    static func region(_ text: String) -> String? {
        let t = text.trimmingCharacters(in: .whitespaces)
        guard (2...40).contains(t.count), !t.unicodeScalars.contains(where: { !(("a"..."z").contains($0) || ("0"..."9").contains($0) || $0 == "-") }) else { return nil }
        return t
    }

    /// The region a host carries: Backblaze's `s3.<region>.backblazeb2.com`, Amazon's `s3.<region>.amazonaws.com`, and `auto` for Cloudflare R2.
    static func regionIn(_ host: String) -> String? {
        let labels = host.split(separator: ".").map(String.init)
        if labels.count == 4, labels[0] == "s3", labels[2] == "backblazeb2", labels[3] == "com" { return labels[1] }
        if labels.count == 4, labels[0] == "s3", labels[2] == "amazonaws", labels[3] == "com" { return labels[1] }
        if labels.count == 3, labels[0].hasPrefix("s3-"), labels[1] == "amazonaws", labels[2] == "com" { return String(labels[0].dropFirst(3)) }
        if host.hasSuffix(".r2.cloudflarestorage.com") { return "auto" }
        return nil
    }
}

/// The form and its checked result hold the application key: neither prints it (a failed test, a `dump`, a log line).
extension CloudForm: CustomStringConvertible, CustomDebugStringConvertible, CustomReflectable {
    var description: String { "CloudForm(hidden)" }
    var debugDescription: String { description }
    var customMirror: Mirror { Mirror(self, children: []) }
}

extension CloudForm.Checked: CustomStringConvertible, CustomDebugStringConvertible, CustomReflectable {
    var description: String { "CloudForm.Checked(hidden)" }
    var debugDescription: String { description }
    var customMirror: Mirror { Mirror(self, children: []) }
}
