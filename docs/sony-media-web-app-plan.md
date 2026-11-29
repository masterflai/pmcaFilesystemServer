# Plan: Sony media API first, camera-served web app second

## Goal and scope

First provide Sony-backed file listing, thumbnails, and previews, supporting
Sony platform/API version **1.1 and later**. Then build a small camera-served
browser application for date-filtered browsing and downloading hundreds of
files, including a multiple-file ZIP download.

This is an implementation plan, not a statement that these features or API 1.1
compatibility have already been implemented or verified.

Current progress: Phase A HTTP integration and Wi-Fi Direct have been user-tested
on A7II; see [native photo API](native-photo-api.md). Phase B is implemented with
host/browser tests; see [photo browser](photo-browser.md) for limits and remaining
camera/iPhone acceptance checks. Platform 1.1 still requires the NEX-5R test.

Constraints:

- Sony platform/API 1.1 is not Android API level 1 or the remote camera HTTP API.
  Keep the existing Android minimum SDK 10 and conservative Java/runtime usage.
- Preserve the working `/api/v1` synchronizer and Python download client. Do not
  silently change timestamp meaning, file identities, or coverage.
- Use Sony's catalog for registered media rather than recursively scanning the
  card for every gallery query. Filesystem access is still needed to validate
  and stream originals and for explicitly unsupported catalog cases.
- Start with photos, including JPEG and RAW. Verify movie support separately;
  do not advertise it based solely on the existence of Sony video stubs.
- No RAW development, camera-side persistent index, cloud integration, or
  wholesale merge of pr-4 is required. Reuse only relevant, verified behavior.

## Phase A — Native media access, without a new frontend

### 1. Establish the API 1.1 compatibility baseline

1. Audit the pinned OpenMemories dependency (`f8df350`) and Sony stubs for the
   exact catalog, metadata, thumbnail, and preview methods needed.
2. Identify which methods and fields actually exist on platform 1.1. The presence
   of a method in the combined framework stubs does not prove old-device support.
   Avoid newer shared column classes or helpers just for convenience.
3. Record hardware revision, API revision, camera model, and firmware in a small
   diagnostic probe. Use the framework's separate hardware/API values rather
   than treating a platform version as a floating-point number.
4. Exercise the probe on a platform 1.1 camera or equivalent verified runtime,
   as well as the user's camera. Framework documentation lists NEX-5T and
   updated NEX-5R/NEX-6 as 1.1 examples; it lists A6000 as 2.4, so an A6000 test
   alone cannot establish minimum-version compatibility.

**Verify:** a recorded compatibility matrix for listing, dates, JPEG/RAW,
thumbnails, and previews. If no 1.1 test device/runtime is available, state that
limitation and do not claim verified 1.1 support.

### 2. Prove native queries, date semantics, and file mapping

1. Query registered images through `AvindexStore`, using the existing
   OpenMemories `MediaManager` as a reference. Test newest-first ordering and
   inspect the available date and file-identity columns.
2. Test whether provider-side start/end selection is supported on 1.1. Do not
   assume that arbitrary SQL expressions, LIMIT, or OFFSET are accepted.
3. If direct range selection is unavailable, evaluate a date-ordered catalog
   cursor: skip entries newer than the range and stop after crossing its lower
   bound. This avoids an application filesystem walk, but is not a promise that
   the provider performs an indexed range lookup.
4. Define gallery ranges as **capture/creation time**, with a documented
   inclusive start and exclusive end. Verify native units, UTC/local-time
   handling, and missing dates before converting browser inputs.
5. Keep existing `modified_after` behavior based on filesystem mtime. A capture
   date cannot safely be substituted for that synchronizer filter.
6. Map catalog entries to actual downloadable files. Check JPEG-only, RAW-only,
   RAW+JPEG pairs, duplicate basenames in different folders, deleted files, and
   files copied onto the card. Expand paired records into separate files when
   needed; do not lose RAW files by assuming one catalog row equals one file.
7. Inspect video coverage and document gaps. Retain explicit filesystem handling
   where the catalog cannot provide the current synchronizer's complete coverage,
   particularly `kind=other`; an empty catalog result is not itself an error.

**Verify:** compare native results with a known card inventory and known shooting
dates. Measure wide versus narrow date ranges and compare time/memory with the
current scanner. Close all cursors and streams; audit wrapper resource ownership
before creating an `ImageInfo` object for every image.

### 3. Integrate Sony-backed listing and image rendition endpoints

1. Add only the small native-media component needed by the server. Use the
   native catalog for media browsing; keep original file download separate.
2. Define a bounded listing contract with date range, media kind, predictable
   ordering, and a paging strategy proven to work on 1.1. Finalize endpoint names
   and encoding after step 2 rather than assuming the provider's paging features.
3. Keep browser queries independent of the synchronizer's singleton cursor.
   Browsing must not force-replace, close, or consume another client's session.
4. Provide thumbnail and preview routes using the verified Sony methods.
   Candidates include `ImageInfo.getThumbnail()` and `getPreviewImage()`, backed
   by native thumbnail/screennail facilities. Verify RAW support instead of
   assuming it from the wrapper signatures.
5. Return a thumbnail when a larger preview is unavailable; clearly report when
   neither exists. Do not send an entire ARW file labeled as a JPEG.
6. Validate requested identities and canonical storage paths, return correct
   image types and lengths, and close resources on completion or disconnect.
   Avoid pre-generating every preview or holding an unbounded image cache.
