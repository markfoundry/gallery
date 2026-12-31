# vectors/userdata

Kind 6, a batch of user data (docs/USER_DATA_SYNC.md section 2 of the gallery app; spec/FORMAT.md section 4 for the container): `bucket/u/<name>`,
`<name>` 32 lower-case hex characters. The container of a segment: header `GCB`, version 1, kind 6, exponent 16, two zero bytes, the salt;
chunks of 64 KiB; the object's key and authenticated data made with the 16 bytes of the name followed by 16 zero bytes.

The three batches are sealed with the master key of `../repo` (its `expected.json` has the code that opens `../repo/bucket/k`), so
`../repo/bucket` and `bucket` here, laid over each other, are one repository. A reader of version 1 or of format 2 lists `o/`, `t/` and `x/`
only and must give the answers of `../repo/expected.json` with these present.

`expected.json`: for each batch its `name`, `salt` (hex), plaintext `size` and `sha256`, and `objectLength`. The plaintext is filler and means
nothing: the record format is not built. Made by `UserDataFixturesTest` (kotlin/core); all keys here are test-only.
