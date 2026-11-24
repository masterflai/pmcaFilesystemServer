# Phase A: native photo HTTP API and computer utility

The first Phase A implementation adds **photo catalog queries, original-file
resolution, thumbnails, and previews** to the main filesystem-server app. It
does not include the Phase B browser interface or ZIP downloads.

The native operations were proven by the A7II probe, and the integration has
host-side tests. **The integrated HTTP version still needs an A7II test. Sony
platform 1.1 remains unverified until the NEX-5R run.** Only older image API
entry points are used; newer shared/video provider classes are not required.

## Build and install the main app

```bash
make apk-release-signed \
  JAVA8_HOME=/usr/lib/jvm/java-8-openjdk \
  ANDROID_SDK_ROOT="$HOME/Android/Sdk"
```

Output: `app/build/outputs/apk/releaseSigned/app-releaseSigned.apk`, version
**0.2.3-phaseA**. This is the main app, not PMCA Media Probe. Install with your
usual PMCA workflow, or:

```bash
pmca-console install -f app/build/outputs/apk/releaseSigned/app-releaseSigned.apk
```

If replacing an existing main-app installation, use the same signing key as
before. Do not uninstall it automatically to work around a signing mismatch.

Launch the app's usual Wi-Fi or Wi-Fi Direct mode and note its displayed URL.
Use a private/trusted network: the existing server is still unauthenticated and
exposes its legacy filesystem routes.

## Query from the computer

Python **3.7 or newer**, standard library only. Fetch one page without resolving
filenames or downloading image data:

```bash
python3 tools/camera_photos.py --base-url http://camera-ip:8080 --limit 10
```

Query a complete date range (start inclusive, end exclusive):

```bash
python3 tools/camera_photos.py --base-url http://camera-ip:8080 \
  --from 2026-11-06 --to 2026-11-24 --all
```

Date-only values mean **UTC midnight**. To select local shooting days, supply
explicit timezone offsets; do not infer the camera timezone from its Android
clock. For example, for a UTC-05:00 day:

```bash
python3 tools/camera_photos.py --base-url http://camera-ip:8080 \
  --from 2026-11-23T00:00:00-05:00 --to 2026-11-24T00:00:00-05:00 --all
```

Inspect original filenames and save a few renditions:

```bash
python3 tools/camera_photos.py --base-url http://camera-ip:8080 \
  --kind raw --limit 5 --details \
  --save-thumbnails ./camera-test/thumbs --save-previews ./camera-test/previews
```

The utility prints UTC capture times, JPEG/RAW flags, page headers, and a summary.
`--details` also prints existing original paths, sizes, filesystem mtimes, and
download URLs. It does not download originals unless you separately use those
URLs or the existing sync client. Details and previews are deliberately opt-in:
the probe measured tens of milliseconds for each filename lookup and roughly
half a second for each preview.

`--kind image` selects entries containing a JPEG; `--kind raw` selects entries
containing RAW. **Pairs match either filter and remain one logical photo**.
Their detail response contains both existing original files. With `--all`, the
utility follows all pages and saves requested renditions for every returned
photo, which may take time. Without `--all`, only one page is fetched.

Equivalent Make target:

```bash
make camera-photos CAMERA_BASE_URL=http://camera-ip:8080 \
  PHOTO_ARGS='--from 2026-11-06 --to 2026-11-24 --all'
```

No sync cursor is created, force-replaced, consumed, or closed. The utility
checks response formats, date/kind filters, newest-first ordering, duplicate
IDs, and page progress. Errors exit nonzero. Saved JPEGs use temporary files
then replacement; failed downloads do not replace an existing output file.

## HTTP contract

| GET route | Query parameters | Result |
| --- | --- | --- |
| `/api/v1/photos.txt` | `captured_from`, `captured_before`, `kind`, `offset`, `limit` | Bounded native catalog page. |
| `/api/v1/photo.txt` | Required numeric `id` | Current filesystem metadata for one photo's existing JPEG/RAW originals. |
| `/api/v1/thumbnail` | Required numeric `id` | Native JPEG thumbnail. |
| `/api/v1/preview` | Required numeric `id` | Native JPEG preview, falling back to a thumbnail if the larger rendition is unavailable. |

The two `.txt` routes also accept extensionless aliases. All new routes require
GET; other methods return 405. Bad parameters return 400, missing items/images
404, read/validation failures 500, and unavailable native APIs 503. The new
responses use `Cache-Control: no-store` to avoid retaining stale card identities.

`captured_from` and `captured_before` are UTC Unix epoch milliseconds. Omitted
bounds are unrestricted; equal bounds produce an empty range. `limit` defaults
to 100 and must be 1–500; `offset` starts at zero and must be nonnegative.

Photo list, with literal tabs between record fields:

```text
# pmca-photos v=1 count=1 catalog_count=452 has_more=1 next_offset=1 format=tsv fields=id,captured_at,jpeg,raw
2532	1795469647000	1	1
```

Follow `next_offset` with the **same filters** when `has_more=1`. It is a native
candidate-row position, not a count of emitted records; kind filtering may skip
rows. `next_offset=-1` means exhausted. Each request opens and closes its own
native cursor, so retrying a page does not consume global state.

This is **not an immutable snapshot**. Avoid taking/deleting photos or swapping
cards while paging; start again from zero after a catalog change. Tied capture
times follow native-provider order. Do not use catalog IDs as durable sync IDs.
An ID identifies a photo in the currently mounted catalog, not a particular
original file across cards or catalog rebuilds.

