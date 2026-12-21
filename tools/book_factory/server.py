"""A loopback-only dashboard and intake for the Book Factory queue.

Public contract
---------------

``serve(queue, inbox, settings, *, port=0)`` binds 127.0.0.1, prints the
dashboard address (it carries a one-time key) and blocks until interrupted.
The caller owns the queue: it calls ``queue.start()`` before and
``queue.close()`` after. Every uploaded book is submitted with
``queue.add(path, settings)``, passing the same ``settings`` object unchanged.
``make_server`` builds the same HTTP server without blocking, for tests and
embedding.

Only the browser that opened the printed address can use the dashboard. Each
request must name the loopback host and port (DNS rebinding protection). State
changes also need a same-origin ``Origin``, a ``SameSite=Strict`` HttpOnly
cookie and a matching request header. The server reads exactly one file of its
own, ``dashboard.html``. Uploads must be real EPUB or MOBI files within
``MAX_UPLOAD_BYTES``. They are written only into the server-owned ``inbox``,
which is created private, and existing inbox files are never replaced.

``settings`` keys this module understands: ``kokoro`` (a voice ID) enables paid
Kokoro narration through OpenRouter, and ``bible_model`` (an OpenRouter model
ID) enables a paid Story Bible. Both send book text to a provider. Without them
narration runs locally with eSpeak NG and no Bible is generated. When either is
present, the dashboard asks for confirmation and the server refuses a
submission without it.

``prepare(source, work, checkpoint, *, export=None)`` returns the job's EPUB
and a canonical export verified against that EPUB, both inside ``work``. A MOBI
uses a valid EPUB next to it, or Calibre's ``ebook-convert`` when installed.
The canonical export comes from the StoryGlass reader. It cannot be derived
here.

``settings`` may also hold private job configuration, such as paths. The
dashboard never shows it; it shows only the labels from ``describe_settings``.
"""

from __future__ import annotations

import hashlib
import hmac
import http.cookies
import json
import os
import re
import secrets
import shutil
import signal
import socket
import socketserver
import stat
import subprocess
import tempfile
import threading
import time
import unicodedata
import urllib.parse
import zipfile
from collections.abc import Callable
from http import HTTPStatus
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

from tools.book_factory.queue import FactoryQueue, JobError, _public_text

HOST = "127.0.0.1"
MAX_UPLOAD_BYTES = 64 * 1024 * 1024
MAX_JSON_BYTES = 1024
MAX_LIMIT = 64
MAX_CONNECTIONS = 16
MAX_CONCURRENT_UPLOADS = 2
SOCKET_TIMEOUT = 30
UPLOAD_DEADLINE = 300
CONVERSION_TIMEOUT = 1800
CHUNK = 1024 * 1024
PARTIAL_PREFIX = ".partial-upload-"
JOB_VERBS = frozenset({"pause", "resume", "retry", "force"})
_JOB_PATH = re.compile(r"/api/jobs/([0-9a-f]{64})/([a-z]{1,16})")
_WINDOWS_RESERVED = re.compile(r"(?i)(con|prn|aux|nul|com[1-9]|lpt[1-9])(\..*)?")
_UNSAFE_NAME_CHARS = re.compile(r'[<>:"|?*]+')
_DASHBOARD = Path(__file__).with_name("dashboard.html")

Checkpoint = Callable[[], None]


# Settings ---------------------------------------------------------------------

def describe_settings(settings: dict) -> list[dict]:
    """Public labels for the processing options a submission will use."""
    voice = settings.get("kokoro")
    model = settings.get("bible_model")
    narration = (
        {"name": "Narration", "detail": f"Kokoro voice {_label(voice)} through OpenRouter", "remote": True}
        if voice else
        {"name": "Narration", "detail": "eSpeak NG on this computer", "remote": False}
    )
    bible = (
        {"name": "Story Bible", "detail": f"{_label(model)} through OpenRouter", "remote": True}
        if model else
        {"name": "Story Bible", "detail": "Supplied reading ledger", "remote": False}
        if settings.get("ledger") else
        {"name": "Story Bible", "detail": "Not generated", "remote": False}
    )
    return [narration, bible]


