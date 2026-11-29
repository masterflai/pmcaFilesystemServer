# Photo browser and ZIP downloads (Phase B)

Version **0.3.1-phaseB** provides a self-contained photo browser at the camera's
displayed HTTP URL. No internet, CDN, or browser extension is needed. The old
HTML/filesystem browser is now at **`/legacy`**, including videos and files that
are not registered in Sony's photo catalog. The synchronizer endpoints and
filesystem modification-time semantics are unchanged.

## Install and use

Build the PMCA-installable signed variant with Java 8 and the existing SDK:

```bash
make apk-release-signed JAVA8_HOME=/usr/lib/jvm/java-8-openjdk ANDROID_SDK_ROOT=/path/to/android-sdk
pmca-console install -f app/build/outputs/apk/releaseSigned/app-releaseSigned.apk
```

Use the same signing key as your installed version. Start normal Wi-Fi or Wi-Fi
Direct, join the camera network, and open the displayed URL on a computer or
phone. Modern browsers are required (Safari 15.4+ or current Chromium/Firefox).
The browser's requirements do not change the camera's Android minimum SDK 10.
Sony platform/API 1.1 hardware verification is still pending the NEX-5R test.

1. Choose capture dates and JPEG/RAW filtering. The date time zone is explicitly
   **this device's time zone** or **UTC**, not the camera's Android wall clock.
   Both displayed dates are inclusive; the request uses the start of the next
   calendar day as the exclusive upper bound, including local DST transitions.
2. Browse pages of 48 logical photos, newest first. RAW+JPEG pairs are one card
   with separate original-file checkboxes. Counts describe the current page;
   the provider's candidate count is not presented as an exact filtered total.
3. Tap/click a thumbnail for an on-demand JPEG preview, original-file sizes,
   separate JPEG/RAW selection, and individual original download links. A RAW
   preview is still a JPEG, not a developed RAW original. Missing thumbnails have
   a placeholder; missing previews do not prevent trying the originals.
4. Select individual originals or **Select this page**. Page selection follows
   the applied type filter. Selection and byte totals persist across result
   pages and filters, but not across a browser reload. **Clear selection** removes
   them. Changing filters cancels unfinished metadata/image work; already
   resolved selections remain.
5. Choose **Prepare ZIP downloads**, then download each numbered part separately.
   Wait for the browser to finish one download before starting the next.

On iPhone, use Safari's Downloads, open the ZIP in Files, then tap it to extract.
Have free space for both the ZIP and extracted originals plus working headroom.
Extraction does not import into Photos, and RAW viewing depends on iOS/device
support. Keep the camera application open throughout downloads.

## Why camera-streamed archives?

Browser-side ZIP creation is possible in modern JavaScript. A conventional
JSZip/Blob approach, however, can hold gigabytes of originals/archive in phone
memory. Direct-to-disk browser streaming is not uniformly available in Safari.
Here, the browser downloads an ordinary attachment, while the camera streams
originals sequentially through small buffers. There is no full archive in
browser or camera memory and no temporary ZIP on the card.

The writer uses the old Java runtime's DEFLATED mode at **level 0**, with data
descriptors: no compression effort, CRC pre-scan, or ZIP64 dependency. Photos
usually compress poorly anyway. CRCs are computed during streaming. Archives
preserve `DCIM/folder/filename` paths so duplicate basenames do not collide.

### 0.3.1 streaming performance fix

The user reported ZIP downloads below 100 KB/s on A7II with 0.3.0, versus about
2 MB/s for individual originals. Old Android's `PipedOutputStream` implements
bulk writes as individual byte writes with per-byte synchronization/notification;
the desktop Java pipe used by host tests does not share this implementation.
Version 0.3.1 replaces that pipe with a bounded 32 KiB ring buffer using bulk
array copies. The buffer size, ZIP compression level, HTTP handling, and archive
limits are unchanged. Waiting writers/readers wake on data, space, completion,
failure, or cancellation without timed polling. CRC and ZIP framing still use
the camera CPU; improved on-camera throughput is not yet measured.

To compare, download the **same large original** individually and in a ZIP
containing only that file, over the same connection, one at a time. Wait for
gallery image requests to finish first. Compare transfer rates, extract the ZIP
and verify its bytes, then cancel another ZIP and retry to check cleanup. Report
both rates and the file size; many-file ZIP startup also includes native metadata
validation, which this pipe change does not optimize.

