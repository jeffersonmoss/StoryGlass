"""Compose the canonical, narration, ledger and packaging stages for the queue."""

from __future__ import annotations

from contextlib import contextmanager, suppress
from hashlib import sha256
from itertools import count
import os
from pathlib import Path
from queue import Empty, SimpleQueue
import re
import shutil
import signal
import stat
import subprocess
import sys
from threading import Thread
import wave
import zipfile

from scripts import factory_bible, kokoro, reading_ledger
from scripts.package_complete_book import (
    COPY_CHUNK,
    MAX_BIBLE_BYTES,
    MAX_BOOK_BYTES,
    MAX_CANONICAL_EXPORT_BYTES,
    _file_identity,
    _json_no_duplicates,
    package_complete_book,
)

from .queue import Checkpoint, JobError, Progress, _fingerprint


SOURCE_SUFFIXES = frozenset({".epub", ".mobi"})
ASSET_TYPES = {
    "canonical_export": ({".zip"}, MAX_CANONICAL_EXPORT_BYTES, "canonical export"),
    "ledger": ({".json"}, factory_bible.MAX_LEDGER_BYTES, "reading ledger"),
    "story_bible": ({".md", ".markdown"}, MAX_BIBLE_BYTES, "Story Bible"),
}
_STAGE_ERRORS = (OSError, ValueError, RuntimeError, EOFError, subprocess.SubprocessError,
                 wave.Error, zipfile.BadZipFile)
_TRACK_PROGRESS = re.compile(rb"^(\d+) tracks, \d+ cues, ")
_PACKAGE_FILE = re.compile(r"Complete Book(?: partial(?: \d+)?)?\.cb\Z")


@contextmanager
def _stage_error(message: str):
    try:
        yield
    except JobError:
        raise
    except _STAGE_ERRORS:
        raise JobError(message) from None


def describe_asset(role: str, path: Path) -> tuple[str, str]:
    suffixes, maximum, label = ASSET_TYPES[role]
    with _stage_error(f"Supply a readable {label} with the expected file extension and size."):
        path = path.expanduser().resolve()
        if path.suffix.lower() not in suffixes:
            raise ValueError
        digest, _ = _file_identity(path, maximum, label)
    return str(path), digest


def _read_attachment(role: str, path: Path, expected: str | None) -> bytes:
    suffixes, maximum, label = ASSET_TYPES[role]
    if path.suffix.lower() not in suffixes or path.is_symlink() or not path.is_file():
        raise ValueError
    with path.open("rb") as stream:
        data = stream.read(maximum + 1)
    if not 1 <= len(data) <= maximum:
        raise ValueError
    if expected is not None and reading_ledger.digest(data) != expected:
        raise JobError(f"The {label} changed. Submit the book again with the updated file.")
    return data


def _prepare(source: Path, work: Path, checkpoint: Checkpoint, *, export: Path | None):
    from .canonical import prepare

    return prepare(source, work, checkpoint, export=export)


def _private_directory(path: Path) -> None:
    path.mkdir(mode=0o700, parents=True, exist_ok=True)
    if path.is_symlink() or not path.is_dir():
        raise OSError


def _stop_process(process: subprocess.Popen) -> None:
    if os.name == "posix":
        with suppress(ProcessLookupError):
            os.killpg(process.pid, signal.SIGKILL)
    elif process.poll() is None:
        process.kill()
    process.wait()


def _narrate_local(export: Path, output: Path, progress: Progress, checkpoint: Checkpoint) -> None:
    if not shutil.which("espeak-ng") or not shutil.which("ffmpeg"):
        raise JobError("Install eSpeak NG and FFmpeg with the Opus encoder for local narration.")

    updates: SimpleQueue[int] = SimpleQueue()
    command = [sys.executable, "-m", "scripts.narrate", "--canonical-export", str(export),
               "--output", str(output)]
    checkpoint()
    with subprocess.Popen(
        command, cwd=Path(__file__).resolve().parents[2], stdin=subprocess.DEVNULL,
        stdout=subprocess.DEVNULL, stderr=subprocess.PIPE, start_new_session=os.name == "posix",
    ) as child:
        def read_progress() -> None:
            for line in child.stderr:
                match = _TRACK_PROGRESS.match(line)
                if match:
                    updates.put(int(match[1]))

        def report_progress() -> None:
            with suppress(Empty):
                while True:
                    progress("Narration", updates.get_nowait(), None, "tracks")

        reader = Thread(target=read_progress, name="storyglass-narration-progress")
        try:
            reader.start()
            while child.poll() is None:
                checkpoint()
                report_progress()
                with suppress(subprocess.TimeoutExpired):
                    child.wait(timeout=0.25)
        except BaseException:
            _stop_process(child)
            raise
        finally:
            if reader.ident is not None:
                reader.join()
        report_progress()
        if child.returncode:
            raise JobError("Local narration failed. Check eSpeak NG and FFmpeg with the Opus encoder.")


