"""Offline tests for the loopback Book Factory dashboard and intake."""
from __future__ import annotations

import contextlib
import http.client
import io
import json
import os
import stat
import tempfile
import threading
import unittest
import zipfile
from pathlib import Path
from unittest.mock import patch

from scripts import demo
from scripts.reading_ledger import archive, encoded
from tools.book_factory import server
from tools.book_factory.queue import FactoryQueue, JobError


def _never_runs(*_args):
    raise AssertionError("The queue is never started in these tests.")


def _temporary(test: unittest.TestCase, prefix: str) -> Path:
    temp = tempfile.TemporaryDirectory(prefix=prefix)
    test.addCleanup(temp.cleanup)
    return Path(temp.name)


def _mobi_bytes() -> bytes:
    header = bytearray(78)
    header[:12] = b"Test edition"
    header[60:68] = b"BOOKMOBI"
    return bytes(header) + b"\0" * 64


class _Server:
    def __init__(self, test: unittest.TestCase, settings: dict):
        self.root = _temporary(test, "storyglass-factory-server-tests-")
        self.queue = FactoryQueue(self.root / "queue", _never_runs)
        test.addCleanup(self.queue.close)
        self.inbox = self.root / "inbox"
        self.settings = settings
        self.httpd = server.make_server(self.queue, self.inbox, settings)
        thread = threading.Thread(target=self.httpd.serve_forever, kwargs={"poll_interval": 0.05})
        thread.start()

        def stop():
            self.httpd.shutdown()
            self.httpd.server_close()
            thread.join(5)

        test.addCleanup(stop)
        self.port = self.httpd.port
        self.origin = f"http://127.0.0.1:{self.port}"
        self.cookie = f"{self.httpd.cookie_name}={self.httpd.token}"

    def request(self, method, path, body=None, headers=None, *, host=None, auth=True, origin=True):
        connection = http.client.HTTPConnection("127.0.0.1", self.port, timeout=10)
        try:
            connection.putrequest(method, path, skip_host=True, skip_accept_encoding=True)
            values = {"Host": host or f"127.0.0.1:{self.port}"}
            if auth:
                values["Cookie"] = self.cookie
                values["X-Factory-Token"] = self.httpd.token
            if origin and method == "POST":
                values["Origin"] = self.origin
                values["Sec-Fetch-Site"] = "same-origin"
            if body is not None:
                values["Content-Length"] = str(len(body))
            elif method == "POST":
                values["Content-Length"] = "0"
            values.update(headers or {})
            for name, value in values.items():
                if value is not None:
                    connection.putheader(name, value)
            connection.endheaders()
            if body is not None:
                connection.send(body)
            response = connection.getresponse()
            return response.status, dict(response.getheaders()), response.read()
        finally:
            connection.close()

    def upload(self, data, name="The Fourth Bell.epub", headers=None):
        values = {"Content-Type": "application/octet-stream", "X-Book-Name": name}
        values.update(headers or {})
        return self.request("POST", "/api/books", data, values)

    def state(self):
        status, _, body = self.request("GET", "/api/state")
        assert status == 200, body
        return json.loads(body)


