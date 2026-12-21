"""Run local StoryGlass Book Factory jobs or open the local dashboard."""

from __future__ import annotations

import argparse
from pathlib import Path
import sqlite3
import sys
import time

from scripts import factory_bible, kokoro

from .pipeline import SOURCE_SUFFIXES, describe_asset, run_job
from .queue import FactoryQueue, JobError


def _parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(
        description="Turn your own DRM-free books into StoryGlass Complete Books.",
        epilog="Hosted options use OPENROUTER_API_KEY from your environment and can incur charges.",
    )
    parser.add_argument("books", nargs="*", type=Path, metavar="BOOK", help="EPUB or MOBI source")
    parser.add_argument("--output", type=Path, metavar="DIRECTORY",
                        help="finished books directory (default: ~/.local/share/storyglass/output)")
    parser.add_argument("--state", type=Path, metavar="DIRECTORY",
                        help="private queue and work directory (default: ~/.local/share/storyglass/state)")
    parser.add_argument("--limit", type=int, metavar="JOBS", help="maximum simultaneous books (initially 2)")
    parser.add_argument("--canonical-export", type=Path, metavar="ZIP",
                        help="matching Android canonical export for one input book")
    parser.add_argument("--serve", action="store_true", help="run the local drag-and-drop dashboard")
    parser.add_argument("--port", type=int, help="dashboard port (default: choose a free port)")
    parser.add_argument("--kokoro", metavar="VOICE",
                        help="send narration text to OpenRouter Kokoro using this voice ID instead of local eSpeak NG")
    parser.add_argument("--bible-model", metavar="MODEL",
                        help="send book text to this OpenRouter model to generate a Story Bible and ledger")
    parser.add_argument("--ledger", type=Path, metavar="JSON", help="provide a reading ledger for the canonical edition")
    parser.add_argument("--story-bible", type=Path, metavar="MARKDOWN", help="provide the ledger's Story Bible")
    return parser


def _serve(queue: FactoryQueue, inbox: Path, settings: dict, port: int) -> None:
    from .server import serve

    serve(queue, inbox, settings, port=port)


def _wait(queue: FactoryQueue, job_ids: set[str]) -> int:
    previous: dict[str, tuple] = {}
    while True:
        snapshot = queue.snapshot()
        jobs = [job for job in snapshot["jobs"] if job["id"] in job_ids]
        for job in jobs:
            status, stage, done, total, unit, error = (
                job[key] for key in ("status", "stage", "done", "total", "unit", "error")
            )
            state = (status, stage, done, total, unit, error)
            if previous.get(job["id"]) == state:
                continue
            if status == "failed":
                detail = f"failed. {error or 'Book processing failed.'}"
            elif status == "running" and stage:
                amount = str(done) if total is None else f"{done}/{total}"
                detail = f"{stage}, {amount} {unit}"
            else:
                detail = status
            print(f"{job['title']} | {detail}", file=sys.stderr)
            previous[job["id"]] = state

        if all(job["status"] in {"completed", "failed", "paused"} for job in jobs):
            return int(any(job["status"] != "completed" for job in jobs))
        if snapshot["paused"] and all(job["status"] != "running" for job in jobs):
            print("The factory queue is paused. Resume it from the dashboard.", file=sys.stderr)
            return 1
        time.sleep(0.25)


def main(argv: list[str] | None = None) -> int:
    parser = _parser()
    args = parser.parse_args(argv)
    if args.serve == bool(args.books):
        parser.error("supply one or more books or use --serve")
    if any(book.suffix.lower() not in SOURCE_SUFFIXES for book in args.books):
        parser.error("book inputs must be EPUB or MOBI files")
    if args.canonical_export and len(args.books) != 1:
        parser.error("--canonical-export requires exactly one input book")
    if args.limit is not None and not 1 <= args.limit <= 2**63 - 1:
        parser.error("--limit must be a positive integer within the supported range")
    if args.port is not None and (not args.serve or not 0 <= args.port <= 65535):
        parser.error("--port requires --serve and a port from 0 through 65535")
    if bool(args.ledger) != bool(args.story_bible) or (args.ledger and args.bible_model is not None):
        parser.error("use --ledger and --story-bible together, or choose --bible-model")
    if args.kokoro is not None:
        try:
            kokoro._validate_voice(args.kokoro)
        except ValueError:
            parser.error("--kokoro requires a valid voice ID")
    if args.bible_model is not None:
        try:
            factory_bible._validate_model(args.bible_model)
        except ValueError:
            parser.error("--bible-model requires an explicit OpenRouter model ID")

    try:
        root = Path.home() / ".local" / "share" / "storyglass"
        if args.output is None or args.state is None:
            root.mkdir(mode=0o700, parents=True, exist_ok=True)
        output = (args.output or root / "output").expanduser().resolve()
        state = (args.state or root / "state").expanduser().resolve()
        settings = {"output": str(output)}
        for option in ("kokoro", "bible_model"):
            value = getattr(args, option)
            if value is not None:
                settings[option] = value
        for role in ("canonical_export", "ledger", "story_bible"):
            path = getattr(args, role)
            if path is not None:
                settings[role], settings[f"{role}_sha256"] = describe_asset(role, path)

        queue = FactoryQueue(state, run_job)
        try:
            if args.limit is not None:
                queue.configure(limit=args.limit)
            if args.serve:
                queue.start()
                _serve(queue, state / "inbox", settings, args.port or 0)
                return 0

            job_ids = set()
            submission_failed = False
            for book in args.books:
                try:
                    job_ids.add(queue.add(book.expanduser().resolve(), settings))
                except JobError as error:
                    submission_failed = True
                    print(f"Book Factory | {error}", file=sys.stderr)
            if not job_ids:
                return 1
            queue.start()
            result = _wait(queue, job_ids)
            return int(submission_failed or result)
        finally:
            queue.close()
    except KeyboardInterrupt:
        return 130
    except JobError as error:
        print(f"Book Factory | {error}", file=sys.stderr)
    except RuntimeError as error:
        if str(error) == "This factory queue directory is already open.":
            print(str(error), file=sys.stderr)
        else:
            print("Book Factory could not run the queue.", file=sys.stderr)
    except (OSError, ValueError, sqlite3.Error):
        print("Book Factory could not open the local state directory or dashboard.", file=sys.stderr)
    return 1


if __name__ == "__main__":
    sys.exit(main())
