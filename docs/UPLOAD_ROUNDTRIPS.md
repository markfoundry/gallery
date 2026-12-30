# Upload round trips

What a cloud backup run asks of the bucket per file, counted on 30 Dec, and where a request could be removed or overlapped
without changing format v1 (the objects, the ids, the index, the journal and the order of a commit stay as
[CLOUD_BACKUP.md](CLOUD_BACKUP.md) sections 4, 5 and 7 say). Nothing here is built: this page is a measurement and a list of
options for the owner to choose from.

## 1. How it was counted

The real engine, target and client (`BackupEngine`, `BucketBackupTarget`, `S3Client`, `JdkTransport`) against `FakeS3Server`
on the loopback, with 300 ms added to every answer (`onRequest`), 3 MiB photos and 40 MiB videos, "Skip files already backed
up" on. A scratch test did the counting and was deleted afterwards. The 300 ms stands for one round trip of an open
connection; the rig does not model the TCP and TLS handshakes, the link's speed or TCP slow start.

Two things the rig cannot say, both about the phone:

- **Whether a connection is reused.** `JdkTransport` calls `disconnect()` after every answer, and the fake closes each socket
  after one answer, so in the rig every request is a connection of its own by construction. On the JDK that is also what
  `disconnect()` does. On Android the same class sits on the platform's own HTTP stack, which may keep a socket in its pool
  when the answer was read to the end. **Not measured on a phone.** The table gives both cases: *reused* (1 round trip a
  request, 300 ms) and *new each time* (TCP, TLS 1.3 and the request: 3 round trips, 900 ms; 4 with TLS 1.2).
- **The S24's own numbers** (1 lane 1.35 MB/s by the heartbeats' byte counts, 2 to 3 lanes 2.0 to 2.2 MB/s, link 2.5 to 2.9 MB/s) fit the *reused* case
  better: a 3 MB photo at 2.5 MB/s is 1.2 s of sending plus 4 x 0.3 s of waiting, 2.4 s, or 1.25 MB/s for one lane. The
  *new each time* case would give about 0.6 MB/s. This is an estimate from two numbers, not a measurement.

## 2. What was counted

Requests, in order. Every one waits for the one before it within a file.

| Case | Requests per file | Which |
|---|---|---|
| Small photo, first run (no ledger row at all: one listing of `o/` answers "already there?" for every file) | 3 | `PUT t/`, `PUT o/`, `HEAD o/` |
| Small photo, any later run (the usual case) | 4 | `HEAD o/` (already there? answers 404), `PUT t/`, `PUT o/`, `HEAD o/` (the stored length) |
| 40 MiB video (6 parts of 8 MiB), later run | 11 | `HEAD o/`, `POST` create, 6 x `PUT` part one after another, `PUT t/`, `POST` complete, `HEAD o/` |
| Index | 1 per 200 files, and 1 at the end of a run | `PUT x/` (the journal is local) |
| Fixed cost of a run that copies at least one file, on top of the files' own requests | 10 | `LIST` (1 key), `GET repo.json`, `GET k`, `LIST` uploads, then for "Skip files already backed up" `GET repo.json`, `GET k`, `LIST x/`, `GET x/` per segment, and at the end `LIST x/`, `PUT x/` |
| A run with nothing to copy (and no check of the bucket due) | 0 | the 10 above are not asked: the bucket is looked at only when there is a file to copy |

Wall time for 12 photos on a later run, 58 requests, 300 ms each: 18.0 s at one upload, 8.0 s at three, 6.9 s at four (four against three: 14% less time, which is 16% more files a second). The
bucket never answered more requests at once than there were uploads: within a file nothing overlaps.

So a small photo spends **4 round trips: 1.2 s if connections are reused, 3.6 s if not**, next to about 1.2 s of sending at
the link's speed. A photo is latency bound as much as it is link bound; a video is link bound (a part is 3 s of sending for
0.3 s of waiting).

## 3. Options

Saving is per small photo (3 MB) on a later run at 300 ms a round trip: *reused* / *new each time*.

