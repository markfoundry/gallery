# The library holds what the bucket holds (version 1, no format change)

Written 31 Dec 2026 on `feat/library-integrity`. It adds reader and writer behaviour on top of [FORMAT.md](FORMAT.md) section 5. **No byte of
the format changes**: the objects, the segments, the first line, the entries and the vectors are as they were. One entry field combination is
new for a writer (section 4); every version 1 reader already reads it.

The rule this page exists for: **a file whose object is in the bucket is always shown and can always be restored**, and a list is called
complete only when that was checked in the visit that says so. The owner frees the phone's copies and keeps photos only in the bucket, so a
file missing from the list is a lost photo in practice.

## 1. What was wrong

| Finding | What happened |
|---|---|
| G1 (gap audit) | The library and the restore read `x/` only. A file uploaded by a run that stored no segment (killed, or the network went as it ended) was in `o/` and in no list. A new phone restored without it and said nothing |
| Drill 1 | A lost or damaged newest segment leaves no gap. The library showed 8 of 31 files as a complete, fresh list, for up to a week |
| Drill 2 | After the backup's check had written the lost entries again, the gap in the numbers stayed, and every run said "damaged 1" for good |
| Drill 3 | An entry made again from an object's block has no hash, so "skip duplicates" uploaded such a file again when its time changed (14 of 21) |
| G2 (gap audit) | Two different photos with one folder and name were one row, the other hidden behind "+1 older". A restore of the list left it out |

## 2. The look at the bucket's own objects (G1, drill 1)

After a visit has read the list (`LibraryIndex.visit`: unchanged, the same requests as before) the reader sets it beside the bucket
(`LibraryIndex.checkObjects`):

1. **`o/` is listed**, a page of 1,000 names a request (20 requests for 20,000 files). The listing is bounded as the listing of `x/` is: a
   page's entries past the 1,000 asked for are not read, a token given twice or over 1,024 characters ends it, and so do 1,000 pages. A
   listing that was not read to its end is **partial**. **An unfinished page is not a whole list**: a page that says more names follow and
   gives no token for them ends the listing before its end, here, in the listing of `x/` (the list is then not whole) and in every listing
   the backup decides from (`S3Client.listAll` throws: the check is not made that run, and what was said lost or damaged before stays).
2. A name that is not an id (a stray) and an object shorter than 2,088 bytes are passed over, as the backup's check passes them over.
3. **Each object no entry names gets its entry from its own record**: the first 2,088 bytes (the header and the sealed metadata block), one
   ranged read, four at a time. The answer must be a `206` whose `Content-Range` says bytes 0 to 2,087 of the length the listing gave. The block
   **An answer that is not that range (a `200`, another range, a total that is not a number, another byte count) is a read that failed**, as it
   is for a chunk: the look ends partial. Only a `Content-Range` of another total is this object's own damage (it is another length than the
   listing says), and that object is left alone. The block
   must open under this phone's key, name this id, and say the size that makes this length. The entry is marked rebuilt (`rb`) and has no
   hash, so a full entry of the same id always beats it. An object that does not open, or says another id or size, is **left alone** (not
   ours, or damaged) and does not keep the list incomplete: nothing could restore it either.
4. The rows are merged again with those entries, by the same rules, as one more segment that exists only in memory. The merge reads the
   saved copies of the segments again. **When a segment the visit read cannot be read now** (its saved copy was removed by another reader's
   listing, or the disk failed), its files are out of the rows while the look counted their objects as named: **the look is then partial**,
   never complete, and the damage is said.
5. **Bounds.** At most 2,000 records are read from the bucket in one look (about 4 MB); the names of at most 20,000 unnamed objects are kept.
   What is over is counted as "not shown". The records read are saved on the phone, still sealed, beside the saved segments
   (`no_backup/cloud-library/h/<id>`, at most 20,000 of them, about 42 MB, and only while that many objects are in no segment), so the next
   look asks only for the ones it has not, and goes on: 20,000 unnamed objects are all shown after ten looks.
