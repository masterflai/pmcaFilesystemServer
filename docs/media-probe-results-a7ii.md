# Native media probe results: Sony A7II

Evidence: the user-provided `tmp/REPORT.TXT` from **0.2-probe**, together with
the user's confirmation that the saved thumbnails and previews display correctly.
The raw report is a local test artifact, not a dependency of this document.

## Tested device and limits

| Property | Observed value |
| --- | --- |
| Model | ILCE-7M2 (A7II) |
| Firmware | 4.01 |
| Sony platform | Hardware revision 2, API revision 10 (2.10) |
| Android | 4.1.2, SDK 16 |
| Probe | 0.2-probe |
| Report output | `/storage/sdcard0/PMCAPROB/RUN00001/REPORT.TXT` |

This verifies the listed operations on this camera/firmware, **not platform
1.1**. Repeat the probe on the borrowed NEX-5R to establish the older baseline.

## Confirmed photo capabilities

| Test | Result |
| --- | --- |
| Query image catalog | 452 entries; query/count reported in 83 ms. |
| Traverse catalog newest-first | All 452 visited in 1,506 ms total, no ordering errors or missing dates. |
| Media flags | 443 RAW+JPEG pairs, 8 RAW-only entries, 1 JPEG-only entry. |
| Inclusive date range | 448 matching entries, no out-of-range values or missing sampled IDs; 1,006 ms. |
| Empty half-open date range | Zero results, 13 ms: the provider did not simply ignore selection. |
| Native thumbnails | All 7 samples succeeded, 160×120 JPEGs, 3,996–10,160 bytes. |
| Native previews | All 7 samples succeeded, 1616×1080 or 1920×1080 JPEGs, 399,677–767,579 bytes. |
| Output naming workaround | Short uppercase directory and file names worked on this run. |

The tested native date column is `content_created_utc_date_time`. Its observed
values are consistent with Unix epoch milliseconds. The successful selection
expressions were:

```text
content_created_utc_date_time >= ? AND content_created_utc_date_time <= ?
content_created_utc_date_time >= ? AND content_created_utc_date_time < ?
```

For the second expression the probe supplied identical start and end values,
so it correctly returned an empty interval. A nonempty half-open interval and
a tight nonempty range returning only a few photos remain useful follow-up
tests. The positive test returned most of the catalog (448 of 452), so these
timings do **not** establish indexed-query complexity or large-card performance.

Thumbnail access itself took 0–2 ms **after** native image-info retrieval, which
took 38–55 ms per sampled entry. Preview calls took 421–703 ms. These timings
support lazy-loading previews rather than generating them for every result.
The 83 ms catalog query is not a benchmark for resolving every filename or
retrieving full metadata for every entry.

## Why the samples appear to come from different ends of the card

The probe traverses the entire catalog in newest-first order and retains up to
three examples **per category**, not three examples overall or explicit first/
last entries. This card produced:

- Three newest RAW+JPEG pairs, dated November 23, 2026.
- The one JPEG-only entry, dated November 7, 2026.
- Three newest RAW-only entries, dated November 6, 2026.

That explains the mix of recent and older photos. It is not evidence of broken
ordering: the full catalog traversal reported zero ordering errors.

## File identity and download implications

- `_data` contains an `avindex://...` media identifier, **not a filesystem path**.
  The probe's `file path=avindex://... exists=false` lines are therefore expected
  diagnostic output, not missing-photo errors.
- `Images.Media.getImageInfo(nativeIdentifier)` accepted those identifiers and
  returned the DCF directory and filename. The derived original paths existed
  for all sampled entries according to their JPEG/RAW flags.
- A RAW+JPEG entry represents two originals. The 452 catalog entries imply
  **895 photo files** from the flags, not 452 downloadable files. Only sampled
  original paths were checked; the probe did not audit all 895 files.
- RAW-only samples had no companion JPEG, yet both native rendition calls
  succeeded. A companion JPEG is therefore not required for previews on this
  tested device.

Keep native identity, capture date, and actual original-file paths separate in
the server implementation. Preserve the synchronizer's path-based identity and
filesystem-mtime behavior when integrating native browsing.

## Clock and timezone caveat

The Android clock reported a run date in **1970**, with timezone GMT, while image
dates correctly describe 2026. OpenMemories explicitly documents that the Sony
Android system clock cannot be used as the camera's actual date/time; its
[`DateTime`](https://github.com/ma1co/OpenMemories-Framework/blob/f8df350/framework/src/main/java/com/github/ma1co/openmemories/framework/DateTime.java)
wrapper uses Sony's `TimeUtil` instead.

In the sampled rows, native UTC and local date values differ by five hours;
the native human-readable shooting date matches the local representation.
Some file mtimes are close to the local date value, with a one-second difference,
rather than the UTC value. Do not treat all these timestamps as interchangeable,
infer the camera timezone from Android GMT, or derive gallery defaults from
`System.currentTimeMillis()` without accounting for this platform behavior.

## Video test: inconclusive because of a probe error

The only reported error is `NoSuchFieldException: EXTERNAL_CONTENT_URI` while
looking up `AvindexStore.Video.Media`. The probe assumed a field that is not
present; it never reached a video-provider query. This does **not** demonstrate
that the camera lacks videos or video catalog support.

The pinned Sony stubs expose a `getContentUri(mediaId)` factory through the
video class's shared superclass, rather than that field. Both classes are marked
as added in API revision 7, so they must not become an unconditional platform 1.1
dependency. Correct the optional probe separately; keep older-platform video
coverage an explicit compatibility question.

## Next implementation implications

1. Use the native catalog for photo date-range queries and ordering; no
   application-side recursive card scan is needed for this tested photo flow.
2. Use native thumbnail/preview facilities, including for RAW-only images, with
   previews fetched only on demand.
3. Expand paired catalog entries into separate originals where the download or
   sync contract requires per-file records; avoid eager full image-info lookup
   for every row when the gallery only needs catalog IDs/dates/flags.
4. Keep the successful short-name output convention for camera-side files.
5. Validate nonempty half-open boundaries, timezone behavior, paging, and the
   platform 1.1 runtime before claiming the complete implementation is compatible.

See the [implementation plan](sony-media-web-app-plan.md) and
[probe instructions](media-probe.md). No production server API was changed as
part of reviewing this report.
