# Compatibility with the pr-4 web interface

## Verdict

**Not compatible as a drop-in frontend or wholesale server replacement.**
The synchronizer API and the new browser UI have different HTTP contracts.
They can coexist because their API routes do not collide, but that requires
integrating the UI's assets, handlers, dependencies, and Android initialization
while preserving `/api/v1`. No such integration is present in this checkout.

Compared revisions:

- Local synchronizer: `231f64c65303cafb3664519428c5d4ac9531b162`.
- Upstream [`pr-4`](https://github.com/schnatterer/pmcaFilesystemServer/tree/pr-4):
  `b35ee70398d01b84fcdfb904eaa6f7dbef0e210d` (“POC for writing JS tests.”).
  Links below are pinned to this revision so later branch changes do not alter
  the basis of this assessment.

See [synchronizer progress and API reference](synchronizer-api.md) for the local
implementation and limitations.

## What the browser actually requests

The interface does **not** use `/api/v1`. Its contracts are defined by upstream
[`loader.js`](https://github.com/schnatterer/pmcaFilesystemServer/blob/b35ee70398d01b84fcdfb904eaa6f7dbef0e210d/app/src/main/js/loader.js),
[`modal.js`](https://github.com/schnatterer/pmcaFilesystemServer/blob/b35ee70398d01b84fcdfb904eaa6f7dbef0e210d/app/src/main/js/modal.js),
[`download.js`](https://github.com/schnatterer/pmcaFilesystemServer/blob/b35ee70398d01b84fcdfb904eaa6f7dbef0e210d/app/src/main/js/download.js),
and its
[`HttpServer.java`](https://github.com/schnatterer/pmcaFilesystemServer/blob/b35ee70398d01b84fcdfb904eaa6f7dbef0e210d/app/src/main/java/info/schnatterer/pmcaFilesystemServer/HttpServer.java).

| Browser requirement in pr-4 | Current checkout | Compatibility |
| --- | --- | --- |
| `/` serves the asset-based gallery; `/assets/...` serves JS/CSS/icons/fallback image. | `/` generates the original HTML file list; no UI assets or asset-serving handler exist. | No gallery bootstrapping. Copying assets alone is insufficient. |
| `GET /api/meta.do` → JSON `{brand, model, log}`. | `/api/v1/hello.txt` is text and omits the log path. `/api/meta.do` falls through to filesystem serving. | Missing route and incompatible payload. |
| `GET /api/list.do?type=image,raw,video` → JSON array, newest mtime first. Each entry has `name`, `size`, `date`, `file`, `preview`, `type`, `thumbnail`. | Cursor create/poll/page flow returns unsorted TSV `path,mtime,size,kind`; supports only one kind or all. | Different route, format, lifecycle, filtering, ordering, and fields. |
| `GET /thumbnail.do?f=<path>` → JPEG thumbnail (RAW/JPEG extraction or video fallback). | No thumbnail extraction or endpoint. | Gallery thumbnails fail. |
| `GET /api/exif.do?f=<path>` → JSON with `Name`, `LastModified`, `success`, optional `preview`, and EXIF fields. | `/api/v1/file.txt` returns only cheap filesystem metadata. | Modal metadata and RAW preview behavior are missing. |
| Direct absolute file URLs for previews, individual downloads, and browser-generated ZIPs. | Unknown routes still delegate to `SimpleWebServer` rooted at `/`. | This existing file-download mechanism is retained for readable files. It does not make the rest of the UI compatible. |
| Debug cross-origin fetch support. | No equivalent `Access-Control-Allow-Origin` response header is added locally. | A separately hosted UI also needs CORS handling; same-origin hosting avoids this issue. |

The list entry shape expected by the gallery looks like:

```json
{
  "name": "DSC01234.ARW",
  "size": 24891234,
  "date": 1719850000123,
  "file": "/storage/sdcard0/DCIM/100MSDCF/DSC01234.ARW",
  "preview": "/storage/sdcard0/DCIM/100MSDCF/DSC01234.ARW",
  "type": "raw",
  "thumbnail": "/thumbnail.do?f=/storage/sdcard0/DCIM/100MSDCF/DSC01234.ARW"
}
```

`date` and the sync API's `mtime` are both epoch milliseconds, `file` corresponds
to `path`, and `type` largely corresponds to `kind`. Thus some metadata can be
mapped, but this alone cannot supply thumbnails or EXIF. The modal chooses a
RAW preview using EXIF endpoint output (matching JPEG or thumbnail).

## Source/build integration conflicts

The two versions overlap in more than HTTP payloads:

1. **Server lifecycle and root route.** Local `HttpServer()` has no context;
   upstream requires `HttpServer(Context)` to read packaged assets. Local
   `WifiActivity` and `WifiDirectActivity` construct the no-argument server.
   Bringing in the upstream constructor requires updating those callers. Choose
   which root UI to serve; both implementations cannot own `/` unchanged.
2. **Scanner signatures.** Upstream server code uses
   `FilesystemScanner.getFileOnExternalStorage(Collection<String>)` and the
   `jpegFormats`, `rawFormats`, `videoFormats` sets. The current compatibility
   scanner has none of these; it exposes three kind-specific methods backed by
   `CameraFileKind`. Combining the files without adaptation will not compile.
3. **Dependencies and generated assets.** Upstream
   [`app/build.gradle`](https://github.com/schnatterer/pmcaFilesystemServer/blob/b35ee70398d01b84fcdfb904eaa6f7dbef0e210d/app/build.gradle)
   adds `metadata-extractor:2.14.0`, the Gradle Node plugin, Node 12.18.3,
   npm asset copying, webpack, and JS/Android test dependencies. The current
   build has none of these frontend/EXIF additions. Copying Java or HTML alone
   does not produce a working APK. Preserve local `releaseSigned` support when
   integrating build configuration.
4. **Wholesale replacement loses synchronization.** Upstream's server has no
   `/api/v1` routes or singleton cursor. Replacing the local server with it
   breaks the supplied Python client, even if the gallery then works.

Both branches use NanoHTTPD 2.3.1 and the same Android SDK baseline, so there is
no obvious framework-version conflict. This is not evidence that a merged APK
builds or works on a camera; dependency and runtime validation is still needed.

## Smallest coexistence approach

For an **unchanged pr-4 frontend**, keep the two contracts separate:

1. Preserve all local `/api/v1` handlers and cursor semantics for automation.
2. Integrate the upstream UI assets/build steps, context-aware asset serving,
   `/api/meta.do`, `/api/list.do`, `/api/exif.do`, and `/thumbnail.do` handlers.
   Reconcile scanner signatures and server initialization explicitly.
3. Serve the gallery at `/`; if manual HTML browsing must also be retained,
   give the old root handler a separate route. Keep direct file URLs working
   for the unmodified frontend, while recognizing their security implications.
4. Keep UI listing independent of the machine cursor. UI filter changes or
   refreshes must not create/close/consume the synchronizer's shared session.

The upstream list handler scans, sorts, and serializes the entire selected
inventory on each request. It is not bounded pagination; retaining it preserves
UI compatibility but not the sync API's bounded-response goal. On large cards,
test its memory use and latency, especially while synchronization is active.

An alternative is to rewrite the frontend to parse TSV and manage cursors, but
that is a larger frontend change, still needs thumbnail/EXIF services, and would
contend with the singleton unless that sharing problem is explicitly resolved.
Neither route is merely a URL rename or a TSV-to-JSON conversion.

## Verification and scope

This review compared the actual pinned upstream Java/JavaScript/build sources
against the local implementation, not just their READMEs. Upstream has API and
UI tests, including JSON list, EXIF, and thumbnail expectations; these were
inspected but not run against a merged tree. The current checkout contains no
checked-in automated tests for the new sync implementation.

A temporary host-side harness compiled the current `HttpServer`,
`CameraFileIndex`, `CameraFileEntry`, `CameraFileKind`, and `FilesystemScanner`
against the real NanoHTTPD 2.3.1 jars, with minimal external-storage, device-info,
and logger stubs. It called `serve()` with synthetic request sessions and a
four-file temporary storage fixture. **All 19 assertions passed**, confirming:

- Hello advertises limits 100/500; create requires POST; multi-kind input fails.
- Default listing includes three media files and excludes a text file;
  `kind=all` includes all four.
- A second live cursor returns `409`; `/api/v1/files.txt` shares the consumed
  page position; close succeeds.
- API download returns exact fixture bytes; single-file metadata rejects an
  outside-storage path; the old root and direct filesystem downloads remain.
- `/api/meta.do`, `/api/list.do`, `/api/exif.do`, `/thumbnail.do`, and
  `/assets/js/main.js` each return `404` in this checkout.

These are handler-level checks, **not** a live-camera, Android-build, browser,
network/CORS, or merge test. No production code was changed for this review.
Before declaring an integration compatible, verify both the upstream UI tests
and sync lifecycle/download behavior, then exercise concurrent gallery browsing
and syncing on a camera with a realistically large card.
