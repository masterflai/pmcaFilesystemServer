# Native Sony media probe (A7II first, NEX-5R later)

This is a **separate diagnostic application**, named **PMCA Media Probe**, with
package `info.schnatterer.pmcaMediaProbe`. It does not replace the filesystem
server. It is not the new gallery or the synchronizer integration.

Recorded camera results: [A7II, firmware 4.01, probe 0.2](media-probe-results-a7ii.md).

It reads Sony's catalog and a small sample of native thumbnails/previews. Its
only intentional writes are its own report and JPEG rendition copies under
`<SD-card-root>/PMCAPROB/RUN00001/` (incrementing the run number). It does not request camera
capture, database update, deletion, settings changes, or network access. As with
other unofficial PMCA apps, runtime compatibility still needs camera testing.

Version **0.2-probe** uses uppercase 8.3-compatible output names throughout:
`PMCAPROB/RUN00001/REPORT.TXT`, `T0000001.JPG` for a thumbnail, and
`P0000002.JPG` for a preview, for example. This addresses a suspected short-name
restriction: the A7II could create PMCADemo's `PMCADEMO` folder but rejected the
first probe's longer folder names. Each run gets an unused directory; existing
reports are not overwritten. Report lines map the short JPEG names to sample IDs.

## Build using Make

Requirements are the same legacy build toolchain as the main project:

- Java **8** (not the default Java 11/21 installation).
- Android SDK platform **23** and build tools **28.0.3**.
- Internet access for the Gradle wrapper and Maven/JitPack dependencies on the
  first build; SDK licenses accepted using the normal SDK tools.

From the repository root, set the paths for your machine:

```bash
make apk-media-probe \
  JAVA8_HOME=/usr/lib/jvm/java-8-openjdk \
  ANDROID_SDK_ROOT="$HOME/Android/Sdk"
```

Alternatively set `JAVA8_HOME` and `ANDROID_SDK_ROOT` in a local `.env` file.
The APK is:

```text
media-probe/build/outputs/apk/release/media-probe-release.apk
```

This release variant uses the local Android debug signing key, retains the
Android API 10 minimum, and is not marked `testOnly`. Sony-PMCA-RE documents
acceptance of both debug and release certificates; a special SPK conversion
is not required for its APK installer. Actual acceptance on your camera is part
of the test, not something a desktop build can prove.

Optional host tests:

```bash
make test-media-probe \
  JAVA8_HOME=/usr/lib/jvm/java-8-openjdk \
  ANDROID_SDK_ROOT="$HOME/Android/Sdk"
```

These check date comparison/range checking, media-category classification,
short output names, and preservation of previous runs,
not Sony's proprietary runtime behavior.

## Install through Sony-PMCA-RE

Use the custom-APK installer in your PMCA GUI version, or the command line:

```bash
pmca-console install -f media-probe/build/outputs/apk/release/media-probe-release.apk
```

If running Sony-PMCA-RE from its source checkout, use its script instead:

```bash
python3 /path/to/Sony-PMCA-RE/pmca-console.py install \
  -f /absolute/path/to/pmcaFilesystemServer/media-probe/build/outputs/apk/release/media-probe-release.apk
```

Connect the camera over USB in a mode supported by your usual PMCA installation
workflow and follow the installer prompts. Do not use firmware updater or
service/tweak commands for this test. The normal application installer suffices.

## Run on the A7II

1. Use a charged battery and insert a writable card. Preferably have a few
   camera-recorded JPEG-only, RAW-only, and RAW+JPEG shots. Photos on two dates
   help interpret catalog dates; an existing movie is useful but optional.
   There is no need to format the card, take thousands of photos, or change
   camera settings for the probe.
2. Disconnect the USB installer connection normally. Launch **PMCA Media Probe**
   from the camera's application menu.
3. Select **Run read-only media probe** using the center/enter button or touch
   controls where available. The app reports progress on screen.
4. Wait until the button says **Finished**, then inspect the report for **DONE**
   or an error. Errors for individual operations are recorded and the remaining
   probes continue where possible; DONE means the run finished, not that every
   operation succeeded. MENU/trash exits and requests cancellation.
   A native operation already in progress may not respond immediately.
5. Retrieve the report folder using a card reader, normal file transfer, or
   adb if already enabled. An optional adb command is:

   ```bash
   adb pull /storage/sdcard0/PMCAPROB ./pmcaMediaProbe-results
   ```

   Use the external-storage path printed on screen if it differs from
   `/storage/sdcard0`.
6. Send back **`REPORT.TXT`** and say whether the saved thumbnail/preview JPEGs
   open normally and show the expected pictures. You do not need to share your
   originals or rendition images. The report includes paths, filenames, dates,
   model, firmware, and platform revisions, but not the camera serial number.
   Redact personal filenames if needed, keeping extensions and relative mapping
   consistent.

If the app exits or stalls, keep the partial `REPORT.TXT`: each operation's
`BEGIN` line is flushed before the call, which helps identify the failing API.
If no report directory exists, share the on-screen error. There is no automatic
upload or log collection from the camera. Version 0.2 also prints storage-root
status and includes parent-directory status in creation errors; share those
details if the short-name build still cannot create its output directory.

## What the report establishes

- Camera model/firmware, separate Sony hardware/API revisions, Android version,
  timezone, and run time.
- Image catalog columns/count, newest-first order, raw native date values, and
  timings. If explicit ordering throws, default-order listing is tried so other
  capabilities can still be tested.
- Provider-side date selection: a known nonempty inclusive range and an empty
  half-open range. Returned rows are checked instead of treating an accepted
  query as proof the provider honored its selection.
- JPEG/RAW/pair flags and native identity-to-file mapping, including existence,
  size, and mtime of selected file candidates; no recursive filesystem scan.
- Native `getImageInfo(path).getThumbnail()` and
  `AvindexGraphics.getScreenNail(path)` results, with JPEG signatures, header
  dimensions, timings, and saved copies for visual inspection.
- Optional video catalog availability and up to three example entries. Video
  thumbnails/playback are not tested.

Limits: up to **5,000 catalog rows** are inspected, with at most three rendition
samples per category (12 total). A range exceeding the row limit is reported
incomplete, not supported/verified. Categories absent from those inspected rows
remain untested. Returned rendition arrays over 8 MiB are not saved; native APIs
allocate their return arrays before this size check. JPEG dimensions are read
without allocating full decoded bitmaps; please visually inspect saved images.

An A7II result verifies only its own firmware/platform. Repeat the same build on
the borrowed **NEX-5R** later, checking that its firmware reports platform 1.1
(the framework table lists firmware 1.02 or newer for that upgrade). Do not
change the borrowed camera's firmware as part of this test without its owner's
agreement. This diagnostic build is deliberately testing compatibility, not
asserting it in advance.

References: [implementation plan](sony-media-web-app-plan.md),
[Sony-PMCA-RE installation documentation](https://github.com/ma1co/Sony-PMCA-RE),
[OpenMemories platform table](https://github.com/ma1co/OpenMemories-Framework/blob/f8df350/docs/Cameras.md).