class FactoryServerSecurityTests(unittest.TestCase):
    def setUp(self):
        self.app = _Server(self, {})

    def test_rejects_foreign_host_names(self):
        for host in ("attacker.example", f"attacker.example:{self.app.port}", "127.0.0.1:1"):
            status, _, body = self.app.request("GET", "/api/state", host=host)
            self.assertEqual(status, 403, host)
            self.assertNotIn(self.app.httpd.token.encode(), body)

    def test_key_sets_strict_cookie_and_page_needs_it(self):
        status, headers, _ = self.app.request("GET", "/", auth=False)
        self.assertEqual(status, 403)
        status, _, _ = self.app.request("GET", "/?key=wrong", auth=False)
        self.assertEqual(status, 403)
        status, headers, _ = self.app.request("GET", f"/?key={self.app.httpd.token}", auth=False)
        self.assertEqual(status, 303)
        self.assertEqual(headers["Location"], "/")
        cookie = headers["Set-Cookie"]
        for part in ("HttpOnly", "SameSite=Strict", "Path=/", self.app.cookie):
            self.assertIn(part, cookie)

        status, headers, body = self.app.request("GET", "/", headers={"X-Factory-Token": None})
        self.assertEqual(status, 200)
        page = body.decode("utf-8")
        self.assertNotIn("__NONCE__", page)
        self.assertNotIn("__TOKEN__", page)
        self.assertIn(self.app.httpd.token, page)
        policy = headers["Content-Security-Policy"]
        self.assertIn("default-src 'none'", policy)
        self.assertIn("frame-ancestors 'none'", policy)
        self.assertEqual(headers["X-Frame-Options"], "DENY")
        self.assertEqual(headers["Cache-Control"], "no-store")

    def test_cross_site_navigation_and_framing_are_refused(self):
        status, _, _ = self.app.request("GET", "/", headers={"Sec-Fetch-Site": "cross-site"})
        self.assertEqual(status, 403)

    def test_api_needs_cookie_header_and_same_origin(self):
        status, _, _ = self.app.request("GET", "/api/state", auth=False)
        self.assertEqual(status, 403)
        status, _, _ = self.app.request("GET", "/api/state", headers={"X-Factory-Token": "wrong"})
        self.assertEqual(status, 403)
        status, _, _ = self.app.request("GET", "/api/state", headers={"Cookie": "other=1"})
        self.assertEqual(status, 403)

        body = json.dumps({"paused": True}).encode()
        json_type = {"Content-Type": "application/json"}
        status, _, _ = self.app.request("POST", "/api/config", body, json_type, origin=False)
        self.assertEqual(status, 403, "missing Origin")
        status, _, _ = self.app.request(
            "POST", "/api/config", body, dict(json_type, Origin="http://attacker.example"))
        self.assertEqual(status, 403)
        status, _, _ = self.app.request(
            "POST", "/api/config", body, dict(json_type, **{"Sec-Fetch-Site": "same-site"}))
        self.assertEqual(status, 403)
        self.assertFalse(self.app.state()["paused"])

    def test_only_known_routes_exist(self):
        for path in ("/dashboard.html", "/server.py", "/../queue/queue.sqlite3", "/etc/passwd",
                     "/api/state?x=1", "/api/inbox"):
            status, _, _ = self.app.request("GET", path)
            self.assertEqual(status, 404, path)
        status, _, _ = self.app.request("PUT", "/api/books")
        self.assertEqual(status, 501)


