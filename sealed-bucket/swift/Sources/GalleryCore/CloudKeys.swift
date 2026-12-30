/// The keys made from the master key `M` (spec/FORMAT.md sections 2 and 3, the app's docs/CLOUD_BACKUP.md section 8, `CloudKeys` in `CloudFormat.kt`): ids, the keyed tag, object keys, the
/// journal's key and the stamp of the phone's own records. A wiped set refuses to be used: an id or a seal made with zeros would be wrong, and silently.
public final class CloudKeys {
    private var master: [UInt8]
    private var idKey: [UInt8]
    private var macKey: [UInt8]
    private var journalKey: [UInt8]
    private var stampKey: [UInt8]
    private var wiped = false

    public init(master: [UInt8]) {
        precondition(master.count == 32)
        self.master = master
        let zero = [UInt8](repeating: 0, count: 32)
        idKey = Crypto.hkdf(ikm: master, salt: zero, info: Bytes.utf8("gcb1/id"))
        macKey = Crypto.hkdf(ikm: master, salt: zero, info: Bytes.utf8("gcb1/mac"))
        journalKey = Crypto.hkdf(ikm: master, salt: zero, info: Bytes.utf8("gcb1/journal"))
        stampKey = Crypto.hkdf(ikm: master, salt: zero, info: Bytes.utf8("gcb1/stamp"))
    }

    private func live() { precondition(!wiped, "the keys were wiped") }

    /// `HMAC(idKey, "gcb1/id" || u16(len) || key || u64(size) || u64(modifiedMs))`: the key as UTF-8 with no normalisation. A key over 65,535 bytes is refused.
    public func id(sourceKey: String, size: Int64, modifiedMs: Int64) -> [UInt8] {
        live()
        let k = Bytes.utf8(sourceKey)
        precondition(k.count <= 0xFFFF, "a source key over 65,535 bytes")
        return Crypto.hmac(idKey, Bytes.utf8("gcb1/id"), Bytes.u16(k.count), k, Bytes.u64(size), Bytes.u64(modifiedMs))
    }

    /// The keyed tag sent in `x-amz-meta-gcb-m`: nothing depends on it.
    public func tag(id: [UInt8], size: Int64, modifiedMs: Int64) -> String {
        live()
        return Bytes.base64url(Array(Crypto.hmac(macKey, Bytes.utf8("gcb1/m"), id, Bytes.u64(size), Bytes.u64(modifiedMs)).prefix(16)))
    }

    /// What the phone's own records of one destination are stamped with (the journal's authenticated data, the state file): a keyed hash of its target id.
    public func stamp(targetId: String) -> String {
        live()
        return Bytes.hex(Crypto.hmac(stampKey, Bytes.utf8("gcb1/stamp"), Bytes.utf8(targetId)).prefix(16))
    }

    func objectKey(kind: UInt8, id: [UInt8], salt: [UInt8]) -> [UInt8] {
        live()
        return CloudFormat.objectKey(master, kind, id, salt)
    }

    /// A copy of `M`, for the caller to wipe.
    func masterCopy() -> [UInt8] {
        live()
        return master
    }

    func journal() -> [UInt8] {
        live()
        return journalKey
    }

    /// Zeroes every key held (the end of a run). Using this object afterwards stops the program.
    public func wipe() {
        wiped = true
        Bytes.wipe(&master)
        Bytes.wipe(&idKey)
        Bytes.wipe(&macKey)
        Bytes.wipe(&journalKey)
        Bytes.wipe(&stampKey)
    }

    /// The ledger key of a bucket destination: its host, bucket and folder prefix (`BackupTargetIds.cloud`).
    public static func targetId(host: String, bucket: String, prefix: String) -> String { "cloud:\(host)/\(bucket)/\(prefix)" }
}