`catalog_count` is the native candidate count **before** application-side kind
and defensive date checks, not a final matching-photo or original-file count.
Date predicates are submitted to Sony's provider. If it rejects selection with
`IllegalArgumentException`, the implementation retries a native catalog query
without selection and filters rows in application code. Rows are also checked
when selection succeeds, so a provider ignoring predicates cannot return
out-of-range photos. There is no application-side filesystem traversal or
whole-inventory array in this browsing path; provider performance is still
device-dependent.

Original-file details use the existing sync record body:

```text
# pmca-photo v=1 id=2532 captured_at=1795469647000 count=2 format=tsv fields=path,mtime,size,kind encoding=backslash
/storage/sdcard0/DCIM/100MSDCF/_DSC7915.JPG	1795451646000	5701632	image
/storage/sdcard0/DCIM/100MSDCF/_DSC7915.ARW	1795451646000	49348608	raw
```

Backslash/tab/CR/LF escaping matches the sync API. Paths are derived only from
native metadata and canonicalized under DCIM. Missing originals are omitted;
404 is returned if no originals remain. Use the existing URL-encoded
`/api/v1/download?path=...` endpoint for original bytes.

Capture timestamps and filesystem mtimes are intentionally **not substituted
for one another**. Existing `/api/v1/cursor/*`, `/api/v1/file.txt`, download
semantics, the Python sync client, and the old HTML root remain unchanged. The
legacy sync inventory still uses its filesystem scanner, including video/other
files not covered by this photo API. Video native queries remain separate work.

Renditions are generated only on demand, with native calls serialized within
the photo component. No rendition files or persistent cache are written on the
camera. Returned arrays are checked for JPEG signatures and an 8 MiB ceiling;
the native API allocates them before that check. There is no full RAW decoder.

## Diagnosing an immediate startup exit

Version 0.2.1 fixed **crash-report capture**. The existing uncaught-exception
handler writes the exception
then exits the process. Previously the main app used the long folder name
`pmcaFilesystemServer`, which failed on the tested camera, losing the report.

The main app now appends crash reports to **`PMCAFS/LOG.TXT`** under the external
storage root, using short uppercase names like the successful probe. It also
logs the original error to Android logcat before attempting the SD write, and
includes the app version in uncaught-exception reports.

The A7II trace then identified a null `wifiDirectManager` at
`setDirectEnabled(true)` during `WifiDirectActivity.onResume`. The application
context's Sony service lookup had returned null. Version **0.2.2** uses activity
context lookup, matching PMCADemo, and checks for a missing service before
registering receivers or enabling Wi-Fi. Pausing a screen whose startup was
skipped no longer attempts to unregister receivers or disable the missing
service. If lookup still returns null, the screen says to use normal Wi-Fi
instead of throwing a null-pointer exception. Successful Wi-Fi Direct operation
after the context change still requires a camera test.

The subsequent A7II test still returned a null legacy service with activity
context. Version **0.2.3** therefore adds a separate newer `wifip2p` path, while
preserving the legacy service for older cameras. It waits for Wi-Fi/Direct/P2P
readiness and group information before starting HTTP and displaying credentials.
See [Wi-Fi Direct modes and testing](wifi-direct.md) for details. The new radio
path still needs an A7II test; the null guard alone was not a connectivity fix.

If Wi-Fi Direct still fails:

1. Install this updated main APK, launch normally, then reproduce the Wi-Fi
   Direct exit once.
2. Retrieve `/storage/sdcard0/PMCAFS/LOG.TXT` using a card reader or the working
   normal-Wi-Fi server's filesystem route. Use the actual SD path if different.
3. If adb is already enabled, either pull the file or collect Android logging:

   ```bash
   adb pull /storage/sdcard0/PMCAFS/LOG.TXT ./wifi-direct-crash.txt
   adb logcat -d -v time pmcaFilesystemServer:E '*:S' > wifi-direct-logcat.txt
   ```

Share the on-screen message, or the latest exception block including its stack
trace if the app still exits. If PMCADemo is
available, note whether its Wi-Fi Direct mode works on the same camera: the
server uses the same family of private Sony APIs. A missing service now produces
an on-screen error rather than a crash report, so there may be no new exception
in the file in that case. Host lifecycle tests verify context selection and
safe missing-service resume/pause paths using the mock Android jar, not actual
radio/network behavior.

## Suggested A7II validation

1. Run a small unfiltered query, then `--all --limit 25` to exercise paging.
   On the unchanged test card, expect 452 logical entries, not 895 rows.
2. Test a tight date range with explicit timezone offsets, then adjacent ranges
   to check inclusive start/exclusive end, including photos sharing timestamps.
3. Fetch `--details` for paired and RAW-only entries; verify the paths and open
   original download URLs for selected files.
4. Save thumbnails/previews, including RAW-only photos; check content visually.
5. Run the existing `camera-probe`/`camera-sync` flow while querying photos to
   verify that the singleton cursor is unaffected.
6. Repeat on the NEX-5R before declaring Sony platform 1.1 supported. Keep its
   result separate from the A7II result.

Host checks:

```bash
make test-unit JAVA8_HOME=/path/to/java8 ANDROID_SDK_ROOT=/path/to/android-sdk
make test-tools
```

Java tests exercise native-cursor adapters using fixture cursors, original-path
validation, and HTTP handlers with a fake native source. Python tests use a local
HTTP fixture server. Neither replaces camera/firmware testing.

See [OpenAPI](openapi.yaml), [A7II probe evidence](media-probe-results-a7ii.md),
and the [implementation plan](sony-media-web-app-plan.md).