def _compile_bible(identity: dict, rows: list[dict], ledger: bytes, bible: bytes) -> bytes:
    document = _json_no_duplicates(ledger, "reading ledger")
    markdown = bible.decode("utf-8-sig")
    if "\x00" in markdown or not markdown.strip():
        raise ValueError
    if markdown.lstrip().startswith("{"):
        candidate = None
        with suppress(ValueError):
            candidate = _json_no_duplicates(markdown.encode(), "Story Bible")
        if isinstance(candidate, dict) and {"editionId", "entries"} <= candidate.keys():
            raise ValueError
    if not isinstance(document, dict) or document.get("editionId") != identity["editionId"]:
        raise JobError("The reading ledger does not match the canonical book edition.")
    return reading_ledger.compile_ledger(identity, rows, document, bible)


def _generated_bible(export: Path, directory: Path, title: str, model: str,
                     progress: Progress, checkpoint: Checkpoint) -> tuple[Path, Path]:
    bible, ledger = factory_bible._output_paths(directory, title)
    for path in (bible, ledger):
        path.with_name(path.name + ".partial").unlink(missing_ok=True)
    if bible.is_file() and ledger.is_file():
        return bible, ledger
    # A process can stop between the two links. The generator keeps its
    # request checkpoints until both files have been published.
    bible.unlink(missing_ok=True)
    ledger.unlink(missing_ok=True)
    return factory_bible.generate(
        export, directory, model,
        progress=lambda done, total: progress("Story Bible", done, total, "paragraphs"),
        checkpoint=checkpoint,
    )


def _same_package(staged: Path, current: Path, checkpoint: Checkpoint) -> bool:
    try:
        info = current.lstat()
        if not stat.S_ISREG(info.st_mode) or info.st_size != staged.stat().st_size:
            return False
        with staged.open("rb") as expected, current.open("rb") as existing:
            while block := expected.read(COPY_CHUNK):
                checkpoint()
                if existing.read(len(block)) != block:
                    return False
            return not existing.read(1)
    except (FileNotFoundError, PermissionError):
        return False


def _publish(staged: Path, output: Path, title: str, checkpoint: Checkpoint) -> None:
    stem = factory_bible._safe_title_stem(title)
    # Leave room for a collision suffix even on filesystems limited by UTF-8 bytes.
    stem = stem.encode()[:200].decode("utf-8", errors="ignore").rstrip(" .") or "Book"
    if re.fullmatch(r"(?i)(CON|PRN|AUX|NUL|COM[1-9]|LPT[1-9])(?:\..*)?", stem):
        stem += " Complete Book"
    for index in count(1):
        checkpoint()
        name = f"{stem}.cb" if index == 1 else f"{stem} ({index}).cb"
        target = output / name
        try:
            os.link(staged, target)
            return
        except FileExistsError:
            if _same_package(staged, target, checkpoint):
                return


def _clear_package_stage(directory: Path) -> None:
    for path in directory.iterdir():
        if _PACKAGE_FILE.fullmatch(path.name):
            path.unlink(missing_ok=True)


def _assemble(book: Path, export: Path, bible: Path | None, bundle: Path | None,
              audiobook: Path, work: Path, output: Path, title: str,
              progress: Progress, checkpoint: Checkpoint) -> None:
    _private_directory(output)
    # The stable per-job directory separates independently opened queues and
    # allows this job to clean up its own interrupted assembly on restart.
    job_key = sha256(os.fsencode(work.resolve())).hexdigest()
    stage = output / f".storyglass-staging-{job_key}"
    _private_directory(stage)
    try:
        _clear_package_stage(stage)
        staged = stage / "Complete Book.cb"

        def report_bytes(done: int, total: int) -> None:
            checkpoint()
            progress("Packaging", done, total, "bytes")

        checkpoint()
        progress("Packaging", 0, None, "bytes")
        package_complete_book(book, bible, bundle, audiobook, staged, canonical_export=export,
                              on_progress=report_bytes)
        _publish(staged, output, title, checkpoint)
    finally:
        _clear_package_stage(stage)
        with suppress(OSError):
            stage.rmdir()


