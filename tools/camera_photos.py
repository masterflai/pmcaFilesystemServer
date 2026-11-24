#!/usr/bin/env python3
"""Query the camera's native photo catalog without touching the sync cursor."""

import argparse
import datetime
import os
import sys
import tempfile
import urllib.error

from camera_client import CameraClient, parse_cursor_page, parse_photo_page


def date_ms(value):
    try:
        if len(value) == 10:
            date = datetime.datetime.strptime(value, "%Y-%m-%d").replace(tzinfo=datetime.timezone.utc)
        else:
            date = datetime.datetime.fromisoformat(value.replace("Z", "+00:00"))
            if date.tzinfo is None:
                raise ValueError("include Z or a timezone offset on date-times")
        delta = date.astimezone(datetime.timezone.utc) - datetime.datetime(1970, 1, 1, tzinfo=datetime.timezone.utc)
        return delta.days * 86400000 + delta.seconds * 1000 + delta.microseconds // 1000
    except ValueError as error:
        raise argparse.ArgumentTypeError("invalid date %r: %s" % (value, error))


def build_argument_parser():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--base-url", required=True, help="Camera URL, e.g. http://192.168.1.20:8080")
    parser.add_argument("--from", dest="captured_from", type=date_ms, help="Inclusive capture date; YYYY-MM-DD is UTC, or give ISO date-time with offset")
    parser.add_argument("--to", dest="captured_before", type=date_ms, help="Exclusive capture date; same formats as --from")
    parser.add_argument("--kind", choices=["all", "image", "raw"], default="all", help="Photos containing JPEG and/or RAW; pairs match either kind")
    parser.add_argument("--limit", type=int, default=100, help="Page size, 1..500 (default 100)")
    parser.add_argument("--offset", type=int, default=0, help="Starting native offset (normally leave at zero)")
    parser.add_argument("--all", action="store_true", help="Follow all result pages; otherwise fetch one page")
    parser.add_argument("--details", action="store_true", help="Resolve actual original paths, sizes, mtimes and download URLs (slower)")
    parser.add_argument("--save-thumbnails", metavar="DIR", help="Save native thumbnail JPEGs for returned photos")
    parser.add_argument("--save-previews", metavar="DIR", help="Save native preview JPEGs for returned photos (slower)")
    parser.add_argument("--timeout-seconds", type=float, default=30.0, help="Per-request network timeout")
    return parser


def require_ok(code, text, operation):
    if code != 200:
        raise RuntimeError("%s: HTTP %d: %s" % (operation, code, text.strip()))


def save_rendition(client, photo_id, directory, preview):
    os.makedirs(directory, exist_ok=True)
    kind = "preview" if preview else "thumbnail"
    destination = os.path.join(directory, "photo-%d-%s.jpg" % (photo_id, kind))
    fd, temporary = tempfile.mkstemp(prefix=".photo-", dir=directory)
    os.close(fd)
    try:
        code, error = client.download_rendition(photo_id, temporary, preview=preview)
        require_ok(code, error or "", kind)
        with open(temporary, "rb") as image:
            if image.read(3) != b"\xff\xd8\xff":
                raise ValueError("%s response is not JPEG" % kind)
        os.replace(temporary, destination)
    finally:
        if os.path.exists(temporary):
            os.unlink(temporary)
    print("saved,%s" % destination)


def main(argv=None):
    parser = build_argument_parser()
    args = parser.parse_args(argv)
    if args.offset < 0 or not 1 <= args.limit <= 500 or args.timeout_seconds <= 0:
        parser.error("offset must be >= 0, limit 1..500, and timeout positive")
    if args.captured_from is not None and args.captured_before is not None and args.captured_from > args.captured_before:
        parser.error("--from must not exceed --to")
    client = CameraClient(args.base_url, timeout_seconds=args.timeout_seconds)
    offset = args.offset
    seen = set()
    previous_date = None
    pages = 0
    try:
        while True:
            code, text = client.photos(args.captured_from, args.captured_before, args.kind, offset, args.limit)
            require_ok(code, text, "photos")
            header, entries = parse_photo_page(text)
            pages += 1
            print("page,%d count=%d catalog_count=%s has_more=%s next_offset=%s" %
                  (pages, len(entries), header.get("catalog_count", "?"), header["has_more"], header["next_offset"]))
            for photo in entries:
                photo_id = photo["id"]
                date = photo["captured_at"]
                if photo_id in seen:
                    raise ValueError("duplicate photo ID across pages; the catalog may have changed")
                if previous_date is not None and date > previous_date:
                    raise ValueError("photos are not ordered newest first")
                if (args.captured_from is not None and date < args.captured_from) or (args.captured_before is not None and date >= args.captured_before):
                    raise ValueError("photo outside requested date range")
                if (args.kind == "image" and not photo["jpeg"]) or (args.kind == "raw" and not photo["raw"]):
                    raise ValueError("photo does not match requested kind")
                seen.add(photo_id)
                previous_date = date
                utc = datetime.datetime.fromtimestamp(date / 1000.0, datetime.timezone.utc).isoformat()
                print("photo,%d captured_utc=%s jpeg=%d raw=%d" % (photo_id, utc, photo["jpeg"], photo["raw"]))
                if args.details:
                    detail_code, detail_text = client.photo_info(photo_id)
                    require_ok(detail_code, detail_text, "photo details")
                    if not detail_text.startswith("# pmca-photo v=1 "):
                        raise ValueError("invalid photo detail response")
                    detail_header, originals = parse_cursor_page(detail_text)
                    if int(detail_header.get("id", "-1")) != photo_id or int(detail_header.get("count", "-1")) != len(originals):
                        raise ValueError("photo detail identity/count mismatch")
                    for original in originals:
                        print("original,%s size=%d mtime_ms=%d path=%s" %
                              (original["kind"], original["size"], original["mtime"], original["path"]))
                        print("download,%s" % client.download_url(original["path"]))
                if args.save_thumbnails:
                    save_rendition(client, photo_id, args.save_thumbnails, preview=False)
                if args.save_previews:
                    save_rendition(client, photo_id, args.save_previews, preview=True)
            if not args.all or header["has_more"] == "0":
                break
            next_offset = int(header["next_offset"])
            if not entries or next_offset <= offset:
                raise ValueError("photo pagination did not advance")
            offset = next_offset
        print("summary,photos=%d pages=%d" % (len(seen), pages))
        return 0
    except (OSError, ValueError, KeyError, RuntimeError, urllib.error.URLError) as error:
        print("ERROR: %s" % error, file=sys.stderr)
        return 1


if __name__ == "__main__":
    sys.exit(main())