7. Update the OpenAPI description and Python probe for the new functionality.
   Reuse native listing inside the existing sync implementation only where its
   mtime semantics, per-file identity, and coverage can be preserved and tested.

**Verify:** automated handler tests plus real-camera checks for both date
boundaries, paging, RAW/JPEG pairs, missing images, invalid paths, and binary
thumbnail/preview decoding. Re-run the existing sync flow without the browser.
Check repeated requests for resource leaks and run the compatibility matrix.

**Phase A exit gate:** Sony-backed browsing, thumbnails, and previews work
without any new web app; sync behavior remains intact. Resolve or explicitly
report any 1.1 blocker before proceeding to frontend work.

## Phase B — Browser UI and multiple-file downloads

### 4. Serve a minimal, self-contained web application

1. Add packaged static assets and context-aware asset serving to `HttpServer`;
   update both Wi-Fi activity constructor paths as necessary.
2. Serve the new interface from the camera, with no CDN, external font, or
   internet connection dependency. Keep the old HTML view accessible through a
   separate route rather than deleting it.
3. Build a mobile-friendly page with date range, JPEG/RAW selection, result
   count, and explicit loading, empty, and error states. Do not display unknown
   totals as final counts or promise exact progress the provider cannot supply.

**Verify:** load from desktop browsers and iPhone Safari on a camera-only/private
network. Confirm original downloads and the Python client are unaffected.

### 5. Add gallery browsing and individual downloads

1. Fetch bounded metadata pages and show a paged gallery; simple pages are
   sufficient for hundreds of items and avoid unnecessary virtualization code.
2. Lazy-load thumbnails with low request concurrency. Fetch a larger preview
   only when an item is opened; never download all originals just to show cards.
3. Support selecting files, showing selected count/total bytes, and downloading
   an original. Clearly distinguish JPEG and RAW originals from JPEG previews.
4. Cancel obsolete requests when filters change, and ensure stale responses
   cannot replace the new results. Handle missing renditions with placeholders.

**Verify:** several hundred mixed files, repeated filter changes, portrait and
landscape photos, RAW-only shots, and concurrent use of the synchronizer. Measure
browser and camera responsiveness before adding caching or other optimizations.

### 6. Add a ZIP download suitable for iPhone Safari

1. Prefer a camera-streamed ZIP attachment, downloaded through the browser's
   normal download mechanism. Do not collect all originals into a JavaScript
   Blob/JSZip bundle: hundreds of RAW files can total several gigabytes.
2. Stream files sequentially with small buffers and low/no compression; already
   compressed photos/videos usually offer little benefit from expensive ZIP
   compression. Select an archive mode supported by the old Android runtime
   without requiring full-file buffering or a CRC pre-scan.
3. Validate a bounded selection before streaming, preserve safe relative paths
   so duplicate basenames do not collide, and reject outside-storage paths.
   Handle cancellation/disconnects and explain failures after a download starts.
4. Establish conservative byte-size limits through testing, and offer smaller
   batches for larger selections. Do not assume the old ZIP writer or iPhone
   supports every ZIP64 case. Avoid staging full archives on the camera's card.
5. Show Safari-friendly download status without claiming byte-level progress
   that a normal attachment navigation cannot report. Document that interrupted
   ZIP downloads initially restart; resumable ZIP downloads are not in scope.

**Verify:** download and extract a small archive, then representative hundred-file
and near-limit batches in iPhone Files. Compare extracted original bytes, test
duplicate names, and check available storage, camera memory, and disconnects.
Actual bytes matter more than file count: 200 files at 25 MB each is about 5 GB.

### 7. Finalize compatibility and user documentation

- Run the same listing/rendition regression tests on the oldest supported Sony
  platform and the user's camera, and test browser/sync coexistence.
- Record measured performance and supported media types, browser versions,
  archive limits, and any native-catalog omissions.
- Update setup/use instructions, the API contract, and the earlier compatibility
  reports to distinguish implemented behavior from the historical review.
- Keep the existing trusted-network warning: these changes do not add login,
  TLS, or server-wide filesystem access restrictions.

**Verify:** a documented end-to-end workflow: choose dates → browse thumbnails →
open a preview → select originals → download ZIP → extract on iPhone.

## iPhone ZIP extraction

Yes. Apple's [Files instructions](https://support.apple.com/en-us/102532) say to
find a ZIP in Files and tap it; Files creates a folder containing the extracted
contents. No separate extraction app is needed on supported iOS versions.

The expected workflow is Safari download → Files/Downloads → tap ZIP → open
the extracted folder. Extraction does not automatically import images into the
Photos library, nor does it make an unsupported RAW/video format viewable. The
phone needs space for both the archive and the extracted files, plus working
headroom. Include these points in the web app's download help.

## Primary implementation references

- [Pinned OpenMemories MediaManager](https://github.com/ma1co/OpenMemories-Framework/blob/f8df350/framework/src/main/java/com/github/ma1co/openmemories/framework/MediaManager.java)
- [Pinned OpenMemories ImageInfo](https://github.com/ma1co/OpenMemories-Framework/blob/f8df350/framework/src/main/java/com/github/ma1co/openmemories/framework/ImageInfo.java)
- [Pinned camera/platform compatibility table](https://github.com/ma1co/OpenMemories-Framework/blob/f8df350/docs/Cameras.md)
- [Current synchronizer implementation review](synchronizer-api.md)
- [pr-4 compatibility review](pr-4-compatibility.md)
