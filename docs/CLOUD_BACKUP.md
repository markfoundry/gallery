# Cloud backup: the format (version 1)

Written 27 Dec 2026 (branch `feat/cloud-backup`). This is the spec the code is built to; section 12 says what was checked
and what only a real bucket can confirm. Phase 2 (a cloud library to scroll, open and restore from) builds on this format
and is **not** built here: the format is designed so a reader needs nothing but the bucket's objects, the recovery code and a way to
read them. **What reading them takes:** the endpoint and a key that may list and read (the key id and the application key, or pre-signed links),
unless the bucket is public; and a reader that runs **in a browser** also needs a **CORS rule on the bucket** that allows `GET` and `HEAD` from its
origin with the headers a request carries (`Authorization`, `x-amz-date`, `x-amz-content-sha256`, `Range`) and exposes `Content-Range`, `Content-Length` and
`ETag` (a bucket made for an app has none, and a browser reader gets nothing without it).

Owner decisions (final): files are **encrypted on the phone before upload**; **thumbnails are encrypted too**; **any
S3-compatible endpoint** the user types (Backblaze B2 is the one that is tested and recommended; presets for B2,
Cloudflare R2, AWS S3 and Custom).

## 1. What is in the bucket

Everything is under an optional folder prefix the user typed (plain text: it is their own word, for example `phone/`).
**The prefix rule:** the typed text is trimmed of spaces and of `/` at both ends; what is left is at most 100 characters, has no backslash and no control
character, and none of its `/`-separated parts is empty, `.` or `..`, **or one of the repository's own names (`o`, `t`, `x`, `k`, `s`, `repo.json`) at any depth** (a repository in
`phone/o/` would put its objects where the one of `phone/` lists them as its own, and one in `phone/s/` its share manifests; the form refuses it, and a saved folder name that has one is refused again when it is loaded,
before anything is sent: "the folder name cannot be used"); the prefix **always ends in one `/`** (`phone` and `phone/` are the same, an empty
one is the bucket's root). **Every key below is the prefix followed by the name in the table.** When a rule here says "the order the provider lists them", it
means ascending by key, compared as UTF-8 bytes (S3 and B2 list so).

| Object key | Kind | What it is |
|---|---|---|
| `repo.json` | plain JSON | `{"gcb":1,"check":"<base64url>"}`: the format version and a key check. Nothing else |
| `k` | sealed, kind 4 | The master key, wrapped by a key made from the recovery code |
| `o/<id>` | sealed, kind 1 | One photo or video: a header, an encrypted metadata block, then the file in encrypted chunks |
| `t/<id>` | sealed, kind 2 | Its thumbnail (about 320 px on the long side, JPEG), encrypted the same way |
| `x/<segment>` | sealed, kind 3 | One index segment: the metadata of many files, encrypted |
| `s/<shareId>` | sealed, kind 5 | One share link's manifest, sealed with the link's own secret `S`, not with `M` (`WEB_SHARING.md` section 3). Never listed or read by a reader of version 1, and not a stray |

`<id>` is 64 lower-case hex characters, `<segment>` and `<shareId>` 32. Nothing in a key or in a header names a file, a folder, a date, a
person or a mime type. **Sizes are visible** (the length of an object is its file size plus a fixed overhead): accepted,
and said in the threat model (section 9). `Content-Type` is always `application/octet-stream`: the real mime type lives
in the encrypted metadata, because it says what the file is.

## 2. Keys

- The **recovery code** has the vault's shape (128 random bits and a 32-bit checksum, 32 Crockford base32 characters in
  groups of 4, the same forgiving typing) but **its own checksum label**, `gcb1/recovery-check` (`CloudCode`): a Vault
  code typed here is told so ("that is your Vault code") instead of being taken for a mistyped one. The Vault's own
  entry does not look for a cloud code. The vault's labels (`pv1/...`) are not used: every label here starts `gcb1/`.
  - **The checksum:** `check = first 4 bytes of SHA-256("gcb1/recovery-check" || secret)`, `secret` being the 16 raw
    random bytes. The 20 bytes `secret || check` (**the secret first**) are written as one bit string, **most significant
    bit first**, cut into 5-bit groups (160 bits: 32 groups, no padding), each shown as a character of the Crockford
    alphabet `0123456789ABCDEFGHJKMNPQRSTVWXYZ`, then grouped in 8 groups of 4.
  - **The forgiving typing** (what a reader does to typed text before it decodes it): upper-case it, drop spaces, tabs, newlines and `-`, then map
    `O` to `0` and `I` and `L` to `1`. What is left must be 32 characters of the alphabet above, or the typing is refused (a wrong length, a character
    outside the alphabet, a checksum that does not match; a code whose checksum matches the Vault's label is told as a Vault code).
  - **"`code`" below is the 16 raw `secret` bytes** (the HKDF input), never the 32-character text and never the check.
- The **master key** `M` is 256 random bits, made once at setup.
- `k` holds `M`: kind 4, key `HKDF-SHA256(ikm = code, salt = header salt, info = "gcb1/obj" || 0x04 || 32 zero bytes)`,
  one chunk whose plaintext is `0x01 || M` (33 bytes), the authenticated data being `"gcb1" || header || 32 zero bytes`.
  **A reader refuses a plaintext that is not exactly 33 bytes, or whose first byte is not `0x01`** (the key object's own version, equal to `gcb`'s).
  A wrong code fails the tag.
- `repo.json`'s `check` is `HMAC-SHA256(HKDF(code, salt = "gcb1", info = "gcb1/check", 32), "gcb1 key check")`, base64url
  without padding. It proves the code, not `M`, and it is **informational only, never a gate**: opening `k` is the only
  test, and a run, a setup and a new phone all do it. A `repo.json` whose check does not match, or one that is missing,
  stops nothing, and **a run writes it again** once `k` opens (section 6, step 7). **Only a `gcb` above 1 stops a run** ("made by a
  newer version of the app"), **whatever else the file holds or lacks** (`{"gcb":2}` alone is refused). A `gcb` that is missing, or is not an
  integer (a string, a float, `null`), is damage: a warning, not a refusal. Types are checked, never coerced.
- Five keys come from `M` with `HKDF(M, salt = 32 zero bytes, info = ..., 32)`: `idKey` (`"gcb1/id"`) and `macKey`
  (`"gcb1/mac"`), which are in the bucket's format, and `journalKey` (`"gcb1/journal"`), `stampKey` (`"gcb1/stamp"`) and the share
  list's key (`"gcb1/shares"`, section 13.12), which are only on the phone (section 8).
- Each object has its **own key**: `HKDF-SHA256(ikm = M, salt = the object's random 16-byte header salt, info = "gcb1/obj"
  || kind || id)`, 32 bytes, with `kind` one byte and `id` the 32 raw bytes. So `o/<id>` and `t/<id>` (same id) never
  share a key, an edited file and its older copy never share one, and a counter nonce can never repeat under a key.
  **The salt is drawn fresh every time an object is written, even for the same id** (a file uploaded again after a lost
  ledger gets a new salt, hence a new key): header and key are made together, inside the Rust format layer, when a sealer
  is made (`SealingOutputStream.fresh`, `CloudSeal.seal`), and nothing else builds them (the shipped library cannot take a
  salt; a fixed salt exists for tests only, in the oracle module and the test fixtures). This is what keeps a key and a
  counter from ever being used twice: AES-GCM does **not** refuse a repeated key and nonce, so the cipher is no safety net here.
- The metadata block of an original has its own key: the same HKDF with info `"gcb1/meta" || kind || id` (the same header
  salt), and its own authenticated data, `"gcb1/meta" || "gcb1" || header (24 bytes) || id (32 bytes)` (section 4).
- **What the `id` field is for kinds 3, 4 and 5.** An original's and a thumbnail's `id` is the object's id (32 bytes). **A
  segment (kind 3) uses its own name**: the 16 random bytes of `x/<32 hex>`, then 16 zero bytes (32 in all), both in the key's
  `info` and in the authenticated data, so a segment copied to another name, or two swapped, does not open. The key object
  (kind 4) uses 32 zero bytes. **A share manifest (kind 5)** uses its name as a segment does (the 16 bytes of `s/<32 hex>`, then 16
  zero bytes), and its key is made from the link's `S` in place of `M`: `HKDF(S, salt, "gcb1/obj" || 0x05 || id32)`.
- Every key is wiped from memory after use where the JVM lets us; no key, code, secret or id is ever written to a log. **Where, exactly:** the master key
  of a setup step, of a loaded secrets file, of the recovery-code dialog and of a key object's plaintext; the recovery code's bytes (`CloudCode.wipe()`) of a
  typed code once its one try is over, of a loaded file, of a run's target when the run ends, of the page's pending code when the page goes, and of the code
  dialog when it goes; a file's own key and the chunk held in memory when its upload is discarded; the per-purpose keys when the run ends. A step that must
  survive the page being destroyed under it works on **its own copies** of the code and the key, so a discard never zeroes what is being kept. **What cannot be
  wiped:** a `String` (the code as displayed, the application key as typed, the JSON of the secrets file while it is built or parsed) lives until it is collected.

## 3. The object id

`id = HMAC-SHA256(idKey, "gcb1/id" || u16(len(key)) || key || u64(size) || u64(modifiedMs))`

- `key` is the ledger's source key: **the folder on the phone (its relative path, ending in `/`) followed by the file's name, with `#<library id>` appended
  when two files on the phone would share one**, as UTF-8 with **no normalisation** (not NFC, not case-folded), and `u16(len(key))` is the length of those UTF-8 bytes
  (a key over 65,535 bytes is refused). **A reader never works an id out: it is opaque** (it needs `idKey`, which only the phone holds, and a reader only takes ids from
  the objects' names and the entries, which must agree).
- `size` and `modifiedMs` are what the backup planner already compares to say a file is unchanged. **Including them is
  how a changed file is kept next to its older copy** (the drive backup's rule: never over the old copy). Plain S3 and R2
  keep no versions unless the bucket is set to; Backblaze B2 always does (see section 9). A stable id would overwrite
  the old file silently on the first two and bury it as a hidden version on the third, so the id moves with the file.
- **The keyed tag** sent in `x-amz-meta-gcb-m` is `base64url(first 16 bytes of HMAC-SHA256(macKey, "gcb1/m" || id (32 bytes)
  || u64(size) || u64(modifiedMs)))`, without padding. Nothing depends on it (section 7).
- The id is the same on every phone that has `M`, so **a lost ledger never makes duplicates**: before a file is
  uploaded the target asks whether `o/<id>` is there (section 7).

## 4. The container

All integers are big-endian.

```
header (24 bytes)
  0   3  "GCB"
  3   1  version (1)
  4   1  kind (1 original, 2 thumbnail, 3 index segment, 4 key, 5 share manifest)
  5   1  chunk size as a power of two (20 = 1 MiB for originals; 16 = 64 KiB for the rest)
  6   2  reserved, zero
  8  16  random salt
[kind 1 only] metadata block (2064 bytes) = AES-256-GCM(2048-byte plaintext), tag 16
  plaintext = u16 length || JSON || zero padding; nonce = 12 zero bytes (the key is used once)
  **the padding is all zero bytes: a block whose padding holds any other byte is refused**, as is a length above 2046
chunks: n = max(1, ceil(P / C)) chunks of AES-256-GCM, every one C plaintext bytes except the last (0..C)
  nonce  = 12 bytes: bytes 0 to 2 are zero, **bytes 3 to 10 are the 64-bit chunk counter (0, 1, 2 ...) in big-endian**,
           byte 11 is the flag (0 = more follow, 1 = the last chunk)
  aad    = "gcb1" || header (24 bytes) || id (32 bytes: the object's id for kinds 1 and 2, **the segment's name padded with
           16 zero bytes for kinds 3 and 5, 32 zero bytes for kind 4**)
  output = ciphertext || 16-byte tag
```

- **The only headers accepted** are version 1, the expected kind, zero in the reserved bytes, and the chunk exponent that
  kind has: **20 for kind 1 and 16 for kinds 2, 3, 4 and 5** (a kind this version does not know has none). Any other exponent is refused (a reader never takes a chunk size
  from an object: a hostile one could ask for a huge buffer).
- **The metadata block's** authenticated data is `"gcb1/meta" || "gcb1" || header (24 bytes) || id (32 bytes)`, its key is
  the one of section 2, its nonce is 12 zero bytes (the key is used once), and its plaintext is `u16 length || JSON || zero
  padding` up to 2048 bytes.

- **Length is a function of the plaintext length `P`:** the fixed overhead (24 bytes of header, and 2064 more for kind 1) plus
  `P` plus **16 bytes per chunk**, `n = max(1, ceil(P / C))` chunks: `24 [+ 2064 for kind 1] + P + 16 * n`. A target can say
  what a complete object must weigh before it is uploaded, and `HEAD` can check it.
- **The inverse, for kinds 2, 3, 4 and 5, which carry no authenticated length.** A kind 1 object's block says `P` (authenticated). A thumbnail, a segment or the
  key object does not, so a reader works the chunk count out of **the object's length `L`**: with `body = L - 24` and `step = C + 16`, **`n = ceil(body / step)`
  (at least 1) and `P = body - 16 * n`**. The object is well formed only if `body` is at least 16, and the **last chunk (`body - (n - 1) * step` bytes) is at least 16
  bytes, and 17 or more unless the content is empty** (`n = 1`): **a full chunk followed by an empty last chunk is not canonical and is refused**, since no
  writer makes it (a writer holds one chunk back so the last carries at least a byte). Chunk `i` is the last one exactly when `i = n - 1`, which is the flag
  its nonce must carry.
- **Ranged reads:** chunk `i` of a kind 1 object starts at `24 + 2064 + i * (C + 16)`. A reader first reads the object's
  first 2088 bytes (header and metadata block: one ranged `GET`, which **must be a `206` whose `Content-Range` says `bytes 0-2087/<total>`**; a `200`,
  which is a server that ignored `Range`, is not read from, and an object shorter than 2088 bytes is not an original of ours), whose block says the content size `s` **authenticated**
  (a server's `Content-Length` is never trusted for it), so it knows the length and which chunk is the last. To read bytes
  `[a, b]` of a video it then makes **one** ranged `GET` of whole chunks `a / C` to `b / C`, decrypts each with its own
  counter, and drops the excess. The answer must be `206` with a `Content-Range` that says exactly the range asked and the
  total the metadata implies, and the bytes must be that many: a server that ignores `Range` (a `200` with the whole
  object) is an error, never something to read (`CloudRanged`).
- **Truncation is detected:** a chunk is only valid with the flag the reader expects; a stream cut at a chunk boundary
  fails the tag of its final chunk (it was sealed with flag 0), and a stream cut inside a chunk fails that chunk.
- **Reorder, swap or move is detected:** the counter is in the nonce, the header and the id are in the AAD, and the key
  is per object.
- An empty file is one empty last chunk (16 bytes).
- **A stream that is closed before it is finished is poisoned** (a `use { }` that ends early, an error path): it can never
  produce a last chunk, and finishing it checks that exactly the promised number of plaintext bytes went in. A short or
  long object therefore never comes out valid and authenticated.
- Every object, key, id, tag and stamp of this section is made by the Rust format layer (`rust/core`, through `:cloudcore-rust`:
  RustCrypto AES-GCM, HMAC and HKDF), behind the same Kotlin classes; it loads at the first use and checks itself once against a
  committed object before anything is sealed. The old JCA code is kept only as the test oracle (`:cloudcore-oracle`). The
  phone's own files (journal, share list) and the vault still use the JCA (`CloudCrypto`).
- **The readers of what a bucket sends are Rust too** (stage 1b, through `RustReaders`): an index line and a whole segment
  (`CloudEntry.parseLine` and `parseSegment`, one call a segment), an object's header (`CloudFormat.parseHeader`), `Content-Range`
  (`contentRangeIs`, `contentRangeStarts`) and a presigned object address (`ShareAddress.isObjectUrl`). Kotlin keeps `repo.json`,
  `prefixClashes`, the range total `CloudChunks` reads to tell another length from another range, the share manifest's and the link's
  readers (no main caller reads with them; their address check is the Rust one), and `StrictJson` and `Utf8` for those. The old Kotlin
  readers are oracle copies; section 5 lists where the two differ.

## 5. The metadata and the index

The metadata of one file is a JSON object (one line):

```
{"v":1,"id":"<64 hex>","n":"IMG_1.jpg","d":"DCIM/Camera/","m":"image/jpeg","s":1234567,"mod":1700000000000,
 "t":1699999999000,"w":4000,"h":3000,"p":false,"h256":"<64 hex or absent>","th":true,"at":1735300000000}
```

`n` name, `d` folder on the phone, `m` mime type, `s` size, `mod` modified time, `t` date taken (0: none), `w`/`h`
dimensions (0: unknown), `p` the file's folder was a private one when it was backed up (the blur-in-private-folders
setting), `h256` the SHA-256 of the plaintext (absent in the object's own block, since the hash is only known after the
last byte, and for a file found again after a lost ledger, which is not read again), `th` a thumbnail exists at `t/<id>`,
`at` the upload time.

- **Required fields are `id`, `n` and `s` only.** Every other field is optional and has a default: `v` 1, `d` and `m` empty,
  `mod`, `t`, `w`, `h` and `at` 0, `p`, `th` and `rb` false, `h256` absent (a JSON `null` reads as absent for `h256` and only there, never as the text
  "null"). A reader must not refuse a line for a **missing** optional field. Unknown fields are ignored.
- **Types are checked and never coerced** (Android's `org.json` turns a number into a string and may read a JSON `null` as the text "null", so a reader that
  asks for "a string" gets one whatever was there): `id`, `n`, `d`, `m` and `h256` are JSON **strings**; `s`, `mod`, `t`, `w`, `h`, `at` and `v` are JSON
  **integers** (not `5.0`, not `"5"`); `p`, `th` and `rb` are JSON **booleans**; `id` is **exactly 64 lower-case hex characters** and `s` is not negative.
  **A field of the wrong type is damage, optional or not**, and so is a missing required one. **The type is the type the parser stored**: Android's parser stores a
  number as an `Int`, a `Long` or a `Double`, and the JVM library the tests parse with also makes a `BigDecimal` or a `BigInteger`; only an `Int` or a `Long` is a whole
  number, so a fraction (`5.5`), an exponent (`1e2`, `3.0`) or a number past a `Long` is damage on every platform, and the tests hold such objects (`JSONObject().put("s", 5.5)`
  stores a `Double`) and do not only parse text.
- **The integers' ranges.** `w` and `h` are any `Int` (-2,147,483,648 to 2,147,483,647) and a number outside it is damage; `s` is a `Long` of 0 or more; `mod`, `t`, `at` and `v` are any `Long`
  (a `v` above 1 is a newer format's line, not damage). A segment's `seq` and each number in its `replaces` are **1 to 2,147,483,647** (`0`, a negative number and 2,147,483,648 make
  the header unreadable). A marker's `gcb` is an `Int` or a `Long`: **one past `Int` is a newer version** (section 6, step 7), never damage.
- **Only strict JSON is accepted** (RFC 8259; the Rust reader reads every index line and every segment's first line, and `StrictJson` looks at `repo.json` before any `org.json` parser does).
  Android's `org.json` is lenient where the JVM's is not: a number with a leading zero is read as octal (`010` is 8), `0x10` as hex, a bare word, a bare key or a
  single-quoted string as a string, a key given twice keeps the last value, `;` and `=>` separate keys from values, comments are skipped. **None of these is accepted**: such a
  text is damage (a line), an unreadable segment (a header) or no marker (`repo.json`), on every platform, so two readers of one bucket cannot read one line two ways. A key twice in one object
  is damage whatever it was spelled as (`"s"` and `"\u0073"` are one key); **nesting is limited to 16 levels, the object or array itself being level 1: 16 are read, 17 and 18 are refused**; **a byte
  order mark, or anything else before the `{`, is not JSON and is damage**; white space around, escapes, any key order and any unknown field stay accepted. The lines are authenticated (a holder of the master key wrote them), so this guards against another writer's bug, not an attacker.
- **Text is read as strict UTF-8.** Bytes that are not UTF-8 (a lone continuation byte, an overlong form such as `C0 80`, a surrogate, a character cut short, a byte that starts nothing) make
  **the whole text damage**: a segment, a marker, a metadata block or a list of lines is never read through a decoder that puts U+FFFD where the bytes were (it would read two different texts
  as one, and a damaged line as a good one with another name). **Lines end at `\n` and nowhere else**: a bare `\r`, U+0085 and U+2028 are inside a line, and two entries joined by a `\r` are one line that is no
  entry. **A line is blank only when it is empty or holds nothing but ASCII space, tab and `\r`** (a Windows file's `\r\n` is fine); a line that holds a no-break space, an ideographic space or any other
  character is content, and content that is no entry is damage. **An empty `h256` is damage**: only a missing field or a JSON `null` is "no hash".
- A line whose `v` is more than 1 is **skipped** by a version 1 reader, never guessed at, whatever else is in it, and is not damage. **A line that is
  not JSON, has no `id`, `n` or `s`, or has a field of the wrong type, is damage**: counted the way an unreadable segment is (below), never skipped silently.
- **`rb`** (`true`, written only when true) marks an entry that was **rebuilt from an object's own metadata block** because no segment named it: its `n` and `d`
  may be cut and it has no `h256`. A reader that merges **prefers an entry without `rb`** of the same id whatever the times, and the phone writes a full entry
  over a rebuilt one when it finds the file again (**a rebuilt entry does not count as "indexed" for that file**: the phone's own set of ids it has settled leaves rebuilt entries
  out, in the journal and in the reader's seed, so the full entry of a file found again is still written). A reader that does not know `rb` merges by `at` alone, and a rebuilt entry carries the block's own `at`,
  not the time it was rebuilt, so it does not win by being new.
- **Cutting to fit.** If the metadata block's JSON is over 2046 bytes, `d` is emptied first and then `n` is shortened **8 Unicode code points at a time**
  (never half of a surrogate pair), until it fits. The index segment keeps the entry whole. **A reader checks only that the block's `n` is a prefix of the
  index entry's `n`** (and its `d` empty or a prefix of the entry's), never that it is cut at any particular place.
- **Where the Rust readers and the old Kotlin ones differ** (stage 1b's parsers differential, `cloudcore-oracle` package `oracle.parsers`, seeded
  corpora of every reader on both Kotlin org.json builds): six classes, each pinned by `ParserClassesTest`, and **no app or bucket writer makes any of
  them**. Everything else reads the same, and the package as the app calls it (the wrappers and the bindings) answers as the Rust core on every case.
  1. **C1, a lone surrogate escape** (`"\ud800"`): Rust reads the line as damage (counted, shown), Kotlin kept it. A writer puts characters as they
     are, and UTF-8 has no lone surrogate.
  2. **C2, `-0`**: the JVM's org.json stored a `Double` (damage in the unit tests); Android's stored 0, and so does Rust.
  3. **C3, a number past a double's range** (`1e400`) in a field nobody reads: Android's `JSONObject.put` refused it inside an object; the JVM's and
     Rust keep it (unknown fields are ignored, as above). No writer writes such a number.
  4. **C4, a link address over 4,096 bytes** (or a fragment over 8,192): Rust has the JS viewer's caps, Kotlin had none. The app's addresses are under
     about 1.5 KB.
  5. **C5, an object address only java.net.URI takes**: Rust takes RFC 3986 characters and a server's host (a DNS name or a dotted IPv4 address, as
     java.net.URI reads one) and refuses everything java.net.URI refused; it is the stricter on a bracketed IPv6 host, a character outside ASCII and a
     bracket in the query. The presigner writes a DNS host (`BucketEndpoint.host` refuses addresses and brackets) and percent-encodes its path and query.
  6. **C6, an expected kind the format does not have**: Kotlin threw `IllegalArgumentException`, Rust says another kind of object. No caller asks for one.

It is written **twice**: in the object itself (the metadata block, padded to 2048 bytes; `d`, then `n`, are cut to fit
if a very long path needs it) and in an **index segment**, so that listing a library does not cost one request per photo.

- A segment `x/<32 hex random>` is kind 3: its plaintext is a **first line** and then the entries, one JSON line each,
  **separated by one `\n` with no newline after the last** (blank lines are ignored by a reader), in chunks of 64 KiB.
  **The 16 bytes of the name are in its key and its authentication** (section 2). A segment holds up to 256 entries (about 80 KB). **A library of 20,000 photos is about 100 segments:
  one `ListObjectsV2` of `x/` and about 100 small `GET`s**, not 20,000.
- **The first line** is `{"seg":1,"seq":<N>,"replaces":[...]}` (**the order of its fields is not significant**: a reader looks
  for the line's `seg` field, not for its text). **It is the first non-blank line, and blank lines anywhere else are ignored. `seg` is the integer 1 and `seq` an
  integer of 1 or more** (`replaces`, when there, an array of such integers; **a `seg` other than 1 is unreadable too**: this reader knows no later segment format): **a segment without such a first line is unreadable** (counted, and it leaves a gap), never read as
  entries with no number. `seq` numbers the segments the repository ever wrote
  (1, 2, 3 ...; a phone that has lost its state file reads the bucket's own numbers before it writes one, so a number is
  never used twice), so a reader sees a **gap** where one is gone. `replaces` is empty in version 1; it is there so that
  a later version can write a compacted segment that stands in for several old ones: **a reader does not read the entries of a segment whose number another segment
  lists in `replaces`** (the one that replaces it stands in for it; a segment that lists its own number does not replace itself), and a number a segment replaces is not a gap. A version 1 entry parser drops the first line (it has no `id`).
  **No compaction is built in version 1**: segments grow with the number of runs (a run that copies one photo writes a
  segment of one entry), not only with the number of files, and phase 2 compacts.
- **Segments are written during a run, not only at its end.** Each finished file adds its entry to a local journal
  (`no_backup/cloud-index.journal`, every entry sealed with a key of its own made from `M`, so the file holds nothing
  readable). A segment is uploaded every 200 files and at the end of a run, and the journal is emptied only after the
  upload (it is put in place whole each time: written beside it, made durable, renamed over it, never deleted first). A run that is killed leaves its journal; the next run's preflight uploads it first.
- **The entry is written after the object, never before.** The order of a commit is: thumbnail `PUT`, then the object
  complete (or its single `PUT`), then a `HEAD` that must give exactly the expected length, and only then the journal
  entry. A kill anywhere in between leaves, at worst, **an object that no entry names** (never an entry whose object is
  not there). Such an object is found again from the `o/` listing and its own metadata block (see "Reconcile" below, and
  section 7 for the lost ledger).
- **A reader reads all segments** and merges by id: the entry with the latest `at` wins, **and any non-null `h256` of the same
  id is kept** (an entry rewritten for a file found again has none, and must not erase the hash: the hash of the latest write
  that has one). **A tie on `at` goes to the entry listed first**: the segments in the order the provider lists them (S3 lists
  by ascending key), the lines of a segment in their order. A reader counts what it could not read (a segment that does not
  open, has no valid first line, or whose name is not **32 lower-case** hex characters) and every gap, and never skips either
  silently. **The damage unit:** a segment that cannot be read at all (it does not open, has no valid first line, or is not valid UTF-8) is counted once as unreadable, and **each damaged line of a segment that opens is
  counted as one more** (a segment that lost three entries has lost three, not one segment), while its good lines are kept; a segment that another replaces is not read, so its lines are not counted; a line of a newer
  format is neither. **Two segments with one `seq` are a warning**: both are read and merged, and the duplicate is counted, never merged silently. **A stray** is an object under `x/` whose name (after the prefix) is not
  exactly 32 lower-case hex characters, or under `o/` or `t/` whose name is not exactly 64 (a `.bzEmpty`, a file of someone else's, an upper-case name, an id with a suffix). It is a **warning**, not damage: the check counts
  the three kinds apart (`x/`, `o/`, `t/`) and logs the counts only, never a name, and **leaves it alone: it is never fetched, never adopted, and never takes one of the 500 places of a check**.
- **What a gap cannot say.** A segment's number is only known from the segments that are there: **removing the segment with the
  highest number leaves no gap** (nothing later says it was there). The reconcile covers that case another way: the objects it
  listed are in the `o/` listing, so each one that no entry names is rebuilt from its own metadata block (below).
- **An orphan `t/<id>`.** A kill between the thumbnail `PUT` and the object leaves a thumbnail with no `o/<id>`. It is never
  listed or read in version 1 and never removed (it is a few tens of kilobytes); the file's next upload writes `t/<id>` again
  under the same name. Phase 2's compaction may prune them.
- **Reconcile.** At most once in seven days, the first time a phone uses a repository, and **in the same run that finds the key object gone** (a wiped or
  replaced folder: the preflight writes `k` again, records that the check is due now before it writes, and the engine plans again, so the ledger's rows are not
  believed over a bucket that is empty; **it also restarts the segment numbering**: the number of the next segment is worked out again from the segments the bucket holds, which for an emptied folder is 1,
  so the new segments do not leave the gaps 1 to N-1 that the list would call incomplete for ever, and for a folder that only lost its key object it is the highest number there plus one; **a folder that kept its key object and
  lost only `o/` and `x/` is found at the first segment a run writes**: when the phone's saved number is above 1 and `x/` lists no segment at all, numbering starts at 1 again, with one `ListObjectsV2` of `x/` for one key, once per run), a run starts by reading the index
  and listing `o/` and `t/` (the second only to count strays): about one request per 1,000 objects plus one per segment, 20 + 100 for 20,000 photos, and one more per 1,000 thumbnails:
  - an entry whose object is **missing or not the length the entry implies** is a **loss**: the file is queued again if it is
    still on the phone (it is then uploaded under the same id and the loss is gone), and otherwise the loss is **kept on the
    phone and said in the words of every run** ("N items in the bucket are missing or unreadable", a warning on an
    otherwise good run) until a later check finds it put right;
  - an object **no entry names** (a kill between the last byte and the entry, or an index segment that is gone) gets its entry
    rebuilt from its own metadata block, with one ranged read of its first 2088 bytes (**the answer's `Content-Range` total must be the object's own length that the listing gave**: a head read that says another total is not about this object
    and the object is left alone; an object that does not open, or that is not the length its block says, is left alone too; at most 500 per run (the page says "up to 500 each time you back up, until every file is back in it": a cloud run starts only on a press), and when more are left the check is **not marked done**, so the next
    run reads again and **goes on after the last object the unfinished check looked at** (`adoptFrom` in `cloud-state.json`: an object that was looked at and left alone, someone else's or one that does not open,
    is not read again), so the weekly pause starts once the last object in the bucket's order has been looked at, even when objects are left alone for ever);
  - a segment that does not open, or a number no segment carries, is counted as damage (the larger of the two counts, since an
    unreadable segment also leaves a gap) and said the same way. The objects it listed are rebuilt from their blocks; the
    warning stays until a compaction (phase 2) writes a segment that replaces it. Nothing is lost beyond the list.
  A check that cannot be made now (offline) is skipped and tried again next run; one that finds the bucket unusable ends the run.
- Nothing is ever removed from an index in version 1 (section 11).

## 6. Setup, and what a new phone does

1. The user fills in provider, endpoint, bucket, key id, application key and an optional prefix. **The consent sheet
   comes first**: it names the exact host and bucket and says what is sent. No request is made before it is accepted.
   The form never types for the user: a provider tab changes the hint under Endpoint (an example, shown as a placeholder), not the field, and clears
   a host that is only an example; the tab that is already chosen changes nothing. A field that holds something wrong is called wrong when it is left
   (an empty one waits for the button, and leaving one keeps the line Test connection gave it); Test
   connection with a problem scrolls to the first field that has one, from the top, and focuses it. The region line under Region says where an empty
   field gets its value: "Leave empty to take it from the endpoint (<region>)" when the endpoint names one, otherwise "Leave empty for <default>". The two key fields carry the provider's own words
   (Backblaze: "Key ID" and "Application key"; the S3 services: "Access key ID" and "Secret access key"). All of it is `ui/backup/CloudFormRules.kt`.
2. **Test connection** = a `ListObjectsV2` of the prefix with at most two keys (the first request: no `HEAD` of the bucket, so
   no `listBuckets` right is needed, and an error text comes back that a clock or a key can be told from), then
   `GET repo.json`. Nothing is written.
3. **A new repository is made only in a folder that holds nothing at all** (`repo.json`, `k`, `o/`, `x/`, anything; **a folder made in the provider's own web page is
   still empty**: Backblaze fills it with a zero-length `.bzEmpty`, and the S3 and R2 consoles make an object whose key is the folder's own name; both are
   ignored in the look and in the write, and a `.bzEmpty` that holds bytes is a file). The app
   makes `code` and `M`, shows the code once together with the endpoint, region, bucket and prefix ("write these down too"),
   and asks for the code's last four characters. Only then is anything written, and the folder is looked at again first:
   **`k` first, then it is read back and must open, with the code, to our `M`**; only then **`repo.json` last** (its
   presence means the repository is complete), which is read back too. A write is never made over an existing `repo.json`
   or `k`. A folder that holds a key object alone is a setup that was cut short: it is finished only when the code opens it. **A folder that already holds this very repository** (a `repo.json` for this code and a `k` that opens to this key,
   which is what a setup whose last step on the phone failed leaves) **is not "not empty any more"**: Create again with the same code is done and writes nothing.
4. **`repo.json` missing but anything else there** (`o/`, `x/`, the user's own files in a bucket's root, with no `k` that is ours) **stops
   with a plain message** ("This folder already holds files. Choose a folder name for the backup, or an empty one") and makes no
   master key: a second library in the same folder would split the first in two or bury it. **A key object `k` next to a `repo.json` that
   is missing, hidden or not readable** (a marker that was deleted, or a setup cut short; the folder may hold `o/` and `x/` too) is not that:
   it is **partial**, and asks for the recovery code. When the code opens `k`, **only `repo.json` is written** (and read back); nothing else
   in the folder is looked at or touched. A `k` the code does not open is "not the recovery code of this backup" and nothing is written.
5. `repo.json` present with a `check`: **an existing repository**. A version above 1 is refused ("made by a newer version of the app"); fields
   this version does not know are ignored. The app asks for the recovery code and **opens `k` to get `M`**: that is the only test.
   `check` is not compared (a wrong code fails the tag of `k` just as well, and a `repo.json` whose check differs stops
   nothing). It carries on without writing either file. The consent, the keys and
   the folder choice are as for a new one. A cloud code or a Vault code pasted in the wrong place is named as such.
6. A setup that is left before the last four characters are typed leaves **nothing** in the bucket and nothing on the phone
   (the pending code and key are held in memory only). **Back ends the step that is running** (Test connection, Create, Continue): the setup's own client is
   stopped (it looks at its stop before every request, every wait and every 64 KiB of a body) and **the connection that is open is closed**, so a bucket that is slow
   to answer is not waited for (a create is up to six requests of five tries each). Nothing more is written to the bucket and nothing is kept on the phone. The one
   exception is a setup that has reached **the point of no return**: from there Back is refused **at once** (it never waits for the commit: the decision is made under a lock, the work
   runs outside it), so what is kept is never half kept; a step whose keeping failed (a phone with no room) can be left again. **The user's backup that is going on is ended at that point
   and not before** (it can take up to 30 seconds): ended earlier, a Back press during its wait would cancel the setup after the backup was already stopped. A setup that fails to keep
   (no room, a Keystore that failed) leaves the backup stopped (nothing else is changed; the next "Back up now" starts it again, and the words say both). **The choices that go with the new key are kept inside this commit**, after the secrets
   (`cloud.json`, the destination in `backup.json`, the old retry cancelled, the old drive's permission given back): a page whose coroutine is cancelled in the wait for the backup to end (a change of language or font
   size, or leaving) cannot leave the new secrets under the old destination, which every run would answer with "the saved key cannot be used"; the page only closes and asks which folders to back up. A step that was ended this way answers as left, never as a problem nobody asked about.
7. **A run that has something to copy first reads `repo.json` only to refuse a newer format, and checks that `k` still opens to this phone's `M`**: this is done
   **once a run and before the index is read or `o/` is listed** (a bucket of someone else's costs a listing of one key and two reads, not hundreds
   of reads that cannot open), and a refused repository is **left exactly as found**: not even the index entries waiting in the journal are written.
   A `repo.json` that is missing, damaged or whose check differs does not stop a run, and **once `k` opens it is written again and read back** (so a new
   phone's look at the folder still sees a repository, not "files that are not ours"). **A marker that exists and cannot be parsed is written again only when its text does not say it is of a newer format**: a text that says a
   `gcb` above 1 in **any spelling** (a byte order mark before it, a key twice, single quotes, `=` or `=>` for the colon, a number as a string or with a `+`, a number past `Int` or `Long`) is refused as "made by a newer version", is
   **never written over**, by a run or by a setup, and is left byte for byte as found; one that says nothing of the kind (garbage, an empty file, a `gcb` of 1 in a spelling the strict reader refuses, `0` or a fraction) is damaged, and is repaired once `k` opens. **The read-back is informational too**: one that is not what was written (a caching proxy that
   answers the old text for a while) is logged (no text in it) and the run goes on; it never ends a run as "a different backup". A `k` that does not open (another backup, a changed
   object) ends the run before anything is written ("This bucket holds a different backup"); one that is **gone** is written
   again from the phone's own `M` and read back, since nothing else can open the files without it.
   **A run with nothing to copy makes none of these requests** (it asks the bucket nothing, so a phone with nothing new costs nothing); the same two
   reads are part of the check that is made at most once in seven days (section 5), which a run with nothing to copy also makes when it is due.
8. "Show the code again" is answered from the phone: the code is kept sealed by an Android Keystore key in
   `no_backup/` (section 8) and shown only after the phone's screen-lock check.
9. **New phone** = endpoint, bucket, key id, application key and the recovery code (and the prefix, if one was used).
10. **Setting up another place while a bucket is the destination is refused** (the "Destination" row's "Change" opens this setup): keeping it would write over `cloud-secrets.bin`, the one file that holds the key and the
    only copy of the recovery code of the bucket in use, and only the code written down could open that backup again. The setup compares the place it was filled in for with the destination in use **before any request**
    (Test connection) and again **before anything is written to the bucket or kept** (a destination that changed in between): when it is another place it stops, in the words "Another bucket is in use ... Go back and use
    Stop using first: it asks before it removes them", which say that only the recovery code you wrote down can open the old backup. **The same place** (new keys for the bucket in use) goes through; so does a setup when no bucket is the destination.

## 7. Uploading

The target sits behind `BackupTarget` ([`BucketBackupTarget`](../cloudcore/src/main/kotlin/com/markfoundry/gallery/backup/cloud/BucketBackupTarget.kt)).

- **Up to three files at once** (13.11; a drive copies one at a time). The engine hands the target the source (a small `KeyedTarget` seam),
  streams the plaintext into it, and the target encrypts it chunk by chunk and uploads it. Before the plan is made the
  engine asks the target to `prepare` (the reconcile of section 5, when it is due) and asks it, for each ledger row, whether
  the file is still there (`isThere`). **When the `o/` listing was read (a first use, or the weekly reconcile), a ledger row is believed only if
  the listing has `o/<id>` and its length is exactly what the row's size implies** (an object that is gone, or cut, is queued again whatever the ledger says);
  otherwise the ledger is believed, as for a drive. **A ledger row is not kept across repositories:** the rows of a target are cleared when a new
  repository is made for it, when the master key that is opened for it is not the one stored on the phone, and when the destination is forgotten (an old row names an
  id from another key, or an object of another bucket, and would make every file read as "Complete").
- **Part size** = `max(8 MiB, ceil(objectLength / 9000))`; a part is buffered in memory (one per upload in flight, 13.11) and uploaded
  with its real SHA-256 in `x-amz-content-sha256` (never `UNSIGNED-PAYLOAD`), which the server is expected to check (not
  confirmed for B2: section 12). An object that fits one part is one `PUT`; a bigger one is `CreateMultipartUpload`,
  `UploadPart` ..., `CompleteMultipartUpload`. A file whose parts would pass 64 MiB each (**64 MiB x 9,000 parts = 603,979,776,000 bytes, about 604 GB**: the app's own part scheme sets this, not the bucket, whose own limit is higher: Backblaze documents objects up to 10 TB, Cloudflare R2 about 5 TB) is refused for
  its size, in the words of a bucket ("1 file is too big for a bucket", with the 604 GB and the 9,000 parts in its body; the drive's words about FAT32 are for a drive only). **The page's count of files that
  are not backed up includes the files the last check found missing in the bucket** (kept on the phone, with no request) while they are still on the phone.
- **`commit()` is, in this order:** the thumbnail `PUT` (`t/<id>`), the object (`CompleteMultipartUpload`, or the single
  `PUT`), a `HEAD` that must give exactly the expected length, and **then** the journal entry (section 5). `discard()` is
  `AbortMultipartUpload`. S3's multipart is atomic: the object does not exist until Complete.
- **Verified, honestly:** every part is sent with its signed SHA-256 (**nothing here claims the provider checks it**: Backblaze is not confirmed to check
  `x-amz-content-sha256`, and the app does not see whether it did), Complete must succeed (a `200` that carries an `<Error>` is an error), and a `HEAD` of the
  finished object must give exactly the expected length. An `ETag` that is a plain 32-character MD5 must be the MD5 of what was sent (a provider that answers with
  another form is not compared). **The first 32-character ETag that is not that MD5 is an error: the write is asked for again** (as any bad answer is, inside the same
  retry loop), because a bit flipped on the way, with the length kept, looks exactly like a provider whose ETag is of another form until the same bytes are written
  twice. **Only when the same bytes come back a second time with the same ETag** (the first answer's MD5 of what was sent and its ETag are remembered for that) **and
  the provider says what it stored is as long as what was sent** (`HEAD` of the object; for a part, `ListParts` from the part before it, one part) is it the
  provider's ETag that is of another form: the write stands, **ETags are not compared again for the rest of the run**, and the run says so once in its diagnostic
  log (no name in it). **The length is asked on the second answer, never on the first**, and once the comparison is off it is not asked for the writes after it in that run: what stays checked for every object
  is the final `HEAD` of its length (above), and the authentication of everything read back. **A same-length corruption that comes back identical on a second write cannot be told from such a provider by this check**; what
  catches it is the AES-GCM tag of the object when its content is read, which version 1 never does (a restore is phase 2; the weekly check reads only each object's first 2088 bytes, header and metadata block, never its
  content). A provider of that kind costs one extra write (of a first part, up to 64 MiB) in each run that meets it. When the length is wrong the write fails and is retried. **ETags that are another one each time for the
  same bytes** (a flip in another place each time, or a provider whose ETag tells nothing) never match the first answer: the write is retried to the end (five tries; each refused write is stored by the provider and may be billed
  as a version), and then the length is asked once: **a wrong length fails that file alone, as before; a right one ends the run** ("This bucket's answers cannot be checked": the copy is the right size, so a damaged one cannot
  be told from a good one) **instead of failing every file of the library the same way**. There is **no full
  read-back** of a cloud copy (it would double the traffic); the drive backup's read-back stays for drives.
- **A stale upload id that cannot be aborted is not a reason to stop.** An answer in the `4xx` range (not `408` or `429`) means the id is gone or this key may not abort:
  it is forgotten. A busy or unreachable bucket keeps it for the next run, five tries in all, and the run goes on. Another phone's old upload that cannot be listed or aborted is left for the next run. A stop and a withdrawn consent still end the run.
- **Resume:** the ledger is per file, as for a drive. A half-done big file restarts from zero after a kill (a limit of
  version 1; see section 11 for what a later version may do). An upload id of ours that a kill left is aborted by the next
  run's preflight (the ids are kept in `no_backup/cloud-state.json`); an unfinished upload of **anyone else's** is aborted
  only when it is more than 24 hours old (billed as storage by the provider, and the run of another phone on the same prefix
  is not ours to kill).
- **What the page says of a loss** is only what is true: a missing or cut object is "N items in the bucket are missing or unreadable"; a segment that cannot be read is "the
  bucket's list of files is incomplete (N parts of it cannot be read)", which says that the files it listed are not necessarily gone, and stays until a compaction (phase 2).
  A segment that is gone but whose objects are all there is no loss: the objects are listed, and each one's entry is rebuilt from its own block.
- **Lost ledger:** a file with no ledger row is looked for by its id, **not** trusted on its looks: an object of `o/<id>` of the
  length the file implies counts as the copy only if its **own metadata block opens** (a ranged read of the first 2088 bytes
  with our key) and names this id, size and modified time. The same length with anything else inside is uploaded again. It is
  then recorded and **not uploaded again**, and its index entry is added if the index lacks it. When the ledger has no rows at
  all (a new phone), one listing of `o/` (about one request per 1,000 objects) answers instead of one `HEAD` per file. A
  plaintext hash is **never** put in a header. The keyed tag `x-amz-meta-gcb-m` is still sent but nothing depends on it (a
  provider that drops metadata must not matter).
- **Request headers:** `Authorization`, `x-amz-date`, `x-amz-content-sha256`, `x-amz-meta-gcb-m` (**on `o/` objects only**: a thumbnail, a segment, `k` and `repo.json` carry no metadata header), `Content-Type`
  (`application/octet-stream`; `application/xml` for the body of Complete), `Range` and a fixed `User-Agent`. No cookie,
  referer or identifier. Any `3xx` is an error, never followed (the `Authorization` header must not reach another host).
  `If-None-Match` and `x-amz-tagging` are **not** used (B2 documents the second as rejected, and the first is unconfirmed).
- **Two writes of one name wait.** A second `PUT` of the same name is made at least a second after the first, and a retry
  of a write waits at least a second whatever `Retry-After` says (a provider can refuse two quick writes of one name).
- **A key that cannot be read on this phone** (the file is there and the phone's own key does not open it, as after a reset or a restore) has **its own words** and no
  request is made: it is not "the bucket refused the key". **A saved master key of 32 zero bytes counts as such a key** (an older build could
  save one when Back was pressed during Create): a run refuses it before any request, and a run also refuses a key object that opens to
  zeros (in the check of `k`, so a stored zero key and a key object wrapping zeros are never "the same key"). Setting up against such a
  backup says "This backup cannot be used" and asks for another, empty folder; nothing is kept and no marker is written.
- **A bucket that answers with something that is not ours has its own words, and is not tried again.** A key object `k` over 4 KiB (a real one is about a hundred
  bytes) ends the run, and a setup against it, as "This folder holds something else" (nothing is read or changed); a `repo.json` over 4 KiB is a damaged marker
  (repaired once `k` opens, as any damaged marker). **A secure connection that fails on a certificate's dates** (not yet valid, or expired: what a phone whose
  date is days out gets from every bucket, **and what a server whose certificate has run out gets from every phone**) ends the run at once, with one request and no retry and no wait for a connection:
  asking again cannot help until the clock is set or the certificate is renewed. **The words do not blame the clock alone**: "The date and time do not fit: the phone's, or the server's
  certificate" says it is the phone's date and time or the server's certificate, and **how to tell** (the clock is wrong if it shows the wrong time or date, so set it to automatic; if it
  is right, open the bucket's address in the phone's browser: a warning there about the certificate is the server's, and only its owner can renew it). A certificate that is not trusted, or a connection that drops, stays "could not reach the bucket".
- **Errors:** `401`, or `403` with `InvalidAccessKeyId`, `SignatureDoesNotMatch` or `AccessDenied`: the run ends
  (`TargetUnavailable`), worded as "the key, the endpoint **or the phone's date and time** is wrong" (a signature fails for
  all three); `RequestTimeTooSkewed` and `RequestExpired`: the phone's clock is off, the bucket's own `Date` header is used to
  sign the next try (once), and if that fails too the run ends worded as the clock. **As a second line, any `403` whose `Date`
  header is more than five minutes from the time the request was signed with** gets the same one retry with the bucket's time,
  whatever code it carries (a provider may only say "forbidden", and an answer to a `HEAD` has no text at all); `403`/`507` that says a cap or quota: bucket
  full or over its limit (`TargetFull`); `404` `NoSuchBucket` on a bucket call: no such bucket (a `404` on an object is "not
  there", never "no bucket"); `429` and `503` `SlowDown`: wait (`Retry-After` when given, else 1, 2, 4 ... up to 64 seconds,
  in slices that look for Stop) and retry; other `5xx` and dropped connections: the same back-off, five tries, then this file
  fails and the run goes on (**a Stop is a Stop wherever it lands**: one that lands in the middle of a body on the last try ends the run as stopped, and is neither
  counted against the bucket nor turned into a dropped connection; a read that times out stays a dropped connection); three requests in a row that kept failing end the run as "could not reach the bucket" (**the app then
  runs it again, up to six times, after 2, 4, 8, 15, 15 and 15 minutes (59 minutes in all), ; the run's result says "Could not reach the bucket" only once the last try fails, and while a retry waits the card says it on a line of its own, "Could not reach the bucket. Trying again in about N minutes." (section 11)**:
  a short drop of the connection must not end a first backup of many hours). Each wait is **a fresh request with its own initial delay** under a
  name of its own, not `Result.retry()`: WorkManager's back-off is its base times the number of starts of the one piece of work, which grows with every
  start whatever ended it (a slice cut by the system's time limit, a lost Wi-Fi or charger), so after a long first backup a blip would have been
  waited out for tens of minutes or, counted as a retry, ended the run at once. **The count of runs in a row that could not reach the bucket is the
  destination's own** (`cloud-state.json`, `unreachable`; reset by a run that copied a file or ended any other way; a run only stopped before it learned anything leaves
  it; **reset also when the series is over**: the run after the sixth retry says so, and the next press starts a new series with the short wait again), and a retry that is still waiting when another run ends is cancelled.
  **A Stop beats a retry.** The run that ended without the bucket flushes its journal before it ends (up to five tries, a minute or more offline), and a Stop in that while would
  have been followed by a retry queued after the cancel. Now every cancel of the work (Stop, "Stop using", a setup, a drive chosen) goes through one gate that counts it,
  and a retry is queued through the same gate **only if no cancel was counted since its run began and the destination is still the one it was asked for** (it is bound to it; **the notification's Stop is the page's Stop**: its button is a broadcast
  to a receiver of the app's own, not exported, that calls the same counted stop, and not WorkManager's cancel for one work id, which no gate saw and which left the waiting work and the stop count alone; the cancels that only drop work that is *waiting*, a retry that a run's ending replaces, an automatic start when "When I open the app" is turned off, and work queued again under a changed charger rule, are not counted, so a run that is going is never taken to have been stopped by them);
  a worker that was stopped queues nothing, and a retry the gate refuses ends as a stop the user asked for. **A stop that lands while a run ends without the bucket is a stop, whatever the count of retries says** (the first try of a series has no retry to ask for): the user's Stop shows "Stopped", a stop by the system (a lost network or charger) is run again by WorkManager and shows nothing, and it is never worded as "Could not reach the bucket". The cancel of the retry's own work is issued **after** the change
  that caused it (the choice is written first, then `cancelUniqueWork`). **A body that goes quiet while it is read is a dropped connection too** (the JDK's read timeout is an
  `InterruptedIOException`, which would be taken for a Stop): it is asked for again and counted like a request that did not answer. The first
  requests of a run (and the reconcile) that fail for any reason other than a stop end the run the same way, and a repository
  of a newer format ends it as such. An error body is read to a cap of 4 KiB, to find the `<Code>`, and is never logged.

## 8. On the phone

| File | Holds |
|---|---|
| `files/cloud.json` | Provider, endpoint host, region, bucket, prefix, path style, the consent (host and bucket it was given for), "charging only" |
| `no_backup/cloud-secrets.bin` | Key id, application key, the recovery code **and the master key `M`**, sealed by an Android Keystore AES-256-GCM key (no authentication needed, so a background run can open it). `M` is kept so a run needs no code typed: whoever can open this file can open every object of the bucket. **It also holds the destination it is for** (the ledger's target id: endpoint, bucket and prefix), and **a run whose saved destination is another one is refused** ("the saved key cannot be used"), so a process death between keeping the key and writing `cloud.json` and `backup.json` (separate files, written later) can never pair the old destination with the new key. A file without it (an earlier build) is refused the same way |
| `no_backup/cloud-index.journal` | Index entries not yet uploaded, each sealed (below) |
| `no_backup/cloud-state.json` | Multipart upload ids this phone started and has not finished, when the index was last checked against the objects, what that check found lost (ids and a count), the damaged segments, the next segment number, and the stamp (below). Nothing in it is a secret |
| `no_backup/backup-ledger.db` | As for a drive: one row per file (target id from endpoint, bucket and prefix) |

- **The journal.** A record is a 4-byte big-endian length and then an AES-256-GCM seal (a random 12-byte nonce first, the tag
  last) of one entry's JSON line under `journalKey = HKDF(M, salt = 32 zero bytes, info = "gcb1/journal", 32)`, with the
  authenticated data `"gcb1/journal/" || stamp`. The file is read from its start, **one position at a
  time: a position is a record only when its seal opens**, and where none does the reading moves on one byte. So a record that does
  not open (another bucket's, another key's, a changed byte), bytes that are no record at all, and a record cut short by a kill (whose
  length would swallow the records written after it) are all passed over, and **every record after them is still read**. A journal
  that was appended to after a kill loses only the cut record.
- **The stamp** is the first 16 bytes, in hex (32 characters), of `HMAC-SHA256(stampKey, "gcb1/stamp" || target id)`, with
  `stampKey = HKDF(M, salt = 32 zero bytes, info = "gcb1/stamp", 32)` and the target id made from endpoint, bucket and
  prefix. It is in `cloud-state.json` and in every journal record's authentication, so a state or a journal written for
  another bucket, another folder or another master key is never taken for this one's (it cannot be turned back into `M`).

**Keeping a new destination** (the end of setup) does its steps in this order, so a failing one loses nothing the next needed: the run that is going ends; the ledger's rows of the place are cleared **when the key is not the one the phone held**; the new secrets are sealed and written; and **only then** are the old journal and state deleted, **and only when they belong to another key or another place** (the same repository at the same place, set up again, keeps its pending entries and its open upload ids). **A secrets file an earlier build wrote names no place** (no target id): set up again with the same key it counts as the same place, so the pending index entries are kept (only another key, or another named place, clears them); a key of zeros never gets that far. **A key object that wraps zeros** ("This backup cannot be used") is worded as what it is: the files already uploaded under it are readable by anyone who can read the bucket, so the words say to delete those objects with the provider's tools (or choose another, empty folder) and set up a new backup. A run that cannot make its client (a saved host that is not a destination) wipes the key and the code it loaded before it ends. A phone with no room for the ledger, or a Keystore that fails (`ProviderException`), ends in words ("Could not keep the key on this phone", which also say that the backup that was running was stopped and "Back up now" starts it again) with the old secrets, journal and state untouched; none of it is an uncaught exception. "Only while charging" is the user's rule for the phone and is not turned back on by setting up another bucket.

**Choosing a drive while a bucket is the destination is refused** (`BackupConfig.needsStopUsingBeforeADrive`): leaving a bucket removes its key and the only copy of its recovery code, which only "Stop using" does, after its confirmation. **No screen offers a drive while a bucket is chosen** (the drive choice is on the card only when there is no destination), so this is a guard and not a path; an earlier build forgot the bucket without asking in that case. **Setting up another bucket over the one in use is refused for the same reason** (the "Destination" row's "Change" leads to a setup that stops with the words of "Stop using first", section 6, step 10); new keys for the same bucket are not.

**Forgetting a bucket** ("Stop using this bucket") removes from the phone: `cloud-secrets.bin` (key ID, application key, code **and master key**), the journal, the state, the choices in
`cloud.json`, **and the backup ledger's rows for that bucket** (what was copied there; a later backup to the same bucket looks at it again). The bucket is left as it is. **The ledger's rows go first**: a phone with no room to clear them forgets nothing at all (the key, the code and the choices stay) and says so, never a bucket whose key is gone and whose rows are not. **Nothing else forgets a bucket**: choosing a drive over it, or setting up another bucket over it, is refused until Stop using has been confirmed; setting a forgotten bucket up again takes its key and the recovery code. A new repository
made for a target, and a master key that differs from the one stored on the phone, also clear the ledger's rows of that target (section 7, lost ledger), since those rows describe other files.

The app already excludes every domain from cloud backup and device transfer (`allowBackup="false"`,
`data_extraction_rules.xml`, `backup_rules.xml`); a test pins it, and that `no_backup/` is not a backed-up domain. The
secret is a password field with a show toggle, never in a log (`LogHygieneTest`) and never in a notification.

## 9. Threat model

- **The provider, or anyone with a copy of the bucket, cannot read** a photo, a thumbnail, a name, a folder, a date, a
  mime type, a dimension or a private flag: all encrypted. They **can see**: how many objects there are, each one's size,
  when each was written, **the prefix you typed (it is part of the address of every request, on every path a request takes: the provider sees it, the network on the way does not because the connection is encrypted, and the app does not encrypt it; the consent sheet, the page, the app's own privacy statement (Settings > Privacy, and the model consent sheet), the README, PRIVACY.md and both privacy policies say so)**, and the request pattern: when a backup runs and what it writes, and, since phase 2 (section 13), **which objects are read and when**: the thumbnails of the tiles you scroll past in the Cloud library, each original you open or restore, and for a video which chunks, so roughly which part was watched (a seek reads the window at the new place). The consent sheet and its row ("Connect to this bucket"), the Back up page's privacy line, PRIVACY.md, the README and both privacy policies say so; reading back goes under the same switch as the backups. **Sizes are exact: no padding is added in version 1**
  (the length of an object is its file size plus a fixed overhead, so a video is told from a photo and a size can be matched
  against a known file). This is an **accepted leak**; a version 2 format can add a padded size (Padme) later.
- **Backblaze B2 facts this design is built around** (Backblaze documents them; the first run on a real bucket is what
  confirms them for this app):
  - **A B2 bucket is always versioned and keeps every version by default.** Overwriting a name keeps the old bytes (and they
    are billed); a delete by name through the S3 API only **hides** the file. So nothing the app writes over is ever really
    gone, and a copy that was overwritten or hidden stays and costs storage until its version is removed.
  - **An S3 delete by name needs only the `writeFiles` capability.** A key that has `writeFiles` and **no** `deleteFiles` can
    still hide every object, and can overwrite any name with other bytes. `deleteFiles` is needed only to delete a specific
    version for good. So "a key without delete cannot remove anything" is **false**: the key is a risk even without it.
  - **What the app needs from a key is `listFiles`, `readFiles` and `writeFiles` on the one bucket.** It never lists buckets and never
    sends a `HEAD` of the bucket (its first request is a `ListObjectsV2` of one key, section 7), so **no `listBuckets` and no
    `deleteFiles` are needed**. **The Backblaze website cannot make such a key:** its key form offers Read and Write, Read Only
    and Write Only, and Read and Write includes `deleteFiles`. The form's help therefore tells the user to make a Read and Write
    key restricted to the one bucket, and says that a key without `deleteFiles` needs the B2 command line
    (`b2 key create --bucket <bucket> <name> listFiles,readFiles,writeFiles`; the older command was `b2 create-key`) or the
    `b2_create_key` call. A key without `deleteFiles` limits a stolen key to hiding and overwriting; it cannot erase versions.
  - **Changing the recovery code cannot revoke the old one.** A new `k` would be a new version of the same name: the old
    version still exists, and whoever holds the old code and a way to read old versions can open it. Version 1 has no "change
    the code"; it is not offered.
  - Phase 2 restore falls back to `ListObjectVersions` and a `versionId` when a `GET` fails or an object is hidden.
- **Anyone with the application key** (not the recovery code) can read the bucket's contents as ciphertext, overwrite or hide
  objects (see above; the app does not need delete), and fill it. They cannot decrypt. They can make a backup unreadable by
  hiding or overwriting it: that is why the bucket's own versions are the user's safety net, and why the loss check of
  section 5 exists (an entry whose object is gone or the wrong length is said, never skipped).
- **Anyone with the recovery code and the bucket** can read everything. The code is 128 bits; guessing it is not a risk.
- **Anyone with the unlocked phone** can read the key id, the application key and the code from the app (the code is
  shown only after the screen-lock check, but the files open without it: the Keystore key needs no user authentication so
  a background run can work).
- **Lose the phone and the recovery code: the backup cannot be read, by anyone, ever.** The app cannot help.
- **Version 1 never deletes from the bucket.** A photo deleted on the phone stays in the bucket (and in the index).
- No application key, password or code is sent: a request carries a signature (SigV4 sends no secret). **The `Authorization`
  header carries the key id** (the provider's name for the key, in clear, as in every S3 request), so the provider sees it;
  the pages that say "it never sends an identifier" say this next to it, and what a share link adds (13.13). The recovery code never leaves the phone.

## 10. Where the network code is

Only `net/` opens a connection (`NetworkOnlyInNetTest`). `HostPolicy` (the model downloads) is untouched, and so is
`ModelGateway`. The bucket has its own `BucketGateway`: https only, port 443 only, no user name, the host must be a
DNS name with at least one dot (no IP address, no `localhost`), and it connects **only to the exact host saved with the
destination**, after the user's consent for that host and that bucket. A changed host or bucket asks again; withdrawing
the consent stops the very next request. It signs with AWS Signature Version 4 (`SigV4`), path style
(`host/bucket/key`, which works with dotted bucket names), with the real payload hash. Share links' service has its own
`ShareGateway`, with the same rules for the share site's host (13.13).

The pure part of `net/` (`SigV4` with `BucketCredentials`, `NetError`, `BucketEndpoint`, `ShareAddress`, the transport and door
interfaces) is built in the package module `cloudcore/` (same Kotlin package, `cloudcore/src/main/kotlin/com/markfoundry/gallery/net/`),
with its tests. So is the format layer (`CloudFormat`, `CloudEntry`, `CloudCode`, `ContentIds`, `StrictJson`, `Utf8`, the cloud copy
of AES-GCM, HKDF and random bytes, `Fingerprint`, `SecretWrap`, `CoreLog`, in `backup/cloud/`) and the Vault's `RecoveryCode` (`vault/`).
So are the upload engine and what it runs against (`BackupEngine`, `BackupTarget` with the ledger and source contracts, `KeyedUploads`,
`UploadSlots`, `BackupOutcome`, in `backup/`; `BackupLayout`, `BackupPlan`, in `domain/`) and the bucket client with the state around it
(`S3Client`, `BucketBackupTarget`, `CloudIndex`, `CloudState`, `CloudSecrets`, `CloudSetup`, `CloudFailures`, in `backup/cloud/`), and the
cloud library (every file of `backup/cloud/library/` but `CloudCaches` and `DeviceLink`, which need a `Context`) with the three restore
contracts it reads (`RestoreList`, `PhoneSide`, `LocalMatch`, in `backup/cloud/restore/`), and the restore engine with its queue file
(`RestoreEngine`, `RestoreQueue`, same folder; the restore's worker, phone port and notices stay); the workers, the stores, the caches and the
setup flow stay in the app. Its test fixtures (`CoreKit`, `HarnessKit`, `RecordingLog`, the plain backup fakes of `BackupFixtures`,
`FakeDeviceWrap`, the library's `LibraryKit` and `OriginalKit`, the restore's `FakeRestorePhone`) reach debug builds and tests only, never
a release: `CoreFixturesGuardTest` keeps them out of the app's main code. That module opens no socket: `NoNetworkInCoreTest` fails if its sources or fixtures name a class
`NetworkOnlyInNetTest` forbids, and the app's guards that read every source (network, brand, privacy claims, log, spelling) read it too.
Only the transport opens a connection: `JdkTransport`, `BucketPolicy`, `BucketGateway`, `SharePolicy`, `ShareGateway` and the
`@TestOnlyNetworkHook` marker are built in the second package module `cloudcore-jdk/` (same Kotlin package,
`cloudcore-jdk/src/main/kotlin/com/markfoundry/gallery/net/`), with their tests; `NetworkOnlyInNetTest` fails if anything but its
`JdkTransport` opens a connection. The plain-http hooks for a local test server stay `internal` to that module: tests and the model download
harness reach them only through `LoopbackNet` in its test fixtures (with the fake bucket and share service, and `CloudRig`, `NoBucket` and
`LibraryBucket`, which wire the core to them), and `NetworkOnlyInNetTest` keeps
those fixtures out of the app's main code and allows `LoopbackNet` in debug code only in `ml/ModelDownloadHarnessActivity.kt`.

The share links' code (every file of `backup/cloud/share/`: the creator and its header reads, the manifest and its seal, the link, the
list, the site and the share service's registrar) is built in `cloudcore/` too, with `ShareLinks` over them; the app's `ShareStores` (a
`Context` and the gateway) is its doors and its links over the phone's repository. The share code's tests run in `cloudcore/`, and in
`cloudcore-jdk/` where they need the fake bucket or the fake share service. What they read of
its internals goes through `ShareCoreKit` (core fixtures); `ShareKit` (jdk fixtures) puts sealed items in the fake bucket and opens a
share as the viewer does. The same two guards keep both out of the app's main code.

What a host app may call is what the two modules make public without `@SealedBucketInternal`: [PACKAGE_API.md](PACKAGE_API.md) lists it,
made from the sources by `tools/package-api/package_api.py`. The marker holds back what only the package uses across its own modules: the
cloud copy of AES-GCM and HKDF, `CloudSeal`, the metadata block's seal, the chunk primitives, a reader's keys, the strict UTF-8 and JSON
readers, the `Content-Range` checks; since step 8 stage F also the bucket client (`S3Client` and its results and errors), a run's target
(`BucketBackupTarget`, `CloudDestination`), the failure classes, the opening stream, ranged answers, the index read and the content ids; a
visit's parts (the `LibraryVisit` constructor, `LibraryParts`, `LibraryOpen`, `Repository.reader` and `libraryParts`, the index, its saved
list and rows, the thumbnails, the saved copies and what is open (`ThumbStore`, `SealedStore`, `ChunkCache`), the originals, the
chunk fetches, the phone's copies, the duplicate reader, `CloudReader`'s constructor and `withMaster`);
the repository's key object and `repo.json` (`CloudRepo`), the index (`CloudIndex`), the keys (`CloudKeys`) and the sealing stream
(`SealingOutputStream`), which the two debug harnesses seed through `HarnessKit`; the restore's list, matching and bucket reads (`RestoreList`, `LibraryRestoreList`, `LocalMatch`, `ChunkBucket`); and the making of a link
(`ShareCreator`, `ShareSigning`, `ShareTools`, the item headers, a `ShareList`'s constructor and `add`, `ServiceRegistrar`'s constructor).
Using it is a compile error unless a source set opts in, and only the package's own do, with the app's unit tests file by file (a test opt-in
ships nothing; `OptInGuardTest` keeps the app's main and debug code and its build files from naming it, and the debug harnesses reach what
they need through `HarnessKit`). What has no user outside `cloudcore/` is plain `internal` (`Repository.whyNot`, the constructors of
`RestoreSession` and `RestoreOpen.Ready`, `PhoneCopies`, `QueueGone`, `HeadMayBeOld`, `ShareListUnreadable`).

**What a host may call**, in short: the facades `BucketSetup` (with `SetupAttempt` and `SetupKeys`), `Repository` (`cannotStart`, `stamp`,
`backupTarget`, `library`, `restore`, `links`, the cache calls, `clearSaved`, `forgetKeys`, `forgetLocal`), `LibraryVisit` (made by
`Repository.library`), `RestoreJob` (by `Repository.restore`) and `ShareLinks` (by `Repository.links`); what it gives them (`Host`,
`Destination`, `BucketDoors`, `ShareDoors`, `LibraryHost`, `BackupParts`, `BackupOptions`, and the ports `BucketDoor`, `ShareDoor`,
`BucketConsent`, `ShareConsent`, `SourceReader`, `BackupLedger`, `SecretWrap`, `CoreLog`, `PhoneSide`, `ThumbnailMaker`); the engine a run
drives itself (`BackupEngine`, `BackupControl`, `KeyedTarget`); and the data types that cross (design 2.7: setup results and `CloudWhy`,
the backup's records and ends, the library's state, rows, thumbnails and originals, the restore's state and checks, the share list's records
and the site). The consent rule is one per facade: a setup's attempt asks `Host.consent` before every request itself; a run and every
session a `Repository` opens read `Host.consent` when made (`cannotStart`, `stamp` and `savedCopies` too), and every bucket request is
left to the door, which must ask it again (`BucketGateway` does). The share service has a consent of its own, the share site's:
`ShareLinks` hands it to the `ShareDoors`, and `ShareGateway` asks it before every request. Still public for the app or its debug harnesses, and held back in a later step: `CloudSecrets` (the Back up page reads
the recovery code and the key's presence), `CloudState` (the backup status's lost ids), `ShareManifest`'s limits, `ShareSiteStore.FILE`, `UploadSlots.SMALL_BELOW`,
and what the restore harness builds its own engine from (`BucketReader`, `RestoreEngine`, `RestoreQueueFile` and its data, `LedgerOf`,
`ChunkedObject`, `CloudChunks`). The package keeps its rules in its
own tests too, with no app file read: `PackageLogTest` (a `CoreLog` line carries counts, ids and reasons, read whole, past any comma),
`PackageTextTest` (no em or en dash, UK spelling, no part of the phone maker's brand, no person's name) and, in `cloudcore-jdk/`,
`JdkNetworkGuardTest` (only `JdkTransport` opens a connection, the plain-http hooks stay `internal` and only `LoopbackNet` reaches them).

**A second host** (a desktop tool, a test) makes a run's target the way the app does, through three types in `backup/cloud/Host.kt` and
`Repository.kt`. `Host` is what the device gives: `keep`, a folder outside every device backup (the secrets, the index journal, the state,
the saved list, the restore queue, the share files); `cache`, a folder the system may clear (thumbnails, open originals, saved copies);
`wrap`, the `SecretWrap` that seals the secrets file; `doors`, a `BucketDoors` that makes a new `BucketDoor` for each client, so that a
cancel closes only that client's connections; `consent`, read when a run is made, which a host's door must ask again before every
request (the app's `BucketGateway` does; the package cannot make a second host's door do it); and
`log`. `Destination` is the place (host, bucket, folder, region); its `targetId`, `cloud:host/bucket/folder`, is the ledger's id and the
input of the stamp, and never changes. `Repository(host) { destination }` holds no key: `cannotStart()` says why nothing can start from
what is saved (no destination, no consent, a folder with one of the backup's own names, then secrets that are missing, kept for another
place or a master key of zeros, in that order), `stamp()` is what the device's records of this key and place are stamped with, and
`backupTarget(parts, options, stop)` makes a run's target or says why there is none; each loads the secrets, copies what it needs and
wipes the rest. The host runs the engine itself (`BackupEngine(target, ledger, reader, arrangement).run(sources, control)`, then
`noteEnd` and `release`), as the app's worker does for a drive too. The names under `keep` and `cache` are fixed (`RepoFiles`, each
pinned by `RepoFilesTest`): a renamed one would leave a phone's key, journal or queue behind without a word. The app's doors are
`CloudSession.doors` (the policy of the saved host and bucket, a `BucketGateway`, a `JdkTransport`); a host without `cloudcore-jdk`
implements `BucketDoor.send` itself and signs with `SigV4.sign`.

**Setting up a bucket** (section 6) goes through `BucketSetup(host)` in `backup/cloud/BucketSetup.kt`; the words, the order of the steps
and the commit (`CloudSetupFlow` and its `Cancel` in the app) stay the host's. A setup has no saved destination yet, so its `Host`
carries the consent the user gave for exactly the place on the form: the app makes one per Test connection (`CloudSession.setup(context,
consent)`, over `CloudSession.doors(consent)`). `attempt(to, credentials, stop)` gives a `SetupAttempt` over a new door of its own, so
`cancel()` closes only that attempt's connections; it gives null when the host may not reach `to` or its door is for another host or
bucket, and every request of an attempt asks `Host.consent` for its place first, whatever the door does. The attempt keeps no key:
`probe()`, `create(keys)`, `open(code)` and `writeMarker(keys)` are `CloudSetup`'s steps with the same results, `newKeys()` makes a new
recovery code and master key (the only way a host gets a new code), and the keys are a `SetupKeys`, whose master key a host cannot read:
`copy()` gives a step keys of its own (null once discarded), `discard()` zeroes the code and the key. `heldBefore(keys)` says what the
device holds before a keep (`NONE`, `OTHER_KEY`, `SAME_KEY_OTHER_PLACE`, `SAME_KEY_SAME_PLACE`; a saved file that names no place counts
as this place): the ledger's rows go for the first two, the local records for all but the last. It wipes what it loaded. `keep(keys)`
writes the key id, the application key, the code, the master key and the place to the secrets file, over what was there, and throws an
`IOException` when it cannot. The attempt's client tries each request up to 5 times and writes to `Host.log`, as a run's does.

**Share links for a second host.** `Repository.links(doors)` gives a `ShareLinks` (`backup/cloud/ShareLinks.kt`): the list of links this
device made and the share site, both in `keep` under fixed names (`cloud-shares.json`, sealed with a key made from the master key and
stamped for the destination; `share-site.bin`, sealed by `wrap`). It holds no key. `list(block)` makes the list's keys from the saved
secrets for one call and wipes them after the block, a throw from it too (what it loaded is wiped before the block runs); it is null when there is no destination or
its key cannot be opened here (none, another place's, a master key of zeros). The bucket's consent is not asked: the list is on the
device, and cancelling a link needs only the share service. `liveCount(nowMs)` is Stop using's count (0 without a list, null when it is
there and cannot be read); `site()` and `saveSite(site)` read and write the site of the destination now; `forget()` removes both files and
their temp files and needs no key. `service()` makes a new `ServiceRegistrar` for one operation over a new door from the host's
`ShareDoors` (`open(host, consent, token)`, null for an address the host may not use), or is null without a site or a token; the consent
and the token it hands the door read the sealed site again each time they are asked. **Asking that consent before every request and
reading the token for each one is the door's duty**: the package cannot see what a second host's door sends, so a door that asked once
would let a withdrawn consent through. The app's doors are `ShareStores.doors` (`SharePolicy.forSite`, a `ShareGateway`, a `JdkTransport`
and the app's user agent), which ask both on every request. The package does not check that a door goes to the host it was opened for (a
test's door to the fake service on 127.0.0.1 is opened for the site's host): that is the door's duty too. `ShareLinksTest` (7, in
`cloudcore-jdk/`) holds all of this against the fake share service.

**Forget (Stop using, a new destination) for a second host.** The host stops its own restore first and clears its own ledger rows of the
destination (the step that can fail on a full device goes first), then calls `Repository.forgetKeys()`, which removes the secrets file and
leaves the device key behind `wrap`, and `forgetLocal(phone)`, which removes, in this order, the library's saved list, the restore's queue
(the hidden rows it names through `phone`, which must delete only a hidden row of the host's own, then the file), the caches (thumbnails,
saved copies, what is open), the links and the share site, then the index journal and the state. Neither reads a key. A queue file that will
not go is logged and the rest goes all the same: it is bound to this destination's stamp. `RepositoryForgetTest` holds the order and the
names; the app's `CloudStores.forgetNow` and `clearLocal` are this sequence over `CloudSession.phoneRepository`.

**A second host's restore** goes through `Repository.restore(parts)` (`backup/cloud/restore/RestoreJob.kt`), where `parts` is a
`LibraryHost` (the network now, the phone's media library as a `PhoneSide`, the backup ledger). The job is the queue file
(`cloud-restore.json` in `keep`, its format and stored names unchanged) and one engine run; scheduling, notices and any gate of the host's
own stay the host's. Its queue operations need no key and no network (`state`, `stop`, `continueNow`, `retryFailed`, `pause`, and `clear`,
which deletes the hidden rows the queue names before the file). A host with no gates of its own calls `begin(items, allowMetered, phone)`
(false: the destination cannot be read now, or a queue of it has not ended; a queue another destination left is forgotten first; an
`IOException` when a file cannot be written or removed) and `run(scope, stop, onState)`, which opens a read-only session in a child of
`scope`, runs the engine over it and ends it before it returns, whichever way it ends (`Run.Ended`, `Run.Cannot(why)`, `Run.NoQueue`); its
keys are wiped a moment after, on the session's close thread. On `Run.Cannot` a queue still going is saved as the app's run saves it:
refused with the reason, or paused by the system when there is none, so it waits for Continue. One run at a time is the host's to keep: a
second run while one goes finds the flag taken and saves the queue as paused for a backup. The app has gates between opening and running (a
run of an older tap never enters; a run still ending is waited for), so it uses the steps those two are made of: `open(scope)` (through
`RestoreWiring.open`, which the debug harnesses replace), `queueOf(session)` (its `allowMetered` goes into the stop), `runIn(session, stop,
onState)` and `beginIn(session, items, allowMetered, phone)` inside the scheduler's restart. A run never goes while a backup does: the job
gives the engine `BackupRunning.global` itself and takes no other flag (owner decision 8: the queue is paused for the backup). On mobile data
a run reads the list only when its queue allowed mobile data, as it reads the files. The sheet's `check(chosen, backupActive,
restoreWorkActive)` reads the phone's access and free space, then the two lambdas, on an IO thread; `RestoreFacts.chosen` makes `chosen`
from the rows the screen shows. The list a run names files from is the library's index over the run's session, with the saved list in
`keep/cloud-library` (`RestoreJobRunTest`).

**The library of a second host** (step 8 stage C). `Repository.library(LibraryHost)` is one visit of the cloud library and its viewer, a
`LibraryVisit` (`backup/cloud/library/LibraryVisit.kt`, the app's `BucketLibrary` until step 8, its logic unchanged): the real `CloudLibrary`
(`state`, `read`, `details`, `olderCopies`, `phonePlace`, `thumbs`, `originals`, `clearSaved`) and the share sheet's `ShareMaker`, with
`screenStarted`, `screenStopped` and `end` for its session's life. `LibraryHost` (`backup/cloud/LibraryHost.kt`) is what a visit needs of the
device besides `Host`: `link` (the network now), `phone` (its media library, a `PhoneSide`), `ledger` (what was backed up), `uriOf` (where a
phone's file opens), `privateFolder` and `savedCap`, each read again when it is needed. Under it the package makes, from the host's folders,
the session (`Repository.reader`: the run's reasons not to start in the run's order, a new door for each client, two tries a request, closed
with its scope and wiped on a reason, on no door and on a throw), the saved list in `keep/cloud-library`, the thumbnails, saved copies and
open originals under `cache` (`LibraryCaches`, the one place that makes them, so each measures the volume its files go to) and one look at
the phone a session. The visit writes to `Host.log` under the tag `CloudLibrary`, as it did in the app. The caches have four calls of their
own, for screens with no visit: `savedCopies(cap)` (the counts of the destination in use, `SavedCopies`; another key's copies go),
`sweepSaved(cap)` after a new cap, `sweepOpen(cap)` at start and when the host comes back to the front (the host runs it on a thread of its
own, one at a time), and `clearSavedCopies()`. All of it blocks or suspends as `CloudLibrary` says; nothing is a platform type.
`Repository.libraryParts(LibraryHost)` and `Repository.reader` are held back (`@SealedBucketInternal`, for the package's tests); the
`Repository.clearSaved()` call is the Back up page's Clear with no visit open (the saved list, the thumbnails, then the kept originals). The
app makes its visit through `CloudLibraryWiring.visit` (the debug harness gives a repository whose doors reach its own bucket) and gives `phoneLibraryHost` (`ui/cloudlib/PhoneLibrary.kt`; a screen makes its visit on the main thread, so the
ledger it gives is asked for at its first question, `BackupStores.ledgerOnUse`) and keeps the cap setting (`CloudCaches.setCapBytes`,
which writes `cloud.json`), the foreground sweep trigger and Stop using.

## 11. Limits of version 1, and what is phase 2

- No delete from the bucket. The browser and restore are phase 2 (section 13).
- **Phase 2 (not built, the format supports it):** a cloud library to scroll, open and restore from (it reads `x/` and the
  thumbnails; restore falls back to versions, section 9); **matching local files to index entries after a restore** (by date
  taken, name and size, or by `h256`, so a restored phone does not upload what is in the bucket again under a different key);
  **compaction** of index segments (first line `replaces`, section 5); **acknowledging a loss** (a note in the index that a
  missing object is known and let go, so the warning of section 5 can end); changing the recovery code (needs versions, see
  section 9); a padded size (a version 2 format).
- A first backup is many hours of work: the foreground job is cut by Android 15's `dataSync` time limit and by the
  system's 10-minute limit for background work. **A big file restarts from zero after every cut**: a file that cannot
  finish inside one slice may never finish (a video that takes longer than a slice to upload). Plug the phone in and
  keep it on an unmetered network. Resuming a half-done multipart upload after such a cut is **out of version 1**; when it is built, the
  re-encryption **must reuse the same key and counters only if the file's size and modified time are unchanged, and take a
  fresh salt otherwise** (a key and counter reused for different bytes breaks AES-GCM).
- **Android 15's time limit:** when the system cuts a `dataSync` foreground job it calls `onTimeout` on WorkManager's
  `SystemForegroundService` (the manifest declares that service with `foregroundServiceType="dataSync"`, and the
  library's version has `onTimeout`; read in the library, not run on a device). The worker is stopped, the streaming
  `PUT` notices at its next body slice and ends with an `InterruptedIOException`, the engine ends the run as stopped, and
  the job is retried by WorkManager. Nothing is left half-committed: an entry is written only after the object is complete.
- One phone per prefix is assumed (two phones on one prefix both work and share ids, but see the upload-id rule above).
- A run waits for **an unmetered network** (usually Wi-Fi; WorkManager's `UNMETERED`, which a mobile plan the phone counts as unmetered also meets, so the app does not say "never mobile data") and, by default, the charger. **The connections are not bound to the network WorkManager chose** (the system gives a worker one only when it starts the work itself, and the app's own scheduler gives none): when the network that qualified goes, WorkManager ends the run, but a retry in the seconds before can use the phone's new default network. The consent sheet and the page say "an unmetered network" and nothing stronger; "Only while charging" can be turned off. **Turning it on or off applies to work that is queued or running:** turning it **on** (stricter) stops what is running and queues it again under the new rule; turning it **off** (looser) leaves a run that is going alone and only queues again what is still waiting for the charger. The new start is **bound to the bucket it was asked for** (a worker that finds another destination chosen does nothing) and is dropped when Stop was pressed in between, so a Stop pressed during the change never leaves a backup nobody asked for. **Every start is bound to a destination**: an automatic start (for a drive) to the drive that was looked at, "Back up now" and a re-applied rule to the destination chosen when it was asked for, so a start that waited for the battery cannot run against a bucket that was set up meanwhile. A drive is never chosen over a bucket (section 8), so no change of the drive ends cloud work; Stop using does, before it forgets anything.
- **A press during a retry's wait runs at once.** The retry for a bucket that could not be reached is its own piece of work under its own name, and "Back up now" is another: the card says "Could not reach the bucket. Trying again in about N minutes." and offers "Back up now" next to "Stop", and a press starts a run without cancelling anything (the work is still started with KEEP, so a press can never cancel a run that has just begun, and the worker lets one run be inside its work). A retry that is still waiting when a run ends is cancelled, and a run that ends again for want of the bucket replaces it with a later one. "Stop" cancels both. **The card says "Could not reach the bucket" only for a retry that has not started** (queued, `runAttemptCount` 0): the retry's tag stays on its work for its whole life, so after it reached the bucket and WorkManager's own back-off queued it again, it is a queued run like any other, and says when it starts again (below). The line counts down in minutes and **is drawn again at each change and when its time passes** (it is computed from the clock). **What is still WorkManager's:** a run the system ends (the ten-minute limit of background work, the dataSync limit, a lost Wi-Fi or charger) and the heat, memory and library-read deferrals come back through `Result.retry()` and WorkManager's linear back-off (base 30 seconds for a cloud run, times the number of starts: the twentieth restart waits ten minutes), and a press during that wait keeps the queued work as for every other start. Once the delay has passed, a retry that waits for the network or the charger is shown as "Waiting for an unmetered network ...", as any queued run. **Queued work that waits for a time that is not the bucket's retry** (a slice the system ended, a pause for heat or memory, a back-off) says "Starting again in about N minutes." from the earliest `nextScheduleTimeMillis` of the work that is queued, and is drawn again as the count changes; only work with no time of its own, or one whose time has passed, says "Waiting for an unmetered network and the charger", because only then is that what it waits for.
- **No automatic start for the cloud.** A cloud backup starts only when the user presses "Back up now" ("When I open the app" is for drives), plus the retries above. After a reboot `RECEIVE_BOOT_COMPLETED` is not in the manifest (the app removes it),
  so **work that was queued when the phone restarted waits until the app is next opened or a backup is pressed**; WorkManager keeps the work and only the wake-up at boot is missing.
- **Android 15's `dataSync` limit (6 hours a day).** A first backup of a big library may need more. A user-initiated data transfer job (`JobScheduler`, with the
  transfer's size and a notification the system shows) has no such limit and is the right home for it: **phase 2 or later**, not built here.
- A progress notification is counts only.

## 12. What was checked, and what was not

**Provider documentation read on 27 Dec 2026** (public pages, no API call was made):

- Backblaze B2 S3-compatible API: path-style (`host/bucket/key`) and virtual-host both supported; endpoint
  `s3.<region>.backblazeb2.com`; https only; Signature Version 4 only; supported: HeadBucket, ListObjectsV2, HeadObject,
  GetObject, PutObject, DeleteObject, CreateMultipartUpload, UploadPart, CompleteMultipartUpload, AbortMultipartUpload,
  ListMultipartUploads, ListParts. Parts 5 MB to 5 GB (all but the last at least 5 MB), 1 to 10,000 parts, at least two
  parts for a multipart upload, objects up to 10 TB. `503 SlowDown` may carry `Retry-After`. `x-amz-tagging` is rejected.
  Buckets are versioned; a delete by name hides the file; the capabilities are `listFiles`, `readFiles`, `writeFiles`,
  `deleteFiles` (section 9).
- AWS Signature Version 4 for S3: the four worked examples (GET with `Range`, PUT, GET `?lifecycle`, GET list with
  `prefix` and `max-keys`) were reproduced with an independent implementation before they were used as known-answer
  tests, and a fifth, non-AWS vector (region `us-west-004`, an encoded path and query) was computed independently too.

**`tools/b2-check` checks the B2 behaviours of this list that one bucket can show** (ranges, the payload hash, metadata on `HEAD`, `If-None-Match`, multipart, hiding by name; not the cap codes, two close `PUT`s or the signing region). Its README says how to run it.

**The same bytes in every port.** `vectors/` (its README says how each file is used) holds known answers that the Kotlin tests make
(`WebFixturesTest`, `WebShareFixturesTest`, `VectorsTest`) and fail on when the code makes other bytes: a repository and a share as the bucket
holds them, 14 SigV4 requests (the four AWS examples above, the fifth vector, three presigned ones, six of the app's own) and recovery codes with
every verdict. The viewer, the share service, `tools/b2-check`, the iPhone core and the Rust crate read the same files. `tools/vectors/check.sh`
(offline, about 20 seconds once the app is built) has Kotlin, Swift, JS and Rust (when `rust/` is in the tree) seal 7 objects with fresh salts,
open every other port's, refuse one changed byte and sign the 14 requests; it prints the matrix and exits 1 on any red cell. One divergence is
known and left out of the vectors: a Vault code pasted with a line end is a mistyped code to the app and the iPhone, a Vault code to the viewer.

**B2 behaviours that are untrusted, in the code and here, until the owner's first real run** (the app does not depend on any of
them being true, or fails loudly when one is false):

- a `206` and a matching `Content-Range` on a ranged `GET` (the ranged reader refuses anything else; the lost-ledger check
  and the reconcile read 2088 bytes this way and **also require a `206`**, so a provider that ignores `Range` makes them see nothing: the file is then
  uploaded again under the same id, and no entry is rebuilt; a first-bytes read that does not open is "not ours"). **Accepted spellings of
  `Content-Range`:** `bytes a-b/N` with the unit in any case, one or more ASCII spaces after it and ASCII spaces around the value (a tab or a no-break space is not trimmed), **numbers in ASCII digits with no leading zero** (`0` itself is
  fine), and the numbers exactly as asked (for a head read the total must also be the object's own length); an unknown total (`*`) is refused;
- `x-amz-meta-*` kept and returned on `HEAD` (nothing depends on it);
- the server checking `x-amz-content-sha256` against the body (the app sends the real hash and also compares a plain MD5
  `ETag`);
- `If-None-Match` on a `PUT` (**not used**);
- the error code for a cap exceeded (three codes and a 403 whose text says a cap are all taken as "full");
- whether the signing region must match the endpoint's (the form fills it from the host);
- two `PUT`s of one name close together (the app waits a second between them).

**What the tests in this repository cover:** an in-process S3 server (`FakeS3Server`) that verifies the Signature Version 4 of
every request independently from what came over the wire, with fault injection (any status and error code, a dropped
connection, a slow answer, a redirect, a clock check, a wrong ETag). The tests run the real engine, the real target, the real
client and the real gateway against it: encryption and decryption of every size around a chunk boundary, tampering and
truncation, ranged reads, multipart, a kill mid-upload, a lost ledger, a lost state file, a missing object, a gap and an
unreadable segment, a missing or foreign `k`, a repository of a newer format, a clock an hour off, retries and back-off, a
refused key, a missing bucket, a redirect, consent withdrawn mid-run, and that no key, secret or name appears in any request
or in the bucket. The tests that guard a behaviour this document names were each run against a mutated copy of the code they guard (the copy was edited, the working tree never). A mutation that no test noticed was made visible by a stronger test, removed as dead code, or **kept as a survivor that no test can observe**, and each survivor known from the third round is listed here once: the zero check in `keepOpened` (it repeats the one in `keep`, which a test does kill), two defensive checks in `firstBytes` (the 206 and `Content-Range` checks before them already refuse the same answers), the `open.remove(connection)` of the transport's set of open connections (bookkeeping: a closed connection that stays in the set is disconnected again by `cancelAll`, harmlessly), and the two defensive wipes of the next paragraph. **The `Double` and `BigDecimal` survivor of the third round is closed**: the type checks are tested on objects that hold a `Double`, a `BigDecimal` or a `BigInteger` (what a parser on the phone stores), and the strict JSON validator is tested on its own, because the JVM's parser refuses some of what Android's reads (a leading zero, a key twice) and a test through it proves nothing about the phone. **Round 4** added about sixty mutants (the retry gate and its order, the Stop and destination checks, the retry line's selection and redraw, each step of the ETag decision, the rebuilt-entry and seed sets, the adoption cursor and its done flag, the unreachable count's reset, the marker read-back, the sequence restart, the commit lock and the place of the backup's end, the repeat Create, the drive choice, every rule of the validator, the wiped key of a client that cannot be made, a legacy secrets file); the ones that survived were a stop on the first try of a series that was shown as an error (found by the review of this round), the pages' folder-name sentence checked only once per file, an untested restart of the sequence (found by it: a state file that held only an upload id claimed it knew the next segment number after a restart, now written only once known), the validator's rules (tested on their own now), a marker of another code next to a key object that opens, and a setup step whose keep failed that could still be left; one equivalent mutant (the count `noteEnd` returns, which decides nothing at zero) was removed by returning the kept count. **Round 5** added about seventy mutants (the refusal to replace another bucket in the look and again at each finish, the setup's writes inside the commit, the Stop receiver and its count, the destination every start is bound to, the numbering restart after a wipe that kept `k`, every rule of the strict readers: the reporting UTF-8 decoder, the line split, the blank rule, the bad-line and stray counts, an empty hash, the `Content-Range` spellings, the recovery-code paste, the newer-marker spellings and the depth limit, the exhausted ETag tries and the "Starting again" line); the ones that survived were a bad byte outside a string in the line parser (tested inside one now), a refused setup of an existing backup that wrote a marker (a test now), the ask check in the worker (the worker's source is pinned to carry it), a non-checksum error that must never end the run (a test now), the state's wiring of the start time (pinned by a test that reads the source) and the spellings of a newer marker (more spellings tested); one is **equivalent and kept**: a `CloudFailure` let through by the classifier's `else` branch. Tests of wording, and a few that read the source to pin where a call is made (`*GuardTest`, `CloudSessionWiringTest`, the retry gate's wiring in `BackupSchedulerTest`, which cannot run WorkManager), were mutated by editing the text they read; the ones that prove an ordering of requests (the abort, the repository check) were mutated by moving the call.

**Screens checked on an emulator in the fifth round** (an emulator of its own, a host under `.invalid`, fake key values typed by hand, no real service): the Settings privacy statement and the destination page's privacy line, both carrying the folder name in the one merged statement; the consent sheet with that statement; and, with a saved bucket and a form for **another** bucket, "Allow and test" answered by the red "Another bucket is in use" words that say the key and recovery code of the old bucket would be removed from this phone. **Not seen on a screen:** the card's "Starting again in about N minutes" line, the words for a run that could not keep a file (it stops and "Back up now" starts it again) and for a provider whose ETag differs on every upload, the Stop button of the notification, and the folder question after setup; they need a run against a bucket, and are covered by unit tests of the words and of the logic.

**Screens checked on an emulator in the third round** (an emulator of its own, fake key and a host under `.invalid`): the consent sheet carrying the sentence that the folder name is
part of every request's address and goes in clear; the page's privacy line carrying it too; "Only while charging" with its new words ("an unmetered network (usually Wi-Fi) and for the
charger"); and **Back pressed while "Looking at the bucket" showed**, which closed the setup page at once and left the app running. **Not seen on a screen:** the card's retry line and
its "Back up now" button, the run-end words (the saved key, the folder name, "This folder holds something else", the phone's date and time, "too big for a bucket") and the words that
refuse a drive while a bucket is the destination (no screen offers one, section 8), all of which need a run that has sealed secrets or a drive picked in the system's chooser; they are unit-tested words, pinned by tests that read the
source where a call's place matters.

**Screens checked on an emulator in the second round** (no real service, no real key; a host under `.invalid`, which never resolves): the cloud form
(the Backblaze help text as the website offers keys, the Key ID field with a keyboard that shows no suggestion strip, a folder
named `o` refused with its words, an unreachable host answered with "Could not reach the bucket"); the consent sheet naming the exact host
and bucket and saying that the key ID goes in each request's signature; the destination page with a saved bucket (the consent switch, "Only
while charging" with its words about an unmetered network, "Show the recovery code" asking for the screen lock, the "Stop using this bucket"
row and dialog naming what is removed, and the reset that follows it). The recovery-code step and the "existing backup" step need a reachable
bucket and are covered by unit tests, not seen on a screen; that those screens and the recovery-code dialog are secure windows is pinned by
tests that read the source (a screenshot of a secure window is blank, so it could not be seen either).

**What only a real bucket can confirm, and was not done here:** the whole B2 list above, a real first run with real
credentials, a first backup of a 100 GB library, the Android 15 `dataSync` time limit on a device, and the phone's real
network and Keystore behaviour. Also not seen on a real service or phone: **a secure connection failing on a certificate's dates** (the detection reads the
cause chain of the exception and is tested on exceptions built by hand and on the transport's mapping; no server with an expired certificate was built), **Back closing a real
HTTPS connection** under Android's own HTTP stack (the tests close a local connection of the JDK's; `HttpURLConnection.disconnect()` from another thread is the documented way to
end a blocked one), what a provider really says to a `k` that is far too big, and whether a provider with an ETag that is not an MD5 and an object the app does not hold the length of
behaves as the check assumes. **Not bound to a network:** a run's connections use the phone's default network (section 11), so a switch from Wi-Fi to a plan the phone does not count as
unmetered is stopped by WorkManager, not by the connection. Two defensive wipes cannot be observed by any test (the local copy of the code a setup step holds, and the plaintext array of a
key object after the key is copied out of it); they were mutated and survive, and are left in as the spec section 2 says.

## 13. Phase 2: the cloud library and restore

Phase 2 reads the bucket of section 1 and writes **only to this phone**. Nothing here writes, deletes or repairs anything in the bucket (only a
backup run does, section 7). This section says what was built, what was checked and what only a real bucket or phone can
confirm.

### 13.1 What was built

- **A read-only session** (`library/CloudReader.kt`, made by `Repository.reader` for the screens' visit and the restore (`Repository.library` and `restore` open it) and by `Repository`'s `contentsFor` for a backup
  run's list of what the bucket holds (13.14), both through the app's `CloudSession.doors`, the one place that builds a `BucketGateway`): the saved choices,
  secrets and the v1 reasons not to start, the consent read again before every request, **two tries per request** (`INTERACTIVE_TRIES`: one wait of
  a second or the bucket's `Retry-After`), the repository check once a session (`repo.json` newer than 1 refuses; `k` must open to this phone's
  master key; a missing `k` is a note, never a write), and a close that ends every request and wipes the keys when the screen's (or the run's)
  scope ends.
- **Originals in chunks** (`library/CloudChunks.kt`): the 2,088-byte head once per file (its authenticated size must be the list's), then windows of
  whole chunks per ranged `GET`, each opened with its own counter and the last flag; only a `206` with exactly the `Content-Range` asked is read.
- **Caches** (the package's `LibraryCaches.kt` under `Host.cache` since step 8; the app's `library/CloudCaches.kt` keeps the cap, the sweep trigger and Stop using): sealed thumbnails in `cache/cloud-thumbs` (64 MB, least recently seen out first, nothing new under 1 GB
  free), what is open now decrypted in `cache/cloud-open` (deleted on close, swept on a thread at app start, removed by Stop using). Both are
  measured against the free space of the cache folder's volume. The library's saved list is `no_backup/cloud-library` (the index's segment cache).
- **The restore** (`restore/`): a durable queue (`no_backup/cloud-restore.json`: object ids, steps, the hidden row's address and the bytes written,
  never a name), the engine (`RestoreEngine`: match, room, a hidden row whose address is saved before a byte is written, fetch in windows, verify,
  the file's own date, publish, record the ledger row), the phone port (`AndroidRestorePhone`) and the worker (`RestoreWorker`).
- **The phone port** writes only into **a new hidden (`IS_PENDING`) row of this app**: in the folder the file came from, else under
  `Pictures/Restored/<folder>`, else `Pictures/Restored/` (a folder with a `.` or `..` part only ever goes there). Open, publish and delete look at
  the row first and refuse anything that is not this app's own hidden row, **and** the update and delete themselves carry the selection
  `is_pending = 1 AND owner_package_name = ?`, so MediaStore itself refuses a shown row or another app's. A publish must change exactly one row and is
  read back after (the backup's key of the new file, through the same `BackupSelection.sources` rule, and `DATE_MODIFIED`). Just before the publish
  the hidden file is given **the photo's own date** (when it was taken, else when it was last changed) through the file layer, by the path
  MediaStore gives for that row only under the same selection, and read back; the publish scan then dates the file by it. A phone that refuses
  publishes the file all the same with the time it has, and the restore counts it (`RestoreState.datesNotKept`, "the original date of N could not
  be kept"); it never fails a file for it. A name that is taken
  gets MediaStore's own new name; nothing is ever overwritten. Files are written with `pread`/`pwrite`/`ftruncate`/`fsync` on an `rw` descriptor; a
  full disk is "no room", never a failed file. At the start of a run the port removes hidden rows a kill left between a create and the save of its
  address, but only provable ones: this app's, hidden, untracked, made before this process, empty, and in a folder and name a waiting item would get.
- **The worker** is a `dataSync` foreground job, unique `cloud-restore`, channel `cloud_restore`, notifications 4128 (progress, counts only, Stop) and
  4129 (the end, only when no screen of the app shows, never for the user's own Stop). Wi-Fi (`UNMETERED`) unless mobile data was allowed for this
  restore (`CONNECTED`); never the charger. **After any stop it waits for a tap**: WorkManager's own rerun (`runAttemptCount` above 0) transfers
  nothing, saves the queue as paused by Android and cancels its own work; a foreground Android refuses pauses the same way, so a restore never runs
  as plain background work; a stop while running ends the run at that step, saved inside `NonCancellable`, and cancels the work. Stop is counted
  before its cancel (`RestoreStopReceiver`, not exported), so the end is the user's Stop and never a pause. Continue, Try again and Restore queue
  fresh work with `REPLACE` (attempt 0) after the run before has left; nothing else queues it, and nothing ever retries. A rerun that finds the
  progress notice a killed run left (Android starts WorkManager's foreground service again with it) takes the foreground for a moment under the
  same id, with a paused notice, so WorkManager lets its service and the notice go when the rerun ends; it still transfers nothing.
- **Statuses**: `PAUSED_BACKUP` (a backup got in first; the two never run together through `BackupRunning.global`) and `CANNOT_TELL` (photo access
  became partial, photo location access was turned off, or MediaStore did not answer: nothing is skipped or restored on a guess).
- **Stop using** (and a new destination) stops the restore through its counted gate and waits for it **before** the ledger rows of the bucket go
  (a restore writes them), then removes the library's saved list, the queue (its hidden rows through the port, then the file) and both cache
  folders, then the v1 files. Restored files stay in the library.

### 13.2 Rules worth knowing

- **Two tries per request** apply to the restore too: a burst of `503` answers longer than one wait pauses the restore ("the network"), and Continue
  goes on from the last synced chunk. Kept on purpose (one client rule for every reader).
- **A size mismatch after a publish.** An item whose published row reads back with another size than the list's counts as not restored (not
  written), and **the engine does not ask to delete it** (the port would refuse too: the row is shown). The file stays in the library (it passed
  every check before it was shown) and gets no ledger row, so the next backup takes it as a new file; a Try again may make a second copy, never a
  loss.
- **The date of a restored file.** MediaStore drops a `DATE_TAKEN` given to a hidden row when the row is published, and its scan dates a photo by
  its EXIF date only with a time zone, or near the file's own time; a PNG has no date inside. So the restore sets the hidden file's time to the
  photo's date before the publish: a JPEG then gets its `DATE_TAKEN` back from its EXIF, and every file's `DATE_MODIFIED` is that date (what a
  gallery falls back to). A video keeps the date its own container says. The ledger row is written from `DATE_MODIFIED` read after the publish,
  so the next backup uploads nothing either way. Measured on an emulator only (13.4); One UI's file layer may differ (13.5).
- **Clear and Stop using read the queue without a key** (the keyless view keeps the file's own stamp and never begins a queue). They delete only
  hidden rows; a file published just before a kill whose ledger row was not written yet is backed up again by the next backup (a second copy in the
  bucket, never a loss). A queue another destination left is removed at the next Restore.
- **Names come only from the list.** A run reads entries through the session's list: the library's index, made by `Repository.restore` with the
  session (the debug harness's sessions too: its repository's doors reach its own bucket). The list must answer null only when a complete list lacks the id (the item then fails as missing) and throw when it cannot
  be read whole.

### 13.3 What the JVM tests check

The real engine over the real phone port, with MediaStore behind a fake that applies the same selection rules (`FakeRestoreStore`): a kill at every
change of a restore (nothing unverified is ever shown, no hidden row is left, the ledger rows are the ones `BackupSelection` gives); every refusal of
the port (a shown row, another app's row, a publish that changes 0 or 2 rows, an insert Android refuses, a short write, a full disk); the worker's
gate, stop reasons, constraints and the order of its calls (read from the source, as `BackupSchedulerTest` does: WorkManager does not run on the JVM);
the queue's keyless view and its one lock per file (a card's Stop waits for the worker's save); the sheet's refusals; the Stop using order. Every
safety rule was mutation-checked (the code edited, a test seen red, the file restored from a copy): 23 mutants for the port, 33 for the worker,
notices, queue and engine statuses, 14 for the caches, the forget order and the network mapping, 3 for an overwrite on a clash and the
ledger's clear, 2 for the publish guard and the card's first look, and 21 for the file's date (where it comes from, that it is set on the hidden
file before the publish and only there, that a refusal fails nothing and is counted), a shown file never deleted on a size mismatch, and the
rerun that lets go of a killed run's notice, all killed.

### 13.4 What was seen on an emulator

An emulator of its own (Android 15, API 35), the debug APK, photo, video and photo-location access granted, **no network**: the debug
`RestoreHarnessActivity` seals synthetic files with the real format into files of the app's own and reads them back with the primitives `CloudChunks`
uses (no client, no gateway; `CloudChunks` itself is checked on the JVM only), then runs the **real** engine and phone port into the emulator's
MediaStore. Every row it made was this app's own and named `rh_`, and all were deleted after.

- **Photo, PNG, video:** each was published with exactly the backed-up bytes (SHA-256 read back), in its own folder.
- **`DATE_TAKEN` does not survive the publish** by itself. The value given to the hidden row is kept while it is hidden and replaced by the
  publish scan: a JPEG whose EXIF has a `DateTimeOriginal` but no `OffsetTimeOriginal`, and a PNG, came out with **no `DATE_TAKEN` at all** (also
  after a later rescan), and an update of `DATE_TAKEN` on the shown row changed nothing; so, without more, a gallery that falls back to
  `DATE_MODIFIED` would show them on the restore day.
- **With the file's own date set before the publish (built, 13.1), through the real port:** the JPEG without an offset came out with its EXIF date
  as `DATE_TAKEN` (2021-06-15 10:20:30 local, the list's date) and that time as `DATE_MODIFIED`; the photo whose name was taken (`rh_clash (1).jpg`)
  the same; the PNG with no `DATE_TAKEN` (none is inside it) and the list's date as `DATE_MODIFIED`; a JPEG with no EXIF and no date taken in the
  list, the list's modified time; the MP4 its container's date as `DATE_TAKEN` and the list's date as `DATE_MODIFIED`. A rescan moved none of them,
  the ledger rows equalled them, no date was counted as not kept, and the photo already on the phone was still found by its bytes. **Emulator only**:
  One UI's file layer may treat a file's time differently (13.5); a phone that refuses publishes the file with today's time and says so.
- **`DATE_MODIFIED`** read back at the publish equalled the ledger row's modified time for every restored file, and a rescan did not move it.
- **A name clash** gave `rh_clash (1).jpg`; the file that had the name kept its bytes. **A folder Android refuses** (`Android/data/...`) went to
  `Pictures/Restored/Android/data/...`.
- **The same photo already on the phone** (another folder, with location tags) was found by its bytes and left out: no new row, and a ledger row for
  it. With photo-location access, a plain read and `setRequireOriginal` both gave the original bytes; `MediaStore.getRedactedUri` gave other bytes of
  the same size, so the port's redacted view is a real one.
- **Item 4 on the device:** the real backup engine over the real library (the harness's files only, through `BackupSelection`), with a target that
  behaves as the bucket's (by id, the ledger believed) and counts uploads: of 7 files it would upload 1, the photo that was on the phone before under
  the clashing name. The restored files and the one found by its bytes: nothing. The same again with the dates kept.
- **A kill mid-file** (`kill -9` with 6 MiB synced, 7 MiB written): after the restart the hidden row was still hidden and this app's, its file 7 MiB
  long (its `SIZE` column said 0), and it **opened `rw` in the new process**. The resume cut it to 6 MiB, hashed that part again, fetched the rest,
  passed the hash and published that same row: no second row.
- **No room:** an item larger than the free space ended "no room" with the space it needs, before any read and with no row made.
- **The worker:** its notification (4128, channel `cloud_restore`) said "Restoring photos" and "0 of 1, 0 B of 14.9 MB", ongoing, with one action;
  a run that ended with no screen of the app showing left 4129 "Restore done", "Restored 1."; Stop (the call the receiver makes) ended it as stopped,
  work cancelled, no end notice. After a `kill -9` mid-run, **WorkManager started the process again by itself about 24 seconds later and ran the work
  with attempt 1: the gate paused the queue, cancelled the work and read nothing.**
- **Found, then fixed:** after that rerun, WorkManager's restarted foreground service kept the old "Restoring photos" notification (still there a
  minute and a half later) until the next restore took the foreground. With the fix (13.1: the rerun that finds it takes the foreground for a
  moment under the same id), a `kill -9` mid-file was followed by WorkManager's rerun about 30 seconds later: the gate paused the queue, the rerun
  took the foreground, WorkManager stopped its service when the work ended, and **no notification of the app was left** (none a minute later
  either); the queue was paused by Android, the work cancelled, nothing read.
- **Not seen:** a tap on the notification's own Stop (the receiver is not exported, so adb cannot send it), a foreground refused to a start from the
  background, Android 15's `dataSync` limit.

### 13.5 What only a real bucket or phone can confirm

B2's ranged `GET` answers (`206` and an exact `Content-Range`, section 12: if B2 answers `200`, opening and restoring refuse loudly); video seeking
and a 4 GiB restore over real latency; Android 15's `dataSync` limit ending a restore on a device, and whether `onTimeout` reaches the worker
cleanly; a foreground start refused on a real Samsung; One UI's MediaStore (its renames, `DATE_TAKEN` after the publish scan, a pending row reopened
after a kill, and **the file's date set through its file layer**: whether it takes, and whether its scan dates a JPEG without an offset by it);
whether the stale notification after a rerun happens on a phone, and whether the rerun may take the foreground there to let it go; how long a
30-second wait for a run that will not leave is in practice.

### 13.6 The integration: the real engine behind the screens

What wave 4 added on top of 13.1 to 13.5, and what it checked.

- **The real library** (`backup/cloud/library/LibraryVisit.kt` in the package since step 8; the app's `BucketLibrary` before): one visit of the Cloud library (its list and its viewer) over a session of
  `Repository.reader`, with the index (`LibraryIndex` over the segment cache in `no_backup/cloud-library`, private folders read now), the
  thumbnails (`ThumbStore`) and the originals (`CloudOriginals`). The session is closed when no screen of the visit is started (its keys are
  wiped) and opened again at the next need; the visit ends with the library's back stack entry. A second visit shows the saved list at once and
  then checks the bucket; a list checked less than a minute ago is not listed again when a screen comes back. The index's states map as the index
  builder wrote: no answer from the bucket is "Refused, no connection" with the saved rows, a refusal is its reason. Network state comes only
  from `DeviceConditions` (through `DeviceLink`).
- **Mobile data** (decision 1): nothing goes over mobile data until the tap, and the tap holds for that visit's list and thumbnails only; an
  original asks for its own tap every time. A new visit asks again.
- **"On this phone" marks**: `PackedRows.withOnPhone` from `LocalMatch` tiers A and B, one match a visit off the main thread, with the phone's
  library read once (a phone that cannot be asked marks nothing, and Info asks it again later).
- **The restore's list** (`backup/cloud/library/LibraryRestoreList.kt`, made with each run's session by `Repository.restore`): one visit a run
  over the run's own session, mobile data only when that restore allowed it; null only from a whole list, a part that cannot be read or a bucket
  that does not answer pauses the run (never "missing").
- **One seam in an engine file** (`LibraryIndex.kt`, additive): the last 4 parsed segments are kept for name look-ups, so a selection of
  thousands opens each segment once instead of once per name.
- **Routes** `cloud-library` and `cloud-viewer` (`ui/cloudlib/CloudRoutes.kt`): the visit is a view model of the library's entry, shared by the
  viewer; only object ids go into saved state (the viewer's current id; after the process ended it comes back on that one id). The library
  route checks for itself that a bucket is the destination and its key is on this phone, and goes back at once otherwise (any app can ask the
  main screen for a launch route). The Dot shutter does not play into or out of the cloud viewer, as for the Photos viewer.
- **The Back up page**: a Cloud library row under the bucket's Destination ("See what is in the bucket and put photos back on this phone"),
  only with the key on this phone; the restore card under the status card (no Open Back up there; Show them opens the library on Not restored);
  **Back up now off** while a restore goes, with "Restoring from the bucket. Back up when it ends." The start handle Free up space shares
  (`rememberStartBackup`, now a `StartBackup`) starts nothing then and says so (a backup started under a restore would find the flag taken and
  do nothing), also after the notification question.
- **Stop order**: Stop using and a new setup stop the restore before the backup (`RestoreScheduler.stopAndWait`, then
  `BackupScheduler.stopAndWait`): a restore holds the flag the backup's stop waits for, 30 s for nothing otherwise. The Stop using dialog names
  the library's saved list and thumbnails and an unfinished restore.
- **Launch route** `cloud-library` (`AppLaunch.ROUTES`), opened over the Back up page. **Not done here:** the restore's notification
  (`RestoreNotifier`, in `restore/RestoreWorker.kt`) still opens the app as it was; it needs `AppLaunch.intent(context, AppLaunch.ROUTE_CLOUD_LIBRARY)`
  (done in 13.7).
- **Privacy rows**: every place that says what notifications and background work are for (the Privacy page, `PRIVACY.md`, the README, the
  policy, both site pages, `docs/play/PERMISSIONS.md`) names a restore from a cloud backup, and `PrivacyClaimsTest` holds them to it.
- **Shared files changed**: `GalleryApp.kt`, `AppLaunch.kt`, `ui/AppRoot.kt`, `ui/backup/BackupEntry.kt`, `ui/backup/BackupPageText.kt`,
  `ui/backup/CloudSetupPage.kt`, `ui/backup/CloudText.kt`, `ui/components/dot/DotShutter.kt`, `settings/PrivacyReport.kt`, and in the screens
  builder's files small additive parameters (`CloudViewerScreen.onShown`, `CloudLibraryScreen.startFilter`, `RestoreCard.onOpenBackup` nullable).
- **Checked on the JVM**: `BucketLibraryTest` (13), `LibraryRestoreListTest` (6), `CloudRoutesTest`, `BackupRestoreGuardTest`, and new cases in
  `BackupPageTextTest`, `RestoreCardPageTest`, `RouteTest`, `AppLaunchTest`, `DotVariantsTest`, `CloudTextTest`. Mutation-checked, all killed: 14
  for the library (the metered tap in each place, the session's close, the recheck window, the saved-list prime, the marks, a phone asked per
  row, the worker's list) and 16 for the integration (Back up now off in each place, the stop order in both places, the gate of the row, the
  card's queue and the route, the viewer's saved id, the launch route, the shutter).

**What was seen on an emulator (the merged build).** emulator-5556 (Android 15, API 35), the debug APK, photo, video and location access
granted, **no network**: the debug `CloudIntegHarnessActivity` seals 66 synthetic files on the phone with the real format (`IntegHarness`: 60
photos over months, a large PNG, a 10-second video, one already on the phone, one whose original is missing, one whose last chunk is damaged, one
from a blurred folder; 4 index segments, thumbnails, `repo.json`, `k`) into files of the app's own, keeps a destination as setup keeps one (host
`s3.harness.invalid`, which never resolves; a key made at run time), and while it is seeded the visit (`CloudLibraryWiring.visit`) and the
restore's session (`RestoreWiring.open`), both the package's over a repository whose doors the harness gives, read those files through `MemBucket`, a `BucketTransport` that answers `ListObjectsV2`, ranged `GET` and
`HEAD` and refuses every write. Everything above the transport is the real code: gateway, client, reader, index, caches, screens, scheduler,
worker, engine, phone port. All rows it made were deleted after.

- **The Back up page** showed the Cloud library row under Destination; the library opened from it with the real reads (`repo.json`, `k`, one
  listing, 4 segments, then thumbnails only for tiles on screen; scrolling read 32 more). The blurred folder's tile was blurred and read "in a
  private folder"; the photo already on the phone was marked ("on this phone"). Footer: "66 items, 10.1 MB in the bucket. List as of 16:45".
- **A photo** opened with two ranged reads and was drawn at full size. **After a kill in the background** the viewer came back on the photo it had
  been swiped to (one page), and Back showed the saved list at once (one listing to check it, no segment or thumbnail read).
- **The video** played and a seek to three quarters went to 0:09 of 0:10 (the whole video was inside the chunks already read).
- **Select all and Restore** (66): the card at the top of the library and on the Back up page; there, "Restoring from the bucket. Back up when it
  ends." above a greyed Back up now, and a tap on it started nothing. Stop: "Stopped. Restored 11 of 66." with Continue and Clear, and Back up now
  on again. **A kill -9 mid-restore:** WorkManager started the process again by itself and ran the work with attempt 1; the gate paused it and
  read nothing. The card then said "Paused: Android allows long transfers about 6 hours a day, or the app was closed. 51 left."; Continue finished
  it: "Restored 62, 2 already on this phone. 2 could not be restored: 1 is damaged in the bucket, 1 is missing.", no hidden row left. Show them on
  the Back up page opened the library on Not restored with those two. (The blurred folder's photo had the same bytes as another synthetic photo,
  so the restore found it on the phone by content while its tile, marked by the cheap tiers only, stayed under Not on this phone.)
- **Dot dark** (the Back up page with the card, the library) and **font 2.0** (the card's words and buttons wrap, the row wraps). Seen, not
  changed (not this work): the status card cuts the bucket's name to one line, and Change squeezes the Destination row at font 2.0.
- **Stop using**: the dialog names the saved list, thumbnails and an unfinished restore; after it no destination and no Cloud library row, and
  the saved list, thumbnails, open files and queue were gone; the restored files stayed.
- **The launch route**: without a cloud it went back at once (Back up page; Back went to Settings); with one, and the notification's flags, the
  app opened on the library over the Back up page.
- **Not seen:** Classic dark and Dot light; the mobile-data ask on a phone (the emulator was unmetered: JVM tests only); TalkBack itself (its
  words were read from the accessibility tree); a video longer than one window; the restore notification's tap (not changed, above).

**What only a real bucket or phone can confirm (added by the integration):** the library's and the restore's reads against B2 or R2 (listing
pages, ranged reads and their latency, the `INTERACTIVE_TRIES` rule under real 503s); the mobile-data ask and the visit's tap on a phone that
switches between Wi-Fi and mobile data; thumbnails and Select all with thousands of items over real latency; Stop using while a real restore holds
the flag (the 30 s wait the stop order avoids).

### 13.7 The fix round: engine and restore

What three reviews found in the engine and the restore, and what changed. Every change has a JVM test that fails without it (mutation-checked:
104 mutants, all killed). Nothing here was seen on a phone or an emulator: the restore notification's tap, the late-start pause and the
Continue that lands while the run before is still ending are checked in code only.

- **Names only from a list read whole** (`LibraryIndex.entryOrThrow`): a part that cannot be opened, or a list that was not read, throws; the
  screens' `entry()` still answers null. The restore's list (`LibraryRestoreList`) stops a run with the bucket's reason (`CloudUnavailable`), and
  a list the network withholds pauses it for the network (`ListUnreachable`: offline, mobile data not allowed, no answer), also for an id the
  saved list does not name. The paused notice says "the connection" when mobile data was allowed.
- **The listing**: cut at a token it gave before, at 20 pages or at 10,000 segments (the list is then not whole and the saved copies stay); a size
  no sealed segment can have is not fetched; a body over the limit is remembered (manifest `big`) and not fetched again at that size; a saved
  copy is read only at its listed size; the manifest and the sweep come after the fetches, so an interrupted visit is not read as damage later.
- **The segment cache**: a `stamp` file beside `list.json` (a damaged `list.json` under the same stamp keeps the copies); every write beside a
  file has a name of its own (`<name>.<process>-<n>.tmp`), and a sweep removes only another process's.
- **The network rule before every request**: before every photo window and video window (a photo opened on Wi-Fi does not go on over mobile
  data); before the restore's repository check; and the repository check (`CloudReader.checkRefusal`) before the first thumbnail or original
  of a session, so another backup or a newer format says so instead of "damaged". A thumbnail asks it inside its lane (a tile that
  scrolled away asks nothing); a video asks it outside its lock (a close never waits).
- **Closing**: a scope's end closes the reader at once and wipes its keys on a thread of its own; a far seek's abandoned client stops at its
  next look, even inside a `Retry-After` wait.
- **Thumbnails**: a trim goes down to 90% of the cap, each file read once.
- **Private folders marked during a visit**: a row keeps its folder as a number into the list's distinct folders (about 4 bytes a row), and
  `isPrivate` asks the marks as they are now; the backup's own mark (v1's `p`) stays a reason. The store of the marks is one per process
  (`PrivateFoldersStore.of`), so the cloud library sees a mark made during a visit from the next page or tile it draws (what is already on screen is not redrawn: the rows are not Compose state; section 13.8). Given the set of marks (`LibraryIndex(privateMarks = ...)`)
  each folder is looked up once per change; without it, once per look (one set look-up). 100,000 rows in 5,000 folders stay under 16 MB.
- **Setup and a restore that did not stop**: "The restore did not stop. Try again." (`RestoreDidNotStop`), not the words about free space.
- **The listing, bounded by what is kept** (after a second review): strays are counted, not kept; segment names stop at 10,000 and the listing
  with them; a page's entries past the 1,000 asked for are not read; a continuation token over 1 KiB ends the listing; the cap is 20,000 objects
  (and 1,000 pages for a listing of empty pages), so a provider of small pages still lists a long bucket whole. Each of these makes the list not
  whole. Segments a full phone cannot save stay in memory up to 64 MiB a visit; the rest count as unreadable.
- **The restore, after the second review**: a start held back past a minute while the network is fine pauses as Android's (not "the Wi-Fi went
  away"); the stop wait marks only the run that was inside when it began; Clear (`RestoreQueue.clearNow`) refuses when the run did not stop and
  keeps a queue a tap made meanwhile; a run whose end was not told lets the card read the queue again. The tap check does not ask for a validated
  network yet: that is one line in `ui/models/DeviceConditions.kt`.
- **The marks' store** is healthy again once the marks are written whole after a damaged file was put aside (a newer version's file never is).
- **Restore, the ledger row**: saved with the row as published (`shown`: media id, size, modified time); a resume records it only when the row
  is still exactly that, and a kill between the publish and its save gives no row (the next backup uploads that file once more, never an
  edit left out). The cross-run hash set is gone: a restored file deleted since does not make a later entry of the same bytes "on this phone".
- **Restore, the sheet**: the counts come from the library's rows (on this phone or not, sizes), so a selection of thousands needs no look-up
  per id; the screens pass the rows (`PhoneRestoreQueue(context, details, rows)`).
- **Restore, the tap**: Restore, Continue and Try again refuse on a network the restore may not use (`RestoreQueue.networkNow`), and the work
  carries the tap's time: work that starts more than a minute after it with no screen showing pauses for the network and transfers nothing.
- **Restore, the queue file**: only `content://media/` Uris, and a Uri for every row being written or shown, or it is no queue; a save never
  makes a removed queue again (`QueueGone`, a quiet end with nothing said); a hidden row whose Uri could not be saved goes at once.
- **Stop using**: `RestoreScheduler.stopAndWait` answers whether the run left, and a run that did not leave is not waited for twice.
  `CloudStores.forgetNow` stops once and answers `DONE`, `NO_ROOM` or `RESTORE_RUNNING` (nothing forgotten but on `DONE`; `forget` keeps its
  Boolean); `forgetLedger` throws when the run did not stop, so a setup keeps nothing; `forgetLocal` goes on (it runs after the setup's point
  of no return, and a stopped run writes no ledger row and saves no removed queue). A run tells the card its state only while no newer tap,
  Clear or Stop using owns the queue.
- **The worker**: no foreground update for stopped work; a new run clears the "Restore done" line; a Continue that lands while the run before
  is still ending starts nothing and leaves the queue as what is true (a stop stays a stop, a run being stopped is paused); the notification's
  tap opens the Cloud library (`AppLaunch.ROUTE_CLOUD_LIBRARY`, request code 5).
- **Not changed**: Free up space cannot show its backup words during a restore (a restore exists only for a cloud destination, which Free up
  space refuses first). A list that is not whole still pauses a run as `PAUSED_SYSTEM`; no status fits it better without a new one.

### 13.8 The fix round: screens, privacy and words

What the same reviews found in the screens, and what changed. Every change has a JVM test that fails without it (mutation-checked: 124
mutants, all killed but one equivalent one, whose redundant line was removed). Seen on emulator-5556 (Android 15) with the integration harness unless marked "code".

- **The viewer's cover** (`CloudVeil`, docs/PRIVATE-BLUR.md): the item opened by a tap is pinned when the viewer opens (none after the process
  ended); a private page reached by swiping shows the blurred thumbnail with "Blurred. Tap to show", opens no original, plays no video and offers
  no Info until shown. Seen: swiping from a normal photo onto a private photo and a private video (both covered, no decoder started until the tap;
  this emulator has no Vault, so the tap showed at once and the lock was not seen). An entry whose list is not read yet asks the folders marked
  now. Seen after a kill: the restored viewer covered a photo of a folder marked since.
- **Screen off**: a video holds (the player lets go of its source and keeps its place; seen: the decoder released, nothing read while off), no
  new session opens while no screen of the visit is on, the player's buffer is 4 to 10 s; seen on a normal video: back at its place (0:03),
  paused, and Play went on from there. A photo whose open was cut short opens again on return (seen).
- **The grid**: tiles are made again only when the list, the chip or the failed items change (code); the screen made again after the viewer
  starts on the tiles and the chip it was left on (seen: no "Nothing here" frame, the Videos chip kept); tiles not made yet draw nothing; a
  "not now" tile is never kept in the loader's memory and is asked again after the screen comes back (code); a list read again keeps the chosen
  tiles it still has (code).
- **TalkBack on a tile** (code): Restore only while the bar's Restore is on; Info opens the Info sheet over the grid and is not offered for a
  private entry while "Blur also in the viewer" is on. The sheet holds the secure window while it shows when the entry was private when Info
  opened or is private now (also when the list is read again without it), and its own window is `SecureFlagPolicy.SecureOn` (a sheet is a
  window of its own and does not take a flag set after it opened; the shared sheet passes its properties on in Classic and Dot).
- **Restore** (`RestoreQueue.networkNow`): the sheet queues nothing offline or on mobile data without its switch, nor when the destination does
  not open as the run opens it, and says why above its button (at font 2.0 the words were first at the end of the scrolled facts, off screen;
  after the move seen offline in Classic and Dot at font 2.0). Continue and Try again say why instead of changing nothing (seen offline, Classic
  1.0 and 2.0, Dot 2.0, where the words now take the card's mono face). Every card that is not going has Clear (pauses, Cannot tell, No room),
  and a refusal has Continue (seen: a pause for the network). Clear saved copies is off with its reason while a restore is on its card (seen,
  Classic 1.0 and Dot 2.0). The visit's queue counts from the rows shown.
- **Stop using** (code): a restore that did not stop ends it with "The restore did not stop. Try again." before the backup's stop, and so does
  `forgetNow`'s `RESTORE_RUNNING`.
- **A new setup over a running restore** (code): `stopRun` stops the restore first and throws `RestoreDidNotStop` when it did not stop, before
  the backup's stop and before `forgetLedger`; `CloudSetupFlow` answers `RESTORE_DID_NOT_STOP` ("The restore did not stop. Try again. Nothing
  was set up yet, and nothing else was stopped."), never `COULD_NOT_KEEP`'s "Free up some space". When the run's stop got past the restore
  (so the backup was stopped too) and `forgetLedger` then refuses, the answer is `RESTORE_DID_NOT_STOP_BACKUP_STOPPED`, which says the backup
  was stopped and that Back up now starts it again. The order stays: the restore stops first, so a refusal there stops nothing.
- **The viewer's words**: a page refused for the recovery code or for a newer format says which (code). The newer format offers nothing (Open
  Back up cannot help with "Update the app", and the app has no update path of its own); the recovery code keeps Open Back up.
- **A covered page** (PRIVATE-BLUR.md): Restore is off as Info is (a restore of a covered entry wrote it sharp into Photos with no lock; seen:
  on a private photo reached by swiping both buttons are off and a tap on Restore opens nothing, on the normal photo before it both are on),
  and the Info sheet is not drawn over a covered page even for the frame before its effect closes it (code). The lock's prompt and its "unlock the
  Vault first" message say "Show this photo" or "Show this video" for a page (`RevealWords.one`), also in the Photos viewer and Open with.
- **The grid's Restore of private entries** (by design, PRIVATE-BLUR.md): a selection, Select all included, takes them, as Copy to folder from
  a phone grid does; each goes back to its folder and is blurred on this phone only when that folder is marked here (Pictures/Restored, or a
  phone where the folder is not marked, shows it sharp).
- **The restore card's Clear**: a card whose restore did not finish (every card with Clear but a clean or failed end) asks first, "Clear
  this restore?", as Clear deletes the files not finished yet; the card reads `RestoreQueue.clearNow`'s answer and says "The restore did not
  stop. Try again." when the run did not stop, on the card it was said on (its answer comes after the card's own change; code). Clear saved
  copies' reason says "On its card, stop the restore if it is going, then clear it." (Stop alone leaves it on its card) and is drawn at full
  secondary contrast, not the disabled item's alpha. Seen: the question on a stopped card in Classic (light, 1.0) and Dot (dark, 2.0), Cancel
  keeping the card and Clear clearing it; a clean end and an end with a damaged file cleared with no question; the reason line in Classic
  light and dark at 1.0 and Dot dark at 2.0.
- **The network** (code, `DeviceConditions.connectionOf`): a network Android has not validated (a captive portal's sign-in page) counts as
  none, for the bucket's reads, the restore's taps and its run, and the model download lines (which then say "a connection" or "Wi-Fi", not
  that the work has simply not started). A network that works but that Android could not validate is offline to the app too. Seen: on the
  emulator's validated Wi-Fi the list, the thumbnails and two restores went as before; a captive portal: code.
- **The consent words**: the provider also sees which thumbnails are fetched for the tiles you scroll past (the sheet and the page's privacy
  line; seen on the page in Dot, dark, 2.0). docs/play/PERMISSIONS.md says the network is asked before every read, every restore tap and while a restore runs.
- **The launch route**: with no bucket set up it opens nothing, not even the Back up page (code). With one, seen at a cold start and on the
  running app with the notification's flags (`AppLaunch.FLAGS`).
- **The harness** (debug): a normal photo and a private video beside the private photo, and a `blur` probe (`--ez on false` to unmark; `clean`
  unmarks too).
- **A mark made during a visit** (13.7's live marks): the rows ask the marks each time, but what is on screen changes only at the next page or
  tile drawn, not at once: the viewer keeps an entry's facts per list and id (`rememberFacts`), the settled page reads whether it is private
  once per settle, a grid tile keeps its request for its source (`MediaTile`), and the rows' answer is not Compose state, so a mark redraws
  nothing. A page or tile on screen when its folder is marked follows it when drawn again (a swipe, a scroll, coming back).
- **Design note, the launch route** (no code): with a bucket set up, any app can ask the exported main screen for the Cloud library
  (`AppLaunch.opens`, `AppRoot`). It opens the library the user allowed, in front and visible, and reads what opening it by hand reads (the list
  and the thumbnails of the tiles on screen, mobile data only after the visit's own question); it starts no restore, and private entries stay
  blurred and covered. Left open: it shows nothing that the app's icon and two taps would not.
- **Not seen**: the lock on a reveal and its words for a page (no Vault), the mobile-data words (no cellular data on this emulator), TalkBack
  itself and so the tile's Info sheet and its secure window, a tile asked while the screen went off (thumbnails came from the saved copies at
  once), the card's "did not stop" line, the newer-format notice, a captive portal.

### 13.9 Saved copies: what was opened opens again, offline too

What the owner asked for (28 Dec): the cloud library as close as it can be to a phone's own photos app with its cloud. Anything opened or played
stays on the phone for a while; the last week's photos stay longer, so scrolling them again (after a trip) reads nothing from the bucket; a
photo or video that was downloaded once opens again **offline**, with no request at all; and a file that is on this phone already is shown from
the phone.

**What is kept, where, and in what form**

| Data | Where | Form | Removed |
|---|---|---|---|
| Originals opened (a photo whole, the parts of a video played) | `cache/cloud-media/<stamp>/<id>` (sparse), `<id>.map`, `index` | **sealed**: the bucket's own bytes at their own offsets (the 2,088-byte head, then chunks of 1 MiB + 16); the map says which chunks; the index holds ids, dates and byte counts only | the rules below; `LibraryParts.clearSavedCopies` (the screens' Clear saved copies); Stop using; Android may take any of it back (a missing file is only a miss) |
| Thumbnails | `cache/cloud-thumbs/<stamp>/<id>` and `recent` | sealed, as before (13.1); `recent` holds the ids and dates taken of the last week's copies | 256 MB, least recently used first, the last week's last; the library's own clear (13.1); Stop using |
| A photo over 32 MB being shown | `cache/cloud-open/<random>/original` | plain, as before | when it is closed; app start; Stop using |
| A video's decrypted chunks | memory only (the last 8 chunks) | plain | when the video is closed |

Nothing kept is ever decrypted on the disk: every open decrypts in memory and **checks every chunk's tag again**, so a changed, cut, moved or
torn chunk on the phone is a miss (fetched again), never a wrong byte. A chunk is kept only after its tag passed; the data is written first,
then the map and the index beside and renamed, so a kill costs a request, never a wrong byte. Bytes are counted from the map, never from a file's
length (the file is sparse: one chunk at 4 GiB reads as a 4 GiB file). The decrypted video chunks that 13.1 kept in `cache/cloud-open` are gone:
a video plays from memory and from the sealed copies, and needs no free space to play.

**How long, and how much** (`library/CachePolicy.kt`, pure, on a fake clock)

- An original is kept until it was last opened plus **24 hours**; one **taken in the last 7 days** until it was last opened plus **7 days**.
  "Of the last week" is judged at each look, not when it was opened: one that ages out falls back to its 24 hours. A date of 0 (not known) is
  never of the last week; a date in the future is, and is still bounded by the last open.
- The store holds at most **the owner's cap** (1, 2, 5 or 10 GB, in decimal units as Android's storage settings count them; 2 GB to start) and never so much that the phone keeps less than **1 GB free**.
  What the store holds counts as room it may keep (`min(cap, saved + free - 1 GB)`): a bare `free - 1 GB` would shrink as the store fills and
  make it evict itself.
- Over the cap: the expired go first, then the earliest to expire, then the least recently opened. **An object open now never goes.**
- A write is asked against the cap and the free space **at every write**, not only at a sweep, and one that does not fit even with everything
  else gone is **not kept** (it is served from memory and fetched again another time): so one open 4 GiB video never holds more than the cap or
  takes the last gigabyte.
- Thumbnails have no time limit: least recently used first, and those **taken in the last 7 days last**. A thumbnail object has no date, so the
  date comes from the list's rows (`ThumbStore(takenOf = ...)`) and is kept beside the copy (`recent`), so a later process that trims before its
  list is read keeps them too.
- Sweeps: at app start (`CloudCaches.sweepAtStart`), when the app comes back to the front (`CloudCaches.sweepNow`, for the screens to call),
  after a write, when a library is opened, when an open ends and before the counts. Nothing periodic, nothing in the background, nothing that
  wakes the phone.

**Reading through the store** (`CloudChunks.head` / `window` with a `SealedStore`, `CloudOriginals(store = ...)`)

- What the phone keeps opens with **no request at all**: the network rule (`gate`) and the repository check (`repo.json`, `k`) are asked
  before each request and only then, so a kept photo, and the kept part of a video, open offline and on mobile data without the tap. A part not
  kept says why at once ("Offline", "needs your OK for mobile data"): never a wait.
- Only the **runs of chunks not kept** are fetched, one ranged GET each, under the same rules as every window (a `206`, exactly that
  `Content-Range`, exactly that many bytes), and kept once their tag passed. A kept head is checked as a fetched one is (this key, this id, this
  size); one that does not open drops everything kept of that object.
- **An object uploaded again.** Version 1 uploads an id again, with a new salt, when it could not tell the object was there (a bucket that did
  not answer, a lost ledger). A head kept from before and a chunk fetched now then do not belong together: a fetched chunk that does not open
  under a kept head reads the head again. The same header: the chunk is damaged ("does not pass its check"). Another one: what was kept of it
  goes and the file is read again under the new head, never called damaged.
- The restore does not read through the store (its `ChunkBucket` passes none): a restore of thousands of files would push out what the owner
  opened, and it reads every byte from the bucket as before.

**On this phone first** (`library/PhoneCopies.kt`, the port `LocalCopies`)

- The file of an object is found by the two cheap tiers of 3.4, which name the very file: a ledger row of this destination names `o/<id>` and
  its file is in the library with the row's size and modified time (a restored file, whose own id is another), or the id a backup would give a
  library file now is `<id>`. Then its row is read again: gone, edited (another size or time) or in Trash, and it is not the object. A test
  holds these tiers equal to `LocalMatch.isHereCheaply` on random libraries and ledgers. The library and the ledger are read together, and read
  again in the background once that look is 20 seconds old (below).
- `ThumbSource.onPhone(id)` and `OriginalOpener.onPhone(id)` answer the file's content address (no request); see "Not done here" for the
  variants the screens use.
- A private folder's file is its own copy like any other: the screens keep a private tile and page covered whatever the source, and the engine
  hands over only an address, never a picture.

**Wiring** (the package's `LibraryCaches.kt` behind `Repository.libraryParts` since step 8; the app's `library/CloudCaches.kt` and `CloudStores` before)

- A visit's `originals(reader, sizeOf)` hands the session's `CloudOriginals` the store of its stamp
  (`SealedStore.of`: one per stamp per process, so every screen and video shares what is open and what is kept) and the phone's copies;
  `thumbs(reader, takenOf)` the same phone's copies and the rows' dates (none until the screens pass them). One `SessionPhone` a session,
  made at the first question and holding the session only weakly, for the copies and, through the parts' `match`, for the library's marks and
  Info: one look at the ledger and then the library (a broken ledger fails before the library is read), every file's id and the copies' and marks'
  maps made on the reading thread. Only the very first look is waited for, and one that failed is not asked again for 20 seconds: the questions
  meanwhile answer at once, not known. Once it is 20 seconds old (`SessionPhone.FRESH_MS`, on a clock that only goes forward) a question still
  answers from it at once and starts one read again on a low-priority daemon thread, which replaces it when done, so a restore that finished while
  the library stays open is seen; a read again that fails, even out of memory, keeps the look in use and is tried once due again, and one whose
  thread cannot start lets the next due question start another. The marks and Info read a due look again themselves, unless a read is going on,
  which they never wait for. Each file's id is made once a session (it is of the file's key, size and modified time, so it stays true). Nothing of
  it throws for a phone, a ledger or a session that cannot answer now (a closed session's `InterruptedIOException`): it is not on the phone.
- **Sweeps.** A library visit (each `originals`) drops the copies of other stamps (another key or place: a Stop using cut short) and sweeps, on a
  thread of its own. App start sweeps each stamp's folder on its own: no key is at hand there, so none is known to be in use, and none removes
  another's (the store's first use no longer drops other stamps; a visit does).
- **Stop using** and a new destination (`Repository.forgetLocal`, from `CloudStores.clearLocal`) wipe `cache/cloud-media` and make every store of it
  keep and write nothing more: a video still playing whose lease closes after it would otherwise sweep and write the forgotten destination's
  index back. **Clear saved copies** (`clearSavedCopies`) empties every store, which keeps again from the next open.
- **The cap** is the owner's choice for this phone: `savedCapBytes` in `files/cloud.json` (0, or a value not offered: 2 GB), read again at every
  write and sweep. `setCapBytes` takes only 1, 2, 5 or 10 GB and sweeps at once; Change keeps it (`keepNewDestination`); Stop using resets
  `cloud.json`, so the cap goes back to 2 GB with it, as "Only while charging" goes back on. `savedCopies` gives the counts ("N items, X MB") of the destination in use only: it reads the
  sealed key once to know its stamp, the copies of any other key or place go then, and so does a copy past its time (never one open now).
- A ledger that cannot be read (`LedgerFull`) means nothing is on this phone, never a failure of the screen.

**Privacy.** The kept files are ciphertext (useless without the key the app holds), in the cache folder (never backed up), stamped per key and
place (another destination's copies go at the next visit), gone with Stop using. Logs carry counts and enum names only (`LogHygieneTest`). The
provider learns less than before: what was opened once is not read again while it is kept. The words are in `PrivacyReport` (`cloud-media`;
`cloud-thumbs` at 256 MB with its note; `cloud-open` now a big photo only; `cloud.json` names the cap), `PRIVACY.md`, the policy (docs/play and
the site) and the README. They say "at most 2 GB" and "gone with Stop using" only, until the Settings row exists.

**What the JVM tests check.** `CachePolicyTest` (9: retention, the week judged when asked, unknown and future dates, the cap and the free space,
the eviction order, open objects, the write that cannot fit), `SealedStoreTest` (17: exact offsets, 4 GiB offsets, bytes from the map, a new
head, torn writes, a cut or vanished file, a damaged map or index, files no index names, sweeps, the cap at every write, the last gigabyte,
readers and a writer at once; and across stamps: the start sweep of each on its own, a visit's claim, one clear and the clear of all, Stop using
with an object still open), `SavedCopiesTest` (10, with a bucket that fails the test on any call: a photo and a big photo offline and on mobile
data, a video's kept part offline and online with no request, the missing runs only, a changed, moved or cut kept chunk and a changed kept head,
an object uploaded again for a photo and a video in play, real damage never kept, an object in use never let go, a new session offline asking
nothing, a file on this phone, a 4 GiB video within the cap), `ThumbStoreTest` (the 256 MB cap, the last week's last even for a process with no
list, a date learned on a hit, offline with no request, a file on this phone), `PhoneCopiesTest` (7: each tier, a file gone, edited or in Trash,
a phone or a ledger that cannot be asked, the parity with `LocalMatch`), `CloudCachesTest` (7: a photo opened through the screens' originals is
kept and the next visit opens it offline with no request, until it is cleared; a visit drops other stamps and what expired; the start sweep of
the saved copies; Stop using with a video still open; the cap in `cloud.json`, read at every use, a new one sweeping at once), `CloudConfigTest`
(the cap's round trip, a missing or nonsense value), `CloudSessionWiringTest` (Change keeps the cap), `PrivacyReportTest` and
`PrivacyStoredTextTest` (the words). Mutation-checked (code edited, a test seen red, the file restored from a copy): the policy 20 (one survivor at first, killed by a
new test), the store 23 (three at first, each killed by a new assertion or test), reading through the store 33 (four at first: three killed by
new tests, one redundant line removed; two mutants that did not compile redone; one equivalent left: the read-ahead over kept chunks only
decrypts them, with no request), the thumbnails 9, the phone's copies 11, the wiring 30 (the store across stamps, `CloudCaches`, the ledger
failure, `cloud.json`, Change keeping the cap): all killed but that one.

**Found in the design, and handled.** (1) The open-object exemption with whole-object eviction let one open video pass the cap and the last
gigabyte: hence the write that is not kept. (2) A cap of `free - 1 GB` evicts the store's own contents as it fills: hence `saved + free - 1 GB`.
(3) Version 1's second upload of an id with a new salt would have made a kept head and a fetched chunk "damaged": hence the head asked again.
(4) Thumbnails have no date taken: the rows give it, and it is kept beside the copy. (5) New subtypes of the sealed `ThumbResult` and
`OpenResult` are not additive: the screens' `when`s are exhaustive and stop compiling, hence `onPhone(id)` beside them. (6) Stop using while a
video plays: the lease's last sweep would have written the forgotten index back; a forgotten store writes nothing. (7) App start has no key, so
it cannot tell which stamp is in use: a store that dropped the other stamps at its first use would have let the start sweep delete the copies
in use; a visit drops them instead.

**Not done here (needs the screens).** `LibraryVisit`'s session (`Session(r, ..., parts.thumbs(r), parts.originals(r, ::sizeOf))`) and any
wrapper must ask `onPhone(id)` first and show the phone's own file (a private row covered as any other), or add the sealed `OnPhone` variants
with the three `when` branches in `ui/cloudlib`; the parts' `thumbs` (`LibraryCaches`) passes the rows' dates (`takenOf`); the placeholders for what is
not kept while offline (a tile: `ThumbResult.Unavailable(OFFLINE)`; a part of a video: `ChunkSourceException` with `OFFLINE` or
`NEEDS_METERED`); the library's own "Clear saved copies" (it clears the list and the thumbnails only: it must call `clearSavedCopies` too,
and say so), and Stop using's dialog (its list of what goes lacks the saved copies, then says nothing else is deleted); the first `onPhone`
of a session reads the whole library and the ledger, so warm it off the main thread when the session opens; the "Saved copies" row in Settings (`CachePolicy.CAP_CHOICES`, `CloudCaches.capBytes` and `setCapBytes`, `savedCopies`,
`clearSavedCopies`, all off the main thread); and, with the row, its words: "the size you choose (2 GB unless you change it)" and "Clear saved
copies" in `cloud-media`, `PRIVACY.md` and the policy, the Privacy page's sentence for temporary copies (`ui/settings/PrivacyPage.kt`), and
`docs/play/DATA-SAFETY.md`'s player line (a video's parts come from the bucket or from the phone's saved copy of them).

**Seen on an emulator** (emulator-5556, Android 15, the integration harness of 13.6 with a new `down` probe: every request of its bucket
fails as an unreachable bucket's does, and is counted). A photo opened once (`repo.json`, `k`, two ranged reads) was kept as
`cache/cloud-media/<stamp>/<id>`, `<id>.map` and `index` (20,558 bytes, one item). With the bucket down and the app killed and started again,
the saved list and thumbnails showed under "Could not reach the bucket" (one refused request, the list's refresh) and **the photo opened with no
request at all**. On a photo never opened, one refused request came in that window (the repository check) and the page's hierarchy said
"Could not reach the bucket. / Try again" (the emulator's screenshots of the viewer were black from there on, so its rendering was not
judged). The 8-second video, with the bucket up, read two ranges; its page's hierarchy then showed 0:08 of 0:08 and a Play button. With the
bucket down and the app started again, the same page reached 0:08 of 0:08 again **with no request**, and the saved copies were two items,
122,184 bytes. The `down` probe leaves Wi-Fi up, so the network rule would have let a request through: none was made. The harness's `clean`, which forgets the destination through
`CloudStores.forget`, left no `cache/cloud-media` and no `cache/cloud-thumbs`. Not seen: the cap and the counts on a screen (no row yet), a
sweep at start or after a day (the clock), Android taking the cache back, the phone's own copy shown (no screen asks `onPhone` yet).

**The review round** (an independent review of 8c0b5564 found no wrong-byte path; these are its small fixes, each with a test that goes red
without it).

- **A clock set back.** A last open after now (opened while the clock ran ahead) counts as now, in the policy and written back by the store at
  load and at every sweep: a copy is never kept for as long as the clock was wrong.
- **Decimal sizes.** The caps, the 1 GB the store leaves free and the 256 MB of thumbnails are 10^9 and 10^6 bytes, so "2 GB" is what the phone's
  storage settings call 2 GB (a cap an earlier build saved in binary units is the same choice: see the second round).
- **A video's close.** A window that finishes during the close never leaves a decrypted chunk in memory (`ended` is asked under the lock the close
  clears under), and the close (on the main thread) never waits for the store: an open waits for the store's lock (its first load, a sweep)
  without holding the lock the close takes, and a lease taken after the close is let go on a thread of its own.
- **Deletes outside the registry's lock.** A library session asks for its store under the library's own lock, which the screens take on the main
  thread: forgetting, clearing and dropping other stamps now only rename folders aside (`cloud-media/.gone-*`) under the registry's lock and
  delete them after it; what a kill left aside goes at the next start sweep and is never taken for a stamp.
- **An older head.** A reader still holding a head the object was read again past (`headAgain`) fails on the new head's chunks, which are good: a
  chunk is dropped only while the head it failed under is the one kept. A sweep that changed nothing (a lease closed on an object the store
  does not keep) writes no index.
- **One look at the phone** (above), which `LibraryVisit`'s marks and Info share through `LibraryParts.match`.
- **The counts** are the destination in use only, and the copies of another key or place (left by a kill between keeping a new key and the clear,
  for one) go when counted or at the next visit.
- **Tests added:** the clock set back (policy, this process and the next), decimal sizes, an index written only when something changed and written
  again after a clock set right, an eviction and a map Android took, an older head's reader, folders set aside and deleted after the lock, leftovers
  of a kill, the counts of the destination in use, one look at the phone a session and a failure asked again, a window that finishes during the
  close, a close that never waits for the store and lets go a late lease, one object's bytes under another id's name (a chunk, then the whole file
  and map: a miss offline, the right photo online), and the library's Clear with the saved copies (the thumbnails' clear alone leaves them;
  `clearSavedCopies` empties them). 29 mutants of these fixes, 28 red; the one left (the start sweep's list taking a folder set aside for a stamp)
  shows only when a visit sets one aside between that sweep's delete and its list, and then sweeps an empty store.

**The second review round** (a review of the merged branch at 3bdf8857).

- **A session closed during its first look** (a crash). Home pressed while the first look made the files' ids closes the reader, whose
  `InterruptedIOException` left `SessionPhone.match` (it caught only `LedgerFull`) for a coroutine with no handler. The match and the copies now
  answer null, not on the phone, for an `IOException`, a `SecurityException` or `LedgerFull`; the `LocalMatch` it gives has every id made already,
  so the marks and Info it answers later make none.
- **A look that ages.** The library and the ledger were read once a session, so a restore that finished while the library stayed open never got its
  marks, and its files' tiles and pages went to the bucket. A look now answers for 20 seconds, then is read again (in the background since, below; a
  clock, not a `refresh()`: nothing in the screens has to call it); the ids stay. The screens keep the `LocalMatch` of a visit, so the marks follow
  at the next read of the list.
- **A failed look is not kept.** `PhoneCopies` kept "nothing on the phone" for the session after one failure (MediaStore busy a moment): only a look
  that succeeded is kept now.
- **The counts sweep first.** A copy past its time was counted, and shown, by a process that lived past its day: `savedOf` sweeps first (never an
  open copy, whose close counts as an open). `CloudCaches.sweepNow` is the start sweep on a thread of its own, one at a time, for the screens to
  call when the app comes back to the front.
- **The registry's lock, renames only.** A clear, a forget or a visit waited, under the registry's lock, for the lock of each store it emptied (held
  through a first load or a sweep), and deleted under it a folder that would not move. Under the lock now: the stores to empty are taken (a
  forgotten one stops writing at once, by a flag) and folders are renamed aside; after it, each store is emptied under its own lock (a write that
  came meanwhile goes too) and everything is deleted. What is set aside carries this process's mark (`.gone-<run>-<n>`): a call deletes what it set
  aside and what another, killed, process left, never what another call of this process is still filling.
- **Binary caps.** A cap an earlier build saved as n << 30 bytes is n GB.
- **Tests added:** a session closed during its first look (marks first and copies first) and a refusing phone; a restored file seen once the look is
  20 seconds old and not before, its id made once; a failed look asked again; the counts sweeping what is past its time but never an open copy;
  `sweepNow` on its own thread, one at a time, and again after; a store busy during a clear, a forget and a visit (the registry free, a forgotten
  store taking no write, a cleared one emptied of it); a folder that would not move deleted after the lock; another call's folder set aside left to
  it, another process's deleted; binary caps. 37 mutants, all red: 29 of these fixes, and 8 earlier ones whose only red test changed (two of them,
  which named the removed `savedAll`, written again).
- **A rescan that held the tiles** (after the second round). The per-file look-up (`onPhone`, for tiles and pages) waited, past 20 seconds, for a
  whole read of the library and the ledger: on a library of 9,000, every 20 seconds while scrolling. A look that aged now answers at once while one
  read again, on a low-priority daemon thread, replaces it (a failed one keeps it); only the very first look waits. The marks and Info read a due
  look again themselves, never behind one they did not start. Tests: a due look answering at once with one read again, also past another 20 seconds,
  and the restored file seen once that read is done; the marks' own read, shared by the copies; a failed read again keeping the look and tried once
  due; a read again stuck in the phone holding no question and no mark; a ledger or phone that throws on the read again; two first questions reading
  once; the read again's thread. 19 mutants of it, 18 red; the one left made the copies' maps on the reading thread too, which only moves a few
  milliseconds of work (the ids are made there already), so that line went.
- **A forgotten store deletes nothing** (a review of 3bdf8857 to 82886cca). After Stop using and the same bucket and code set up again (the same
  stamp), an old viewer's forgotten store could delete by path the new store's copy of an id: its head read again, a chunk dropped, a forget, a
  sweep, or a first load or emptying of it that came late. A forgotten store now reads, moves and deletes nothing. Tests: an old viewer going on
  after the new store kept the same id; a store forgotten while busy, loading and emptied after the new store wrote. 4 mutants, 3 red; the fourth
  (the flag set before the move) changed nothing, as every store emptied for good was marked under the registry's lock already, so that flag went
  (its two mutants run again, red).
- **The last engine round** (a review of cc1a7ef5 and 9767d2e9). A first look that failed was asked again by every tile, one after another, behind
  the same lock (a tile waited about as many reads as tiles before it): it is now not asked again for 20 seconds, and the ledger is read before the
  library, so a broken one fails at once. Nothing thrown on the read again's own thread leaves it (an OutOfMemoryError there would end the app), and
  a thread that cannot start lets the session read again. The copies' maps are made with the look again, so the tiles never wait behind one question
  that makes them after a swap. A write in flight at Stop using, which passed its check before the store was forgotten, made the folder again and
  left a sealed file in it: it now deletes the file it made and that folder when nothing else is in it (a file it did not make, a new store's of the
  same stamp, stays). Tests: a failed first look and a broken ledger; out of memory on the read again's thread and a thread that cannot start; the
  maps of a new look never made on a question's thread; a head, a head over a new store's copy and a chunk in flight at Stop using. 12 mutants, all
  red, and the one earlier mutant whose only red test changed, run again, red.

**Only a phone can confirm.** A sparse file on One UI's file system (the bytes counted are the map's either way); Android taking back cache
files under storage pressure while a video plays (a miss, fetched again); how much the last week's thumbnails save over real latency.

### 13.10 Saved copies on the screens

This is the screens' half of 13.9: what 13.9 lists under "Not done here" is done below, and its line "They say 'at most 2 GB' and 'gone with
Stop using' only, until the Settings row exists" no longer holds (the words are in "Privacy words" below). The control is on the Back up page
and in the Cloud library's menu, not in Settings.

**The phone's own file first** (`ui/cloudlib`)

- The visit (`LibraryVisit`) hands the thumbnails the list's dates taken (`parts.thumbs(reader, ::takenOf)`: a row's `takenMs`, none when
  it is 0), so the last week's thumbnails are evicted last; and both wrappers the screens hold (`thumbs`, `originals`) forward `onPhone(id)`
  to the session, off the main thread. When a session opens, its first `onPhone` (which reads the whole library and the ledger once, under a
  lock) is asked at once on an IO thread with a well-formed id that is no object's (`Session.looked`); every later `onPhone` of the wrappers
  waits for that job (`join`, which holds no thread and can be cancelled) before it asks.
- **Marks not known yet.** Until the session's look at the phone is back, the rows a visit draws (the saved list at once, a first visit's
  parts, the list after Clear) are `MarksPending`: `CloudThumbs.phoneOf` says null for each row, and its tile asks the phone first, waiting up
  to `MARKS_WAIT_MS` (3 s) for that look, and only then the bucket. So no thumbnail of a file on this phone is fetched while the marks are
  coming, as long as that look ends within the 3 s (it was, before this round: every tile went to the bucket until the marks landed); on a
  phone whose look takes longer, a tile still waiting then goes to the bucket. A row known to be on the phone asks it; one known
  not to be asks nothing of it. Only `true` is part of the tile's key (`~p`), so a row that turns out not to be on the phone keeps its tile,
  and one that turns out to be is drawn again from the phone. The viewer's posters follow the same three states (`ViewerFacts.onPhone`; an
  item named only by its entry is not known).
- **A look that fails.** When the visit's first look at the phone fails, the match is none and the list read with it stays `MarksPending`
  (`marked(rows, null)`), never "not on this phone": its tiles still ask the phone first, until a look succeeds. A row not known yet has no
  badge and a neutral label (`MarksPending.onPhone` is false), and the "Not on this phone" chip lists nothing while the marks are not
  known; its empty page says "Not checked yet" and "Which items are on this phone is not known yet." (`CloudTiles.phoneNotKnown`). The
  session's first look runs in a guard: any failure but a cancel is logged by its class name only and ends neither the app nor the session.
- Info asks the phone as it is now (`parts.match` at each Info: looks within 20 s are shared, so it is cheap), so a file restored after the
  list was read is "on this phone" in Info at once; the grid's mark still changes only at the next read of the list.
- A tile on the phone is the phone's own thumbnail (`loadThumbnail`, on IO), blurred for a private row as one from the bucket is. A phone file
  that fails in any way (`CloudThumbs.guarded`: any exception but a cancel, or running out of memory) gives no picture, and the tile goes on to
  the bucket, or to its calm tile when the bucket cannot be read.
- A photo page asks `onPhone` before `photo(id)` and decodes the content address (`decodedOffMain`, on an IO thread); a video page asks it
  before binding the player, which plays the address with `ContentDataSource`. Only a **format** error is the file's own
  (`CloudVideoErrors.isFormat`: Media3's parsing codes 3001 to 3004, and decoding failed, exceeds the device and format not supported,
  4003 to 4005), so the page says "This phone cannot play this video's format." and asks the bucket nothing. Any other error of the phone's
  file (a read, a decoder that could not start or was taken back, an audio track, anything else) plays the bucket's copy from the same
  place, and if that copy fails too its notice names the phone's copy (`VideoFlags.after` returns the whole next state, which the
  fallback's bind keeps). From the bucket, a format error of a copy that decrypted and passed its checks is "cannot play", never
  "damaged"; any other error says the source's reason. The bucket's source gives one for every failure of its own, damage included, so an
  error with none and no format code is a failure inside the player (a decoder or audio track the phone could not give it then, the 1000
  codes): "This video could not be played just now." with Try again, which prepares the player again; the words for damage are said only
  when the source says damage. A covered (private) page opens
  nothing either way: `CloudVeil` is unchanged, the address is asked only for the page that is shown, and a cover that comes while it is
  asked cancels that ask before anything is bound (`bindEach`, which collects the latest page only), so a private video never starts.
- No `OnPhone` variant was added to `ThumbResult` or `OpenResult` (13.9, point 5).

**What is not saved, said calmly**

- A tile that is not saved while the bucket cannot be read (`ThumbResult.Unavailable` with `OFFLINE`, `NEEDS_METERED` or `UNREACHABLE`) is
  a dimmed picture glyph with a small crossed cloud: no spinner and no error. The banner says it once at the top: "Offline: showing what is
  saved on this phone (the list as of ...)." and, when the bucket did not answer, "Could not reach the bucket. Showing what is saved on this
  phone ...".
- A page not saved while offline: "This photo is not saved on this phone, and the phone is offline. Connect to the internet to open it." (and
  "This video ... to play it."), with Try again. A file that **is** on this phone but whose copy there could not be shown says so instead: "The
  copy of this photo on this phone cannot be shown, and the phone is offline. Connect to the internet to open the backup's copy." (and "The copy
  of this video on this phone cannot be played ..."), never "not saved on this phone".
- A part of a video that is not saved: the player's load error policy fails a load at once when its cause is `OFFLINE` or `NEEDS_METERED`
  (no retries, so no spinner), and the page says "Needs a connection to play this part." with Try again, or "Needs your OK for mobile data
  to play this part." with Open on mobile data. Both go on from where it stopped (`prepare()` again, or the same position after the tap). A
  saved photo, a saved video and the saved part of a video open with no request.

**The control** (`SavedCopies.kt`, `BackupEntry`, `CloudLibraryScreen`)

- One sheet from both places: "N items, X saved on this phone" (or "Nothing saved on this phone"), the sentence "Kept encrypted for 24 hours
  after you last opened them (7 days for photos and videos taken in the last week), and removed by the next time you open the app after that.", "Keep
  at most" with one choice per `CachePolicy.CAP_CHOICES` and Clear saved copies. Its labels are built from the bytes with the engine's
  `CachePolicy.GB` (a whole number of gigabytes reads "2 GB", anything else the app's usual size), never from literals: 1, 2, 5 and 10 GB.
- The count is the engine's own, of the destination set up now (`CloudCaches.savedCopies`, which sweeps what is past its time first); the
  screens make no stamp of their own. Until it is read, the line says "Reading saved copies" (the sheet's live region and the Back up page's
  row are never empty).
- Every read and write (the count, `capBytes`, `setCapBytes`, the clear) runs on IO; the count is read again after a change or a clear and
  when the page comes back. The Back up page's row ("Saved copies", with the count) sits under Cloud library.
- **Clear saved copies** has one meaning everywhere: the list, the thumbnails and the copies of what was opened (`clearSavedCopies`), from
  the library's menu (with or without a session open) and from the sheet on either page. It always asks first, with words that name the saved
  copies, and it is off while a restore is on its card, with the reason under it.
- Classic and Dot, font 2.0 (the choices wrap two by two, each row 48 dp), TalkBack (the choices are radio buttons under "Keep at most"; the
  count is a polite live region), UK spelling, no dashes.

**When a copy goes.** Nothing runs in the background. The saved copies are swept at app start, at a visit of the library, after a write, at
the end of an open, and **when the app comes to the front** (`ForegroundSweep`: one `ActivityLifecycleCallbacks` hook that `GalleryApp`
registers, so the start of any of the app's activities sweeps, Open with and the picker other apps ask for included; the engine's
`CloudCaches.sweepNow`, asked off the main thread, which runs one sweep at a time and drops a call that overlaps one). There is no throttle,
so a copy whose time has passed is gone by the next time the app is opened even a few seconds later, and a process that lives for days
removes it then, not at its next library visit.

**Privacy words.** No page promises removal at 24 hours: `PrivacyReport` (`cloud-media`), `PRIVACY.md`,
the policy (docs/play and the site), the README and the Privacy page's sentence for temporary copies say a copy goes by the next time you open
the app once 24 hours (7 days for the last week's) have passed since it was last opened, the cap is "the size you choose (2 GB unless you change it)", and the list,
the thumbnails and the copies are "Gone with Clear saved copies and Stop using". Stop using's question names the Cloud library's saved list,
thumbnails and copies before "Nothing else is deleted". `docs/play/DATA-SAFETY.md`'s player line adds the phone's saved copy and a
`content://media/` address for a video on this phone.

**What the JVM tests check.** `BucketLibraryTest` (the wrappers forward `onPhone`, the warm question, the dates passed, the clear with and
without a session), `CloudThumbsTest` (a tile on this phone made from the phone's file with no request and no lane, its key, the calm tile
for a bucket that cannot be read, the private blur), `CloudPlayerTest` (a part not saved fails at once and Try again goes on from where it
stopped; a file on this phone played from its address), `CloudViewerModelTest` (the offline and part words), `CloudVeilTest` (the entry points
a covered page never calls), `SavedCopiesScreenTest` (the words, the labels from the choices, the count of the current stamp only with two
stamps saved, every call off the main thread, both entry points), `CloudTextTest`, `PrivacyReportTest`, `PrivacyStoredTextTest` and
`PrivacyClaimsTest` (the words on every page). Mutation-checked as before: m20 (26: wiring, tiles, player, viewer), m21 (18: control,
banners, words) and m22 (5: the remaining privacy words; two survived at first, `PRIVACY.md`'s rows and its browsing paragraph, and were killed by new
assertions in `PrivacyClaimsTest`). All 49 killed.

**Review round (29 Dec).** New behaviour tests: `BucketLibraryTest` (a tile of a file on this phone, drawn from the saved list while the look
at the phone is held back, gets the phone's address and the bucket gets no `t/` request, while one that is not on it asks the bucket once;
the marks then say true and false; a first visit's parts drawn while the look is out are not known yet either, and a file on the phone among
them asks the bucket nothing; a tile waits for a slow look only its time limit), `CloudThumbsTest` (the time limit with a phone that
never answers, a row known not to be on it never asks it, the keys of the three states, the viewer's facts, the grid's tiles made from the
state through the page and every chip still not known, a phone file failing in any way),
`CloudPlayerTest` (`CloudVideoErrors.after` for every I/O, parsing, decoding and audio code, from the phone and from the bucket; the phone's
photo decoded on an IO thread, a failure of any kind no picture), `CloudViewerModelTest` (the phone copy's words, "cannot play"),
`SavedCopiesScreenTest` ("Reading saved copies", the engine's gigabyte) and `ForegroundSweepTest` (once a minute at most, off the caller's
thread, the app root's wiring). Still read from the source, as a JVM test cannot run ExoPlayer or Compose: `retry()` preparing again rather
than loading again, the player and pages calling these rules, the grid and posters passing `phoneOf`. Mutation-checked: m23 (24: the
pending marks, the wait, the guard, the keys, the player's fallback, the format notice, the phone copy's words, the decode thread, the saved
line, the gigabyte), m24 (12: the foreground sweep and every page's new words) and m25 (4: a first visit's parts, the sweep from Open with
and from the picker, Info's fresh look), all killed. One mutant, the wrappers not waiting for the
look, first hung its test (the tile blocked on the slow phone for good); the test now ends the slow look by itself after 5 s and the mutant
fails it.

**Second review round (29 Dec).** The once-a-minute limit of the sweep above is gone, and its three resume calls (the app root, Open with,
the picker) are replaced by the one hook in `GalleryApp` (no new library: `ProcessLifecycleOwner` would have needed one). New behaviour
tests: `BucketLibraryTest` (a first look that fails leaves the marks not known, and the tiles still asking the phone, until a later look
succeeds; a first look that throws something other than an I/O error leaves the session open, and the next read uses it), `CloudThumbsTest` (a row not
known yet has no "on this phone" or "not on this phone" label, and the "Not on this phone" chip lists nothing and says "Not checked yet"
while the marks are not known, but lists the rows once they are), `CloudPlayerTest` (every Media3 code sorted into a format error or not,
from the phone and from the bucket; the phone's failure kept through the fallback's bind and named by the notice; a page covered while its
phone file is asked is never bound to it) and `ForegroundSweepTest` (only an activity's start sweeps, every call runs, off the caller's
thread). The scan of `SavedCopiesScreenTest` for `1_000_000_000` is gone (the label tests cover it). Mutation-checked: m26 (20: a failed
look read as "not on the phone", the guard, the pending marks, the chip and its words, collecting every page rather than the latest, the
format codes either way, the fallback's flags, the sweep hook, a throttle put back), all killed. Then a stop with no reason of the
source's and no format code became "could not be played just now" with Try again, never damage (`CloudPlayerTest` through `VideoFlags`,
from the bucket and after a phone file fell back; `CloudViewerModelTest`); m27 (7: the damage words back, no Try again, its order before
"cannot play", its words, its tone, every such stop read as the format, Try again preparing nothing), all killed.

**Seen on emulator-5556** (debug build, the harness of 13.6 with its `down` probe; requests counted by clearing logcat before each step and
counting the harness bucket's `send: request N` lines, which it writes for every request, refused or not).

- Bucket down, app killed and started again: the banner "Could not reach the bucket. Showing what is saved on this phone (the list as of 28 Dec,
  23:41)." with Try again (one refused request, the list's refresh). The photo opened once before: shown, **0 requests**. The 10-second video
  played once before: played to 0:10, **0 requests**.
- The 4 June photo, which is on this phone and was never opened from the library (so nothing of it was saved), with the bucket down: shown
  whole, **0 requests**: it came from the phone's own file. Its tile carries the "on this phone" mark.
- Tiles never fetched, bucket down: the calm tile (dimmed glyph, crossed cloud, no spinner); each tried the bucket once (28 refused).
- Wi-Fi and mobile data off, bucket up: "Offline: showing what is saved on this phone (the list as of 28 Dec, 23:41)."; the visit, the saved
  photo and the saved video (playing) made **0 requests**. A photo not saved: its thumbnail under "This photo is not saved on this phone, and
  the phone is offline. Connect to the internet to open it." with Try again, 0 requests. The private video not saved: the same words for a video
  in the page's hierarchy (its screenshots are black: the page holds the secure window); its tile stayed blurred.
- The sheet from the library's menu: "2 items, 147 KB saved on this phone", the sentence, 1.1 / 2.1 / 5.4 / 10.7 GB with 2.1 checked (the engine's binary units then; they read 1, 2, 5 and 10 GB since); 5.4
  picked was still checked when the sheet opened again, then 2.1 again. The Back up page's row read "Saved copies / 2 items, 147 KB saved on
  this phone". Its Clear asked "Clear the saved copies?" with the words above; after it, `cache/cloud-media`, `cache/cloud-thumbs` and
  `no_backup/cloud-library` were gone and the row read "Nothing saved on this phone". The library menu's Clear, after a photo was opened
  again, removed `cache/cloud-media` and `cache/cloud-thumbs` (the open screen then read the list again, as it always has).
- Font 2.0 in Classic and in Dot: the sheet opens half way, drags up whole, the choices wrap two by two and Clear is shown and enabled.
- Stop using: its question named the saved list, thumbnails and copies before "Nothing else is deleted"; after it, no `cloud-media`,
  `cloud-thumbs`, `cloud-library` or `cloud-secrets.bin`.
- Not seen (code and JVM tests only): the part notices of a video (the harness's videos are one chunk), "Needs your OK for mobile data" (no
  metered network on the emulator), a tile made from the phone's own thumbnail at its moment of drawing (the on-phone tile had been fetched
  before), TalkBack speaking, dark theme, the labels in decimal GB. The review round of 29 Dec (the pending marks, the player's fallback, the
  phone copy's words, the foreground sweep) was not run on the emulator.

### 13.11 Parallel uploads

Until now a run uploaded **one file at a time**: one request in flight, and each small photo a chain of three requests (thumbnail `PUT`, object
`PUT`, `HEAD`), each on a connection of its own (the transport disconnects after every answer). A first backup of 50 to 100 GB took 8 to 24 hours, and Android 15 cuts a `dataSync` job after
6 hours a day. A run to a bucket now uploads **up to N files at once**. Nothing of the format changes: the objects, the ids, the container, the
index, the journal and the order of a commit are those of sections 4, 5 and 7. A drive still copies one file at a time (docs/BACKUP.md); the one change it shares is that a try a Stop or a
Vault import cut short is not made again (5).

**N.** 3 (`BucketBackupTarget.DEFAULT_UPLOADS`), never more than 4 (`UploadSlots.MAX`, whatever a target asks), and 1 runs the same code one
file at a time. It is given to the target when a run starts (`CloudSession.target`, through `Repository.backupTarget`), and a run keeps the N it started with. **No "Upload speed"
row is built** (Gentle 1, Balanced 3, Fast 4 were asked for only if small): such a choice belongs with "Only while charging" among the rules a
new setup keeps, and the line that keeps them is pinned word for word by `CloudSessionWiringTest`, which this change leaves as it was; and a new
row on the page could not be seen on a phone or an emulator in this round. Either is a small change once the owner wants the row.

**What runs at once, and what does not**

| At once, one thread per upload | One at a time, on the run's own thread |
|---|---|
| The look for a file already in the bucket (`alreadyHas`: `HEAD`, the ranged read of its block) | The plan, the preflight, the check of the index against the bucket, the listing of `o/` |
| With "Skip files already backed up", the file's hash and the look for an object with its bytes (13.14) | The read of the bucket's list for that (once a run), and a file that waits for its twin |
| The thumbnail, the encryption and the hashes, the parts, Complete or the single `PUT`, the `HEAD` (threads named `backup-upload`, made for the run and ended with it) | Every ledger write (a row, a file left alone for its size) |
| The journal entry and the segment every 200 files (both behind the index's own lock: one writer at a time) | The counts, the progress, the pacer between files, the words at the end |
| | The segment at the end of the run (after every upload has ended) |

The pacer (docs/EFFICIENCY.md) is asked after each file but the last, as before. While it sleeps the uploads in flight go on and no new one
starts. When it says to leave the phone alone for the battery (battery saver, a low battery, unplugged with "Only while charging"), **no file
starts after it and the uploads in flight finish**, as a started file always did one at a time: cut, a long video would start again from its
first byte on the next run, and the same pause could come back before it ever finished. When the phone is hot or short of memory, the uploads
in flight **end at once** (a hot or starved phone is not left with up to N long uploads running), as for a Stop or the Vault hold (5). The
pacer says which: the engine is told only the kind of the pause (`BackupControl.pausedFor`, a `PauseKind`: `LET_UPLOADS_FINISH` or
`END_UPLOADS`), which the app maps from the pacer's `deferredFor` (`PacerPause`, a table test); the log line still says the pacer's own
reason (13.15). Every backup run is unattended, so a pause always ends it. **Memory is judged for light work** (docs/EFFICIENCY.md): a pause for memory
is only the system's own signals (its low-memory flag, less than the critical line available, a trim of RUNNING_LOW or worse), and it ends at 1.5 times the
line twice in a row, whatever the swap is. A phone that sits at 90 to 99% swap all day (RAM Plus) is not paused for it, and a run is not deferred for
it: while swap is over 85% with less than three times the line available, **one upload at a time** runs (`BackupControl.uploadsAllowed`: the files in
flight finish, none starts above the limit). The limit goes down at once and goes up only where the pacer was asked, at the start and right after a
file's end for which it said to go on, so a rise starts a file only after a pause check, except a twin's give-back (13.14: a file that waited for the twin with its hash frees its slot with no file end and no check), and the approval at the start is the deferral check taken before the library was read, not a check at the moment of the first start; the usual count is back at the end of the next file
after the swap pressure ends. A memory that cannot be read keeps the narrowing. A real shortage (memory only) is not left until a file ends: the engine
asks the host about once a second while a file waits (`BackupControl.urgentPause`), and answers it as a false pacer check (no file starts; the uploads
in flight end, as `END_UPLOADS` says). It asks while a battery pause lets the uploads in flight finish, too: memory that then runs short ends them, and a repeated "let them finish" is no new pause. What it
measures is the process's CPU time while files are worked on, and the CPU the uploads use while it sleeps falls between two of its windows:
above one upload the budget is looser than it says (little at 10 Mbit/s up; on fast Wi-Fi the automatic 0.4 of a core can be passed). The
pacer is shared with the scans, so it is left as it is.

**Which file goes next.** Files leave the plan in its order (newest first). A file under **32 MiB** is *small*: every photo a phone camera
writes as JPEG or HEIC (a 200 MP JPEG is 20 to 30 MB) and clips of a few seconds, at most four parts, so it holds a slot for under half a
minute at 10 Mbit/s up. With N of 2 or more and a small file waiting, **big files hold at most N - 1 slots**: the last slot is the small files'
lane, so a long video (or three) never holds up the photos behind it. When no small file is left, big files take every slot. With N = 1
there is no lane: one file at a time, in the plan's order, as before.

**Memory.** An upload holds one part (section 7: **8 MiB for every file under about 75 GB**, `ceil(length / 9000)` above, up to 64 MiB),
the sealing stream's two 1 MiB chunk buffers and a 256 KiB read buffer: about **10.3 MiB per upload**. The parts in flight stay within
**N x 8 MiB**: a file whose part does not fit waits, except that a file always starts when nothing else runs and a small file always starts
when no other small file runs. So the worst case is **N x 10.3 MiB** (31 MiB at 3, 41 MiB at 4; one upload at a time held about 10.3 MiB),
and with a file over 75 GB, its part of up to 64 MiB beside one small file's 8 MiB and the spare buffers the files before it gave back, about
**93 MiB** at 3 (about 100 MiB at 4). Between files the target keeps the 8 MiB part buffers given back for the next ones; one is made only
when none is spare, so held and spare they never come to more than N (`ParallelUploadsTest` counts them). A larger part is dropped with its
file. Such a file's part is over the budget, so it starts only when no file runs at all: small files keep starting while it waits, those
behind it in the plan too, and the big files behind it wait for it. Files that size are rare on a phone. A thumbnail is tens of kilobytes (its bitmap about 400 KB
while it is made).

**Invariants** (each has a test that fails when it is broken: `ParallelUploadsTest` and `ParallelSharedStateTest` against the fake bucket,
`KeyedUploadsTest` with a scripted destination, `UploadSlotsTest` and `ThrottleGateTest` pure; 6 and 8 also lean on the existing
`BackupNoticesTest` and `BackupRunningTest`)

1. **The entry follows the object, per file.** One thread does a file's whole commit in the order of section 5 (thumbnail, object, `HEAD` of its
   length, entry) and its ledger row is written by the run's thread only after that thread is done. Concurrency only interleaves files.
2. **One writer at a time.** The journal is appended and rewritten under the index's lock (a record is written whole, then made durable); the
   segment upload holds the same lock, so an entry that arrives meanwhile waits and is never lost by the journal being put in place. The ledger is
   written by the run's thread alone. A segment may hold up to N - 1 entries more than 200 (the uploads that finished while it was asked for):
   at most 203, under the 256 a segment holds.
3. **A key and a counter never serve two uploads.** Each upload makes its own header and key (`SealingOutputStream.fresh`, a fresh 16-byte salt), its
   own sealing stream and its own part buffer; nothing of them is shared.
4. **A throttle slows every upload.** A `429` or a `503` that is to be tried again pushes one shared "not before" time (its `Retry-After`, else 1,
   2, 4 ... 64 s by that request's tries) and **every request waits for it** (in slices that look for Stop) before it is sent, the told one
   included; a request already on the wire finishes. The last such answer to a request that then gives up holds the others back too. An abort
   does not wait (as before), but its own `503` or `429` (in a preflight, or a halted run's discard) holds every other request for what it asked,
   at most 64 s (1 s when it asks nothing). "Three requests in a row that kept failing" now counts
   across the uploads: any answer resets it.
5. **Every end ends every upload.** Stop, a lost network, the system's time limit (`onTimeout`) and a cancelled worker reach each upload
   through the run's stop test (the worker's `isStopped`), as before; an interrupt of the run's thread halts the uploads the same way and is
   passed on once they have all ended. Whatever ends the run, and so an end the run decides itself too (the Vault hold, a pause for heat or
   memory, a run-ending answer to one upload, a ledger that is full; not a pause for the battery, above), **halts the client**: each request ends at its next 64 KiB slice of a body or its next wait (one
   that waits for an answer ends with the answer or the 60 s read timeout, as for a Stop), and each upload is discarded (its multipart upload
   aborted, which asks once and does not wait, or left for the next run's preflight). The first end decides the words: what the halt makes of
   the other uploads (a stop, a request cut short) does not replace it, and a fault that is no end of a run (a bug) is passed on whatever came
   first. `run` returns only after every upload thread has ended; the halt is then lifted, so the segment at the end is still written. An upload
   that finished meanwhile is counted and recorded. A try that the halt or a Stop cut short is not made again (no second read and thumbnail
   of the photo) and the file is not counted as failed. A file whose thread cannot be made (a phone out of memory) is not waited for: the run
   ends with that fault instead of hanging.
6. **Counts are exact.** Files done, copied, failed, found and left alone are counted on the run's thread only, and progress is reported from
   it alone; each upload keeps its bytes so far in a counter of its own, which the run's thread adds in when it reports (after each file, and once a
   second while uploads run and their bytes move). The notification stays counts only.
7. **A file that fails fails alone.** Its two tries and its failure kinds are those of one file at a time; the others go on. The words at the end
   are made from the same result.
8. **One run per destination.** The single-run rule is untouched, and nothing of a run outlives `run`, so the rule covers every upload.
9. **Segments.** A segment is still uploaded once the journal holds 200 entries and at the end of the run, and the journal is emptied only after
   the upload (section 5).

**What was checked.** JVM tests only: no phone, no emulator, no real bucket. The test rig uploads three at once, as the app does (the default of
`CloudRig.target` is `DEFAULT_UPLOADS`), so the cloud suite (901 tests) runs at the N that ships. Nine of its tests count what one
file at a time does, not an invariant, and are pinned to one upload, each with a comment that says why: six failed at least once in seven runs
of the suite at three, and three more count the same things.

- **Segments** (six tests, with a small `flushEvery`): one file at a time writes exactly that many entries per segment; entries that
  finish together go into the same one. At three, `ParallelUploadsTest` asserts what does not depend on it, for a phone that lost its state
  and for a wiped folder: the numbers run from 1 with no gap and none twice, and the entries are every file's.
- **Consent withdrawn at the second file:** a third file in flight may finish meanwhile. Run 40 times at three, it ended as not allowed every
  time, no request asked for consent after the withdrawal, and in 5 runs one that had asked just before it (the next file's thumbnail) reached
  the bucket after it, as a request already on the wire does. The aborts after the withdrawal are refused too, so up to N unfinished uploads
  wait in the state file for the next run's preflight. At three, `ParallelUploadsTest` asserts that the run ends as not allowed and that no
  request that asked after the withdrawal was let through.
- **A provider whose ETags tell nothing:** each file in flight makes its own five tries before the run ends, up to N files' worth instead of
  one (`ParallelUploadsTest` bounds it). It is still never every file of the library.
- **A bucket that fills at the second file's thumbnail:** the first file may still be in flight. At three, the run still ends as full.

With those pinned, the suite at three passed 11 runs in a row. Thirty-four mutations are each caught by a test: a shared part
buffer, no gate, no lane, no budget, a halt ignored or never lifted, the entry or the ledger row early, one disputed ETag, the journal unlocked,
progress from an upload's thread, no wait for the uploads, the first end overwritten, a bug swallowed, a late file not recorded, one salt, the
pacer after the last file, a bigger file tried, a throttle that holds nobody, a halted run still starting files, an interrupt swallowed, the
last slow-down holding nobody, a cut try made again, a file with no thread waited for, a battery pause that halts, a pause that still starts
files, a pause that hides a Stop, a hot phone's uploads let finish, a charger pause that ends them, a part buffer never given back, no memory
asked for a file, the target's budget unbounded, a lost state numbering from 1, and a wiped folder whose numbers are not restarted (in both of
the two places that restart them: either alone is covered by the other). One more, spare buffers kept with no cap, was not caught: the cap
could never bind, so it was removed.

**What is not claimed.** No speed-up was measured: the fake bucket answers on the same machine. The gain on a phone depends on the uplink, the
provider and the round-trip time, and only a run against a real bucket on the owner's connection can say it. A half-done file still restarts from
zero after a cut (section 11).

### 13.12 Share core

The phone's half of web sharing, without screens. The design is `docs/WEB_SHARING.md` (sections 3, 4 and 7 for this part); this section records what
was built and checked. The code is `backup/cloud/share/` and two files in `net/`; nothing in the app calls it yet (the sheet, the links page, the
share site setting, its gateway and consent are P5's).

**What was built**

- **Kind 5 and `s`** (sections 1 and 4): `CloudFormat.KIND_SHARE`, exponent 16; `chunkLog2` names every kind and throws for one it does not know (it
  gave 16 to any kind but 1 before). `s` is in `TOP_NAMES`: the prefix rule refuses it at setup and on load, with
  the same words as `o`, `t`, `x`, `k`. `s/` objects are not listed by the library and are not strays. `ShareSeal` seals and opens `s/<shareId>` with
  the link's `S` through `CloudSeal`; it refuses an `S` that is not 32 bytes and an object longer than the biggest manifest (8 MiB) before it opens it.
- **Header salts and keys** (`ShareHeaders`): one ranged read of bytes 0 to 23 of `o/<id>` and of `t/<id>` (when the entry has a thumbnail), six at
  a time, each answer checked by `CloudChunks.check` (made `internal` for this): a `206` with exactly the asked `Content-Range`, and for an original
  the total its entry implies. `K_o` and `K_t` are `CloudKeys.objectKey` of kinds 1 and 2, made inside the session's key lock, and the manifest
  that holds them is wiped once it is sealed. An original that is missing stops the share (`MISSING`, with the ids), one that is not ours too
  (`DAMAGED`); a thumbnail that is missing or not ours leaves the item without one (no `tk`, no `u.th`).
- **`SigV4.presign`** (`net/`): path style, `host` the only signed header, `UNSIGNED-PAYLOAD`, `X-Amz-Expires` 1 to 604,800 seconds (anything else
  is refused); the header signer and the query signer share one core, which wipes every intermediate key.
- **`ShareManifest`** (written by hand in one fixed key order, read with `StrictJson` and then with exact types), **`ShareLink`** (both forms,
  strict), **`net/ShareAddress`** (the viewer address: https, a DNS name, no path; the link's form; a presigned object address, checked by the
  Rust core since stage 1b), `ShareExpiry`,
  `ShareId`, `ShareTier`.
- **`ShareCreator`**: the whole run for tier 1 and tier 2, with one signing moment (to the second) for every address and for the manifest's
  times; tier 2 through `ShareRegistrar` (`register`, `cancel`, `cancelAll`; P5 implements it) and `fallBack` for a registration that fails. It
  keeps the library's rules: the session's repository check, the mobile data tap, a closed session, the library's failure words.
- **`ShareList`** (`no_backup/cloud-shares.json`): sealed with `HKDF(M, 32 zero bytes, "gcb1/shares")`, the destination's stamp in the
  authenticated data, written beside, made durable and renamed over, as the journal is. Per link: the whole link text, the service host (tier 2),
  the id, `S`, the tier, the times, the counts of photos and videos, the cancelled flag; never a file name.
- **The fake bucket checks presigned requests** on its own (its own encoder and signer): a changed address, a life outside 1 second to 7 days,
  a header and a query signature together, and a request past `X-Amz-Date` plus `X-Amz-Expires` on its `presignClockMs` are refused.
- **Share vectors** (`vectors/share/`, by `WebShareFixturesTest`): an original of 2,448 bytes (one chunk) and its thumbnail as the bucket
  holds them, both manifests (tier 1 on the host `fixture.invalid`, tier 2 without `u`), both link texts and `expected.json` (the plaintext hashes, the
  keys, the salts, the manifests' exact plaintext). They are made by the real creator from a fixed master key, salts, ids, `S` and clock, and the
  test fails with how to make them again when a file differs. The manifests are kept in `expected.json` as base64url, because a presigned address
  in plain text trips the repository's secret scanner.

**Known-answer vectors.** The AWS documentation's presigned GET (bucket `examplebucket`, `test.txt`, `20130524T000000Z`, 86,400 seconds, us-east-1)
is in the virtual-host form, so it is reproduced through `presignPath`, the lower-level function that signs a given path on a given host (`/test.txt`
on `examplebucket.s3.amazonaws.com`): it gives the documented signature. The path-style vector (host `s3.us-west-004.backblazeb2.com`, bucket
`my.bucket`, a key with a space and a share name, 7 days) was computed independently with Python's `hmac` and `hashlib`, which first reproduced the
AWS example; the Kotlin gives the same signature. Both use the documentation's example key pair, joined from parts at runtime (the secret
scanner refuses it whole).

**Rules worth knowing**

- A tier 1 address is always `https://` plus the bucket's host; the JVM tests swap it to `http` for the local fake (the signature does not cover
  the scheme).
- The salt is read from the 24 bytes alone, as the design says. It is not authenticated there: a wrong salt only makes keys that fail at the
  viewer's first tag.
- The manifest holds exactly the documented keys and its required fields are `sv`, `c`, `e`, `i` and, per item, `id`, `n`, `s`, `k`; tier 1 needs
  `u.o` on every item and `u.th` exactly when `tk`; tier 2 has no `u`; an id listed twice is refused. The phone writes the index's `m` as it is: the
  type allow-list is the viewer's.
- A stop (or a closed session) before the `PUT` writes nothing; after it, at worst a stray `s/` object that no shown link names; after a
  registration, a best-effort cancel. `S` is wiped when the creator ends, made or not; the link and the record keep their own copies.

**What the JVM tests check.** `ShareSealTest` (10: round trip at every size, the key worked out by hand, a fresh salt, every refusal: kind,
exponent, name, `S`, cut, reordered, changed, flag, length), `ShareManifestTest` (12: the fixed order, the exact key set, both tiers, strict JSON
and UTF-8, types, duplicates, the addresses of each tier, caps, `sv`), `ShareLinkTest` (6), `ShareAddressTest` (3), `ShareExpiryTest` (3),
`ShareHeadersTest` (3: the keys against HKDF by hand, no thumbnail, a stop), `ShareListTest` (6: read back, cancel and remove, ended, no `S` and no
name in the file, another place's list, an interrupted write), `ShareCreatorTest` (11: tier 1 end to end with the fake checking every presigned
request, ranged reads, a seek and the end; tier 2's registered keys; a missing thumbnail; a missing or damaged original; bad answers and a refused
key; six at a time; a stop at every step; a failed registration and the fallback; refusals before any request; the repository checks; the link
given back byte for byte), `SigV4PresignTest` (5), `FakeS3ServerPresignTest` (5), `WebShareFixturesTest` (2), and the reserved name in
`CloudSetupFlowTest`, `CloudSessionStartTest`, `BackupMessagesTest` and `CloudReaderChecksTest`. Mutation-checked: 30 mutants across the
package, kind 5, the reserved name, the presigner and the fake. Two survived at first (the creator's `S` not wiped after a link was made or a
stop; the header reads going on after a stop) and were killed by new assertions in `ShareCreatorTest` and a new test in `ShareHeadersTest`. All 30
killed.

**Not done here.** No screen, string, setting, gateway, consent or privacy text (P5). `ShareList` is not wired yet: P5 adds its file, its
`PrivacyReport` row and its delete on Stop using together. Nothing was tried on a real bucket: B2's presigned reads and limits are section 11 of
`WEB_SHARING.md`.

**Review round (29 Dec).** An independent review found no P1 (no key, `S` or id leaks; both vectors reproduced on its own). What changed:

- **Every check before any request** (`ShareCreator.checked`): the items, the time for the tier, a registrar for tier 2, the viewer's address in the
  form `ShareAddress.viewer` gives, a title of at most `ShareManifest.MAX_TITLE` (200) characters, and signing facts that presign an address of an
  object (a probe name, signed and checked as a link's would be). Before, a typed viewer address failed only after the `PUT` and the registration.
- **Progress**: `create(request, progress, stop)` and `fallBack(failed, request, progress, stop)` tell `progress(done, total)` once per item whose
  headers are read, from the reading threads (the same signature as P5's branch).
- **Header reads**: the wait for each item polls the stop every 200 ms, and `ShareHeaders.read` cancels its own client when it ends, so a stop or a
  failure lets go of a read in flight at once (a read that hung held the sheet for the transport's timeouts before). A failure that clears up by
  itself (`CloudErrors.isTransient`: a 503, a dropped connection) is read again, 250 and 500 ms later, three reads in all, each of the client's two
  tries; a refusal is asked once. A read that fails as the stop lands is the stop. A thumbnail shorter than a header, or of a length no thumbnail
  has, goes without its key; one whose `Content-Range` total is too long for a number is an answer that cannot be used (the share fails in those
  words, never with a crash). **Not closed**: a thumbnail cut inside its one chunk keeps a length a thumbnail can have (every length from 40 to
  65,576 bytes is one), so its `K_t` is still given; the viewer's tag check finds it, and the viewer should then show no thumbnail rather than fail.
- **The fallback** sends the cancel of the failed id on a thread of its own while the tier 1 link is made, checks the stop before any request, and
  waits at most `ShareCreator.CANCEL_WAIT_MS` (2 s, a stop ends it) once the link is made; the cancel's answer never changes the outcome. A failed
  registration keeps the items' header salts (never a key: a salt is in every object's header) and the destination's stamp; the fallback reads
  only the items they do not cover, and reads them all for another destination.
- **Tier 2 custom times start at 2 minutes** (`ShareExpiry.minMinutes`): a 1 minute end, counted from the second the link is made, falls before the
  service's "now + 60 s".
- **Wipes**: `ShareSeal.sealManifest` wipes the manifest's keys and its UTF-8 text once sealed, or once that failed; a manifest made part way
  wipes the keys it has; the list wipes the copies of `S` it encodes and decodes.
- **The list** (`ShareList`): a file that cannot be read is never written over. `liveCount` is null (not known, never 0, so Stop using cannot say no
  link works), `add` throws `ShareListUnreadable` (an IOException), and only `startOver()`, the owner's choice, removes it. No `.bad` copy is
  kept, so there is no other file to list. P5 keeps one instance a file, and gives it keys that stay whole while it is used (it asks for the master key at each read and write).
- **Nulls**: a field that is `null` is damage, never absent (`WEB_SHARING.md` section 3); the viewer's reader must agree.
- **The fake bucket** now signs a presigned path from the key, each part decoded and encoded again as S3 does, so a signer that spells a letter its
  own way in both places fails; a third vector (a folder with `+`, `~`, spaces and accents) was computed with Python's `hmac` and its own encoder.

New tests: the refusals before any request (viewer, title, prefix), progress, a stop while a read hangs (headers and creator, which also counts
the reads asked), the client let go, the retries and the refusal asked once, the stop as a read fails, short thumbnails, the fallback (bounded,
stop, salts reused or not), the tier 2 minimum, the manifest's wipe, the list's key worked out by hand and its exact fields, the unreadable list,
nulls, the path from the key and the new vector, a total that is no number. The timing bounds leave room for a loaded machine (5 s for a stop,
7 s for the fallback); the mutants they catch take 20 s. Counts now: `ShareSealTest` 11, `ShareManifestTest` 13, `ShareHeadersTest` 8, `ShareListTest` 7,
`ShareCreatorTest` 14, `SigV4PresignTest` 6, `FakeS3ServerPresignTest` 6; the rest as above. Mutation-checked: 26 mutants of these fixes, 25 killed.
The one left removes the creator's stop check after the header reads: the check before the `PUT` catches the same stop, so nothing differs but
the work done.

### 13.13 Share on the phone

P5 of `docs/WEB_SHARING.md` (sections 6 and 7): the share service client, the share site, the sheet, the links page and the privacy words. This
section records what was built, what the JVM tests check and what was not seen.

**What was built**

- **`net/SharePolicy` and `net/ShareGateway`**: the rules of `BucketGateway` for the share service. https only, port 443, no user name, a DNS
  name with a dot (no IP address, no `localhost`), **exactly** the host saved with the share site (it answers on the viewer's host), and only the
  four owner calls (`GET /api/owner/ping`, `PUT` and `DELETE /api/owner/shares/<32 hex>`, `DELETE /api/owner/shares`). Consent for that host and
  the owner token are read from the sealed site file **for every request**, so turning the service off, removing the token or changing the host
  stops the next one. The token goes only in `X-Gallery-Owner` and must have the service's shape (`[A-Za-z0-9_-]{43}`). Fixed headers (a user
  agent of its own, `Accept: application/json`, a type only with a body), no redirect followed (a 3xx is a failure), answers capped at 4 KiB,
  bodies at 256 KiB, the transport's timeouts and a 30 s deadline for the whole request (an answer that comes after it is refused: the JDK may
  send a GET again on a new connection). `backup/cloud/ShareStores` is the one place that builds a `ShareGateway` (`NetworkOnlyInNetTest`), a
  new one for each operation (`ShareStores.doors`, the app's `ShareDoors`), and it gives the gateway its user agent (`ShareStores.USER_AGENT`, the app's name plus `-share-links`). The core sees the gateway only as a
  `ShareDoor` (`ServiceRegistrar`), and a bucket's as a `BucketDoor` (`S3Client`): the doors are the interfaces the cloud package asks the host for.
- **`ServiceRegistrar`** (the `ShareRegistrar` of the core): exact statuses (ping 200 with exactly `{"ok":true,"v":2}`, register 201, cancel
  204), every other answer a plain `ServiceWhy` (not allowed, no token, unreachable, not a share service, token refused, id exists, invalid,
  service error, stopped, retry). **The registrar tries nothing again**: a lost answer to a `PUT` would come back as "exists". Only the exact
  `503 {"error":"retry"}` (the service's clock at or behind the last Cancel all) is "retry", and the sheet then makes the link again with a
  **new** id and `S`, at most twice, after 0.7 s and 1.4 s, before it offers tier 1. Logs say the call and the status only.
- **The share site** (`ShareSite`, `ShareSiteStore`, `no_backup/share-site.bin`): the viewer's origin, the optional owner token, the host the user
  allowed and the destination's id, in one file sealed by the bucket key's Keystore key with its own authenticated data. A site of another
  destination reads as none; Stop using deletes it with the list of links (`cloud-shares.json`), and both are rows of Settings > Privacy.
- **The sheet** (`ShareSheetModel`, `ShareWords`, `ShareSheet`): Share link in the Cloud library's selection bar and in the viewer's toolbar (a
  lost or blurred page has none). The choices of section 7 (tier 2 only with a token and consent for the site's own host), the exact end in the
  phone's time zone, the section 7 sentence on what the recipient gets, an optional title, private folders asked first with a count, more than
  500 items said plainly, progress of the header reads with Stop, then the link with Copy (marked sensitive on the clipboard, the compat extra
  before Android 13) and Share (`ACTION_SEND`). A failed registration **offers** a tier 1 link of at most 7 days that says it cannot be cancelled
  early and what its addresses show, with a new id and `S`; the failed one is wiped and cancelled once, best effort, on the creator's own
  thread, through a registrar that neither the run's end, a Stop nor closing the sheet stops. A registration that a Stop or closing the sheet cut
  off is cancelled through a registrar of its own, on the IO thread. The title holds at most `ShareManifest.MAX_TITLE` (200) characters, with a
  count, never half a character; Custom says its range (1 hour to 7 or 365 days). Try again leaves out the items the bucket no longer has or that
  failed their check. Progress after the run ended never puts the sheet back on Working. The sheet is a secure window.
- **Share links** (`ShareLinksModel`, `ShareLinksPage`, Back up photos > Share links, beside Saved copies): newest first, each with its kinds of
  items, state, when it was made and ends; Copy link (the stored text), Cancel link only for a live tier 2 link of the service allowed now at its
  own host (marked cancelled only after the 204), "Cannot be cancelled early, ends on ..." for tier 1, Remove from list (it says the link keeps
  working), Cancel all links with a question that says how many still work. A cancel says the link stops working for anyone who opens it from
  now on and that a page already open may keep working for a few minutes (the service's URLs live 10 minutes). Stop, and leaving the page,
  end a call that waits; a cancel the service took but the list could not save says so; every failure ends in words, never a busy page. A
  list that cannot be read says so and offers Start a new list, after a question (earlier links are no longer listed and keep working until
  they end). Stop using this bucket first says how many links still work (read off the main thread before its question opens; not known for a
  list that cannot be read), that it does not end them, and that afterwards only Cancel all links, once the share site is set up again, ends
  those of the service. The list opens with the bucket switch off (it needs only the destination's own usable key).
- **The share site page** (`ShareSiteModel`, `ShareSitePage`): the address and the token (Show and Hide, never in saved state, a secure window);
  a token saved for a host not allowed yet opens the consent sheet, which names the exact host and says what is sent, and Test connection comes
  after it (and asks first when the service is off). The switch turns the service off at once.
- **Privacy words**: the owner's sentence is kept word for word, with a clause next to it, as the key ID is: each share link puts one more
  encrypted file in the bucket and goes only where the user sends it, and only with a share service of the user's own, the link's id, its items'
  ids and its end go to that service, never a file name, a decryption key or a photo, each request with the owner token. One paragraph
  (`PrivacyReport.SHARE_PARAGRAPH`) says what a link gives and to whom, what the provider and the service
  learn (the service's read-only key, which reads every encrypted file under the folder and decrypts none, and whose ID a tier 2 link shows),
  that a photo or a video may hold the place it was taken, and that a tier 1 link cannot be cancelled early, on the Privacy page and in
  `PRIVACY.md`, the README, both policies and `DATA-SAFETY.md`. The statements say three reasons for the internet, one file for each link,
  `S` in the link and the phone's sealed list, a cancel from now on, and what Stop using leaves to Cancel all links. About's Network row (and
  the model download sheets) name the share service as a connection, and the row says "No web links". The bucket's consent sheet says the same
  switch lets the phone write a share link's file.

**Core changes (additive).** `ShareCreator.create` and `fallBack` take a `progress(done, total)` before `stop`, fed by `ShareHeaders.read`'s
count; `ShareTools` (the session's manifest writer and signing) is made by `Repository.reader` from the same secrets, so a link never reads
the key again. `feat/share-core` (13.12's review round) is merged in: its `ShareCreator` and `ShareHeaders` whole, `ShareList.liveCount` null
for a list that cannot be read, `add` refusing one, `startOver`, and the creator checking every argument first.

**What the JVM tests check.** `ShareGatewayTest` (11: every header exactly, consent and token per request, no socket without either, redirects not
followed, the answer cap and an endless answer, only the four calls, the policy's refusals, a stop, the deadline for a slow or dripping service),
`ServiceRegistrarTest` (6: the exact body and a 409 not retried, the exact retry answer,
every status, a dropped connection and a `PUT` not sent twice, logs with the call and the status only, tier 2 end to end with the creator and the
fallback's cancel), `ShareSiteTest` (5), `ShareSheetModelTest` (17), `ShareWordsTest` (7), `ShareMakerTest` (1), `ShareLinksTextTest` (12),
`ShareLinksModelTest` (10), `ShareSiteModelTest` (9, the phone's parts give the site and the service of the destination asked only), `ShareStoresTest` (5: the list with the switch off, Stop using's count, consent and token
read per request by the very lambdas the door is opened with, the user agent, the app's doors), `ShareLinksTest` (7: the package's links), the forget test in `CloudStoresForgetTest`, the one-place test in `NetworkOnlyInNetTest`, the
progress test in `ShareCreatorTest`, and the words in `PrivacyClaimsTest` (the clause on every line that makes the promise, the paragraph on
every statement, the files, the delete row, the stale wordings of 29 Dec), `PrivacyReportTest`, `CloudTextTest`, `PrivacyLinksTest` and
`ModelsTextTest`. The fake service (`FakeShareService`) is a `ServerSocket` on the loopback that checks every header of every request. Mutation-
checked: 15 mutants (consent skipped, the token's shape, another host, 409 read as an error, Cancel link with the service off, marked before the
204, Cancel all for another host, consent kept for another host or given to one the sheet did not name, a silent fallback, Stop using keeping
the files or dropping its count, the clause and the paragraph gone), and 7 in the review round (consent always yes, the list needing the
switch, the deadline never firing, a cancel the list could not save said as done, a retry answer never retried, Start a new list for a list
that reads, the quiet cancel left where a closed sheet skips it); all killed.

**Not seen.** No screen was run on an emulator or a phone in this round: the sheet in light and dark, the links page and the share site page at
font scale 1.3, TalkBack's order and the 48 dp targets are checked only by reading the source: the source tests are **wiring pins** (they say a
call is made where it must be, not that a screen looks or behaves right). Nothing was sent to a real
share service or bucket. What only a real AWS account, bucket and browser can confirm is section 11 of `WEB_SHARING.md`.

**Left open after the review round.** For the core: a Stop that lands after the service's 201 makes the creator cancel through the run's own
registrar, which the Stop has just stopped, so that cancel is never sent (harmless, `S` is wiped; the fix is to throw
`ShareRegistrationFailed(id, ServiceFailed(STOPPED))` there, which the sheet already cancels through a registrar of its own). `ShareList` locks
its instance, not its file: a make that finishes while the links page saves a change can lose one of the two (one lock per path would end it).
For the owner: tier 1 is signed with the phone's own clock, not the gateway's corrected one (the creator's doc says otherwise); `BucketGateway`
and `ModelGateway` still name the app in their user agents with a fixed word (the share gateway now uses `AppInfo.NAME`).

### 13.14 Duplicates by content hash

The design is `docs/DEDUP.md`; this is what was built, how it was checked, and what was not seen. A file whose exact bytes the bucket holds
already (the same photo copied to a new phone, or in two folders of one phone) has another id (section 3), so until now it was uploaded again. A
run to a bucket now **hashes each file before it is uploaded and, when the bucket's list names an object with those bytes, records the file as
held by that object and sends nothing of it**. Nothing of the format changes: no new object kind, no new field, the ids, the container and the
index rules are those of sections 3 to 5. A drive is not touched.

**The switch.** "Skip files already backed up" on the cloud destination page, under "Only while charging": **on by default** (`CloudConfig.skipDuplicates`, `true` when the saved settings have no such key), with one line, "Only identical files are
skipped: one whose exact bytes are in the bucket already is not sent again." While it is on and the app does not have the Photo locations
permission, a second line says "Without Photo locations, photos are compared with their place left out, so a photo whose copy in the bucket keeps its place is uploaded again."
(`CloudText.duplicatesSummary`). "Change" keeps it with the other rules a new setup keeps. Off, a run reads no list and hashes nothing: every
file goes as before.

**The list of what the bucket holds.** Read once a run, after the preflight and the check of section 5, only when the switch is on and there is
something to upload. It is the cloud library's own reader (13.1): `LibraryIndex` over the
saved segments in `no_backup/cloud-library`, which the screens share, so only segments it has not seen are fetched (a `ListObjectsV2` of `x/`
and the new ones), over a read-only session of its own (`CloudReader`, two tries a request, its own copy of the keys, wiped when it is closed),
closed once the list is read and again when the run ends. From the merged entries (`CloudEntry.merge`: the latest wins, so a hash written later
is kept) it keeps, packed and sorted, each object's hash, id and size (`ContentIds`, 72 bytes an object: about 7 MB for 100,000). **A list that
is not read whole now** (offline, on mobile data, a bucket that does not answer or refuses, a segment that cannot be fetched, a Stop) gives no
map, and the run uploads every file as before: it is read before the first upload starts, so the run waits for that read alone (two tries a
request, ended by a Stop), never for a list it cannot get, and never fails for it. An entry with no hash (rebuilt from an object's
own block, section 5) is never added, so it never matches.

**Where the hashing runs.** On the upload's own thread, in its slot (13.11), after the look for the file by its id (`alreadyHas`) and before
anything of it is made or sent (no thumbnail, no part, no `PUT`): a duplicate costs one read of the file and, when the run has no listing, a
`HEAD` of the object that holds its bytes, besides the look for its own id that every file has. SHA-256 is
streamed through a 1 MiB buffer of that slot's (made when it is first needed and kept for the run, so **at most N MiB more**: 3 MiB at three
uploads, the worst case of 13.11 becomes about N x 11.3 MiB). Stop, the system's time limit and the Vault hold are looked at before each 1 MiB
read: the file is closed and nothing of it is kept or recorded, and the run ends as for a stop during an upload. The pacer is asked after each
file, a duplicate included, as for any other file. A file that is uploaded is read twice (once for its hash, once for the upload); how long the
hash takes on a phone was not measured.

**When a hash is trusted.** Only for the file as the plan has it: the bytes read must be exactly the plan's size, and the library
(`SourceReader.stat`: MediaStore's size, `DATE_MODIFIED` and `GENERATION_MODIFIED`) must give the plan's size and time once the bytes are read,
**with the generation it gave before the read**, which moves on once MediaStore sees a write: a file touched after the plan was made, or written over in
place with the same size and time while it is read, is not trusted, and goes as before. **A hash is kept for the run only**, by the file's key (the keys of one run are its own), so a file that
waits for its twin is not read again, and it is used again only while the library still gives that size, time and generation. **The ledger keeps
no hash.** A first build kept one between runs (by key, size and time); the review found three ways it could answer for other bytes (a file
written over in place after an upload cut short, a file queued again after its object was lost, a key another file of the same name takes
over), and the rules that make a kept hash safe (none from an upload that did not finish, none for a file queued again) leave no case where one
would be read. So the table and the schema change were removed: a file pending again is read again. A file the library cannot say the size,
time and generation of, or that cannot be read, goes as before. **What is hashed is what the upload sends**: with the Photo locations permission
the file's own bytes, without it the copy with the location blanked (the owner's decision). An index `h256` is always the hash of what was sent,
so a match still means the bucket holds exactly what the upload would store: copies on this phone and in one run are skipped either way, and an
photo whose copy in the bucket keeps its place (stored while the permission was given, on any phone) is not matched by a run without it; a photo
with no place gives the same bytes either way and still matches (the switch's second line).

**A match.** The hash's objects (the smallest id first) are taken only if the size is the file's, the object is not one the check of section 5
found lost, and **it is seen whole now**: the length the `o/` listing gives when the run has one (a first use, the weekly check), else a `HEAD`
of the exact length, as an upload's own row waits for its `HEAD` (section 7). A `HEAD` that fails or is refused means no match and the file is
uploaded; a bucket that cannot be used at all ends the run as an upload's request would. The file's ledger row is then
`BackupRecord(key, size, modified, "o/<that id>")`: **the shape the restore already writes for a photo it found on the phone by its bytes**
(13.4), so no new ledger state. Every reader of the ledger takes it as backed up by that object: the next run's plan (`isThere`), the photo
marks and counts (`BackupStatus`), "already on this phone" (`LocalMatch` by the row's object), the copies on this phone of a photo. No index
entry is written for it (the bucket's list names the first copy only, so the library shows that copy's name, folder and dates). **A file whose
own object the check found lost is uploaded under its own id** even when another object holds its bytes, which puts the loss right. **An
object this run started to write is never taken on the list's word**: the list was read before the run, and a file written over in place keeps
its id, so its object may now hold other bytes than the list says (a twin of the old bytes was recorded as held by it, for good, until this
was fixed after the second review); only this run's own uploads, by the hash of what they sent, answer for it.

**A moved file** (another folder, the same bytes) has a new key and so a new id: it is skipped as a duplicate of its old object, nothing is
uploaded, and its new row names that object. The old row stays in the ledger (only Free up space forgets rows), which misleads no reader: the
plan, the marks and the copies on this phone go by the files the library has. The bucket's entry keeps the old folder, so the cloud library shows
the file there and **a restore puts it back in its old folder**. A move into a blurred folder leaves that entry unblurred (on main the old entry
stays unblurred too, beside a new blurred one).

**Two identical files in one run.** The first to be hashed claims the hash and is uploaded. A second one, hashed while the first is in flight,
**gives its slot back** and waits on the run's thread, so twins never hold the slots; when the first ends, whatever became of it, its waiters
go back into the plan in their place and are asked again (their hash is kept: no second read). If it was uploaded they find it: this run's
uploads are looked up by **the SHA-256 of the bytes that were sent** (taken by the commit, never the hash read before), so a file edited between
its hash and its upload never vouches for a twin. If it failed, the next one claims the hash and goes itself.

**When the object goes.** A duplicate row counts as backed up only while its object does: the check of section 5 that finds an object missing
or the wrong length marks it lost, and every row that names it (the file's own and every duplicate's) is queued again by the next run's plan
(`isThere` refuses a row whose object is lost). A queued duplicate does not take the lost object again: it finds another whole copy, or is
uploaded under its own id. The photo marks show such files as not backed up as soon as the check has run.

**Free up space.** It deletes only for a drive: for a bucket it refuses (`FreeUpRefusal.CLOUD_DESTINATION`) before it reads a ledger row, and it
reads only rows of a drive (`saf:`). So **no file is ever deleted on the strength of a duplicate row**, and a test fails if a bucket is ever
let through. A cloud Free up space, if one is built, must verify each row's object (a `HEAD` of the exact length) whatever made the row; that is
the owner's decision.

**The words.** The closing words gain one sentence: "1 file was already in the bucket and was skipped (3.0 KB)." or "N files were already in
the bucket and were skipped (X GB).", after the rest (a clean ending whose words would otherwise say nothing says "Backed up" with it). The
count and the bytes are kept with the ending (`BackupOutcome`: `dups`, `dupBytes`; an ending from before reads 0), so the card says it after a
restart. A duplicate counts as a file done in the progress, and not as one still to do. The worker's log line adds the count, never a name.

**Privacy.** Nothing new is sent and nothing new is stored in the bucket or on the phone: the list is the one the library already reads, and a
`HEAD` asks the user's own bucket. When the run has no listing, that `HEAD` of the matched object, with nothing uploaded after it, lets the
provider tell that a new file of this phone is a copy of that object (PRIVACY.md says so).

**What the JVM tests check** (`DuplicatesTest`, the real engine, target, client and library index against the signature-checking fake bucket, at
three uploads unless said; `LibraryContentsTest`, `ContentIdsTest`, `DuplicateOnThisPhoneTest`; one test each in `BackupStatusTest`,
`FreeUpRulesTest`, `CloudSessionWiringTest`, `CloudTextTest`, `CloudConfigTest`, `BackupOutcomeTest`, and the words in `BackupMessagesTest`):

- a duplicate across runs: no object, no thumbnail, one `HEAD` of the object it names, one read for its hash, no index entry, the words, and a
  next run that reads nothing; a new phone with the same files uploads none, and one listing answers for all of them (no `HEAD`);
- three identical files at three uploads: the first one's `PUT` is held until another file is in, which only happens if the two that wait gave
  their slots back; one object and one thumbnail for the three; a twin whose first copy fails is uploaded itself;
- an object the weekly check finds lost: its duplicate is queued again, read again for its hash and uploaded under its own id; still queued
  in a later run that has no listing, with no `HEAD` of the lost object; one written over in place before the loss is not taken for a copy of
  its old bytes that another phone keeps; a file whose own object is lost is uploaded under its own id though another copy is there;
- a missing or cut object found by its `HEAD` at the match: the file is uploaded;
- a file touched after the plan was made; a file written over while it is hashed (in place with the same size and time, and a minute newer), while it waits for its twin (in place,
  and bigger and newer), between its hash and its upload (the uploading twin, in place: its twin is uploaded under its own id), after a failed
  upload, and after it was recorded as a duplicate: never taken for the old bytes, hashed again;
- a key another file takes over (the same folder, name, size and time, after the first file's upload failed and another phone stored its
  bytes): the new file is read for itself;
- without Photo locations: two copies on the phone make one object holding the blanked copy, a third is skipped the next run, and an original
  stored by a phone with the permission is not matched; the switch's line with and without the permission, word for word;
- a lost ledger: read and hashed again, the same duplicates found, no new object and no new `PUT`;
- a Stop while a file is hashed: one open, one close, one read of 1 MiB, nothing recorded, nothing sent;
- a list that cannot be read now (offline, and a new segment that fails), with an older list saved: every file uploaded as before, none
  hashed;
- an entry without a hash never matches; the switch off reads no list and hashes nothing; a file whose size and time the library cannot say
  is uploaded as before; the switch's line with and without the permission;
- the library's map equals what `CloudIndex` reads (replaced segments, rebuilt entries, a later hash, older copies), a second read fetches
  only new segments, and each read closes its session;
- two rows naming one object both become "not backed up" when it is lost; a duplicate on a restored phone is "already on this phone" from the
  ledger alone; Free up space refuses a bucket.

**Mutations.** Each made once on a copy and put back. First build: eighteen; fifteen were caught at once and three (a lost row believed and a
lost object taken, in the runs after the check, and a saved list used when the new one cannot be read) once their tests were added. After the
review, eighteen on the build as it is: no generation compare after the read, no size and time compare after it, a hash of this run trusted
without its generation, a twin's waiters recorded as its duplicates once it is copied (the review's F2), no Photo locations line, no lost-own-id
check, no lost-object check, no "whole" check, no `HEAD` without a listing, no Stop in the hash loop, no claim, waiters never put back, no in-run
map, a duplicate row naming its own id, a lost row believed, the switch ignored, a list not read now used, Free up space letting a bucket
through. All eighteen are caught; the size and time compare only once the test of a file touched after the plan was added. Two more stand for
what was removed or never built: a hash kept across runs and trusted on size and time (the first build's rule), run against each of the four
tests of a file read again (after a loss, after a failed upload and a rewrite, a key another file takes over, the weekly loss), fails each one
alone; and this run's uploads looked up by the hash asked about rather than the one sent (the review's other F2 refactor) fails the test of the
uploading twin written over. After the second review, on the merged build, twenty-eight runs in one sweep, all caught: the twenty above (the cross-run
cache once against each of its four tests) and five for guards that had no test before: an id this run writes taken on the list's word (the reviewer's probe, kept as a test), a listing's length
taken as presence, a failed `HEAD` of the holder taken as a match, the Vault hold ignored during a hash, and this run's map filled before the
commit's length check. The guard that puts a waiter back when its twin ended first is still not mutated (no test can set the order). Checks that could
never change an outcome were removed: the hasher's originals check and the engine's (the same bytes are hashed either way now), a lost object
among this run's uploads (whole by their commit's `HEAD`), and a plan check before the read (the one after it decides).

**The cloud suite with the switch on.** `CloudRig.target` reads the list by default, as a phone does, so every cloud test runs with "Skip files
already backed up" on at three uploads: 938 tests (`backup.cloud` and `ui.cloudlib`), all green; when it was first turned on, the only
failures were counts. Four count
the run's own requests and keep the switch off, each with a comment: the phone-clock test (the list's session has a first request of its own,
corrected the same way), the weekly-check test (one more `ListObjectsV2` of `x/`), the repository test (the list's session reads `repo.json`
and `k` once more) and the consent-withdrawn test (the list's session asks the rig's consent, not the test's). So a run with the switch on costs,
besides the list's new segments, one `repo.json`, one `k` and one listing of `x/` more than before.

**Left as they are (review, low priority).** A new file is read twice even when no entry of its size exists (hashing only a file whose exact
size is in the map, or that two pending files share, would save that read). A twin whose look comes just before the first one's commit fills
this run's map, and claims after the first one let go, uploads a second copy (no loss). A waiter left when the run's loop ends would end the run
as Complete; it cannot happen today. The list is decrypted and parsed twice (once to merge, once for the map), without the run's Stop, and stays
referenced by the target for the run. One object backs many files: a delete in the provider's console takes away every file recorded as held by
it, on every phone, until its weekly check (DEDUP.md section 4). A duplicate row is not checked against its object's content again: if the
first phone writes that object again with other bytes, another phone's row still names it (DEDUP.md section 4, for the owner). The run keeps the
hash of every file it read, though only a file that waits for its twin needs it (about 17 MB at 100,000 files). The guard that puts a waiter back
when its twin ended first has no test: the order of the two endings cannot be set from a test without a hook into the run's thread.

**What was not seen.** No phone, no emulator, no real bucket: the switch row and its second line were not seen on a screen, and no run against
real files was made. The ledger is as on main (schema 2), so no upgrade is needed. The tests prove the generation rule with a fake that moves
the generation at every write; that MediaStore's `GENERATION_MODIFIED` moves when a file is written over in place keeping its size and time is a
device check (write such a file, read the column before and after). A write MediaStore has not seen yet when the hash is checked is the same
window main has, which uploads then and records the same size and time.
**No saving is claimed**: how many of the owner's files match (DEDUP.md section 7), how long hashing takes on a phone and how long a new phone's
first read of a big list takes are known only after a real run.

### 13.15 The log file, and what a backup run writes to it

A night-long backup of 76 GB wrapped logcat, a restart empties it, and nobody could read it without wireless adb. Every line the app logs now also
goes to a file on the phone, and a backup run says why it started, how fast it went and why it stopped.

**What was built**

- **`log/LogFileWriter`** (pure Java, no Android) and **`log/LogFile`** (its wiring). `Log.v/d/i/w/e` also append one line,
  `MM-dd HH:mm:ss.SSS L/Tag(pid): message`, the same text logcat gets (`v` and `d` only in a debuggable build; a throwable as `Log.describe` in a
  release build, as a one-line trace in a debuggable one). **A release build never writes an error's message; a debug build can** (owner decision
  29 Dec: the build on the S24 is a release build, and PRIVACY.md and the app's own words say which is which). The messages of the app itself carry
  counts, ids (the opaque numbers of the phone's own photo list) and reasons, never file or place names; every description of the log says so. Only `Log` may append (`LogHygieneTest`). The cloud code logs through
  `CoreLog`, which the app gives as `log/AppLog` (each line handed to `Log` as it is); a class made without one writes nothing, so `LogHygieneTest`
  checks that the app and the debug harnesses give `AppLog` to every one they make, and scans its `log.d/i/w` calls with the rest. Two files, `gallery-log-0.txt` (current) and
  `gallery-log-1.txt`, of 1 MiB at most: when the next line would pass the limit the current file becomes the previous one and the old previous one
  goes, so the last 1 to 2 MiB are kept, oldest first in `-1` then `-0`. A line is cut at 4,000 characters and a message's line breaks become ` | `.
- **Where:** `getExternalFilesDir("logs")` (`/sdcard/Android/data/<package>/files/logs`, so `adb pull` works with no permission, and a computer reads it
  over USB), else `files/logs`. Android's backup rules already exclude both; uninstalling or Clear storage removes them. `OwnFiles` now refuses the
  app's own folder on shared storage for the open-with screen like its private ones.
- **Never hurts the app.** One daemon thread of its own, at the lowest priority, behind an `ArrayBlockingQueue` of 4,096 lines that is only ever
  `offer`ed to: when it is full the line is dropped and counted, and `N lines dropped` is written once the queue has drained. `append` never
  blocks, throws or touches the disk (the folder is made on the writer thread; it is a lock on the queue, held for nanoseconds, so "never blocks" means never
  waits for the disk or for room). A failure on the writer thread (no folder, a disk that is full, a rename that fails, any `Throwable` such as an out of
  memory error while a line is made) turns the file off for the rest of the process and tells logcat once, and releases every caller that was waiting.
  Flushed every 2 s of writing or quiet, when an activity is paused, and, with a wait of at most 0.5 s in all (one deadline for room in the queue and
  the answer; skipped on the writer's own thread), when an uncaught exception is about to end the process (`CrashHook` writes the line, flushes, and
  always calls the handler that was there before). With nothing waiting to be flushed the thread sleeps until the next line, with no timer. A command
  whose caller gave up waiting is skipped, not run later. A file or folder removed from outside (`adb shell rm` after a pull) is made again at the next
  flush or roll, and a file that a killed process left without its last line break gets one before the next line.
- **The switch and two buttons** (Settings > Privacy > Log file, **Advanced**, so the Simple count of 27 is unchanged; they are found by search in
  either mode): `keepLogFile` (on by default; an `AppSettings` field, saved in the settings file, read by the writer thread at the first line and
  followed from `MainActivity` by a `SideEffect`, a volatile write) and Share log and Clear log. Off writes nothing more, makes no folder (Clear and Share
  make none either; Android itself makes the empty `Android/data/<package>/files` when the app asks for it) and deletes nothing. **Share log** copies the
  two files (oldest first) to `cache/share/log-<time>/gallery-log.txt`, the one folder the file provider already exposes (no change to
  `file_paths.xml`), and opens the system share sheet; the next share removes copies over a day old, and the Vault's clean-up (by photo id) leaves
  the folder alone. **Clear log** deletes both files in both places the log may be (`Android/data/.../files/logs` and `files/logs`; the lines queued
  before it are written first and go with them) and every `cache/share/log-*` copy. Nothing removes a copy when the share sheet closes (the app that
  was given it may read it later), so a copy stays until Clear log or until the next share made a day or more after it. Privacy > On this phone only
  has a Log file row with its size.
- **The lines of a backup run** (`BackupRunLog`, `BackupWhy`, all counts, ids, seconds and words; tag `PhotoBackup`, and `S3Client` for the two `exec:` lines):

  | Line | When |
  |---|---|
  | `run: start files=1204 mb=76543 uploads=3 network=wifi charging=yes auto=no` | the plan is made (`network` is wifi, mobile or none) |
  | `heartbeat: done=120/1204 mb=4120/76543 avg=11.8MB/s inflight=3 small=95 big=22` | at most once a minute while it goes, also while every upload stalls (`avg` is that minute's speed) |
  | `file: id=5821 size=big mb=412 seconds=61 outcome=copied` | a file that is big (32 MiB or more), took 30 s or more, or did not copy (`failed`, `too_big`, `stopped`, `error`). Only a bucket run writes these: a drive run copies one file at a time and is covered by its heartbeat |
  | `pause: why=battery detail=not_charging` | the pacer ends the run at a file boundary; `why` is `battery`, `heat`, `memory`, `stop` or `vault_hold`; a stop WorkManager asked for says `why=other systemStop=timeout` (or the word its reason maps to), as the closing line will |
  | `pause: why=memory detail=low_memory availMb=900 thresholdMb=500 lineMb=1000 swapUsedPct=93 systemLow=no trimLevel=0` | the same, for memory, with the numbers of the last reading (`MemoryPolicy.describe`) and the last trim level Android sent (a pause can come from a trim alone) |
  | `uploads: limit=1 of 3 availMb=1482 thresholdMb=390 lineMb=780 swapUsedPct=94 systemLow=no trimLevel=0` | the uploads at once the phone allows changed (`limit=3 of 3` when it is back), with the memory numbers of the last reading (`memory=unreadable` instead when the last read failed, here and in a pause line); a line a minute at most, and the last state is still said, at the run's end too (`BackupRunLog.uploadsLimit`, `closing`) |
  | `deferred: nothing was started, why=heat detail=thermal` | the budget defers the run before it reads anything (`BackupPass.deferred`; Free up space asks it too, and writes the line under its own tag `FreeUpCheck`) |
  | `exec: PUT will be tried again, status=503, retry 2 of 5, waiting 2 s` | a request is asked again; a dropped connection says `error=Unreachable cause=SocketTimeoutException` instead of the status (the first word is a fixed one, not a class name: a release build renames the app's classes) |
  | `exec: PUT failed for good, status=403, tries=1` | a request gives up |
  | `doWork: ended Stopped, copied 10, ..., remaining 13, why=battery, elapsed=7980s mb=76000 avg=9.5MB/s` | the closing line: the old counts, then `why` (`none` when complete, else `battery`, `heat`, `memory`, `stop`, `vault_hold`, `network_lost` or `other`, with `systemStop=timeout` and so on when WorkManager stopped it) and the whole run's time, bytes and speed |

  **A line for every file is not written.** Tens of thousands of photos would wrap the log's 2 MB in a night and push out the start and the pauses;
  the heartbeat counts the small fast ones (`small=`, `big=`) and a file gets its own line only when it is big, slow or not copied.
  Never a name, a path, a key, the bucket, the host or the text of an answer or an exception.

**Not built.** Pushing the log to the owner's Mac over the local network: it would be a new `net/` destination with its own consent (and a listener
on the Mac), so it is a decision for the owner, not part of this.

**What the JVM tests check.** `LogFileWriterTest` (15: the line format, a runaway message, rolling at the limit with both files and the order of
their lines, the drop counter with a stalled writer and an `append` that does not wait, an unwritable folder and no folder at all turning the file
off once, a notice that throws, the switch off writing and removing nothing, 8 threads of 1,000 lines with none torn and each thread's in order,
Clear, export order and an export that cannot be written, stop, a flush on the writer's own thread), `LogTest` (12: the same text as logcat, `v`/`d`
only when debuggable, a throwable as class and place in release and the trace in one line in debug, the crash hook's order and a hook whose log
fails), `LogHygieneTest` (8: only `Log` appends, and the cloud-secret scan now reads `BackupRunLog`, `BackupWhy`, `BackupPass` and the retries of
`S3Client`), `LogFileSettingTest` (5), `LogShareTest` (4), `BackupWhyTest` (5), `BackupRunLogTest` (9: the heartbeat's minute and its speed, which
files get a line, the pause lines, the closing numbers, only words and numbers), `BackupNotesTest` (10: the engine's plan, a drive's heartbeat and
pauses, every file end of a bucket run with its seconds, a heartbeat while uploads stall, the worker's wiring), two in `S3ClientTest` (retries
logged by status or class and never the key, the bucket or the address), one each in `MemoryPolicyTest`, `PrivacyReportTest` and `OwnFilesTest`.
Mutation-checked: 8 mutants of the writer (no rolling, a roll that drops the file, drops not counted, a blocking append, no drop line, the switch
ignored, a failure that does not turn it off, Clear leaving the previous file) and 8 of the lines (a heartbeat on every call, a line for every
file, memory numbers for every pause, no heartbeat in the poll loop, a failed file not noted, no retry line, no pause note on a drive, the message of
a throwable in release); all killed.

**Not seen.** No emulator or phone was used: the row and its two buttons on the Privacy page, the share sheet with the log, `adb pull` of the real
folder, and a night's run are untested by sight; nothing about how long a real 76 GB run writes is measured.

### 13.16 The browser reader core

A second reader of this format, in the browser (`web/viewer/`, plain ES modules, no dependency, no build step; its README has the module map).
It is the core only: the recovery code, `repo.json` and `k`, the listing and merge of `x/`, thumbnails and ranged reads of originals, Signature V4
over WebCrypto. It reads and never writes, and keeps every secret in memory only (WebCrypto keys that cannot be read back; the raw bytes are
zeroed once imported). Its pages, share mode and service worker come later (`docs/WEB_SHARING.md`).

- **It reads exactly what the phone reads.** The rules of sections 1 to 5 are ported from `CloudFormat`, `CloudEntry`, `StrictJson`, `CloudRepo`,
  `CloudCode`, `IndexMerge` and `LibraryIndex`: the headers a kind may have (the chunk size from the kind, never the object), canonical lengths,
  the counter and last flag of every chunk, the metadata block's zero padding, strict UTF-8 and strict JSON (a key twice, nesting past 16, a
  whole number kept apart from `3.0`), types never coerced, the merge by id and the rows of one file with its older copies, the counts, the
  listing caps (10,000 segments, 1,000 a page, 20,000 objects, a token given before or over 1 KiB), and a ranged read that must be a `206` with
  exactly the `Content-Range` of section 12. A segment whose body is not its listed size is unreadable, as a saved copy is on the phone.
- **Known answers come from the app's own code.** `WebFixturesTest` seals a small repository with a fixed key, code and salts (an original of
  three chunks, its thumbnail, two segments with damaged, newer and rebuilt lines, a gap) into `vectors/repo`, with the merged rows and
  range hashes the Kotlin code reads back, and fails when the committed files differ from what the code makes now; the node tests decrypt them.
  An in-process bucket checks the Signature V4 of every request on its own.
- **Where a browser differs.** A reader in a page cannot read a response's `Date` (it is not a header CORS exposes by default), so it does not
  correct a skewed clock; it tries each request once; and `fetch` strips tabs around header values, so a `Content-Range` with a tab at an end
  is accepted there though section 12 refuses it. `-0` reads as 0, as Android's parser reads it (the JVM's reads a fraction): section 5 does
  not say which.
