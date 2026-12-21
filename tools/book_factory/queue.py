"""Durable local scheduling for a cooperative, stage-resumable book runner."""

from __future__ import annotations

import hashlib
import json
import os
import sqlite3
import stat
import threading
import time
from collections.abc import Callable
from pathlib import Path


Progress = Callable[[str, int, int | None, str], None]
Checkpoint = Callable[[], None]
RunJob = Callable[[Path, dict, Path, Progress, Checkpoint], None]

_PUBLIC_FIELDS = "id, title, status, stage, done, total, unit, error"
_RETRY_DELAYS = (1, 2, 4)
_GENERIC_ERROR = "Book processing failed."


def _public_text(value: str, maximum: int, fallback: str) -> str:
    if (
        not isinstance(value, str)
        or len(value) > maximum
        or not value.isprintable()
        or "/" in value
        or "\\" in value
    ):
        return fallback
    return value


class JobError(Exception):
    """A runner failure with a short, intentionally public message.

    A transient failure can restart the runner in its existing work directory.
    Use a fixed message suitable for display. Keep diagnostics out of it.
    """

    def __init__(self, message: str, *, transient: bool = False):
        super().__init__(_public_text(message, 240, _GENERIC_ERROR))
        self.transient = transient


class _Suspended(BaseException):
    """Cooperative interruption at a runner checkpoint."""


def _source_stat(info: os.stat_result) -> str:
    if not stat.S_ISREG(info.st_mode):
        raise JobError("The book source must be a regular file.")
    return json.dumps(
        [info.st_dev, info.st_ino, info.st_size, info.st_mtime_ns, info.st_ctime_ns]
    )


def _fingerprint(source: Path, checkpoint: Checkpoint | None = None) -> tuple[str, str]:
    try:
        before = _source_stat(source.stat())
        digest = hashlib.sha256()
        with source.open("rb") as stream:
            if before != _source_stat(os.fstat(stream.fileno())):
                raise JobError("The book source changed while being read.", transient=True)
            while chunk := stream.read(1024 * 1024):
                if checkpoint is not None:
                    checkpoint()
                digest.update(chunk)
            after = _source_stat(os.fstat(stream.fileno()))
        if before != after or before != _source_stat(source.stat()):
            raise JobError("The book source changed while being read.", transient=True)
        return digest.hexdigest(), before
    except OSError:
        raise JobError("The book source could not be read.") from None