Each part is capped at **200 files** and **1 GiB (1,073,741,824 bytes) of original
data**. ZIP headers and level-0 deflate framing make the downloaded ZIP slightly
larger. These are conservative implementation limits, not measured camera/iOS
capacity claims. Oversized individual files can be downloaded separately.
Only one producer per server instance can stream a ZIP at a time; another
request returns HTTP 409. No auth/session state or sync cursor is involved.

Requests contain native catalog IDs plus `image`/`raw`, not filesystem paths.
All files, canonical storage/DCIM containment, duplicates, count, and byte total
are validated before streaming. Removed files fail before download where
possible. Removal/read failure after headers interrupts the transfer; there can
be no reliable replacement HTTP error then. Discard incomplete ZIPs and retry
from the beginning. ZIP range/resume is not supported. Do not modify/eject the
card while browsing/downloading. Disconnect closes the pipe and original file.

**Security is unchanged:** no login or TLS, and the legacy server still exposes
the camera filesystem. The new endpoints' path validation is not a server-wide
filesystem restriction. Use trusted private networks only.

## HTTP additions

- `GET /`, `/gallery.js`, `/gallery.css`: packaged, allowlisted static assets.
- `GET /legacy`: previous generated HTML browser.
- `GET /api/v1/original?id=7&kind=image`: native-resolved original attachment;
  `kind=raw` selects the RAW original. Existing `/api/v1/download?path=...` stays
  unchanged for synchronizers.
- `GET /api/v1/photos.zip?files=7%3Aimage%2C7%3Araw`: streamed ZIP attachment.
  `files` is a comma-separated list of `id:kind` tokens, at most 6,000 decoded
  characters / 200 originals. Only GET is accepted (including no HEAD streaming).
  Responses: 400 invalid/duplicate/oversized selection, 404 missing original,
  409 busy, 503 native API unavailable, 500 storage read failure before streaming.

The frontend loads thumbnails lazily with two queued requests at a time and
revokes image object URLs on page changes. A preview adds at most one separate
image request. Old page responses cannot replace newer filter results. Original
data is never fetched into JavaScript to build bundles.

## Local verification

```bash
make test-unit
make test-gallery
# Optional real browser checks, with Playwright installed outside the repository:
npm install --prefix /tmp/opencode/pmca-browser-tests playwright
NODE_PATH=/tmp/opencode/pmca-browser-tests/node_modules make test-gallery-browser
# Set CHROMIUM=/path/to/chromium if needed.
# Optional: install Playwright WebKit and its host libraries, then set WEBKIT=1.
```

Host Java tests cover original/asset routes, exact archive extraction for 100
files including duplicate basenames, invalid selections, preflight 1 GiB
boundaries using sparse files, and disconnect/busy cleanup. Additional Java tests
cover repeated ring-buffer wraparound,
large-original CRC validation, EOF/error propagation, interruption, bounded-buffer
backpressure, and waking readers/writers on close. Node tests cover
time-zone/DST conversion, escaping, and byte/count splitting. Automated Chromium
desktop (1366×900) and phone (390×844) checks use a 452-photo fixture and cover
paging, selections, on-demand preview/original links, multipart download
controls, obsolete filters, missing thumbnails, empty/error states, and narrow/
landscape phone overflow. WebKit could not run locally because host libraries
were missing; Chromium phone emulation is not an actual iPhone Safari test. The
browser download fixture is not a real camera archive; archive integrity is
tested separately in Java. Local tests cannot establish camera performance or
actual iPhone Files extraction.

### Camera acceptance checklist (still required)

- A7II: browse JPEG-only, RAW-only, and paired photos; compare capture dates and
  UTC/local boundaries against known shots, including portrait/landscape.
- Computer and iPhone Safari: filter rapidly, page back/forward, retain
  selections, open previews, download both original kinds; try phone landscape.
- Download/extract a small ZIP, a representative hundred-file set, then a
  near-limit part. Compare extracted original bytes or hashes to the SD card.
  Confirm Files extraction and available phone space; record iOS/browser version.
- Disconnect during ZIP transfer and retry after reconnecting. Confirm the busy
  guard clears and the camera remains responsive. Watch memory and transfer time
  before treating the 1 GiB cap as practical on a specific body.
- Run the existing Python sync client concurrently; verify its singleton cursor
  and mtime filtering are unaffected. Repeat exit/reopen in both Wi-Fi modes.
- Run the same workflow on the NEX-5R before claiming Sony API 1.1 compatibility.
