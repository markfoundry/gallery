# The cloud backup format in Rust

`gcb-core` is the format layer of docs/CLOUD_BACKUP.md (sections 2 to 5) and docs/WEB_SHARING.md (sections 3 and 4). It is
sans-io: bytes in, bytes out, the time passed in. It has no sockets, files or clock, forbids `unsafe`, returns one `Error` enum and never panics on bad input.

| Module | Public API |
|---|---|
| `format` | `KIND_*`, `header`, `parse_header`, `object_length`, `plain_length`, `chunk_start`, `nonce`, `aad`, `name_id` |
| `keys` | `object_key`, `meta_key`, `object_key_of`, `repo_check`, `repo_check_matches`, `CloudKeys` (`id`, `tag`, `stamp`, journal and shares keys) |
| `container` | `Sealer` and `Opener` (streamed: `push`, `finish`), `seal`, `open_small`, `open_small_with_key`, `open_meta`, `open_original`, `open_original_with_key`, `seal_key_object`, `open_key_object`, `plan_range`, `decrypt_range`, `content_range_is` |
| `share` | `Link` (`presigned`, `service`, `fragment`, `parse_fragment`), `Manifest` (`read`, `to_bytes`), `seal_manifest`, `open_manifest`, `item_keys`, `is_object_url` |
| `sigv4` | `Credentials`, `Request`, `sign` (header form), `presign` (query form), `amz_date` (from Unix ms) |
| `code` | `parse` (the forgiving typing; a Vault code is told apart), `format`, `normalize`, `random` |
| `hash` | `sha256`, `sha256_hex`, `ContentHasher` (streamed; another length than planned is refused) |
| `index`, `json`, `b64` | `parse_line`, `parse_segment` (version 1); `parse_line2`, `parse_segment2`, `Tombstone`, `LINE_MAX` (format 2, docs/CLOUD_DELETE.md section 3.2); strict JSON `parse`, `parse_bytes`, `write_string`; strict base64url |
| `view` | `view` (the live, held and due ids at a clock the caller gives, and the damage counted: CLOUD_DELETE.md sections 3.3 to 3.5), `View::purgeable`, `View::holders` |
| `repo` | `read_marker` (`gcb` 1 and 2 taken, above 2 `Error::Newer` in any spelling, anything else damaged), `parse_repo`, `marker_version`, `is_newer`, `MARKER_MAX` |

- **Features:** `os-random` (default) draws salts, codes and keys from the OS; without it nothing seals (the wasm reader). `fixed-salt` is for known-answer tests and the interop host only.
- **Secrets:** keys, code secrets, credentials and a manifest's text are `zeroize` types. Checksums and checks compare in constant time.
- **Crypto:** RustCrypto `aes-gcm`, `hkdf`, `hmac`, `sha2` (pure Rust on every target, key schedules wiped on drop).
- **Not here:** the engine (entry writer, journal, uploads), HTTP and files. Those stay in each host. Format 2 here is read-only:
  no tombstone writer, no marker repair, no purge.
- **Two line readers:** the host binary still answers with the version 1 counts (`parse_segment`), because the interop matrix's
  segment holds `{"v":2,"x":1}`, which format 2 calls damage.

The other crates: `host` (the `gcb` binary `tools/vectors/check.sh` drives, one JSON request on stdin), `ffi` (`open_object`,
`seal_object`, `derive_key`, `sign_request`, exported through UniFFI with the `uniffi` feature), `bindgen` (UniFFI's generator
at the same version) and `wasm` (`openObject` through wasm-bindgen; it opens, it never seals).

Checks, offline once the crates are fetched:

- `cargo test --workspace`: the known answers from `../vectors/` (`lines2/` included, every case); `GCB_VECTORS` points elsewhere.
- `./check-no-net.sh`: no HTTP, socket, DNS, TLS or file crate in gcb-core's tree.
- `checks/toolchain.sh`: Android, iOS and wasm release builds, the bindings run from Swift and Kotlin, and the speed on this Mac.
