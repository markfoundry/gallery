# Format 2 (plaintext)

Known answers for the rules of format 2 (docs/CLOUD_DELETE.md sections 3, 4, 5.2 and 6.1): tombstone lines, the live, held and due ids an index gives at a clock, what a
writer writes, what a marker says, what a put back does with its checks, and what a purge erases. Plaintext only: no sealing and no keys. **Written by hand from the spec**, not made by any implementation.

- `lines.json` (81): `cases`, each `{name, line, verdict, ...}`. `line` is one content line of a segment after its first line. `verdict` is `tombstone` (with `id`, `at`
  and `pa`), `entry` (with `id`), `newer` (skipped, not damage) or `damage` (with `tombstone: true` for a damaged tombstone, section 3.2 rule 7).
- `merge.json` (50): `cases`, each `{name, now, segments, live, held, due, damage, purgeable, raisesMarker}` and in some cases `holders`.
  - `segments` are in the order the bucket lists them. Each is the lines of one segment's plaintext, the header first, to be joined with one `\n`, or `null`
    for a segment that does not open.
  - `now` is the purge clock. `live` is `{id, at, n, h256}` of the entry shown (`h256` null when there is none); `held` and `due` are `{id, at, pa, entry}` of the winning
    tombstone, `entry` being `{at, n, h256}` of the entry shown (what the held list shows and a put back writes), or null when no entry names the id. All three are sorted by id.
  - `damage` is `unreadable`, `gaps` and `badLines` (counted as CLOUD_BACKUP.md section 5 counts them), `damagedTombstones` (part of `badLines`) and `newer` (lines this
    reader skips: not damage, but they pause a purge).
  - `purgeable` is the due ids that have been due for a whole day (`now - pa >= 86400000`), when every count of `damage` is 0, and empty otherwise: the index conditions of a
    purge (section 6.1, conditions 2 and 3), before the marker and the listing.
  - `raisesMarker` says whether a line read has a `v` that is an integer of 2 or more (section 4: a repair then writes 2).
  - `holders` gives, for each hash, the live ids whose merged `h256` it is, smallest first (as `ContentIds` answers): a held or due id is never a holder.
- `writes.json` (40): `cases`, each `{name, action, id, segments, phone, bucket, expect}` and, by action, `hold` (days), `seen` or `wrote` (a tombstone's `{at, pa}`)
  and `kept` (this phone's purge kept the due id, for that tombstone). `action` is `delete`, `eraseNow`, `putBack` or `upload` (an entry written for an id, as after "Back up again"). The
  writer clock is `bucket`; `phone` only matters for an upload of an id with no tombstone. `expect` is `{write: {...}}`, the fields of the line written (compare fields,
  not text: writers order keys differently), or `{skip: reason}`: `atMax`, `alreadyDeleted`, `written`, `putBackElsewhere`, `changed`, `alreadyDue`, `notHeld`,
  `alreadyLive` or `noEntry` (section 3.7). A due id is put back while `bucket - pa` is under a day (the day the purge waits), and after that only when `kept`;
  Erase now of a due id needs `kept`.
- `markers.json` (26 + 7): `cases`, each `{name, text, verdict, ...}`: `accepted` (with `version`, and `r`, the raise time, null when it is missing or not an integer of 0 or
  more), `newer` (refused, never written over) or `damaged` (with `says`: 1, 2 or null). `repairs`, each `{name, says, saved, raises, write}`: the version a repair writes.
- `purge.json` (36): `cases`, each `{name, phone, bucket, marker, segments, versions, expect}` and sometimes `recheck`, `relist` or `refuses`. The purge clock is the earlier of `phone` and
  `bucket`. `segments` are `{modified, lines}` (the provider's last-modified time of the `x/` object) or null; `versions` maps `o/<id>` and `t/<id>` to their listed versions
  `{id, modified, marker}` (`id` null where the provider lists no versions; the text `"null"` is the id S3 and MinIO give to what was written while none were kept: it is sent with the erase as it is, and listed again it cannot say "the version that was there before"; `marker` true for a delete marker); `recheck` is `t/<id>` listed again (a `HEAD` on a bucket without versions) just before its erase: condition 4 is applied to it too, and when it is given
  its versions are the ones erased; `relist` is `t/<id>` listed again after its versions were erased (data versions only count). Times are compared in whole
  seconds, equal kept.
  `expect` is `erase` (`{name, version}` in the order sent), `kept` (ids kept by condition 4, by the check before the erase or by the listing after it), `gone` (ids with no data version of the original
  left) and `paused` (`marker`, `index` or null). Section 6.1. `refuses` (`found` or `known`, section 6.2): the key may not erase a version, found in this purge or known
  before it; an erase of a version is then one hide of the name (`{name, hide: true}` in `erase`) and `expect` has `hidden`, the count of ids whose names are hidden and still stored.
- `putback.json` (15): `cases`, each `{name, when, o, t, left, expect}`: what a put back does with its `HEAD` of `o/<id>` and `t/<id>`, `when` `before` it writes
  or `after` its entry is written (and at the next run). `o` and `t` are `"200"`, `"404"`, another status or `"timeout"`; `left` says a data version of `o/<id>` is left.
  `expect.check` is `go`, `done`, `emptyThumb`, `copyBack`, `erased`, `hide` or `retry` (section 5.2, step 4).
- `repo-format2.json`: `vectors/repo` read by format 2 rules. That bucket stays byte for byte as version 1 made it; a format 2 reader takes the values named here
  (`stats.badLines` 4) in place of those of `vectors/repo/expected.json`, and every other value from that file. `why` names the one line that reads differently.
- Every expected integer, and `now`, `phone` and `bucket`, is a decimal string: a JSON reader that makes doubles loses digits past 2^53, and some cases are at the largest
  64-bit integer. Small counts (`hold`, `version`, `says`, the `damage` counts) are JSON numbers.
- The files are ASCII; other characters (a byte order mark, a no-break space, U+2028) are JSON escapes. Invalid UTF-8 is not here: it makes a whole segment
  unreadable, not a line.
- Ids are one hex character repeated 64 times (and `0123456789abcdef` four times); hashes are `1`, `2` or `3` repeated.
- The shared cases are shared content (two ids with one hash, DEDUP.md). Chunks are never shared between objects.

**Who runs what** (section 15): read-only readers (the viewer, Rust) run `lines.json`, `merge.json`, the `cases` of `markers.json` and `repo-format2.json`; writers
(Kotlin, Swift) also run `writes.json`, `putback.json` and the `repairs` of `markers.json`; the purge (Kotlin; Swift when it gets one) also runs `purge.json`.

**Check:** `node tools/vectors/lines2.mjs` (Node only, no packages) is a reference of the format 2 rules: it reads every file here, checks every case, opens `vectors/repo`
with its recovery code for `repo-format2.json`, and exits 1 on any failure. It takes strict JSON, strict UTF-8 and line splitting from the viewer's version 1 readers
(`web/viewer/lib`), so it checks the format 2 rules, not that layer. Each reader (Kotlin, Swift, the viewer, Rust) runs these files in its own tests. It is not part of
`tools/vectors/check.sh` yet.

A changed case is a changed spec: edit the spec first, then the case by hand, then run the checker. Never copy a reader's output into a case.