class FactoryServerQueueTests(unittest.TestCase):
    def setUp(self):
        self.app = _Server(self, {"output": "/home/example/finished"})

    def test_state_lists_local_options_without_private_settings(self):
        state = self.app.state()
        self.assertFalse(state["remote"])
        self.assertEqual([option["remote"] for option in state["options"]], [False, False])
        self.assertNotIn("/home/example/finished", json.dumps(state))
        self.assertEqual(state["maxUploadBytes"], server.MAX_UPLOAD_BYTES)

    def test_epub_upload_is_private_and_settings_pass_unchanged(self):
        with patch.object(self.app.queue, "add", wraps=self.app.queue.add) as add:
            status, _, body = self.app.upload(demo.epub(), name="The%20Fourth%20Bell.epub")
        self.assertEqual(status, 201, body)
        job_id = json.loads(body)["id"]
        stored, settings = add.call_args.args
        self.assertIs(settings, self.app.settings)
        self.assertEqual(stored, self.app.httpd.inbox / "The Fourth Bell.epub")
        self.assertEqual(stored.read_bytes(), demo.epub())
        if os.name == "posix":
            self.assertEqual(stat.S_IMODE(self.app.httpd.inbox.stat().st_mode), 0o700)
            self.assertEqual(stat.S_IMODE(stored.stat().st_mode), 0o600)
        jobs = self.app.state()["jobs"]
        self.assertEqual([(job["id"], job["title"], job["status"]) for job in jobs],
                         [(job_id, "The Fourth Bell", "queued")])
        self.assertEqual([p.name for p in self.app.httpd.inbox.iterdir()], ["The Fourth Bell.epub"])

    def test_names_cannot_escape_or_replace_inbox_files(self):
        status, _, _ = self.app.upload(demo.epub(), name="..%2F..%2Fescape.epub")
        self.assertEqual(status, 201)
        self.assertTrue((self.app.httpd.inbox / "escape.epub").is_file())
        self.assertFalse((self.app.root / "escape.epub").exists())

        status, _, first = self.app.upload(demo.epub(), name="escape.epub")
        self.assertEqual(status, 201)
        other = io.BytesIO()
        with zipfile.ZipFile(other, "w") as book:
            book.writestr("mimetype", "application/epub+zip", compress_type=zipfile.ZIP_STORED)
            book.writestr("META-INF/container.xml", "<container/>")
        status, _, _ = self.app.upload(other.getvalue(), name="escape.epub")
        self.assertEqual(status, 201)
        names = sorted(p.name for p in self.app.httpd.inbox.iterdir())
        self.assertEqual(names, ["escape (copy 2).epub", "escape.epub"])
        self.assertEqual((self.app.httpd.inbox / "escape.epub").read_bytes(), demo.epub())

    def test_mobi_is_detected_by_content(self):
        status, _, body = self.app.upload(_mobi_bytes(), name="Pocket%20Edition.epub")
        self.assertEqual(status, 201, body)
        self.assertTrue((self.app.httpd.inbox / "Pocket Edition.mobi").is_file())

    def test_rejects_non_books_bad_lengths_and_types(self):
        status, _, body = self.app.upload(b"%PDF-1.7 not a book", name="Book.epub")
        self.assertEqual(status, 415)
        self.assertNotIn(str(self.app.root).encode(), body)
        status, _, _ = self.app.upload(b"", name="Empty.epub")
        self.assertEqual(status, 400)
        status, _, _ = self.app.upload(demo.epub(), headers={"Content-Type": "multipart/form-data"})
        self.assertEqual(status, 415)
        status, _, _ = self.app.request(
            "POST", "/api/books", None,
            {"Content-Type": "application/octet-stream", "Content-Length": str(server.MAX_UPLOAD_BYTES + 1)})
        self.assertEqual(status, 413)
        status, _, _ = self.app.request(
            "POST", "/api/books", None,
            {"Content-Type": "application/octet-stream", "Content-Length": None, "Transfer-Encoding": "chunked"})
        self.assertEqual(status, 411)
        self.assertEqual(self.app.state()["jobs"], [])
        self.assertEqual(list(self.app.httpd.inbox.iterdir()), [])

    def test_queue_errors_are_short_and_public(self):
        with patch.object(self.app.queue, "add", side_effect=JobError("The book source could not be read.")):
            status, _, body = self.app.upload(demo.epub())
        self.assertEqual((status, json.loads(body)), (400, {"error": "The book source could not be read."}))
        with patch.object(self.app.queue, "add", side_effect=ValueError(f"raw {self.app.root}")):
            status, _, body = self.app.upload(demo.epub(), name="Other.epub")
        self.assertEqual((status, json.loads(body)), (500, {"error": "The request failed."}))

    def test_limit_pause_and_job_actions(self):
        json_type = {"Content-Type": "application/json"}
        for payload, expected in (({"limit": 3}, 200), ({"paused": True}, 200), ({"limit": 0}, 400),
                                  ({"limit": True}, 400), ({"limit": server.MAX_LIMIT + 1}, 400),
                                  ({"paused": "yes"}, 400), ({"other": 1}, 400), ({}, 400)):
            status, _, _ = self.app.request("POST", "/api/config", json.dumps(payload).encode(), json_type)
            self.assertEqual(status, expected, payload)
        state = self.app.state()
        self.assertEqual((state["limit"], state["paused"]), (3, True))
        status, _, _ = self.app.request("POST", "/api/config", b"x" * 2048, json_type)
        self.assertEqual(status, 413)

        _, _, body = self.app.upload(demo.epub())
        job_id = json.loads(body)["id"]
        for verb, expected in (("force", 200), ("retry", 409), ("pause", 200), ("pause", 409),
                               ("resume", 200), ("delete", 404)):
            status, _, _ = self.app.request("POST", f"/api/jobs/{job_id}/{verb}")
            self.assertEqual(status, expected, verb)
        status, _, _ = self.app.request("POST", f"/api/jobs/{'0' * 64}/pause")
        self.assertEqual(status, 404)
        status, _, _ = self.app.request("POST", "/api/jobs/not-an-id/pause")
        self.assertEqual(status, 404)


class FactoryServerRemoteTests(unittest.TestCase):
    def test_paid_options_require_explicit_confirmation(self):
        app = _Server(self, {"kokoro": "bf_lily", "bible_model": "example/model-one"})
        state = app.state()
        self.assertTrue(state["remote"])
        self.assertEqual([option["remote"] for option in state["options"]], [True, True])
        status, _, body = app.upload(demo.epub())
        self.assertEqual(status, 428)
        self.assertIn("paid provider", json.loads(body)["error"])
        self.assertEqual(app.state()["jobs"], [])
        status, _, _ = app.upload(demo.epub(), headers={"X-Confirm-Remote": "send"})
        self.assertEqual(status, 201)

    def test_describe_settings_labels(self):
        self.assertFalse(server.sends_remotely({"output": "x", "ledger": "y"}))
        self.assertEqual(server.describe_settings({"ledger": "y"})[1]["detail"], "Supplied reading ledger")
        self.assertTrue(server.sends_remotely({"kokoro": "bf_lily"}))
        self.assertTrue(server.sends_remotely({"bible_model": "example/model-one"}))