| # | Option | Saving per photo | Risk | Size of change |
|---|---|---|---|---|
| 1 | **Measure connection reuse on the S24** (count sockets or time the first byte of each request in a debug build; no behaviour change) | none by itself; decides whether option 2 is worth 2.4 s or nothing | none | small, debug only |
| 2 | **Keep connections open**: do not `disconnect()` after an answer that was read to the end; Stop still closes what is in flight | 0 / 2.4 s (2 round trips on each of 4 requests), and a warm connection skips part of slow start | medium: a pooled socket the bucket closed fails the next streamed `PUT` (the retry loop takes it, a try is spent); `cancelAll` and the "one connection per request" tests change | small in `JdkTransport`, medium in tests |
| 3 | **Answer "already there?" from one listing** when a later run has many files to copy (the first run does this today, `planned`): `LIST o/` once instead of a `HEAD` per file | 0.3 s / 0.9 s | low: the path exists and is tested; a listing is 1 request per 1,000 objects, so it pays only when the files to copy outnumber the bucket's objects divided by 1,000 (30,000 objects: 30 requests, worth it from about 30 files) | small (`BucketBackupTarget.planned`, tests) |
| 4 | **Send the thumbnail and the object at once** (`PUT t/` beside `PUT o/`, the entry still written only after both and the length check) | 0.3 s / 0.9 s | medium-low: the order "thumbnail, object, length, entry" becomes "thumbnail and object, length, entry", which keeps "never an entry without its object"; twice the requests in flight (rate limits), one more thread per upload, a failed thumbnail must still fail the file | medium (`Upload.commit`, order tests) |
| 5 | **Drop the `HEAD` after a single `PUT`** where the answer's ETag was checked as the MD5 of what was sent (it is, `checkEtag`); keep it for multipart and for providers whose ETag is not an MD5 | 0.3 s / 0.9 s | medium: it is the read-after-write proof a commit asks for before its ledger row (section 5), so a promise in the spec changes; a bucket with server-side KMS has no MD5 ETag | small in code, the spec and its tests change |
| 6 | **More lanes for small files only** (today 3, never over 4; each upload holds an 8 MiB part buffer whatever the file's size) | none per photo; more photos in flight. Rig: 4 lanes take 14% less time than 3 (16% more files a second). On the S24 two to three lanes already reach 2.0 to 2.2 of 2.5 to 2.9 MB/s, so 3 MB photos gain 15 to 45% at most (the gap to the link's ceiling); files under 1 MB (screenshots) gain nearly in proportion | medium: memory on a phone that lives in swap (a small file would need a buffer of its own size, not 8 MiB), throttling answers from the bucket | medium (`UploadSlots`, buffers, tests) |
| 7 | **Parts of a video in parallel** | 0 for a photo; under 10% for a video (a part is link bound) | medium: a second 8 MiB buffer per upload | medium. Not worth it |
| 8 | **Batch index segment writes** | 0.003 s: already 1 `PUT` per 200 files | | nothing to do |
| 9 | **One look at the repository per run** (the duplicate reader asks `GET repo.json` and `GET k` again) and no `LIST x/` before the last segment | 0.6 to 0.9 s a run, nothing per photo | low | small. Only matters for runs of a few files |

## 4. What follows

- Options 3 and 4 together take a photo from 4 round trips in a row to 2 (1.2 s to 0.6 s, reused). At one upload that is about
  1.25 to 1.67 MB/s for 3 MB photos; at three uploads the link is nearly full already, so the gain there is the 15 to 45% up
  to the link's ceiling, more for small files.
- Option 1 comes first: if the phone opens a connection per request, option 2 alone is worth more than everything else on
  this page (2.4 s a photo), and if it does not, option 2 is worth nothing.
- Option 5 is the only one that changes a promise of the spec. The others keep every invariant of 13.11.
- Not looked at: the CPU side (each file is read twice with "Skip files already backed up" on, once to hash and once to
  send), the time to make a thumbnail, and a real bucket (no real network was used).