def sends_remotely(settings: dict) -> bool:
    return any(option["remote"] for option in describe_settings(settings))


def _label(value: object) -> str:
    text = value if isinstance(value, str) else ""
    return text if 0 < len(text) <= 160 and text.isprintable() else "configured"


# Files ------------------------------------------------------------------------

def _private_directory(path: Path) -> Path:
    path = Path(path).absolute()
    path.mkdir(mode=0o700, parents=True, exist_ok=True)
    info = os.lstat(path)
    if not stat.S_ISDIR(info.st_mode):
        raise ValueError("The inbox must be a real directory, not a link.")
    if os.name == "posix":
        if info.st_uid != os.getuid():
            raise ValueError("The inbox must belong to the current user.")
        os.chmod(path, 0o700)
    return path


def _remove_stale_partials(inbox: Path) -> None:
    for entry in os.scandir(inbox):
        if entry.name.startswith(PARTIAL_PREFIX) and entry.is_file(follow_symlinks=False):
            try:
                os.unlink(entry.path)
            except OSError:
                pass


def sniff_book(path: Path) -> str | None:
    """Return "epub" or "mobi" from the file's content, or None."""
    try:
        with open(path, "rb") as stream:
            head = stream.read(68)
        if head[:4] == b"PK\x03\x04":
            with zipfile.ZipFile(path) as archive:
                info = archive.getinfo("mimetype")
                if info.file_size > 64 or info.flag_bits & 0x1:
                    return None
                names = set(archive.namelist())
                if (archive.read(info).strip() == b"application/epub+zip"
                        and "META-INF/container.xml" in names):
                    return "epub"
            return None
        if len(head) >= 68 and head[60:68] == b"BOOKMOBI":
            return "mobi"
    except (OSError, KeyError, zipfile.BadZipFile, RuntimeError, NotImplementedError, ValueError):
        return None
    return None


def safe_stem(name: str) -> str:
    """A display and file name stem from an untrusted file name."""
    stem = name.replace("\\", "/").rsplit("/", 1)[-1]
    if stem.lower().endswith((".epub", ".mobi")):
        stem = stem[:-5]
    stem = unicodedata.normalize("NFC", stem)
    stem = "".join(" " if unicodedata.category(ch).startswith("C") else ch for ch in stem)
    stem = _UNSAFE_NAME_CHARS.sub(" ", stem)
    stem = " ".join(stem.split()).lstrip(".").rstrip(". ")[:120].rstrip(". ")
    if _WINDOWS_RESERVED.fullmatch(stem):
        stem += " book"
    if not stem or _public_text(stem, 240, "") != stem:
        return "Untitled book"
    return stem


def _sha256(path: Path, checkpoint: Checkpoint | None = None) -> str:
    digest = hashlib.sha256()
    with open(path, "rb") as stream:
        while block := stream.read(CHUNK):
            if checkpoint is not None:
                checkpoint()
            digest.update(block)
    return digest.hexdigest()


def _store_upload(partial: Path, inbox: Path, stem: str, kind: str, digest: str) -> Path:
    """Publish without replacing anything. Identical content reuses its file."""
    for number in range(1, 100):
        name = f"{stem}.{kind}" if number == 1 else f"{stem} (copy {number}).{kind}"
        target = inbox / name
        try:
            os.link(partial, target)
            return target
        except FileExistsError:
            try:
                info = os.lstat(target)
                if stat.S_ISREG(info.st_mode) and _sha256(target) == digest:
                    return target
            except OSError:
                pass
    raise JobError("Too many books share this name. Rename the file and try again.")


# Preparation ------------------------------------------------------------------