class FactoryServeTests(unittest.TestCase):
    def test_serve_prints_address_and_closes_on_interrupt(self):
        root = _temporary(self, "storyglass-factory-serve-tests-")
        queue = FactoryQueue(root / "queue", _never_runs)
        self.addCleanup(queue.close)
        (root / "inbox").mkdir()
        (root / "inbox" / f"{server.PARTIAL_PREFIX}stale").write_bytes(b"old")
        printed = io.StringIO()
        closed = []
        original = server.FactoryHTTPServer.server_close

        def serve_forever(self, poll_interval=0.5):
            raise KeyboardInterrupt

        def server_close(self):
            closed.append(True)
            original(self)

        with patch.object(server.FactoryHTTPServer, "serve_forever", serve_forever), \
                patch.object(server.FactoryHTTPServer, "server_close", server_close), \
                contextlib.redirect_stdout(printed):
            server.serve(queue, root / "inbox", {})
        self.assertEqual(closed, [True])
        self.assertRegex(printed.getvalue(), r"http://127\.0\.0\.1:\d+/\?key=[A-Za-z0-9_-]{40,}")
        self.assertEqual(list((root / "inbox").iterdir()), [])
        self.assertFalse(queue._closed, "the caller owns the queue")

    def test_inbox_must_not_be_a_link(self):
        root = _temporary(self, "storyglass-factory-serve-tests-")
        queue = FactoryQueue(root / "queue", _never_runs)
        self.addCleanup(queue.close)
        (root / "real").mkdir()
        (root / "link").symlink_to(root / "real", target_is_directory=True)
        with self.assertRaises(ValueError):
            server.make_server(queue, root / "link", {})


class PrepareTests(unittest.TestCase):
    def setUp(self):
        self.root = _temporary(self, "storyglass-factory-prepare-tests-")
        self.work = self.root / "work"
        self.work.mkdir()
        self.source = self.root / "The Fourth Bell.epub"
        self.source.write_bytes(demo.epub())
        self.export = self.root / "canonical.zip"
        self.export.write_bytes(self.export_bytes(demo.edition(demo.epub())))

    @staticmethod
    def export_bytes(identity):
        return archive({"canonical.txt": "\n\n".join(demo.LINES).encode(),
                        "edition.json": encoded(identity), "title.txt": demo.TITLE.encode()})

    def test_copies_verified_export_and_reuses_it(self):
        calls = []
        book, canonical = server.prepare(self.source, self.work, lambda: calls.append(1), export=self.export)
        self.assertEqual((book, canonical), (self.work / "book.epub", self.work / "canonical.zip"))
        self.assertEqual(book.read_bytes(), demo.epub())
        self.assertEqual(canonical.read_bytes(), self.export.read_bytes())
        self.assertTrue(calls, "prepare must checkpoint")
        self.export.unlink()
        self.assertEqual(server.prepare(self.source, self.work, lambda: None), (book, canonical))

    def test_requires_a_matching_export(self):
        with self.assertRaisesRegex(JobError, "canonical ZIP"):
            server.prepare(self.source, self.work, lambda: None)
        identity = dict(demo.edition(demo.epub()), sourceSha256="0" * 64)
        self.export.write_bytes(self.export_bytes(identity))
        with self.assertRaisesRegex(JobError, "does not match"):
            server.prepare(self.source, self.work, lambda: None, export=self.export)
        self.assertFalse((self.work / "canonical.zip").exists())

    def test_rejects_non_books(self):
        self.source.write_bytes(b"plain text")
        with self.assertRaisesRegex(JobError, "EPUB or MOBI"):
            server.prepare(self.source, self.work, lambda: None, export=self.export)

    def test_mobi_uses_sibling_epub_or_reports_missing_converter(self):
        mobi = self.root / "The Fourth Bell.mobi"
        mobi.write_bytes(_mobi_bytes())
        book, _ = server.prepare(mobi, self.work, lambda: None, export=self.export)
        self.assertEqual(book.read_bytes(), demo.epub())

        self.source.unlink()
        other_work = self.root / "other"
        other_work.mkdir()
        with patch("tools.book_factory.server.shutil.which", return_value=None):
            with self.assertRaisesRegex(JobError, "ebook-convert"):
                server.prepare(mobi, other_work, lambda: None, export=self.export)


class SafeStemTests(unittest.TestCase):
    def test_untrusted_names(self):
        cases = {
            "The Fourth Bell.epub": "The Fourth Bell",
            "..\\..\\secret.mobi": "secret",
            "../.hidden.epub": "hidden",
            "a\x00b\nc.epub": "a b c",
            'what?<>:"|*.epub': "what",
            "CON.epub": "CON book",
            "": "Untitled book",
            "....epub": "Untitled book",
            "x" * 300: "x" * 120,
        }
        for raw, expected in cases.items():
            self.assertEqual(server.safe_stem(raw), expected, raw)


if __name__ == "__main__":
    unittest.main()
