# Smart search: find photos by what is in them

Written 25 Dec 2026 (branch `feat/smartsearch`). Owner request: typing "juice", "christmas", "bike" or "car" in
Search should find those photos, like Samsung Gallery and Apple Photos. Smart search does it on the phone with
OpenAI's CLIP ViT-B/32 (int8 ONNX), run by the ONNX Runtime 1.22.0 the app already ships. It is off until the user
turns it on, and the model files are not in the APK: the app downloads them after the user says yes (docs/models.md, section 10), or the user installs them from a folder.

**Status:** the real model files ran on the emulator (section 9). On the phone it has run on nothing yet.
Section 11 lists what only the phone can confirm.

## 1. The model files (not in the repository, not in the APK)

| File | Bytes | SHA-256 |
|---|---|---|
| vision_model_quantized.onnx | 89,117,001 | 583fd1110a514667812fee7d684952aaf82a99b959760c8d7dca7e0ab9839299 |
| text_model_quantized.onnx | 64,504,507 | 73baab855d406190da9faa498cfedf65f15cf309f4cc7385b7b032e6d08e5c3a |
| vocab.json | 862,328 | 5047b556ce86ccaf6aa22b3ffccfc52d391ea4accdab9c2f2407da5b742d4363 |
| merges.txt | 524,619 | 9fd691f7c8039210e0fced15865466c65820d09b63988b0174bfe25de299051a |
| preprocessor_config.json | 520 | 6f638fb9401a6d6296feff533ee7efe657b787c49f954f82f5906b36ef2a1b1f |

- **Source:** Xenova's ONNX export of `openai/clip-vit-base-patch32` on Hugging Face (the `onnx/*_quantized.onnx`
  files and the tokenizer files). The owner approved the download. A copy for development lives in
  `~/markLab/gallery/tmp/models/`. Never commit it.
- **Pinned in code:** `ml/smart/SmartModelFiles.kt`. The app refuses any file with another size or SHA-256.
  `SmartInstallTest` checks the pins against the real files when `SMART_SEARCH_MODELS` points at that folder.
- **Download (owner decision 25 Dec):** Settings > Smart search > Model files > "Download (about 150 MB)" opens a sheet that names the five files, their exact sizes, the host (huggingface.co) and what is sent; Download starts it. The same files, folder and pins are used, so a download and an install are interchangeable. How it works, and every rule of the connection: [models.md](models.md), section 10.
- **Install by hand:** Settings > Smart search > Model files > "Choose folder" (the system folder picker) or "Choose files".
  Each file is copied to a `.part` file in `no_backup/smartsearch/models/`, hashed as it streams, capped at its
  pinned size, flushed to disk and only then renamed. A wrong or partial file is deleted. Cancel deletes the part
  files. The picker needs no permission: it grants access to the chosen folder only.
- **Licence:** MIT, from OpenAI's CLIP repository, shown in About > Open source licences under "Models"
  (`res/raw/licence_mit_clip.txt`). **Unverified:** the text there is the standard MIT licence with the line
  "Copyright (c) 2021 OpenAI", written without fetching the upstream file (builders may not download). Compare it
  with `LICENSE` in github.com/openai/CLIP before any release. The Xenova export adds no licence of its own.

## 2. What the graphs say (read from the files with a small protobuf reader during the build)

- Vision: input `pixel_values`, float32 `[batch, 3, 224, 224]`; output `image_embeds` `[batch, 512]`. Opset 11.
- Text: input `input_ids`, int64 `[batch, sequence]` and nothing else (no attention mask); output `text_embeds`
  `[batch, 512]`. Opset 14. The end token is found with ArgMax over the ids (`select_last_index = 0`), so padding
  with the end token (49407, as Hugging Face pads CLIP) is safe.
- Both outputs come straight from the projection: **not normalised** (norms about 11 on the emulator). The app
  normalises every vector.
