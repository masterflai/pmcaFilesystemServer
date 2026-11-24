# Synchronizer progress and current API

Reviewed local commit `231f64c65303cafb3664519428c5d4ac9531b162`.
See also [compatibility with the pr-4 web interface](pr-4-compatibility.md).

## Progress in jad7's fork

The local `origin` is `git@github.com:jad7/pmcaFilesystemServer.git`.
The three synchronizer-related commits below are recorded under the author name
**Ilya Krokhmalyov**; “jad7's work” here refers to these changes in that fork,
not a separately verified mapping of the author's name to a GitHub account.

| Commit | Delivered | Status at current HEAD |
| --- | --- | --- |
| [`6e4f488`](https://github.com/jad7/pmcaFilesystemServer/commit/6e4f488d2ba6a1ec6ff50389326192af25c8c6c7) — Add sync API docs and status endpoint | Initial working text API, background full-storage index, sorted/token-based pagination, per-file metadata/download, OpenAPI contract, and build helpers. | The API foundation remains, but the full index and token pagination were superseded. |
| [`cd125d2`](https://github.com/jad7/pmcaFilesystemServer/commit/cd125d2dbb648c7be6525fa7c6bb864fc9c49a7b) — Add singleton cursor sync API and live adb tools | Explicit create/status/page/close lifecycle; background filtered scan; compact parallel arrays; cancellation and expiry; storage-root validation for single-file access; Python HTTP client and live probe; adb/install helpers. | This is the current camera-side architecture. |
| [`231f64c`](https://github.com/jad7/pmcaFilesystemServer/commit/231f64c65303cafb3664519428c5d4ac9531b162) — Add camera sync client and media-only default cursor | Local-directory downloader, TSV parsing, skip-existing logic, temporary-file downloads, and media-only default listing. | Implemented, including `make camera-sync`. |

This is a working synchronizer **API and basic download client**, not just a
proposal. However, a persistent sync database, discovery, content deduplication,
automatic retries, and Immich import are not implemented. The intended split is
still lightweight camera metadata/downloads versus local-server sync decisions
and library integration. The README's “Planned”/“Proposed” headings understate
what the code already implements.

## Implementation structure

All Java paths below are under
[`app/src/main/java/info/schnatterer/pmcaFilesystemServer/`](../app/src/main/java/info/schnatterer/pmcaFilesystemServer/).

| Component | Responsibility |
| --- | --- |
| [`HttpServer.java`](../app/src/main/java/info/schnatterer/pmcaFilesystemServer/HttpServer.java) | NanoHTTPD `SimpleWebServer`, port 8080, all interfaces; routes `/api/v1`, renders text/TSV, streams files, and preserves the old HTML root and filesystem fallback. |
| [`CameraFileIndex.java`](../app/src/main/java/info/schnatterer/pmcaFilesystemServer/CameraFileIndex.java) | Process-wide singleton cursor, iterative background directory walk, filters, packed metadata arrays, page position, status, cancellation, and expiry. Single-file lookup reads current filesystem metadata independently of the cursor. |
| [`CameraFileEntry.java`](../app/src/main/java/info/schnatterer/pmcaFilesystemServer/CameraFileEntry.java) | Path, modification time, size, and kind for a single-file result. |
| [`CameraFileKind.java`](../app/src/main/java/info/schnatterer/pmcaFilesystemServer/CameraFileKind.java) | Case-insensitive extension classification: `.jpg`/`.jpeg` → `image`, `.arw` → `raw`, `.mts`/`.mp4` → `video`, everything else → `other`. |
| [`FilesystemScanner.java`](../app/src/main/java/info/schnatterer/pmcaFilesystemServer/FilesystemScanner.java) | Compatibility helper for manual HTML browsing; scans separately for video, JPEG, and RAW. Not used for machine cursor pages. |
| [`CursorToken.java`](../app/src/main/java/info/schnatterer/pmcaFilesystemServer/CursorToken.java) | Leftover token encoder/decoder from the first design; no callers in the current implementation. It does not describe the current protocol. |

The Android baseline remains `minSdkVersion 10`, `compileSdkVersion 23`, and
NanoHTTPD 2.3.1. No database or content hashing is introduced on the camera.

## Current HTTP contract

Base URL: `http://<camera-ip>:8080`. Metadata responses are `text/plain`, not
JSON. Parameters are URL query parameters, including on POST requests; the
handlers do not parse a JSON/form request body.

| Method | Canonical route | Parameters | Result |
| --- | --- | --- | --- |
| GET | `/api/v1/hello.txt` | None | `200`: protocol, device brand/model, limits, capabilities. |
| POST | `/api/v1/cursor/create.txt` | `modified_after`, `prefix`, `kind`, `force` | `202`: scan started; `409`: active cursor exists without force; `400`: invalid filter/storage prefix. |
| GET | `/api/v1/cursor/status.txt` | None | `200`: current cursor state and counters, including idle/error states. |
| GET | `/api/v1/cursor/files.txt` | `limit` | `200`: next TSV page; `409`: cursor not ready/absent/closed/expired; `500`: cursor error. |
| POST | `/api/v1/cursor/close.txt` | None | `200`: cancel/close and release metadata arrays. |
| GET | `/api/v1/file.txt` | Required `path` | `200`: current metadata for one file; `400`: missing path; `404`: missing/outside-storage/non-file path. No cursor required. |
| GET | `/api/v1/download` | Required `path` | `200`: file bytes with MIME type and fixed length; `400`/`404` as above. No cursor required. |

Every canonical `.txt` route also accepts the same route without `.txt`.
`/api/v1/status[.txt]` aliases cursor status, and `/api/v1/files[.txt]` aliases
cursor pages. These are **aliases to the new lifecycle**, not backward
compatibility with the initial token-based protocol. Only create and close
explicitly enforce POST (`405` otherwise); other handlers do not enforce GET.

### Filters and limits

- `modified_after`: signed epoch milliseconds; accepts files with
  `mtime > modified_after` (strictly greater). Omitted/empty means no time filter.
- `prefix`: absolute path under Android's external-storage root. It is
  canonicalized and matched as an exact path or descendant, not an arbitrary
  filename prefix. Outside-root paths are rejected.
- `kind`: one of `image`, `raw`, `video`, `other`, `all`, case-insensitive.
  Omitted/empty includes image + raw + video, excluding other files. `all`
  includes other files too. Comma-separated selections are not supported.
- `force`: `1`, `true`, `yes`, or `on` replaces an existing live cursor
  (words are case-insensitive). Otherwise an active cursor yields `409`.
- `limit`: default **100**, maximum **500**, clamped to 1–500; malformed values
  use the default. Some existing README/OpenAPI examples still say `100,200`;
  [`CameraFileIndex.java`](../app/src/main/java/info/schnatterer/pmcaFilesystemServer/CameraFileIndex.java)
  and the hello response currently specify `100,500`.

### Wire formats

Hello response (device values depend on the camera):

```text
protocol,pmca-sync,1
device,Sony,ILCE-6000
limits,100,500
capabilities,text,cursor,status,singleton
```

Create/status/close and non-ready page responses use comma-separated key/value
lines. `cursor,1` is a constant marker, **not a unique session identifier**:

```text
cursor,1
status,ready
matched,245
scanned,9823
emitted,100
remaining,145
```

States are `idle`, `scanning`, `ready`, `closed`, `expired`, and `error`.
An error may add `error,<message>`. `scanned` counts visited regular files;
`matched` counts filtered files; `emitted` counts records consumed by page
requests; `remaining` is `max(matched - emitted, 0)`. Counts grow during scanning
and are retained when the session closes/expires/errors. A retained remaining
count after closure does not mean those records are still available.

A successful page starts with a comment header, followed by four tab-separated
columns: absolute `path`, `mtime` in epoch milliseconds, byte `size`, and `kind`.
The record below uses literal tabs:

```text
# pmca-sync cursor v=1 cursor=1 status=ready limit=100 count=1 has_more=0 matched=1 scanned=42 emitted=1 remaining=0 format=tsv fields=path,mtime,size,kind encoding=backslash
/storage/sdcard0/DCIM/100MSDCF/DSC01234.ARW	1719850000123	24891234	raw
```

Path escaping is `\\` for backslash, `\t` for tab, `\r` for CR, and `\n` for LF.
The single-file response uses `# pmca-sync file v=1` followed by the same record
format. Path is the identity: there is no separate ID or filename column.
URL-encode paths and filters in requests; TSV escaping is not URL encoding.

### Cursor lifecycle and limitations

1. Probe hello, then POST create with the desired filters.
2. Poll status until `ready`; handle error/expiry rather than continuing blindly.
3. GET pages until the header says `has_more=0`. Each successful request advances
   the **shared server-side position**. There is no next token or offset.
4. Compare metadata locally and download missing/changed files; optionally
   revalidate with `/file.txt` first.
5. POST close to release the inventory.

Important operational constraints:

- Only one cursor exists across clients. Creating with force, closing, or paging
  can interfere with another synchronizer. The supplied Python tools force
  replacement by default; use `--no-force` when sharing access.
- The whole filtered inventory is collected before the first page is available.
  Page sizes and session count are bounded, but array memory is **O(matched
  files)**, with no fixed total-entry cap. There is no sorting or persistent index.
- Lifetime is ten minutes from creation, not ten minutes of inactivity. Polling
  does not extend it; cleanup/state expiry is checked on cursor access. Exhausted
  cursors remain ready until close/expiry and return empty pages.
- A page is consumed before its response is received. Retrying a lost response
  gets the next page, not a replay; recovery requires a new scan and local
  deduplication. There is no durable resume across restart or expiry.
- Metadata is not an immutable filesystem snapshot. Files can change or vanish
  after listing. The API download handler does not implement HTTP Range/resume,
  checksums, or conditional download validation.
- Single-file API paths are canonicalized and restricted to external storage.
  This is **not server-wide protection**: the inherited filesystem browser and
  direct file routes still expose readable files outside that root. There is no
  authentication or TLS; use a trusted/private network.

## Local client and remaining work

- [`tools/camera_client.py`](../tools/camera_client.py): standard-library HTTP
  requests, query encoding, text/TSV parsing and unescaping, streaming downloads.
- [`tools/live_camera_probe.py`](../tools/live_camera_probe.py): prints hello,
  creates/polls a cursor, prints pages, and normally closes it. It is a live
  smoke-test utility, not a comprehensive assertion-based test suite.
- [`tools/camera_sync.py`](../tools/camera_sync.py): mirrors camera paths locally,
  skips existing files with equal size and mtime within one second, downloads to
  a temporary file then replaces the destination, and preserves mtime. Supports
  dry-run, overwrite, filtering, and full-time-range inventory. It does not
  persist a sync database, retry failures, or explicitly compare downloaded size
  against listing size before replacement.
- [`Makefile`](../Makefile): build/test/APK and adb helpers plus `camera-probe`
  and `camera-sync`; configuration template is [`.env.template`](../.env.template).

For a full media inventory rather than the client's default last-24-hours window:

```bash
python3 tools/camera_sync.py --base-url http://camera-ip:8080 \
  --dest-dir ./camera-media --all-files --no-force
```

`--all-files` disables only the time filter; add `--kind all` to include non-media.
The default stripped camera path prefix is `/storage/sdcard0`; use
`--strip-prefix` if the target camera reports a different storage path.

The existing [OpenAPI description](../docs/openapi.yaml) remains in `docs/`;
this report is in the requested `doc/`. Source code takes precedence where old
examples differ. No camera-side or Python automated tests are checked into this
checkout. Host-side handler checks performed for this review are described in
the [compatibility report](pr-4-compatibility.md#verification-and-scope); real
camera performance, Android builds, and end-to-end synchronization remain
unverified by this review.