6. **When another look would show no more** (objects past the 20,000 names, or a phone with no room to keep the records), the health says so
   (`moreToRead` false) and the app offers no Try again: the backup's own check is what adds those, 500 a run.
7. **The listing itself is bounded** as the listing of `x/` is: 1,000 pages, a token of at most 1,024 characters, and a token seen before
   ends it. A listing cut that way, or one that failed, is a partial look. What it saw unnamed before it stopped still makes the backup's
   check due.
8. **What it costs on mobile data.** The figure the app shows before it asks ("about N MB") is what is saved of the list plus one listing
   page (about 300 KB) for every 1,000 files of the saved list. The records of unnamed objects (about 2 KB each, at most about 4 MB a look)
   are not known before the look and are not in the figure.

**The library never writes to the bucket.** It holds only the read-only half of the session.

### What the list can say (`LibraryHealth`)

| Field | Meaning |
|---|---|
| `objects` | `NOT_CHECKED` (a saved list, or before the look), `CHECKING`, `CHECKED` (the listing was read to its end and every record asked for came), `PARTIAL` (the network, mobile data not allowed, a listing or a read that failed part way) |
| `unlisted` | Files shown from their own records |
| `hidden` | Files the bucket holds that are not shown: their record could not be read, or there were more than one look reads; also the objects of ids the list says were deleted while a part of the list could not be read (that part may hold the entry that put the file back) |
| `damaged` | A part of the list cannot be read (the old meaning of "not complete") |
| `complete` | `objects == CHECKED` and `hidden == 0` |

`complete` no longer means "every segment opened". It means **everything the bucket holds is in the rows**. So:

