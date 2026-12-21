import hashlib
import json
import tempfile
import threading
import unittest
from pathlib import Path
from unittest.mock import patch

from tools.book_factory.queue import FactoryQueue, JobError


class FactoryQueueTests(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory(prefix="storyglass-factory-queue-tests-")
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.directory = self.root / "queue"

    def book(self, title):
        path = self.root / (title + ".epub")
        path.write_text(title, encoding="utf-8")
        return path

    def queue(self, runner, *, limit=2):
        queue = FactoryQueue(self.directory, runner, limit=limit)
        self.addCleanup(queue.close)
        return queue

    def status(self, queue, job_id, status):
        # Synchronize with queue notifications so these tests need no polling.
        with queue._changed:
            ready = queue._changed.wait_for(
                lambda: any(job["id"] == job_id and job["status"] == status
                            for job in queue.snapshot()["jobs"]),
                timeout=5,
            )
            self.assertTrue(ready, queue.snapshot())
        return next(job for job in queue.snapshot()["jobs"] if job["id"] == job_id)

    def test_deduplicates_and_remembers_watcher_input_after_restart(self):
        def runner(*_):
            self.fail("This test keeps the queue paused.")

        source = self.book("Original")
        alias = self.root / "Copy.epub"
        alias.write_bytes(source.read_bytes())
        queue = self.queue(runner)
        queue.configure(limit=3, paused=True)
        first = queue.add(source, {"voice": "local", "format": "opus"})
        self.assertEqual(first, queue.add(alias, {"format": "opus", "voice": "local"}))
        second = queue.add(source, {"voice": "other"})
        self.assertNotEqual(first, second)
        queue.close()

        queue = self.queue(runner)
        with patch("tools.book_factory.queue._fingerprint") as fingerprint:
            self.assertEqual(first, queue.add_if_changed(source, {"voice": "local", "format": "opus"}))
            fingerprint.assert_not_called()
        snapshot = queue.snapshot()
        self.assertEqual((snapshot["limit"], snapshot["paused"]), (3, True))
        self.assertEqual([job["id"] for job in snapshot["jobs"]], [first, second])
        self.assertEqual(
            set(snapshot["jobs"][0]),
            {"id", "title", "status", "stage", "done", "total", "unit", "error"},
        )
        self.assertNotIn(str(self.root), json.dumps(snapshot))
        with self.assertRaisesRegex(RuntimeError, "already open"):
            other = FactoryQueue(self.directory, runner)
            self.addCleanup(other.close)

    def test_force_expires_and_normal_jobs_wait_for_capacity(self):
        entered = {name: threading.Event() for name in ("First", "Forced", "Ordinary")}
        release = {name: threading.Event() for name in entered}

        def runner(source, settings, work, progress, checkpoint):
            self.assertEqual(settings["source_sha256"], hashlib.sha256(source.read_bytes()).hexdigest())
            entered[source.stem].set()
            if not release[source.stem].wait(5):
                raise JobError("The test gate did not open.")

        queue = self.queue(runner, limit=1)
        for gate in release.values():
            self.addCleanup(gate.set)
        first = queue.add(self.book("First"), {})
        ordinary = queue.add(self.book("Ordinary"), {})
        forced = queue.add(self.book("Forced"), {})
        queue.start()
        self.assertTrue(entered["First"].wait(5))
        self.assertTrue(queue.action(forced, "force"))
        self.assertTrue(entered["Forced"].wait(5))
        self.assertEqual(queue.snapshot()["limit"], 1)

        release["First"].set()
        self.status(queue, first, "completed")
        self.status(queue, ordinary, "queued")
        release["Forced"].set()
        self.assertTrue(entered["Ordinary"].wait(5))
        release["Ordinary"].set()
        self.status(queue, ordinary, "completed")

    def test_pause_and_restart_keep_stage_work(self):
        entered = threading.Event()
        proceed = threading.Event()

        def runner(source, settings, work, progress, checkpoint):
            marker = work / "checkpoint.txt"
            if marker.exists():
                self.assertEqual(marker.read_text(encoding="utf-8"), "saved")
                progress("Narration", 2, 2, "chapters")
                return
            marker.write_text("saved", encoding="utf-8")
            progress("Narration", 1, 2, "chapters")
            entered.set()
            if not proceed.wait(5):
                raise JobError("The test gate did not open.")
            checkpoint()
            raise JobError("The runner should have suspended.")

        queue = self.queue(runner)
        self.addCleanup(proceed.set)
        job_id = queue.add(self.book("Resumable"), {})
        queue.start()
        self.assertTrue(entered.wait(5))
        self.assertTrue(queue.action(job_id, "pause"))
        proceed.set()
        self.assertEqual(self.status(queue, job_id, "paused")["done"], 1)
        queue.close()

        queue = self.queue(runner)
        queue.start()
        self.assertEqual(queue.snapshot()["jobs"][0]["status"], "paused")
        self.assertTrue(queue.action(job_id, "resume"))
        completed = self.status(queue, job_id, "completed")
        self.assertEqual((completed["stage"], completed["done"], completed["unit"]),
                         ("Narration", 2, "chapters"))

    def test_close_requeues_a_running_job_at_its_checkpoint(self):
        entered = threading.Event()

        def runner(source, settings, work, progress, checkpoint):
            progress("Assembly", 1, 2, "files")
            entered.set()
            with queue._changed:
                if not queue._changed.wait_for(lambda: queue._closing, timeout=5):
                    raise JobError("The queue did not close.")
            checkpoint()
            raise JobError("The runner should have suspended.")

        queue = self.queue(runner)
        job_id = queue.add(self.book("Interrupted"), {})
        queue.start()
        self.assertTrue(entered.wait(5))
        queue.close()

        reopened = self.queue(runner)
        self.assertEqual(self.status(reopened, job_id, "queued")["done"], 1)

    def test_rechecks_source_and_hides_unexpected_errors(self):
        def runner(source, settings, work, progress, checkpoint):
            raise RuntimeError(f"Raw diagnostic at {work}")

        queue = self.queue(runner)
        source = self.book("Changed")
        changed = queue.add(source, {})
        source.write_text("New edition", encoding="utf-8")
        broken = queue.add(self.book("Broken"), {})
        queue.start()
        self.assertIn("source changed", self.status(queue, changed, "failed")["error"])
        self.assertEqual(self.status(queue, broken, "failed")["error"], "Book processing failed.")

    def test_transient_retries_are_bounded_and_manual_retry_restarts_job(self):
        attempts = []

        def runner(source, settings, work, progress, checkpoint):
            attempts.append(work)
            if len(attempts) <= 3:
                raise JobError("The local provider is temporarily busy.", transient=True)

        queue = self.queue(runner)
        job_id = queue.add(self.book("Retryable"), {})
        with patch("tools.book_factory.queue._RETRY_DELAYS", (0.01, 0.01)):
            queue.start()
            failed = self.status(queue, job_id, "failed")
            self.assertEqual(failed["error"], "The local provider is temporarily busy.")
            self.assertEqual(len(attempts), 3)
            self.assertTrue(queue.action(job_id, "retry"))
            self.status(queue, job_id, "completed")
        self.assertEqual(len(attempts), 4)
        self.assertEqual(len(set(attempts)), 1)


if __name__ == "__main__":
    unittest.main()