- Both models quantise activations with `DynamicQuantizeLinear`: one scale per tensor over the **whole batch**. An
  image's vector depends on what shares its run: batch of 8 against one at a time gave cosine 0.988 to 0.990. The
  scan therefore runs one image per model run (`SmartTuning.MODEL_BATCH = 1`), so a photo's vector never depends
  on its neighbours. Batching 8 was only 20% faster.

## 3. Text and pixels

- **Tokenizer** (`ClipTokenizer.kt`): CLIP's BPE in Kotlin. NFC, control characters dropped, whitespace runs folded
  (by hand: Android's ICU regex rejects the `(?U)` flag, which the emulator found), lower case, CLIP's split regex,
  GPT-2 byte-to-character table, 48,894 merges, at most 75 tokens between start 49406 and end 49407, padded to 77
  with 49407. `ClipTokenizerTest` marks each reference case: "a photo of a cat" is **verified** against the ids
  Hugging Face publishes; the others were worked out by hand from vocab.json (**assumed**). Skipped on purpose:
  `ftfy` repair and HTML unescaping (typed queries do not need them).
- **Pixels** (`ClipPreprocess.kt`): a MediaStore thumbnail (videos give their poster frame), never the full file.
  The thumbnail is requested as a square big enough that the short side is at least 224 after MediaStore's own
  scaling, capped at 1024. Then PIL's bicubic (a = -0.5) to short side 224, centre crop 224, CLIP's mean and std,
  NCHW. Hand-checked values in `ClipPreprocessTest`. 9 ms an image on the emulator.

## 4. The index

One file, `no_backup/smartsearch/index.bin` (never backed up, listed on the Privacy page):

- 64-byte header: `SMSI`, schema 1, dimension 512, record size, preprocessing version, and the vision model's
  SHA-256. Another model or preprocessing version starts a new index. A **newer schema is never overwritten**: the
  page says so and offers only "Delete the index".
- 564-byte records: id, size, version, file print (8 bytes each), flags, unreadable and missing marks (minutes,
  4 bytes each), scale, 512 int8 values, CRC32. Each vector is quantised with its own scale, so a stored vector
  comes back at length 1.
- Append only, last record per photo wins, forgetting writes a tombstone. A torn tail is ignored and a record with
  a bad CRC is skipped. Compaction (when dead records are 2,000 or more and a quarter of the file) writes a temp file,
  flushes it and renames it over.
- Search reads the file memory-mapped, splits it across 4 threads and keeps the best 300.
- **Size: 0.564 MB per 1,000 photos, 33.8 MB for 60,000.** On the Mac's JVM, 60,000 photos searched in 6.4 ms
  with 4 threads (14.9 ms with one) and reopened in 32 ms (`EmbeddingStoreTest`).

Which photos (`SmartPlanner.kt`): photos and videos that are not in Trash, the Vault or a hidden album, newest first.
A photo's key follows the app's same-file rule: same id and the same size or print, or a new id with the same size
and print (a renumbered file keeps its vector). The print is FNV-1a 64 of name and lower-cased relative path. A
photo that went out of scope (Trash, Vault, hidden) is forgotten at once. A photo that vanished is marked and
forgotten after `ForgetGuard.PARTIAL_GRACE_MS` (30 days), and never in a pass where `ForgetGuard` holds (a read
that saw too little). A file that could not be read is tried again after 30 days, or at once when it changes.

## 5. Indexing

- WorkManager, the same pattern as People: `smart-scan-now` ("Scan now", foreground, the shared `dataSync`
  notice builder with its own quiet channel "Smart search indexing" and a Pause action), `smart-scan-catchup`
  (photos not indexed yet, checked when Search or Settings opens) and `smart-scan-daily` (every 24 hours, phone idle).
- "Only while charging" (default **on**, and the switch says so) holds every pass, "Scan now" too. No pass runs on a
  low battery. "Keep up automatically" (default on) schedules the catch-up and daily passes.
- Every 8 photos are written before the next 8 start, so a pass killed, paused or stopped resumes where it was.
  Pause holds automatic passes until Resume or "Scan now". "Scan now" takes over from a running automatic pass.
- One pass at a time in the process, so one vision model in memory (about 240 MB of native heap on the
  emulator); the session is closed when the pass ends.
- The page and the notice say "Indexed 1,240 of 6,252" with the time left at the measured speed.

## 6. Searching

- Typing: a row "Photos that look like "bike"" under People's names, when Smart search is on with its files in,
  the text has 2 or more characters with a letter, and it is not a file name (`IMG_2041`, `beach.jpg`, a long
  number) or only dates and kinds the normal search already understands.
- Pressing search runs the normal search. When it finds nothing and the text describes a photo, Smart search runs
  instead (typing "bike" and pressing search finds bikes, not only files named bike).
- The model gets the typed words without the kinds and dates, which still filter ("bike videos" is "bike" among
  videos). "Big", "large" and "huge" go to the model ("big wave"), not the 5 MB size filter. The filter chips apply.
- Each query is encoded as `a photo of {q}` and as typed, in one run, each normalised, averaged and normalised
  again. The last 8 query vectors are kept. The text model loads on the first search (373 ms on the emulator,
  tokenizer included) and is released 60 s after the last one.
- Results go in the normal grid, "Best match" first (no month headers), with Newest, Oldest and Largest still in
  the order menu. A line under the count says "Photos that look like "bike"".
- No results: "No photos look like "juice"", and "Smart search understands English only. Search in English" when
  the text is in another script.

## 7. Tuning (`SmartTuning` in `SmartVectors.kt`)

| Constant | Value | Why |
|---|---|---|
| FLOOR | 0.25 | No result scores below it. On the emulator, matching queries topped out at 0.26 to 0.32; queries with nothing to find ("bike", "car", "juice", "christmas" over app-icon photos) topped out at 0.21 to 0.23. |
| DELTA | 0.06 | Results stay within this of the best one: only the cluster near the best match. |
| FLOOR_UNKNOWN_WORDS | 0.27 | The floor instead, when no word of the query is in CLIP's vocabulary whole (`ClipTokenizer.knowsAWord`). Typed gibberish ("qwzx vbnm") reached 0.26 over synthetic noise and over an app icon; "asdfgh" and "blorp zint" stayed under 0.24. Rare real words ("samosa", "rangoli", typos like "bycicle") get this floor too, not nothing. |
| MAX_RESULTS | 300 | |
| PROMPT | `a photo of %s` | The ensemble's template, with the query as typed. |
| MODEL_BATCH | 1 | Section 2. |
| THREADS | 4 | Emulator, 4 cores: 2 threads 43 images/s, 4 threads 46, 6 threads 32. |
| BATCH | 8 | Photos per checkpoint. |
| SCAN_RATE_SLOW / FAST | 10 / 40 a second | The first-scan estimate on the page. FAST is the emulator's measured speed rounded down; SLOW is a guess for a phone that must make most thumbnails first. |
| TEXT_SESSION_KEEP_MS | 60 s | |

How to retune on the phone: install a debug build, add the model files, then
`adb shell am start -n com.markfoundry.gallery/.ml.smart.SmartSearchHarnessActivity --es mode all` and read
`adb logcat -s SmartHarness:I` until `END`. It prints the top scores for a list of queries over synthetic scenes
and over the library (`--es mode photos`), and the speed (`--es mode speed`). Look for the gap between queries that
should match and ones with nothing to find, and set FLOOR inside it. Change `SmartVectorsTest` with it (it pins
the values and replays the emulator's scores on purpose).

## 8. Settings, Search and privacy

- Settings > Smart search (under People): the paragraph (what it does, 150 MB, the first-scan time, nothing leaves
  the phone, English only), the switch (off by default), Model files (Not installed / percentage while copying /
  Installed / Wrong file, Download (about 150 MB) with its progress, Cancel and Download now on mobile data, Choose folder, Choose files, Remove model files with a confirm), Index (progress
  with a polite spoken update every 10%, Scan now / Pause / Resume, Delete the index with a confirm), and
  Indexing ("Only while charging", "Keep up automatically", greyed out while the switch is off).
- New settings keys, additive with no schema bump: `smartSearchEnabled` (false), `smartSearchCharging` (true),
  `smartSearchAuto` (true). New Search key: `smartHintDismissed` in `search_prefs.json`.
- Search start: a one-line hint, closed for good with its X: "Find photos by what is in them / Set up" while off,
  "Smart search needs its model files / Add files" while the files are missing, "Smart search: indexed 1,240 of
  6,252 / Details" while the first index runs. Nothing once it is done.
- Privacy page: a "Smart search" row with the size of the model files and of the index, and "Made and used on this
  phone; nothing is sent anywhere". `PrivacyReport` lists `smartsearch/models`, `smartsearch/index.bin` (with its
  `.tmp`) and `smartsearch/state.json`, all no-backup. While Smart search is off and never set up, nothing is
  written: reading sizes, progress or a search never creates the index (only a scan does).
- Smart search itself uses no connection. The only network use in the app is the model download (docs/models.md, section 10), which has the INTERNET permission since 25 Dec 2026. The debug manifest gains the exported harness activity (debug only).

## 9. Measured on the emulator (sdk_gphone64_arm64, Android 35, 4 cores, 2 GB), 25 Dec

- Vectors are unit length after normalising; raw norms 10.3 to 12.2.
- The same image twice: identical (max difference 0.0).
- One image at a time against batches of 8: cosine 0.988 to 0.990 (section 2).
- "a red image" ranks the red scene first (0.280 against 0.258 for the next); "christmas tree" finds the drawn tree
  (0.301, next 0.239); "bike" the drawn bicycle; "car" the drawn car; "smiley face", "heart" and "checkerboard"
  their scenes.
- Speed with preprocessing, one image per run: 46 images/s at 4 threads (43 at 2, 32 at 6); 56 with batches of 8;
  48 with XNNPACK (4% faster, not used: not clearly faster). NNAPI was listed but not measured (the emulator only has
  the reference driver, and NNAPI is deprecated from Android 15).
- A query: 16 ms in the text model (both prompts), then the index search.
- The real flow: the folder picker on `Download/smartsearch` installed and checked all five files in about 2 s;
  the automatic pass indexed the emulator's 24 photos in 1.4 s (model load included); "Scan now" ran again in
  1.5 s with its notification channel; "blue icon" found the four blue app icons first; "juice" with the search key
  showed "No photos look like "juice""; "qwzx vbnm" showed nothing; light, dark and Dot screens looked right.

## 10. Limits

- English only. It does not read text in photos, and it does not know people's names, places or artworks.
- Quality is CLIP ViT-B/32 at int8: good for objects, scenes and colours, weak for counting, small objects and
  fine distinctions.
- The first scan of a large library is long: 60,000 photos is about 25 minutes to 2 hours by the page's range, and
  it waits for the charger by default.
- Storage: 155 MB of model files plus 0.56 MB per 1,000 photos.

## 11. Only the real phone can confirm

- [ ] Speed on the S24 (thumbnail making included) and the page's 10 to 40 photos a second range.
- [ ] FLOOR, FLOOR_UNKNOWN_WORDS and DELTA on real photos: real photos of bikes, juice, Christmas trees and cars
      against unrelated queries, gibberish, and rare real words (Indian dishes, festival names) that only exist in
      pieces in the vocabulary.
- [ ] Memory: about 240 MB of native heap while indexing (emulator); the text model's share was not measured.
- [ ] Battery and heat over a long first scan on the charger, and Android 15's 6-hour `dataSync` limit.
- [ ] Query time under 40 ms on a 60,000-photo index (6.4 ms on the Mac's JVM, 16 ms for the text model on the
      emulator).
- [ ] Resume after the app is killed, the phone is unplugged and after a reboot mid-scan.
- [ ] Videos: the poster frame thumbnail is used (the emulator had no video worth a query).