- a list is never complete before the look, while it goes on, or when it could not be finished;
- a damaged part does not make a list incomplete once every object is named all the same (drill 2, on the reader's side).

### The restore

`LibraryRestoreList` runs the look after it has read the list. It says "missing" for an id **only when the list is complete and does not name
it**: then no object of that id was in the listing. A file of a lost segment is named from its own record and restored. While the look cannot
be finished, an id the list does not name pauses the run; nothing is decided.

## 3. Who writes the entries back (decision)

**The library only shows them. The backup side writes them**, in its existing check of the index against the bucket (FORMAT.md section 5,
"Reconcile"), which already makes an entry from an object's block and stores it in a segment.

- Why not the library: a screen must not be able to change the bucket, and Free up space proves its copies over the same read-only session.
- What is new: the check used to be due once in seven days. The look records on the phone when it last found files no segment names
  (`unlisted` in `no_backup/cloud-library/list.json`, a time, 0 for none). **A backup run whose last check is older than that time makes its
  check in that run.** A run with no such note inside the week still asks the bucket nothing.
- The alternative that was not taken: let the library write a segment itself. It would close the gap one run sooner and would put a writer
  behind every screen.

**The damage count (drill 2).** The backup's check counted a gap, an unreadable segment and a damaged line as damage until a compaction would
replace them. It now counts them **only while an object no entry names is left** after the check. Once every object in `o/` has an entry (the
list's own, or one made from its block by this check or an earlier one), nothing is missing from the list and the run says no damage. An
object that cannot be given an entry (it does not open) keeps the damage said while a part of the list is unreadable, since it may be the
file that part named. So does an object of an id the list says was deleted: a tombstone alone names it, and the part that cannot be read
may hold the entry that put the file back; once the object is erased the damage is no longer said. No segment with a non-empty `replaces` is written: that would be the first one any version 1 writer wrote, and it is
left for a format review.

## 4. Entries with no hash, and "skip duplicates" (drill 3, decision)

An object's block cannot hold the SHA-256 of its content (it is written before the last byte), so an entry made from a block has none, and so
has the entry written for a file found again after a lost ledger.

**The choice: the hash is computed from the object itself, when it is needed, and never from anything else.**

**Off in the app (`readBackHolders` false), by a second decision below.** What is built and tested:

- When a run with "skip duplicates" on has a file to upload, no hashed entry holds its bytes, and the list has an entry **with no hash of
  exactly the file's size**, the run **reads that object back**: its head, then every chunk, each opened under its own key and counter, and
  hashes the content. That is a download of the object's size (and of a second object of that size when the first is another file), for
  an upload of that size it may save: it saves room in the bucket, not data. Equal hashes: the file is recorded as a duplicate and nothing
  is uploaded. Either way **the entry is written again with the hash** (`rb` kept, `h256` added), so no run reads the object again and the
  restore can check that file's hash too.
- Bounds: files of 1 byte to 256 MiB; at most two objects are read back for one file; two chunks (2 MiB) are held at a time.
- An object that does not open, is cut, or answers a ranged read with anything but the range asked is never taken for a copy and gets no hash.

**What was not done, and why.**

- *Hash the phone's own file and write that as the object's hash.* The phone's file is not proof of what was sent: without photo-location
  access the upload sends a view with the location blanked, so the two hashes differ, and a wrong `h256` makes the restore refuse a good
  object.
- *Match on name, size and the first and last chunk.* For a file of up to 2 MiB those two chunks are the whole file, so this is the same
  proof. Above that it is a guess, and a wrong guess skips an upload of a photo the owner may then free from the phone. Reading the whole
  object costs no more than the upload it replaces.

**Why it is off: "Free up space" (feat/free-up-bucket).** Its check of a copy answers "no hash" for every entry marked rebuilt, whatever
`h256` it carries, and keeps the photo. A file skipped against a read-back object is held only by such an entry, so it could **never be freed
from the phone**. With read-back off, a file whose time changed after a lost segment is uploaded again under its own id, as before this
branch: it costs the upload and the room, and the file gets a full entry with its hash and can be freed. **For the owner:** turn read-back
on once the copy check accepts a rebuilt entry with a hash (the hash is of the object's own bytes, stronger than the uploader's word), or
leave it off. Drill defect 3 (a second upload after a rebuild) is therefore **still there by choice**.

The map of what the bucket holds by content (`LibraryIndex.contents`) leaves **every entry marked rebuilt out, with a hash or without**, so
no run skips a file against one on the list's word either. Turning read-back on later means letting that map name them again.

**For the format review.** An entry with both `"rb":true` and `"h256"` is new for a writer. FORMAT.md's readers keep "any non-null `h256` of
the same id", and prefer an entry without `rb` whatever the times, so the merged entry is the full one when there is one, with this hash.

## 5. One row, one file (G2, decision)

The library folded every entry with the same folder and name under the newest and showed the rest as "older copies".

**The rule now: entries are one row only when they have the same folder, the same name, the same size and the same SHA-256.** Different
bytes are different files and each is a row. An entry with no hash (or a hash that is not 64 hex characters) is always a row of its own.

- Two photos named `IMG_0001.jpg` in one folder (two phones, a counter that started again, the phone and its card) are two tiles, and a
  restore of the list restores both; the phone names the second `IMG_0001 (1).jpg`, never over the first.
- The same bytes sent again under another time are still one tile with "+1 older".
- **What changes for the user:** a photo edited in place (rotated, a date written into the file) used to show as one tile with the old
  version behind it. It now shows as two tiles.
- **The alternative, for the owner:** fold entries of one lineage as well (the same date taken and pixel size, or a ledger that names the
  older id). It would keep an edit's history behind one tile. It is a guess at "the same photo", and a wrong guess hides a photo, so it was
  not built.
- **Not changed:** the other readers (the browser viewer core in `js/`, the Swift and Rust cores) still fold by folder and name, and
  `vectors/repo/expected.json` still pins that fold for them. The Kotlin test makes that file from the merged entries with version 1's fold
  and checks that the app's rows hold exactly those entries.

## 6. What is tested

`LibraryObjectsCheckTest`, `ReadBackTest`, `LibraryRestoreListTest`, `CloudResilienceTest`, `IndexMergeTest`, `LibraryIndexPropertyTest`
(500 random buckets against the new fold), with the real engine, target, client and index against the signature-checking fake:

- a run that stored no segment, then a new phone: every file is a row, named from its block; the library writes nothing;
- two phones on one bucket before either stored a segment;
- 2,300 unnamed objects with 1,000 read a look: three looks, complete only after the third, each record asked for once;
- a listing that fails on its second page, a record that does not come, offline and mobile data: partial, never complete;
- strays, short objects, another key's object and a record of another object: left alone;
- the drill: two of three segments removed, the library shows 12 of 12, the next run inside the week writes one segment, uploads nothing and
  says no damage; the run after it asks nothing;
- a hole in the list with an object that cannot be given an entry: still damage;
- as the app has it (read-back off): a rebuilt entry and a changed time is uploaded again and gets a full entry with its hash;
- a segment's saved copy removed between the visit and the look: partial, damage said, never complete;
- a record answered with a 200, a shifted range or a total that is no number: partial; another total: that object left alone;
- a listing of objects that goes round, sends a token too long, or never ends: cut after 2, 1 and 1,000 pages, partial;
- 20,150 unnamed objects: all counted as not shown, and no more to read;
- with read-back on: a rebuilt entry and a changed time: read back, 0 uploads, the list learns the hash, the next change reads nothing back;
- another file of the same size: uploaded, and the object read back gets its own hash; a damaged object: uploaded, no hash;
- two different photos with one name: two rows; the same bytes twice: one row and an older copy.

Most rules above were broken on purpose once and their tests failed (the list is in the branch's `tmp/progress.md`); it is not every
line of the code. Known not to bite: "a record of another object is accepted" (the block is bound to its id by the cipher, so no test can
reach the check).

## 7. Not done

- The other readers (section 5) do not make the look. The iPhone app and the browser viewer still read `x/` only.
- The look does not mark a row whose object is gone ("lost"): that is still the backup's check.
- A backup run does not notice a lost segment by itself between its weekly checks; the library's visit is what makes the check due.
- The 500-objects-a-run limit of the backup's check is unchanged: a bucket whose whole list is gone is shown by the library 2,000 more
  files each look, up to 20,000 (past that only the backup's check adds them), and written back 500 files a run.
- **A lost middle segment and "Free up space" (feat/free-up-bucket), for the owner.** After the check has given every object an entry, the
  backup says no damage (section 3). The gap in the segment numbers stays for ever, because nothing writes a segment that replaces it, and
  the copy check of "Free up space" refuses a list with any gap. So after such a loss Back up says all is well and Free up space stays
  paused, and its Try again does not help. It fails safe (nothing is freed). The ways out: write a replacing segment (format review), or
  let the copy check accept a gap once every object it vouches for has an entry it read itself. Neither is built here.
- **A lost part is told by the files, not by counts.** After the merge every id the visit's rows named must still be named; one part
  lost while another became readable is a partial look.
- **Only `NoSuchKey` is an object that went.** A 404 with no such code (a proxy's, a gateway's) is a read that failed.
- **An object whose length is not the one the listing gave** (its `Content-Range` says another total) is left alone and does not keep the
  list incomplete, as an object that does not open: nothing could restore it either. For the owner: it could be counted as not shown
  instead; then one damaged object would keep "not shown" on the screen for ever.
- **Records of objects that are not ours are not kept.** A bucket with more than 2,000 objects under `o/` that do not open with this key,
  sorting before ours, makes every look read those 2,000 again and never reach ours. No bucket the app wrote can be in that state (one
  key, one prefix). Keeping a "not ours" mark for each would end it; not built.
- **The count of kept records is per cache object** (a library and a restore each hold one): the 20,000 cap can be passed by a few
  hundred while two write at once. It is a bound on room, nothing reads it as a truth.
- The look's listing failing leaves the backup's check to its week only when nothing unnamed was seen before it failed.
- Not seen on a phone or against a real provider: fake bucket only.