class FactoryQueue:
    """One live queue per local directory. Call close() to release ownership.

    The runner gets a private work directory that is reused on every attempt.
    It should checkpoint at safe suspension points, verify its stage artifacts
    on reentry, and return only when its outputs are ready. Checkpoints can
    interrupt the call and must be allowed to unwind the runner. The runner
    owns any subprocesses it starts and must stop them before unwinding.

    Settings must be JSON-serializable. Pass only durable job configuration,
    and use short public labels for progress stages and units.
    The queue supplies source_sha256 and checks the source before every attempt.
    """

    def __init__(self, directory: Path, run_job: RunJob, *, limit: int = 2):
        self._validate_limit(limit)
        self._directory = Path(directory).resolve()
        self._directory.mkdir(mode=0o700, parents=True, exist_ok=True)
        self._runner = run_job
        self._changed = threading.Condition()
        self._closing = False
        self._closed = False
        self._failure: Exception | None = None
        self._scheduler: threading.Thread | None = None
        self._active: dict[str, threading.Thread] = {}
        self._finished: list[str] = []
        self._db = sqlite3.connect(
            self._directory / "queue.sqlite3", timeout=0, check_same_thread=False
        )
        self._db.row_factory = sqlite3.Row
        try:
            with self._db:
                # The connection retains the database lock even between commits.
                # A killed process releases it and SQLite recovers its journal.
                self._db.execute("PRAGMA locking_mode = EXCLUSIVE")
                self._db.executescript(
                    """
                    BEGIN EXCLUSIVE;
                    CREATE TABLE IF NOT EXISTS configuration (
                        singleton INTEGER PRIMARY KEY CHECK (singleton = 1),
                        job_limit INTEGER NOT NULL,
                        paused INTEGER NOT NULL
                    );
                    CREATE TABLE IF NOT EXISTS jobs (
                        id TEXT NOT NULL UNIQUE,
                        title TEXT NOT NULL,
                        source TEXT NOT NULL,
                        settings TEXT NOT NULL,
                        source_sha256 TEXT NOT NULL,
                        status TEXT NOT NULL DEFAULT 'queued',
                        stage TEXT,
                        done INTEGER NOT NULL DEFAULT 0,
                        total INTEGER,
                        unit TEXT,
                        error TEXT,
                        held INTEGER NOT NULL DEFAULT 0,
                        forced INTEGER NOT NULL DEFAULT 0,
                        retries INTEGER NOT NULL DEFAULT 0,
                        available_at REAL NOT NULL DEFAULT 0
                    );
                    CREATE TABLE IF NOT EXISTS sources (
                        path TEXT PRIMARY KEY,
                        fingerprint TEXT NOT NULL,
                        sha256 TEXT NOT NULL
                    );
                    """
                )
                self._db.execute(
                    "INSERT OR IGNORE INTO configuration VALUES (1, ?, 0)", (limit,)
                )
                self._db.execute(
                    "UPDATE jobs SET status = CASE WHEN held THEN 'paused' ELSE 'queued' END "
                    "WHERE status = 'running'"
                )
                self._limit, self._paused = self._db.execute(
                    "SELECT job_limit, paused FROM configuration"
                ).fetchone()
        except BaseException as exc:
            self._db.close()
            if isinstance(exc, sqlite3.OperationalError) and str(exc) == "database is locked":
                raise RuntimeError("This factory queue directory is already open.") from None
            raise

    @staticmethod
    def _validate_limit(limit: int) -> None:
        if type(limit) is not int or not 1 <= limit <= 2**63 - 1:
            raise ValueError("limit must be a positive integer supported by SQLite")

    def _ensure_open(self) -> None:
        if self._closing or self._closed:
            raise RuntimeError("The factory queue is closed.") from self._failure

    def start(self) -> None:
        """Start scheduling. Jobs and configuration can be added before start."""
        with self._changed:
            self._ensure_open()
            if self._scheduler is None:
                scheduler = threading.Thread(target=self._schedule, name="book-factory-queue")
                scheduler.start()
                self._scheduler = scheduler

    def close(self) -> None:
        """Stop admissions and wait for running jobs to return or checkpoint."""
        with self._changed:
            if threading.current_thread() in self._active.values():
                raise RuntimeError("The queue cannot be closed from a runner.")
            if self._closed:
                return
            self._closing = True
            self._changed.notify_all()
            scheduler = self._scheduler
        if scheduler is not None:
            scheduler.join()
        with self._changed:
            if not self._closed:
                self._db.close()
                self._closed = True
            if self._failure is not None:
                raise RuntimeError("The factory queue stopped unexpectedly.") from self._failure

    def add(self, source: Path, settings: dict) -> str:
        """Explicitly submit a book after reading and hashing its source."""
        return self._add(source, settings, reuse_stat=False)

    def add_if_changed(self, source: Path, settings: dict) -> str:
        """Submit from a watcher, reusing an unchanged file's recorded digest."""
        return self._add(source, settings, reuse_stat=True)

    def _add(self, source: Path, settings: dict, *, reuse_stat: bool) -> str:
        if not isinstance(settings, dict):
            raise TypeError("settings must be a dictionary")
        settings = dict(settings)
        settings.pop("source_sha256", None)
        settings_json = json.dumps(settings, sort_keys=True, separators=(",", ":"), allow_nan=False)
        source = Path(source).absolute()
        source_path = str(source)
        digest = None
        if reuse_stat:
            try:
                fingerprint = _source_stat(source.stat())
            except OSError:
                raise JobError("The book source could not be read.") from None
            with self._changed:
                self._ensure_open()
                cached = self._db.execute(
                    "SELECT sha256 FROM sources WHERE path = ? AND fingerprint = ?",
                    (source_path, fingerprint),
                ).fetchone()
                if cached is not None:
                    digest = cached["sha256"]
        if digest is None:
            digest, fingerprint = _fingerprint(source)

        job_id = hashlib.sha256((digest + settings_json).encode("ascii")).hexdigest()
        title = _public_text(source.stem, 240, "Untitled book")
        with self._changed:
            self._ensure_open()
            with self._db:
                self._db.execute(
                    "INSERT OR IGNORE INTO jobs (id, title, source, settings, source_sha256) "
                    "VALUES (?, ?, ?, ?, ?)",
                    (job_id, title, source_path, settings_json, digest),
                )
                self._db.execute(
                    "INSERT OR REPLACE INTO sources (path, fingerprint, sha256) VALUES (?, ?, ?)",
                    (source_path, fingerprint, digest),
                )
            self._changed.notify_all()
        return job_id

    def snapshot(self) -> dict:
        with self._changed:
            self._ensure_open()
            jobs = self._db.execute(f"SELECT {_PUBLIC_FIELDS} FROM jobs ORDER BY rowid")
            return {
                "limit": self._limit,
                "paused": bool(self._paused),
                "jobs": [dict(job) for job in jobs],
            }

    def configure(self, *, limit: int | None = None, paused: bool | None = None) -> None:
        if limit is not None:
            self._validate_limit(limit)
        if paused is not None and type(paused) is not bool:
            raise TypeError("paused must be a boolean")
        with self._changed:
            self._ensure_open()
            new_limit = self._limit if limit is None else limit
            new_paused = self._paused if paused is None else paused
            with self._db:
                self._db.execute(
                    "UPDATE configuration SET job_limit = ?, paused = ?",
                    (new_limit, new_paused),
                )
            self._limit, self._paused = new_limit, new_paused
            self._changed.notify_all()

    def action(self, job_id: str, verb: str) -> bool:
        """Apply an action, or return False if its state does not allow it.

        Force gives a queued job one admission above the configured limit.
        It respects global pause and any scheduled retry delay.
        """
        if verb not in ("force", "pause", "resume", "retry"):
            raise ValueError("Unknown factory queue action.")
        with self._changed:
            self._ensure_open()
            job = self._db.execute("SELECT status, held FROM jobs WHERE id = ?", (job_id,)).fetchone()
            if job is None:
                raise KeyError(job_id)
            status, held = job
            if verb == "force" and status == "queued":
                update = "forced = 1"
            elif verb == "pause" and status in ("queued", "running") and not held:
                update = (
                    "held = 1, forced = 0, "
                    "status = CASE WHEN status = 'queued' THEN 'paused' ELSE status END"
                )
            elif verb == "resume" and held:
                update = (
                    "held = 0, status = CASE WHEN status = 'paused' THEN 'queued' ELSE status END"
                )
            elif verb == "retry" and status == "failed":
                update = "status = 'queued', error = NULL, retries = 0, available_at = 0"
            else:
                return False
            with self._db:
                self._db.execute(f"UPDATE jobs SET {update} WHERE id = ?", (job_id,))
            self._changed.notify_all()
            return True

    def _schedule(self) -> None:
        with self._changed:
            while True:
                for job_id in self._finished:
                    self._active.pop(job_id).join()
                self._finished.clear()
                if self._closing and not self._active:
                    return
                try:
                    timeout = None
                    if not self._closing and not self._paused:
                        now = time.time()
                        candidate = self._candidate(now)
                        if candidate is not None:
                            timeout = candidate["available_at"] - now
                            if timeout <= 0:
                                self._start_job(candidate)
                                continue
                except Exception as exc:
                    self._failure = exc
                    self._closing = True
                    timeout = None
                    if not self._active:
                        return
                    self._changed.notify_all()
                self._changed.wait(timeout)

    def _candidate(self, now: float) -> sqlite3.Row | None:
        return self._db.execute(
            "SELECT * FROM jobs WHERE status = 'queued' AND (? OR forced = 1) "
            "ORDER BY (available_at > ?), forced DESC, "
            "CASE WHEN available_at > ? THEN available_at ELSE 0 END, rowid LIMIT 1",
            (len(self._active) < self._limit, now, now),
        ).fetchone()

    def _start_job(self, candidate: sqlite3.Row) -> None:
        job_id = candidate["id"]
        worker = threading.Thread(
            target=self._run, args=(candidate,), name="book-factory-job"
        )
        with self._db:
            self._db.execute(
                "UPDATE jobs SET status = 'running', forced = 0, error = NULL WHERE id = ?",
                (job_id,),
            )
        worker.start()
        self._active[job_id] = worker

    def _run(self, job: sqlite3.Row) -> None:
        job_id = job["id"]

        def checkpoint() -> None:
            with self._changed:
                held = self._db.execute("SELECT held FROM jobs WHERE id = ?", (job_id,)).fetchone()[0]
                if self._closing or self._paused or held:
                    raise _Suspended

        def progress(stage: str, done: int, total: int | None, unit: str) -> None:
            stage = _public_text(stage, 80, "Processing")
            unit = _public_text(unit, 40, "items")
            for value in (done,) if total is None else (done, total):
                if type(value) is not int or not 0 <= value <= 2**63 - 1:
                    raise ValueError("Progress counts must be nonnegative integers supported by SQLite.")
            with self._changed, self._db:
                self._db.execute(
                    "UPDATE jobs SET stage = ?, done = ?, total = ?, unit = ? WHERE id = ?",
                    (stage, done, total, unit, job_id),
                )

        status = "completed"
        error = None
        retries = job["retries"]
        available_at = 0
        try:
            checkpoint()
            source = Path(job["source"])
            digest, _ = _fingerprint(source, checkpoint)
            if digest != job["source_sha256"]:
                raise JobError("The book source changed. Submit it again to process the new version.")
            settings = json.loads(job["settings"])
            settings["source_sha256"] = digest
            work = self._directory / "work" / job_id
            work.mkdir(parents=True, exist_ok=True)
            checkpoint()
            self._runner(source, settings, work, progress, checkpoint)
        except _Suspended:
            status = "queued"
        except JobError as exc:
            error = _public_text(str(exc), 240, _GENERIC_ERROR)
            status = "failed"
            if exc.transient and retries < len(_RETRY_DELAYS):
                status = "queued"
                available_at = time.time() + _RETRY_DELAYS[retries]
                retries += 1
        except BaseException:
            error = _GENERIC_ERROR
            status = "failed"

        with self._changed:
            try:
                with self._db:
                    self._db.execute(
                        "UPDATE jobs SET status = CASE WHEN ? = 'queued' AND held THEN 'paused' "
                        "ELSE ? END, error = ?, retries = ?, available_at = ?, "
                        "held = CASE WHEN ? IN ('completed', 'failed') THEN 0 ELSE held END "
                        "WHERE id = ?",
                        (status, status, error, retries, available_at, status, job_id),
                    )
            except Exception as exc:
                self._failure = exc
                self._closing = True
            finally:
                self._finished.append(job_id)
                self._changed.notify_all()
