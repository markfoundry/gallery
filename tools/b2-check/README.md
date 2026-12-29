# b2-check

A Node script with no dependencies that checks one real Backblaze B2 bucket, through its S3-compatible API, for the
behaviours the app and the web viewer depend on and that no Backblaze page confirms (docs/CLOUD_BACKUP.md section 12,
docs/WEB_SHARING.md section 11). It signs every request itself (SigV4 on `node:crypto`, header and presigned forms, path
style). It shares no code with the app or the viewer, because the point is to test B2, not them.

## Run it

```sh
chmod 600 ~/markLab/gallery/tmp/b2.env
node tools/b2-check/check.mjs --env ~/markLab/gallery/tmp/b2.env --dry-run
node tools/b2-check/check.mjs --env ~/markLab/gallery/tmp/b2.env --report ~/markLab/gallery/tmp/b2-report.md
```

The key must be for the whole bucket, not restricted to one name prefix (the check writes under `check-<12 hex>/` at the
bucket's root), with `listFiles`, `readFiles`, `writeFiles` and `deleteFiles`. Without `deleteFiles` the checks still run,
but the cleanup cannot remove the versions it made.

The env file holds five lines (blank lines, `#` comments, `export` and quotes are allowed):

```
B2_ENDPOINT=s3.<region>.backblazeb2.com
B2_REGION=<region>
B2_BUCKET=<bucket>
B2_KEY_ID=<key id>
B2_APP_KEY=<application key>
```

Options:

- `--report <file>`: writes the same lines as markdown to a new file (mode 0600). An existing file is never overwritten.
- `--only <n|name>`: runs one check (`1`..`9` or `auth`, `put`, `payload-hash`, `range`, `presign`, `cors`, `multipart`,
  `misc`, `versions`). The cleanup still runs after it.
- `--origin <https origin>`: the `Origin` of the CORS check (default `https://example.invalid`). After a CORS rule is on the
  bucket, run `--only cors --origin https://<the viewer's origin>`.
- `--dry-run`: reads and checks the env file, prints the plan, and opens no connection.
- `--cleanup check-<12 hex>/`: removes everything under a prefix an earlier run left (it takes no other prefix).
- `--save-link <file> --env2 <file>` and then `--probe-link <file>`: the manual test of whether deleting a key ends its links
  (below).

Exit codes: 0 when nothing failed (UNCONFIRMED does not fail), 1 a FAIL, 2 refused before anything was sent, 130 Ctrl-C.

## What it never does

- It reads the env file (and a saved link) only when the file is a regular file, owned by you, with mode 0600 or stricter.
  It does not follow a symlink.
- It talks only to `B2_ENDPOINT`, which must match `^s3\.[a-z0-9-]+\.backblazeb2\.com$`, over https on port 443. It never
  follows a redirect: a 3xx is reported as it came.
- It writes, reads and deletes only under one fresh prefix `check-<12 random hex>/`. At the bucket level it only lists that
  prefix, plus one listing of the bucket root with `max-keys` 1, which prints no names. It uploads at most 12 MiB in a run
  (about 5.2 MiB is used). A name whose `.` or `..` segments would leave the prefix is refused.
- It never prints or writes the key id, the application key, a signature, a presigned address, the account id or an
  authorization header. Every output line passes through a redactor as a second wall. It prints status codes, error codes
  (only when a code is a plain word), a few named headers, the ETag form (never the ETag), timings and verdicts.
- The cleanup runs after every run: after a check that threw, after a guard that stopped the run, and after Ctrl-C (a second
  Ctrl-C stops the cleanup and prints the `--cleanup` command). It aborts every open multipart upload and deletes every
  version and delete marker under the prefix: those the listings show and those the run noted itself (the
  `x-amz-version-id` of each write and delete marker, the id of each upload begun), so a refused ListObjectVersions does not
  leave them. Then it shows from ListObjectVersions, ListMultipartUploads and ListObjectsV2 that the prefix is empty. A
  listing that is refused makes the cleanup UNCONFIRMED and names that listing.
- A 500 or 503 (B2's `503 SlowDown`) is sent once more after its `Retry-After` (at most 5 s), and the line says so.

## The checks

Assertions set the verdict. Records are only reported.

| # | Name | Asserted (FAIL when false) | Recorded |
|---|---|---|---|
| 1 | auth | ListObjectsV2 of the prefix answers 200 | whether the key can list the bucket root |
| 2 | put | a 3 KiB PUT (real SHA-256, `x-amz-meta-gcb-m`) answers 200; HEAD has Content-Length 3072 | ETag `md5` or `other`; the metadata returned or not |
| 3 | payload-hash | after a PUT with the right hash works, a PUT with a wrong `x-amz-content-sha256` is refused | its status and error code |
| 4 | range | `bytes=10-99` and `bytes=100-` give 206, the exact Content-Range and the right bytes; no Range gives 200 | a range past the end |
| 5 | presign | a 1-hour link gives 200; the same link plus an unsigned Range gives 206 and the exact Content-Range; a 7-day link (604800) works; a 2-second link works at once and is refused 4 s later | 604801 and 2592000 (B2's real maximum), B2's clock |
| 6 | cors | (informational) when CORS headers come back, a page can read Content-Range of a presigned ranged GET and the preflight allows the library's headers | the status and every `access-control-*` header of the preflight, the presigned ranged GET, a missing object, a bad signature and the listing |
| 7 | multipart | parts of 5 MiB and 100 KiB: ListParts sizes, the joined length (5 MiB + 100 KiB), a read across the boundary (206, exact); a second upload is listed alone under the prefix, then aborted (204) and gone | the ETag form (`-2 suffix` or not) |
| 8 | misc | Content-Type comes back as `application/octet-stream` | `If-None-Match: *` over an existing name (the app does not use it); the `Date` skew |
| 9 | versions | a DELETE by name hides: ListObjectsV2 no longer shows the name, ListObjectVersions still has its version | the delete markers |
| - | cleanup | the prefix is empty afterwards | what was removed |

UNCONFIRMED means the check could not tell. For example, its own test object could not be uploaded, a 2-second link was
refused at once, the server clock is 2 s or more behind so a link may not have ended yet, a listing was refused, or check 6
got no CORS headers at all (or no 206 for its ranged GET). No CORS headers is the expected result while the bucket has no CORS rule. Check 6 fails only when CORS headers come
back but a page still could not use them: Content-Range not exposed, or the preflight not allowing `range`,
`authorization`, `x-amz-date` and `x-amz-content-sha256`.

If a DELETE of a version is refused with 403 (the key has no `deleteFiles`, or the bucket has object lock), the cleanup
fails with plain words. It says how many versions remain and which prefix to remove (in the Backblaze website, or with
`--cleanup` and a key that has `deleteFiles`).

## Does deleting a key end its links?

1. Make a second, throwaway key for the same bucket and put it in its own 0600 env file (only `B2_KEY_ID` and `B2_APP_KEY`
   are needed).
2. `node tools/b2-check/check.mjs --env <b2.env> --env2 <throwaway.env> --save-link <link file>`. It uploads one 1 KiB
   object under a fresh prefix, makes a 24-hour link to it with the second key, checks that the link answers 200, and saves
   the link to a new 0600 file. The link is never printed. The object is kept, and the prefix is printed.
3. Delete the throwaway key in the Backblaze website.
4. `node tools/b2-check/check.mjs --probe-link <link file>`. It prints only the status the link gets now.
5. `node tools/b2-check/check.mjs --env <b2.env> --cleanup <the printed prefix>`, then delete the link file.

## What it cannot check

- A real browser. Check 6 reads headers the way a browser would judge them. A browser's own preflight, its Range rules and
  the viewer's service worker are not run.
- B2's native CORS rule names (`s3_get`, `s3_head`), and how a rule made through `PutBucketCors` is shown in the website.
- The error codes of a cap that is exceeded, two PUTs of one name close together, a signing region that differs from the
  endpoint's, and many or large parts (only two parts are sent).
- Whether deleting a key ends its links, except through the manual steps above.

## Tests

```sh
node --test 'tools/b2-check/test/*.test.mjs'
```

The tests make no network connection: every socket, name lookup and `fetch` is refused. They run the real script against
`test/fake-b2.mjs`, an in-process B2 reached through its own transport. It checks SigV4 from what arrived (its header-form
check is copied from `web/test/fake-s3.mjs` and taught payload hashes, and its presigned check is that fake's own). It keeps
versions and delete markers, does multipart and CORS, and has fault switches for each way B2 might misbehave. The fake keys
are made at runtime. One test runs the whole check through the real `node:https` transport, with `https.request` handing
each request to the fake.
