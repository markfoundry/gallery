# Vectors

Known answers for the bucket format (docs/CLOUD_BACKUP.md), web sharing (docs/WEB_SHARING.md section 9) and SigV4. The cloud package's Kotlin
tests make every file, so Kotlin is the source of truth; every port reads the same bytes. All keys here are test-only.

- `repo/`: a small repository as the bucket holds it (`bucket/`: `repo.json`, `k`, an original `o/<id>` of three chunks with its
  metadata block, its thumbnail `t/<id>`, two segments `x/<name>`) and `expected.json`: the recovery `code` (it opens `k` to the master
  key), the Vault code, the object id inputs, plaintext sizes and SHA-256 hashes, ranged reads, segment counts and the merged rows.
  Made by `WebFixturesTest`.
- `share/`: one shared photo as the bucket holds it (`bucket/phone/o`, `t`, and both manifests `s/<shareId>`), the two link forms
  (`link-tier1.txt` is `#1.S.shareId.urlB64`, `link-tier2.txt` is `#2.S.shareId`) and `expected.json`: `S`, the salts, `K_s`, the
  item keys `ko` and `kt`, each manifest's plaintext (base64url) and hash, the tier 2 registration. Made by `WebShareFixturesTest`.
- `sigv4/sigv4.json`: 14 requests, 9 in header form (`signedHeaders`, `signature`) and 5 presigned (`signature`, `url` in base64url).
  `signers` holds each signer's id and value as parts to join; `from` says where an expected value comes from. Made by `VectorsTest`.
- `code/codes.json`: recovery codes (`raw` hex secret, its `text` and its Vault code `vault`), forgiving `typed` texts with the secret they
  read to, and `refused` texts with the verdict: `checksum`, `length` (`count`), `character` (`char`) or `vault`. Made by `VectorsTest`.
- `lines2/`: format 2 (delete): plaintext known answers written by hand from docs/CLOUD_DELETE.md, no sealing and no keys: tombstone lines, merge, markers, writes, purge, put back. Its README lists the files; `tools/vectors/lines2.mjs` checks them.
- `restore-queue/`: a device file, not a bucket object: the restore queue `cloud-restore.json` and its steps `cloud-restore.json.log`, one queue
  (five items, a whole save, nine steps) as each engine writes it. `kotlin/` is made by `RestoreQueueFixturesTest` (the JVM's org.json; its
  generation is one run's), `rust/` by the Rust engine's `st2_restore_queue` test (a phone's spelling, byte for byte every run). Each engine's
  test reads the other's. No key and no name in either.
- `userdata/`: kind 6, a batch of user data `u/<name>`: three batches sealed under the master key of `repo/`, and `expected.json`. Its own README says the rest. Made by `UserDataFixturesTest`; with it the live half seals 8 objects.

Readers: Kotlin (`cloudcore/src/test`, `cloudcore-jdk/src/test`), the viewer (`web/test`), the share service (`web/service/test`), `tools/b2-check/test`, the iPhone
core (`ios/GalleryCore`, which also keeps a byte copy of `repo/` and `share/`) and the Rust crate (`rust/`, when present).
The Kotlin package reads these bytes through the Rust core since stage 1b (`RustReaders`: index lines and segments, headers,
`Content-Range`, object addresses); the writers that make them are still its Kotlin.

To make them again after a deliberate format change, run the three Kotlin classes with `WRITE_VECTORS=1`, then every reader:
`WRITE_VECTORS=1 ./gradlew :cloudcore-jdk:test --tests '*WebShareFixturesTest*' --rerun :cloudcore:test --tests '*cloud.VectorsTest' --tests '*WebFixturesTest*' --rerun`.
Presigned addresses are stored in base64url because a plain one reads as a credential to the secret scanner.
`tools/vectors/check.sh` is the live half: every port seals 7 objects with fresh salts and opens every other port's, then signs `sigv4/`.
