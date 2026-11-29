import argparse
import contextlib
import io
import os
from pathlib import Path
import sys
import tempfile
import threading
import unittest
from http.server import BaseHTTPRequestHandler, HTTPServer
from urllib.parse import parse_qs, urlparse

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from camera_client import CameraClient, parse_photo_page
from camera_photos import date_ms, main


JPEG = b"\xff\xd8\xff\xe0test\xff\xd9"


class Handler(BaseHTTPRequestHandler):
    mode = "normal"
    requests = []

    def log_message(self, *args):
        pass

    def do_GET(self):
        request = urlparse(self.path)
        params = parse_qs(request.query)
        type(self).requests.append((request.path, params))
        status = 200
        content_type = "text/plain"
        if request.path == "/api/v1/photos.txt":
            if self.mode == "http-error":
                status, data = 503, "native API unavailable\n"
            else:
                offset = int(params["offset"][0])
                photo_id = 7 if offset == 0 or self.mode == "duplicate" else 6
                date, jpeg = (200, 1) if photo_id == 7 else (100, 0)
                more = offset == 0
                data = ("# pmca-photos v=1 count=1 catalog_count=2 has_more=%d next_offset=%d "
                        "format=tsv fields=id,captured_at,jpeg,raw\n%d\t%d\t%d\t1\n" %
                        (more, 1 if more else -1, photo_id, date, jpeg))
        elif request.path == "/api/v1/photo.txt":
            data = ("# pmca-photo v=1 id=%s captured_at=200 count=1 "
                    "format=tsv fields=path,mtime,size,kind encoding=backslash\n"
                    "/storage/sdcard0/DCIM/100MSDCF/A.JPG\t99\t10\timage\n" % params["id"][0])
        elif request.path in ("/api/v1/thumbnail", "/api/v1/preview"):
            data = b"not JPEG" if self.mode == "bad-jpeg" else JPEG
            content_type = "image/jpeg"
        elif request.path == "/api/v1/download":
            data = b"original bytes"
            content_type = "application/octet-stream"
        else:
            status, data = 404, "not found\n"
        if isinstance(data, str):
            data = data.encode("utf-8")
        self.send_response(status)
        self.send_header("Content-Type", content_type)
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)


class CameraPhotosTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.server = HTTPServer(("127.0.0.1", 0), Handler)
        cls.thread = threading.Thread(target=cls.server.serve_forever, daemon=True)
        cls.thread.start()
        cls.url = "http://127.0.0.1:%d" % cls.server.server_port

    @classmethod
    def tearDownClass(cls):
        cls.server.shutdown()
        cls.server.server_close()
        cls.thread.join()

    def setUp(self):
        Handler.mode = "normal"
        Handler.requests = []

    def run_cli(self, *args):
        output, errors = io.StringIO(), io.StringIO()
        with contextlib.redirect_stdout(output), contextlib.redirect_stderr(errors):
            result = main(["--base-url", self.url] + list(args))
        return result, output.getvalue(), errors.getvalue()

    def test_dates_are_utc_or_explicit_offset(self):
        self.assertEqual(0, date_ms("1970-01-01"))
        self.assertEqual(0, date_ms("1969-12-31T19:00:00-05:00"))
        self.assertEqual(123, date_ms("1970-01-01T00:00:00.123Z"))
        with self.assertRaises(argparse.ArgumentTypeError):
            date_ms("2026-11-23T12:00:00")

    def test_rejects_malformed_records_and_headers(self):
        valid = ("# pmca-photos v=1 count=1 has_more=0 next_offset=-1 "
                 "fields=id,captured_at,jpeg,raw\n7\t200\t1\t1\n")
        self.assertEqual(7, parse_photo_page(valid)[1][0]["id"])
        for text in [valid.replace("count=1", "count=2"), valid.replace("\t1\t1", "\t2\t1"),
                     valid.replace("next_offset=-1", "next_offset=2"), "<html>old server</html>"]:
            with self.assertRaises(ValueError):
                parse_photo_page(text)

    def test_follows_pages_and_queries_details_without_sync_cursor(self):
        result, output, errors = self.run_cli("--all", "--limit", "1", "--details")
        self.assertEqual(0, result, errors)
        self.assertIn("summary,photos=2 pages=2", output)
        self.assertIn("path=/storage/sdcard0/DCIM/100MSDCF/A.JPG", output)
        paths = [path for path, params in Handler.requests]
        self.assertEqual(2, paths.count("/api/v1/photos.txt"))
        self.assertEqual(2, paths.count("/api/v1/photo.txt"))
        self.assertFalse(any("cursor" in path for path in paths))

    def test_one_page_is_default(self):
        result, output, errors = self.run_cli("--limit", "1")
        self.assertEqual(0, result, errors)
        self.assertIn("summary,photos=1 pages=1", output)
        self.assertEqual(1, len(Handler.requests))

    def test_encodes_date_bounds_and_saves_jpegs(self):
        with tempfile.TemporaryDirectory() as directory:
            result, output, errors = self.run_cli("--from", "1970-01-01T00:00:00.200Z", "--to",
                    "1970-01-01T00:00:00.300Z", "--kind", "raw", "--limit", "1",
                    "--save-thumbnails", directory, "--save-previews", directory)
            self.assertEqual(0, result, errors)
            params = Handler.requests[0][1]
            self.assertEqual(["200"], params["captured_from"])
            self.assertEqual(["300"], params["captured_before"])
            self.assertEqual(["raw"], params["kind"])
            self.assertEqual(JPEG, Path(directory, "photo-7-thumbnail.jpg").read_bytes())
            self.assertEqual(JPEG, Path(directory, "photo-7-preview.jpg").read_bytes())

    def test_bad_jpeg_keeps_existing_file_and_removes_partial_download(self):
        Handler.mode = "bad-jpeg"
        with tempfile.TemporaryDirectory() as directory:
            target = Path(directory, "photo-7-thumbnail.jpg")
            target.write_bytes(b"previous file")
            result, output, errors = self.run_cli("--save-thumbnails", directory)
            self.assertEqual(1, result)
            self.assertIn("not JPEG", errors)
            self.assertEqual(b"previous file", target.read_bytes())
            self.assertEqual([target.name], os.listdir(directory))

    def test_duplicate_ids_fail_instead_of_silently_skipping_photos(self):
        Handler.mode = "duplicate"
        result, output, errors = self.run_cli("--all", "--limit", "1")
        self.assertEqual(1, result)
        self.assertIn("duplicate photo ID", errors)

    def test_http_failures_are_reported_without_traceback(self):
        Handler.mode = "http-error"
        result, output, errors = self.run_cli()
        self.assertEqual(1, result)
        self.assertIn("HTTP 503", errors)
        self.assertNotIn("Traceback", errors)

    def test_client_still_downloads_originals_with_url_encoded_paths(self):
        with tempfile.TemporaryDirectory() as directory:
            target = os.path.join(directory, "original.jpg")
            code, error = CameraClient(self.url).download_to_path("/storage/sdcard0/A B.JPG", target)
            self.assertEqual(200, code)
            self.assertEqual(b"original bytes", Path(target).read_bytes())
            self.assertEqual(["/storage/sdcard0/A B.JPG"], Handler.requests[0][1]["path"])


if __name__ == "__main__":
    unittest.main()