def _atomic_copy(source: Path, target: Path, checkpoint: Checkpoint) -> None:
    partial = target.with_name(target.name + ".partial")
    partial.unlink(missing_ok=True)
    try:
        with open(source, "rb") as reader, open(partial, "xb") as writer:
            while block := reader.read(CHUNK):
                checkpoint()
                writer.write(block)
            writer.flush()
            os.fsync(writer.fileno())
        os.replace(partial, target)
    finally:
        partial.unlink(missing_ok=True)


def _convert_mobi(source: Path, target: Path, checkpoint: Checkpoint) -> None:
    converter = shutil.which("ebook-convert")
    if converter is None:
        raise JobError("Converting a MOBI needs Calibre's ebook-convert, or an EPUB beside it.")
    partial = target.with_name("converted.partial.epub")
    partial.unlink(missing_ok=True)
    process = subprocess.Popen(
        [converter, str(source), str(partial)],
        stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL,
        start_new_session=os.name == "posix",
    )
    deadline = time.monotonic() + CONVERSION_TIMEOUT
    try:
        while True:
            try:
                code = process.wait(timeout=1)
                break
            except subprocess.TimeoutExpired:
                checkpoint()
                if time.monotonic() > deadline:
                    raise JobError("MOBI conversion took too long.") from None
        if code != 0 or sniff_book(partial) != "epub":
            raise JobError("The MOBI could not be converted to EPUB.")
        os.replace(partial, target)
    finally:
        if process.poll() is None:
            if os.name == "posix":
                try:
                    os.killpg(process.pid, signal.SIGKILL)
                except ProcessLookupError:
                    pass
            else:
                process.kill()
            process.wait()
        partial.unlink(missing_ok=True)


def _intake(source: Path, work: Path, checkpoint: Checkpoint) -> tuple[Path, str]:
    """Place the job's exact EPUB at work/book.epub and return its digest."""
    from scripts.package_complete_book import MAX_BOOK_BYTES

    source, work = Path(source), Path(work)
    book = work / "book.epub"
    record_path = work / "intake.json"
    kind = sniff_book(source)
    if kind is None:
        raise JobError("The book source must be an EPUB or MOBI file.")
    try:
        source_digest = _sha256(source, checkpoint)
        record = None
        if record_path.is_file() and book.is_file():
            try:
                record = json.loads(record_path.read_text(encoding="utf-8"))
            except (UnicodeError, ValueError):
                record = None
        if (isinstance(record, dict) and record.get("sourceSha256") == source_digest
                and record.get("epubSha256") == _sha256(book, checkpoint)):
            return book, record["epubSha256"]
        if kind == "epub":
            origin = source
        else:
            sibling = source.with_suffix(".epub")
            if sibling.is_file() and not sibling.is_symlink() and sniff_book(sibling) == "epub":
                origin = sibling
            else:
                _convert_mobi(source, book, checkpoint)
                origin = book
        if origin != book:
            _atomic_copy(origin, book, checkpoint)
        if sniff_book(book) != "epub" or book.stat().st_size > MAX_BOOK_BYTES:
            raise JobError("The EPUB is invalid or larger than the reader accepts.")
        epub_digest = _sha256(book, checkpoint)
        record_path.write_text(
            json.dumps({"sourceSha256": source_digest, "epubSha256": epub_digest}), encoding="utf-8"
        )
        return book, epub_digest
    except OSError:
        raise JobError("The book source could not be read.") from None


def _export_matches(path: Path, epub_digest: str) -> bool:
    from scripts.reading_ledger import read_export

    try:
        identity, _rows = read_export(path)
    except (OSError, ValueError, KeyError, zipfile.BadZipFile, UnicodeError):
        return False
    return identity.get("sourceSha256") == epub_digest


