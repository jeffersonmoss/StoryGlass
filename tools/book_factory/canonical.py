"""Prepare exact reader text for the portable Book Factory, without a phone."""

from __future__ import annotations

import os
from pathlib import Path
import shutil
import subprocess
import sys
from tempfile import TemporaryDirectory
from threading import Lock
import time
from zipfile import BadZipFile, ZipFile

from scripts.package_complete_book import MAX_BOOK_BYTES, _canonical_export_edition, _file_identity
from .queue import Checkpoint, JobError

_ANDROID = Path(__file__).resolve().parents[2] / "android"
# One host test target shares compilation and reports across the worker pool.
_EXPORT_LOCK = Lock()


def _run(command, folder, checkpoint, failure, *, extra=None, seconds=1200):
    checkpoint()
    env = {k: v for k, v in os.environ.items()
           if not k.upper().endswith(("_API_KEY", "_TOKEN")) and not k.startswith("STORYGLASS_")}
    env.update(extra or {})
    deadline = time.monotonic() + seconds
    try:
        process = subprocess.Popen(command, cwd=folder, env=env, stdin=subprocess.DEVNULL,
                                   stdout=subprocess.DEVNULL, stderr=subprocess.STDOUT)
    except OSError:
        raise JobError(failure) from None
    try:
        while process.poll() is None:
            checkpoint()
            if time.monotonic() >= deadline:
                raise JobError(failure, transient=True)
            try:
                process.wait(timeout=0.5)
            except subprocess.TimeoutExpired:
                continue
        if process.returncode:
            raise JobError(failure)
    finally:
        if process.poll() is None:
            process.terminate()
            try:
                process.wait(timeout=5)
            except subprocess.TimeoutExpired:
                process.kill()
                process.wait()


def _epub(source: Path, checkpoint: Checkpoint) -> Path:
    if source.suffix.lower() == ".epub":
        book = source
    elif source.suffix.lower() == ".mobi":
        book = source.with_suffix(".epub")
        if not book.exists() and not book.is_symlink():
            candidates = [p for p in source.parent.iterdir()
                          if p.stem == source.stem and p.suffix.lower() == ".epub"]
            if len(candidates) > 1:
                raise JobError("Several EPUBs match the MOBI. Choose the EPUB directly.")
            if candidates:
                book = candidates[0]
            else:
                convert = shutil.which("ebook-convert")
                if not convert:
                    raise JobError("Install Calibre and put ebook-convert on PATH, or supply the EPUB.")
                # Keep the EPUB beside the MOBI for the next import. Never
                # overwrite anything another process created during conversion.
                with TemporaryDirectory(prefix=".storyglass-conversion-", dir=source.parent) as temp:
                    result = Path(temp) / "Converted.epub"
                    _run([convert, str(source), str(result)], temp, checkpoint,
                         "Calibre could not convert the MOBI. Check the source or supply a DRM-free EPUB.")
                    _check_epub(result)
                    checkpoint()
                    try:
                        os.link(result, book)
                    except FileExistsError:
                        raise JobError("A matching EPUB appeared during conversion. Submit that EPUB.") from None
                    except OSError:
                        raise JobError("Could not preserve the EPUB beside the MOBI. Use a writable local folder.") from None
    else:
        raise JobError("Choose an EPUB or MOBI.")
    _check_epub(book)
    return book


def _check_epub(path: Path) -> None:
    if path.is_symlink() or not path.is_file() or not 0 < path.stat().st_size <= MAX_BOOK_BYTES:
        raise JobError("Choose a regular EPUB within the size limit.")
    try:
        with ZipFile(path) as book:
            book.getinfo("META-INF/container.xml")
    except (KeyError, BadZipFile):
        raise JobError("The EPUB container is missing or unreadable.") from None


def _matches(path: Path, digest: str) -> bool:
    try:
        return _canonical_export_edition(path)["sourceSha256"] == digest
    except (OSError, ValueError, BadZipFile):
        return False


def prepare(source: Path, work: Path, checkpoint: Checkpoint, *,
            export: Path | None = None) -> tuple[Path, Path]:
    """Return the exact EPUB and a bounded, verified export of its edition."""
    checkpoint()
    book = _epub(source.absolute(), checkpoint)
    digest, _ = _file_identity(book, MAX_BOOK_BYTES, "EPUB")
    if export is not None:
        if not _matches(export, digest):
            raise JobError("Choose the canonical export for this exact EPUB.")
        return book, export
    work = work.absolute()
    cache = work / "Canonical export.zip"
    if _matches(cache, digest):
        return book, cache

    while not _EXPORT_LOCK.acquire(timeout=0.5):
        checkpoint()
    try:
        wrapper = _ANDROID / ("gradlew.bat" if sys.platform == "win32" else "gradlew")
        cmd = [str(wrapper), "--max-workers=1", "--no-scan", ":app:testDebugUnitTest",
               "--tests", "com.storyglass.narration.importer.CanonicalExportHostTest", "--rerun"]
        if os.environ.get("STORYGLASS_GRADLE_OFFLINE") == "1":
            cmd.insert(1, "--offline")
        with TemporaryDirectory(prefix=".storyglass-export-", dir=work) as temp:
            target = Path(temp) / "Export.zip"
            _run(cmd, _ANDROID, checkpoint,
                 "Reader export failed. Check the EPUB, JDK 17 and Android SDK, or supply a canonical export.",
                 extra={"STORYGLASS_EXPORT_SOURCE": str(book),
                        "STORYGLASS_EXPORT_DESTINATION": str(target),
                        "STORYGLASS_EXPORT_SHA256": digest})
            checkpoint()
            if not _matches(target, digest):
                raise JobError("The reader did not produce a matching canonical export.")
            os.replace(target, cache)
    finally:
        _EXPORT_LOCK.release()
    return book, cache
