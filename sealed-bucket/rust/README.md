# The cloud backup format in Rust

`gcb-core` is the format layer of spec/FORMAT.md (sections 2 to 5) and spec/WEB_SHARING.md (sections 3 and 4). It is
sans-io: bytes in, bytes out, the time passed in. It has no sockets, files or clock, forbids `unsafe`, returns one `Error` enum and never panics on bad input.

| Module | Public API |
|---|---|
| `format` | `KIND_*`, `header`, `parse_header`, `object_length`, `plain_length`, `chunk_start`, `nonce`, `aad`, `name_id` |
| `keys` | `object_key`, `meta_key`, `object_key_of`, `repo_check`, `repo_check_matches`, `CloudKeys` (`id`, `tag`, `stamp`, journal and shares keys) |
| `container` | `Sealer` and `Opener` (streamed: `push`, `finish`), `seal`, `open_small`, `open_small_with_key`, `open_meta`, `open_original`, `open_original_with_key`, `seal_key_object`, `open_key_object`, `plan_range`, `decrypt_range`, `content_range_is`, `content_range_starts` |
| `share` | `Link` (`presigned`, `service`, `fragment`, `parse_fragment`), `Manifest` (`read`, `to_bytes`), `seal_manifest`, `open_manifest`, `item_keys`, `is_object_url` (RFC 3986 characters, a server's host as java.net.URI reads one) |
| `sigv4` | `Credentials`, `Request`, `sign` (header form), `presign` (query form), `amz_date` (from Unix ms) |
| `code` | `parse` (the forgiving typing; a Vault code is told apart), `format`, `normalize`, `random` |
| `hash` | `sha256`, `sha256_hex`, `ContentHasher` (streamed; another length than planned is refused) |
| `index`, `json`, `b64` | `parse_line2`, `parse_segment2`, `Tombstone`, `LINE_MAX` (format 2, spec/CLOUD_DELETE.md section 3.2: damaged tombstones and newer lines counted, `raises_marker`); `parse_line`, `parse_segment` (the version 1 verdict, for `vectors/repo/expected.json`); strict JSON `parse`, `parse_bytes`, `write_string`; strict base64url |
| `view` | `view` (the live ids, the held and due ones with their tombstone and the entry shown, at the purge clock the caller gives; damage and newer lines counted: CLOUD_DELETE.md sections 3.3 to 3.5), `View::paused`, `View::purgeable` (due for a day, nothing paused: section 6.1), `View::holders`, `DAY_MS` |
| `repo` | `read_marker` (`gcb` 1 and 2 accepted with the raise time `r`, above 2 `Error::Newer` in any spelling, anything else damaged with the 1 or 2 it says: section 4), `repair_version`, `parse_repo`, `marker_version`, `is_newer`, `MARKER_MAX` |

- **Features:** `os-random` (default) draws salts, codes and keys from the OS; without it nothing seals (the wasm reader). `fixed-salt` is for known-answer tests and the interop host only.
- **Secrets:** keys, code secrets, credentials and a manifest's text are `zeroize` types. Checksums and checks compare in constant time.
- **Crypto:** RustCrypto `aes-gcm`, `hkdf`, `hmac`, `sha2` (pure Rust on every target, key schedules wiped on drop).
- **Not here:** the engine (entry writer, journal, uploads), HTTP and files. The engine is `gcb-engine` (`engine/`, docs/RUST_CORE.md): std only, over host ports, with an in-memory S3 bucket for tests (feature `testkit`); HTTP and files stay in each host. The app does not call the engine yet. Format 2 here is read-only:
  no tombstone writer, no marker repair, no purge.
- **Two line readers:** the host binary answers with the format 2 counts (`parse_segment2`). The version 1 readers stay for the
  version 1 verdict: `vectors/repo/expected.json` counts 3 bad lines where format 2 counts 4 (`vectors/lines2/repo-format2.json`).
- **Who reads with it:** the Kotlin package seals, opens, signs and reads codes through it (stage 1a) and reads what a bucket
  sends through it (stage 1b, `RustReaders`: index lines and segments, headers, `Content-Range`, object addresses); its writers of
  entries and segments stay Kotlin. Where the readers differ from the old Kotlin (six classes, none from a writer): spec/FORMAT.md section 5.

The other crates: `host` (the `gcb` binary `tools/vectors/check.sh` drives, one JSON request on stdin), `ffi` (the phones'
surface, exported through UniFFI with the `uniffi` feature: `Keys` holds M and the keys made from it, `Sealer` seals a stream
pushed at most 1 MiB at a time, `open_chunk`, `plan_range` and `decrypt_range`, the key object and repo check, typed code
verdicts, SigV4 at a given date and `presign_url`, the readers with typed verdicts (`parse_line`, `parse_segment` one call a segment, the format 2 readers `parse_segment2`, `read_marker` and `repair_version`, `parse_header`,
`content_range_is`, `content_range_starts`, `is_object_url`), and the first four calls; one flat `FfiError`; and in
`engine_ports` the engine's ports as foreign traits the host implements (`TransportPort`, `StorePort`, `LedgerPort`, ...), with
`Cancel`, `RunGuard` and `run_idle`. `engine_facade` exports the first part of the engine's facade over them (`EngineRepository`); the app does not call it yet: the app's docs/RUST_WIRING.md),
`bindgen` (UniFFI's generator at the same version) and `wasm` (`openObject` through wasm-bindgen; it opens, it never seals).

- **Bindings:** Kotlin in `com.markfoundry.sealedbucket.ffi` (`ffi/uniffi.toml`), checked in under
  `kotlin/rust-bridge/src/generated/kotlin`; it needs JNA 5.12 or newer. Sizes and times cross as `Long`, text that feeds a MAC
  as the bytes the host encoded, keys as copies wiped on the Rust side (UniFFI's own transit buffers are freed unwiped).
- **Libraries:** `./build-libs.sh android|host [--out DIR]` builds the Android arm64-v8a `.so` (API 30, NDK 28.2.13676358,
  16 KB pages) and the macOS dylib for the JVM tests: offline, locked, opt-level 3, panic unwind, the home folder remapped out.

Checks, offline once the crates are fetched:

- `cargo test --workspace`: the known answers from `../vectors/` (`lines2/` included: every case of `lines.json`, `merge.json`, `markers.json`
  and `repo-format2.json`; `writes.json` is the writers'); `GCB_VECTORS` points elsewhere.
- `./check-no-net.sh`: no HTTP, socket, DNS, TLS or file crate in gcb-core's or gcb-engine's tree or sources.
- `checks/toolchain.sh`: Android, iOS and wasm release builds, the bindings run from Swift and Kotlin, and the speed on this Mac.
- `checks/bindings.sh [--write]`: the checked-in Kotlin is what the library generates (twice, the same), and the shipped
  library has no `fixed-salt`.