def prepare(source: Path, work: Path, checkpoint: Checkpoint, *,
            export: Path | None = None) -> tuple[Path, Path]:
    """Return (EPUB, canonical export) inside ``work``, verified to match.

    A supplied export is copied in after verification. Without one, a
    previously verified ``work/canonical.zip`` is reused.
    """
    work = Path(work)
    checkpoint()
    book, epub_digest = _intake(source, work, checkpoint)
    canonical = work / "canonical.zip"
    checkpoint()
    if export is not None:
        if not _export_matches(Path(export), epub_digest):
            raise JobError("The canonical export does not match this EPUB edition.")
        try:
            _atomic_copy(Path(export), canonical, checkpoint)
        except OSError:
            raise JobError("The canonical export could not be read.") from None
    if not canonical.is_file():
        raise JobError("Export this book from the StoryGlass reader and supply its canonical ZIP.")
    if not _export_matches(canonical, epub_digest):
        raise JobError("The canonical export does not match this EPUB edition.")
    return book, canonical


# HTTP -------------------------------------------------------------------------

class FactoryHTTPServer(ThreadingHTTPServer):
    daemon_threads = False
    block_on_close = True
    allow_reuse_address = False

    def __init__(self, queue: FactoryQueue, inbox: Path, settings: dict, port: int):
        self.queue = queue
        self.inbox = inbox
        self.settings = settings
        self.token = secrets.token_urlsafe(32)
        self.uploads = threading.BoundedSemaphore(MAX_CONCURRENT_UPLOADS)
        self.slots = threading.BoundedSemaphore(MAX_CONNECTIONS)
        self.template = _DASHBOARD.read_text(encoding="utf-8")
        super().__init__((HOST, port), FactoryHandler)
        self.port = self.server_address[1]
        self.cookie_name = f"storyglass_factory_{self.port}"
        self.hosts = {f"{HOST}:{self.port}", f"localhost:{self.port}"}
        self.origins = {f"http://{host}" for host in self.hosts}
        self.url = f"http://{HOST}:{self.port}/?key={self.token}"

    def server_bind(self):
        # Skip HTTPServer's reverse DNS lookup, which can stall startup.
        socketserver.TCPServer.server_bind(self)
        self.server_name, self.server_port = self.server_address[:2]

    def process_request(self, request, client_address):
        if not self.slots.acquire(blocking=False):
            self.shutdown_request(request)
            return
        try:
            super().process_request(request, client_address)
        except BaseException:
            self.slots.release()
            raise

    def process_request_thread(self, request, client_address):
        try:
            super().process_request_thread(request, client_address)
        finally:
            self.slots.release()


class _Reject(Exception):
    def __init__(self, status: HTTPStatus, message: str):
        super().__init__(message)
        self.status = status
        self.message = message