def run_job(source: Path, settings: dict, work: Path,
            progress: Progress, checkpoint: Checkpoint) -> None:
    """Run one queue job. Paths in settings are private and JSON-serializable."""
    if source.suffix.lower() not in SOURCE_SUFFIXES:
        raise JobError("Supply a DRM-free EPUB or MOBI.")
    ledger_path, bible_path = settings.get("ledger"), settings.get("story_bible")
    model, voice = settings.get("bible_model"), settings.get("kokoro")
    if bool(ledger_path) != bool(bible_path) or (ledger_path and model):
        raise JobError("Supply both a reading ledger and Story Bible, or choose a Bible model.")
    if model is not None:
        with _stage_error("Supply an explicit OpenRouter model ID for the Story Bible."):
            factory_bible._validate_model(model)
    if voice is not None:
        with _stage_error("Supply a valid Kokoro voice ID."):
            kokoro._validate_voice(voice)

    with _stage_error("Could not open the private factory work directory."):
        _private_directory(work)
        work.chmod(0o700)
        output = Path(settings["output"]).resolve()

    checkpoint()
    progress("Canonical text", 0, 1, "editions")
    export_value = settings.get("canonical_export")
    requested_export = Path(export_value) if export_value else None
    with _stage_error("Could not prepare a matching canonical export for the book."):
        if requested_export is not None:
            _, actual = describe_asset("canonical_export", requested_export)
            if settings.get("canonical_export_sha256", actual) != actual:
                raise JobError("The canonical export changed. Submit the book again with the updated export.")
        book, export = _prepare(source, work, checkpoint, export=requested_export)
        identity, rows = reading_ledger.read_export(export)
        title = factory_bible._read_title(export)
        book_sha, _ = _file_identity(book, MAX_BOOK_BYTES, "book")
        if book.suffix.lower() != ".epub" or identity["sourceSha256"] != book_sha:
            raise JobError("The canonical export does not match the EPUB source.")
        submitted_sha = settings.get("source_sha256")
        if submitted_sha is not None:
            source_sha = book_sha if source.suffix.lower() == ".epub" else _fingerprint(source, checkpoint)[0]
            if source_sha != submitted_sha:
                raise JobError("The book source changed. Submit the updated book again.")
    progress("Canonical text", 1, 1, "editions")

    checkpoint()
    bible = bundle = None
    if ledger_path or model:
        message = ("Story Bible generation failed. Check the OpenRouter environment and model."
                   if model else "The reading ledger or Story Bible could not be validated.")
        with _stage_error(message):
            if model:
                progress("Story Bible", 0, len(rows), "paragraphs")
                bible, ledger = _generated_bible(export, work / "story bible", title, model, progress, checkpoint)
                bible_bytes = _read_attachment("story_bible", bible, None)
                ledger_bytes = _read_attachment("ledger", ledger, None)
            else:
                bible_bytes = _read_attachment("story_bible", Path(bible_path), settings.get("story_bible_sha256"))
                ledger_bytes = _read_attachment("ledger", Path(ledger_path), settings.get("ledger_sha256"))
                # Package the same bytes the ledger compiler saw, even if the
                # supplied Markdown is edited while narration is generating.
                bible = work / "Supplied Story Bible.md"
            checkpoint()
            progress("Reading ledger", 0, 1, "bundles")
            compiled = _compile_bible(identity, rows, ledger_bytes, bible_bytes)
            if ledger_path:
                bible.write_bytes(bible_bytes)
            bundle = work / "story-bible.storybundle"
            bundle.write_bytes(compiled)
            progress("Reading ledger", 1, 1, "bundles")

    checkpoint()
    audiobook = work / "narration.storyaudio"
    with _stage_error("Kokoro narration failed. Check the OpenRouter environment, voice and FFmpeg."
                      if voice else "Local narration failed. Check eSpeak NG and FFmpeg with the Opus encoder."):
        audiobook.with_name(audiobook.name + ".partial").unlink(missing_ok=True)
        if not audiobook.is_file():
            progress("Narration", 0, None, "phrases" if voice else "tracks")
            if voice:
                kokoro.generate(
                    export, audiobook, voice,
                    progress=lambda done, total: progress("Narration", done, total, "phrases"),
                    checkpoint=checkpoint,
                )
            else:
                _narrate_local(export, audiobook, progress, checkpoint)

    checkpoint()
    with _stage_error("Could not verify or publish the Complete Book. Check the output directory and free space."):
        _assemble(book, export, bible, bundle, audiobook, work, output, title, progress, checkpoint)
    progress("Complete", 1, 1, "books")