class FactoryHandler(BaseHTTPRequestHandler):
    server: FactoryHTTPServer
    server_version = "StoryGlassFactory"
    sys_version = ""
    timeout = SOCKET_TIMEOUT

    def log_message(self, format, *args):  # noqa: A002 - quiet by design
        return

    # Responses

    def _send(self, status: HTTPStatus, body: bytes, content_type: str, headers: dict | None = None) -> None:
        self.send_response(status)
        self.send_header("Content-Type", content_type)
        self.send_header("Content-Length", str(len(body)))
        self.send_header("Cache-Control", "no-store")
        self.send_header("X-Content-Type-Options", "nosniff")
        self.send_header("X-Frame-Options", "DENY")
        self.send_header("Referrer-Policy", "no-referrer")
        self.send_header("Cross-Origin-Resource-Policy", "same-origin")
        self.send_header("Cross-Origin-Opener-Policy", "same-origin")
        for name, value in (headers or {}).items():
            self.send_header(name, value)
        self.end_headers()
        if self.command != "HEAD":
            self.wfile.write(body)

    def _json(self, status: HTTPStatus, value: object) -> None:
        body = json.dumps(value, ensure_ascii=False, separators=(",", ":")).encode("utf-8")
        self._send(status, body, "application/json; charset=utf-8")

    def _error(self, status: HTTPStatus, message: str) -> None:
        self._json(status, {"error": message})

    # Request checks

    def _check_host(self) -> None:
        hosts = self.headers.get_all("Host") or []
        if len(hosts) != 1 or hosts[0].lower() not in self.server.hosts:
            raise _Reject(HTTPStatus.FORBIDDEN, "This address is not allowed.")

    def _check_fetch(self, unsafe: bool) -> None:
        site = self.headers.get("Sec-Fetch-Site")
        allowed = ("same-origin",) if unsafe else ("same-origin", "none")
        if site is not None and site not in allowed:
            raise _Reject(HTTPStatus.FORBIDDEN, "Cross-site requests are not allowed.")
        origin = self.headers.get("Origin")
        if (unsafe and origin is None) or (origin is not None and origin.lower() not in self.server.origins):
            raise _Reject(HTTPStatus.FORBIDDEN, "Cross-site requests are not allowed.")

    def _has_cookie(self) -> bool:
        cookie = http.cookies.SimpleCookie()
        try:
            cookie.load(self.headers.get("Cookie", ""))
        except http.cookies.CookieError:
            return False
        morsel = cookie.get(self.server.cookie_name)
        return morsel is not None and hmac.compare_digest(morsel.value, self.server.token)

    def _check_api(self, unsafe: bool) -> None:
        self._check_fetch(unsafe)
        header = self.headers.get("X-Factory-Token", "")
        if not (self._has_cookie() and hmac.compare_digest(header, self.server.token)):
            raise _Reject(HTTPStatus.FORBIDDEN, "Open the address printed in the terminal.")

    def _length(self, maximum: int) -> int:
        if self.headers.get("Transfer-Encoding") is not None:
            raise _Reject(HTTPStatus.LENGTH_REQUIRED, "Send a fixed-length request.")
        raw = self.headers.get("Content-Length")
        if raw is None:
            raise _Reject(HTTPStatus.LENGTH_REQUIRED, "Send a fixed-length request.")
        if not raw.isdigit() or len(raw) > 12:
            raise _Reject(HTTPStatus.BAD_REQUEST, "The request length is invalid.")
        length = int(raw)
        if length > maximum:
            raise _Reject(HTTPStatus.REQUEST_ENTITY_TOO_LARGE, "The request is too large.")
        return length

    def _read_json(self) -> dict:
        if self.headers.get_content_type() != "application/json":
            raise _Reject(HTTPStatus.UNSUPPORTED_MEDIA_TYPE, "Send JSON.")
        length = self._length(MAX_JSON_BYTES)
        try:
            value = json.loads(self.rfile.read(length).decode("utf-8"))
        except (UnicodeError, ValueError):
            raise _Reject(HTTPStatus.BAD_REQUEST, "The request is not valid JSON.") from None
        if not isinstance(value, dict):
            raise _Reject(HTTPStatus.BAD_REQUEST, "The request is not valid JSON.")
        return value

    # Dispatch

    def _handle(self, handler) -> None:
        try:
            self._check_host()
            handler()
        except _Reject as reject:
            self._error(reject.status, reject.message)
        except (BrokenPipeError, ConnectionResetError, socket.timeout):
            self.close_connection = True
        except Exception:
            self._error(HTTPStatus.INTERNAL_SERVER_ERROR, "The request failed.")

    def do_GET(self):
        self._handle(self._get)

    def do_POST(self):
        self._handle(self._post)

    def _get(self) -> None:
        parsed = urllib.parse.urlsplit(self.path)
        if parsed.path == "/":
            self._page(parsed.query)
        elif parsed.path == "/api/state" and not parsed.query:
            self._check_api(unsafe=False)
            self._state()
        else:
            raise _Reject(HTTPStatus.NOT_FOUND, "Not found.")

    def _post(self) -> None:
        path = self.path
        if path == "/api/books":
            self._check_api(unsafe=True)
            self._upload()
        elif path == "/api/config":
            self._check_api(unsafe=True)
            self._configure()
        elif match := _JOB_PATH.fullmatch(path):
            self._check_api(unsafe=True)
            self._action(*match.groups())
        else:
            raise _Reject(HTTPStatus.NOT_FOUND, "Not found.")

    # Routes

    def _page(self, query: str) -> None:
        self._check_fetch(unsafe=False)
        key = urllib.parse.parse_qs(query).get("key", [""])[0]
        if key and hmac.compare_digest(key, self.server.token):
            cookie = (f"{self.server.cookie_name}={self.server.token}; "
                      "HttpOnly; SameSite=Strict; Path=/")
            self._send(HTTPStatus.SEE_OTHER, b"", "text/plain; charset=utf-8",
                       {"Location": "/", "Set-Cookie": cookie})
            return
        if query or not self._has_cookie():
            self._send(HTTPStatus.FORBIDDEN, b"Open the address printed in the terminal.\n",
                       "text/plain; charset=utf-8")
            return
        nonce = secrets.token_urlsafe(18)
        page = (self.server.template.replace("__NONCE__", nonce)
                .replace("__TOKEN__", self.server.token)).encode("utf-8")
        policy = (f"default-src 'none'; script-src 'nonce-{nonce}'; style-src 'nonce-{nonce}'; "
                  "connect-src 'self'; form-action 'none'; frame-ancestors 'none'; base-uri 'none'")
        self._send(HTTPStatus.OK, page, "text/html; charset=utf-8",
                   {"Content-Security-Policy": policy})

    def _state(self) -> None:
        try:
            snapshot = self.server.queue.snapshot()
        except RuntimeError:
            raise _Reject(HTTPStatus.SERVICE_UNAVAILABLE, "The queue is closed.") from None
        snapshot["options"] = describe_settings(self.server.settings)
        snapshot["remote"] = sends_remotely(self.server.settings)
        snapshot["maxUploadBytes"] = MAX_UPLOAD_BYTES
        snapshot["maxLimit"] = MAX_LIMIT
        self._json(HTTPStatus.OK, snapshot)

    def _configure(self) -> None:
        body = self._read_json()
        if not body or set(body) - {"limit", "paused"}:
            raise _Reject(HTTPStatus.BAD_REQUEST, "Send a limit or a paused value.")
        limit = body.get("limit")
        paused = body.get("paused")
        if limit is not None and (type(limit) is not int or not 1 <= limit <= MAX_LIMIT):
            raise _Reject(HTTPStatus.BAD_REQUEST, f"The limit must be 1 to {MAX_LIMIT}.")
        if paused is not None and type(paused) is not bool:
            raise _Reject(HTTPStatus.BAD_REQUEST, "Paused must be true or false.")
        try:
            self.server.queue.configure(limit=limit, paused=paused)
        except RuntimeError:
            raise _Reject(HTTPStatus.SERVICE_UNAVAILABLE, "The queue is closed.") from None
        self._json(HTTPStatus.OK, {"ok": True})

    def _action(self, job_id: str, verb: str) -> None:
        if verb not in JOB_VERBS:
            raise _Reject(HTTPStatus.NOT_FOUND, "Not found.")
        if self._length(0) != 0:
            raise _Reject(HTTPStatus.BAD_REQUEST, "This request takes no body.")
        try:
            applied = self.server.queue.action(job_id, verb)
        except KeyError:
            raise _Reject(HTTPStatus.NOT_FOUND, "That job no longer exists.") from None
        except RuntimeError:
            raise _Reject(HTTPStatus.SERVICE_UNAVAILABLE, "The queue is closed.") from None
        if not applied:
            raise _Reject(HTTPStatus.CONFLICT, "That action is not available for this job now.")
        self._json(HTTPStatus.OK, {"ok": True})

    def _upload(self) -> None:
        server = self.server
        if sends_remotely(server.settings) and self.headers.get("X-Confirm-Remote") != "send":
            raise _Reject(HTTPStatus.PRECONDITION_REQUIRED,
                          "Confirm that this job sends book text to a paid provider.")
        if self.headers.get_content_type() != "application/octet-stream":
            raise _Reject(HTTPStatus.UNSUPPORTED_MEDIA_TYPE, "Send the book file itself.")
        length = self._length(MAX_UPLOAD_BYTES)
        if length == 0:
            raise _Reject(HTTPStatus.BAD_REQUEST, "The file is empty.")
        try:
            name = urllib.parse.unquote(self.headers.get("X-Book-Name", ""), errors="strict")
        except UnicodeError:
            name = ""
        if not server.uploads.acquire(blocking=False):
            self.close_connection = True
            raise _Reject(HTTPStatus.TOO_MANY_REQUESTS, "Another upload is in progress. Try again shortly.")
        descriptor, partial_name = -1, ""
        try:
            descriptor, partial_name = tempfile.mkstemp(prefix=PARTIAL_PREFIX, dir=server.inbox)
            partial = Path(partial_name)
            digest = hashlib.sha256()
            deadline = time.monotonic() + UPLOAD_DEADLINE
            remaining = length
            with os.fdopen(descriptor, "wb") as stream:
                descriptor = -1
                while remaining:
                    if time.monotonic() > deadline:
                        self.close_connection = True
                        raise _Reject(HTTPStatus.REQUEST_TIMEOUT, "The upload took too long.")
                    block = self.rfile.read(min(remaining, CHUNK))
                    if not block:
                        self.close_connection = True
                        raise _Reject(HTTPStatus.BAD_REQUEST, "The upload was incomplete.")
                    stream.write(block)
                    digest.update(block)
                    remaining -= len(block)
                stream.flush()
                os.fsync(stream.fileno())
            kind = sniff_book(partial)
            if kind is None:
                raise _Reject(HTTPStatus.UNSUPPORTED_MEDIA_TYPE, "Choose a DRM-free EPUB or MOBI file.")
            try:
                stored = _store_upload(partial, server.inbox, safe_stem(name), kind, digest.hexdigest())
                job_id = server.queue.add(stored, server.settings)
            except JobError as error:
                raise _Reject(HTTPStatus.BAD_REQUEST, str(error)) from None
            except RuntimeError:
                raise _Reject(HTTPStatus.SERVICE_UNAVAILABLE, "The queue is closed.") from None
            except OSError:
                raise _Reject(HTTPStatus.INTERNAL_SERVER_ERROR, "The book could not be saved.") from None
        finally:
            if descriptor >= 0:
                os.close(descriptor)
            if partial_name:
                try:
                    os.unlink(partial_name)
                except OSError:
                    pass
            server.uploads.release()
        self._json(HTTPStatus.CREATED, {"id": job_id})


def make_server(queue: FactoryQueue, inbox: Path, settings: dict, *, port: int = 0) -> FactoryHTTPServer:
    """Build the loopback server without serving. The caller closes it."""
    if type(port) is not int or not 0 <= port <= 65535:
        raise ValueError("port must be 0 to 65535")
    inbox = _private_directory(inbox)
    _remove_stale_partials(inbox)
    return FactoryHTTPServer(queue, inbox, settings, port)


def serve(queue: FactoryQueue, inbox: Path, settings: dict, *, port: int = 0) -> None:
    """Serve the dashboard on 127.0.0.1 until interrupted. The caller owns the queue."""
    server = make_server(queue, inbox, settings, port=port)
    try:
        print(f"Book Factory dashboard: {server.url}", flush=True)
        server.serve_forever(poll_interval=1.0)
    except KeyboardInterrupt:
        pass
    finally:
        server.server_close()
