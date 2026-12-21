from contextlib import redirect_stderr, redirect_stdout
from io import BytesIO, StringIO
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import Mock, patch
import zipfile

from scripts.reading_ledger import archive, digest, encoded, units
from tools.book_factory import JobError, __main__ as cli, pipeline


class SuspendJob(BaseException):
    pass


class FactoryPipelineTests(unittest.TestCase):
    def setUp(self):
        temporary = TemporaryDirectory(prefix="storyglass-factory-pipeline-")
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name)
        self.work = self.root / "work"
        self.output = self.root / "output"
        self.source = self.root / "Source.epub"
        self.source.write_bytes(b"mock EPUB bytes")
        self.export = self.root / "canonical.zip"
        text = "A lamp is lit."
        self.identity = {
            "editionId": digest(b"mock edition"),
            "sourceSha256": digest(self.source.read_bytes()),
            "canonicalSha256": digest(text.encode()),
            "canonicalLength": units(text),
            "extractionProfile": "mock-profile",
            "paragraphCount": 1,
        }
        self.export.write_bytes(archive({
            "canonical.txt": text.encode(),
            "edition.json": encoded(self.identity),
            "title.txt": b"The Lamp",
        }))
        self.progress = Mock()
        self.checkpoint = Mock()
        self.settings = {"output": str(self.output), "source_sha256": self.identity["sourceSha256"]}
        prepare = patch.object(pipeline, "_prepare", return_value=(self.source, self.export))
        self.prepare = prepare.start()
        self.addCleanup(prepare.stop)

    def run_job(self, **settings):
        pipeline.run_job(self.source, {**self.settings, **settings}, self.work,
                         self.progress, self.checkpoint)

    def fake_audio(self, export, output, *args, **kwargs):
        self.assertEqual(export, self.export)
        track = b"mock synthesized audio"
        name = "audio/part-1.opus"
        manifest = {key: self.identity[key] for key in ("editionId", "canonicalSha256", "canonicalLength")}
        manifest.update(schema="storyglass-audiobook-cues-v1", tracks=[
            {"relativePath": name, "sha256": digest(track), "byteLength": len(track)}
        ])
        output.write_bytes(archive({"manifest.json": encoded(manifest), name: track}))

    def supplied_pair(self, directory, edition=None):
        directory.mkdir(exist_ok=True, parents=True)
        ledger = directory / "reading ledger.json"
        bible = directory / "Story Bible.md"
        ledger.write_bytes(encoded({
            "editionId": self.identity["editionId"] if edition is None else edition,
            "entries": [{"reveal_seq": 1, "evidence_seqs": [1], "statement": "A lamp shines."}],
        }))
        bible.write_text("# Story Bible\n\nA lamp is lit.\n", encoding="utf-8")
        return {"ledger": str(ledger), "story_bible": str(bible)}

    def test_default_uses_local_narration_and_publishes_once_after_restart(self):
        self.output.mkdir()
        existing = self.output / "The Lamp.cb"
        existing.write_bytes(b"another package")
        _, export_hash = pipeline.describe_asset("canonical_export", self.export)
        with patch.object(pipeline, "_narrate_local", side_effect=self.fake_audio) as local, \
                patch.object(pipeline.kokoro, "generate") as hosted, \
                patch.object(pipeline.factory_bible, "generate") as bible:
            for _ in range(2):
                self.run_job(canonical_export=str(self.export), canonical_export_sha256=export_hash)
        self.prepare.assert_called_with(self.source, self.work, self.checkpoint, export=self.export)
        local.assert_called_once()
        hosted.assert_not_called()
        bible.assert_not_called()
        self.assertEqual(existing.read_bytes(), b"another package")
        packaged = self.output / "The Lamp (2).cb"
        self.assertEqual(set(self.output.iterdir()), {existing, packaged})
        with zipfile.ZipFile(packaged) as container:
            self.assertEqual(set(container.namelist()), {"manifest.json", "book.epub", "audiobook.storyaudio"})
        self.progress.assert_called_with("Complete", 1, 1, "books")

    def test_a_mobi_uses_the_converted_epub_edition_and_member(self):
        mobi = self.root / "Source.mobi"
        mobi.write_bytes(b"mock MOBI bytes")
        with patch.object(pipeline, "_narrate_local", side_effect=self.fake_audio):
            pipeline.run_job(mobi, {**self.settings, "source_sha256": digest(mobi.read_bytes())},
                             self.work, self.progress, self.checkpoint)
        self.prepare.assert_called_once_with(mobi, self.work, self.checkpoint, export=None)
        with zipfile.ZipFile(self.output / "The Lamp.cb") as container:
            self.assertEqual(container.read("book.epub"), self.source.read_bytes())

    def test_supplied_ledger_and_markdown_travel_together(self):
        pair = self.supplied_pair(self.root)
        with patch.object(pipeline, "_narrate_local", side_effect=self.fake_audio), \
                patch.object(pipeline.factory_bible, "generate") as generated:
            self.run_job(**pair)
        generated.assert_not_called()
        with zipfile.ZipFile(self.output / "The Lamp.cb") as container:
            self.assertIn("story-bible.storybundle", container.namelist())
            self.assertEqual(container.read("story-bible.md"), Path(pair["story_bible"]).read_bytes())

    def test_swapped_duplicate_or_mismatched_attachments_fail_before_narration(self):
        pair = self.supplied_pair(self.root, edition=digest(b"another edition"))
        with patch.object(pipeline.kokoro, "generate") as hosted:
            with self.assertRaisesRegex(JobError, "does not match"):
                self.run_job(kokoro="example_voice", **pair)
            with self.assertRaisesRegex(JobError, "could not be validated"):
                self.run_job(kokoro="example_voice", ledger=pair["story_bible"], story_bible=pair["ledger"])
            pair = self.supplied_pair(self.root)
            Path(pair["story_bible"]).write_bytes(Path(pair["ledger"]).read_bytes())
            with self.assertRaisesRegex(JobError, "could not be validated"):
                self.run_job(kokoro="example_voice", **pair)
        hosted.assert_not_called()
        self.assertFalse(self.output.exists())

    def test_changed_attachment_is_rejected_before_hosted_generation(self):
        pair = self.supplied_pair(self.root)
        with patch.object(pipeline.kokoro, "generate") as hosted:
            with self.assertRaisesRegex(JobError, "Story Bible changed"):
                self.run_job(kokoro="example_voice", story_bible_sha256=digest(b"previous version"), **pair)
        hosted.assert_not_called()

    def test_hosted_routes_use_explicit_settings_and_forward_progress(self):
        def generate_bible(export, directory, model, *, progress, checkpoint):
            self.assertEqual((export, model), (self.export, "provider/example-model"))
            self.assertIs(checkpoint, self.checkpoint)
            progress(1, 1)
            pair = self.supplied_pair(directory)
            return Path(pair["story_bible"]), Path(pair["ledger"])

        with patch.object(pipeline.kokoro, "generate", side_effect=self.fake_audio) as hosted, \
                patch.object(pipeline.factory_bible, "generate", side_effect=generate_bible), \
                patch.object(pipeline, "_narrate_local") as local:
            self.run_job(kokoro="example_voice", bible_model="provider/example-model")
        local.assert_not_called()
        self.assertEqual(hosted.call_args.args, (self.export, self.work / "narration.storyaudio", "example_voice"))
        self.assertIs(hosted.call_args.kwargs["checkpoint"], self.checkpoint)
        self.progress.assert_any_call("Story Bible", 1, 1, "paragraphs")

    def test_suspension_during_packaging_keeps_audio_and_exposes_no_package(self):
        def suspend_during_copy(stage, done, total, unit):
            if stage == "Packaging" and total is not None:
                self.checkpoint.side_effect = SuspendJob

        self.progress.side_effect = suspend_during_copy
        with patch.object(pipeline, "_narrate_local", side_effect=self.fake_audio) as local:
            with self.assertRaises(SuspendJob):
                self.run_job()
            self.assertEqual(list(self.output.iterdir()), [])
            self.checkpoint.side_effect = None
            self.progress.side_effect = None
            self.run_job()
        local.assert_called_once()
        self.assertTrue((self.output / "The Lamp.cb").is_file())

    def test_local_progress_reports_tracks_and_ignores_child_diagnostics(self):
        child = Mock()
        child.stderr = BytesIO(b"Private child diagnostics\n1 tracks, 2 cues, 3.0 seconds\n")
        child.poll.return_value = 0
        child.returncode = 0
        child_manager = Mock()
        child_manager.__enter__ = Mock(return_value=child)
        child_manager.__exit__ = Mock(return_value=False)
        with patch.object(pipeline.shutil, "which", return_value="available"), \
                patch.object(pipeline.subprocess, "Popen", return_value=child_manager):
            pipeline._narrate_local(self.export, self.work / "audio.storyaudio", self.progress, self.checkpoint)
        self.progress.assert_called_once_with("Narration", 1, None, "tracks")

    def test_local_child_is_stopped_when_the_job_is_suspended(self):
        child = Mock()
        child.stderr = BytesIO()
        child.poll.return_value = None
        child_manager = Mock()
        child_manager.__enter__ = Mock(return_value=child)
        child_manager.__exit__ = Mock(return_value=False)
        self.checkpoint.side_effect = [None, SuspendJob]
        with patch.object(pipeline.shutil, "which", return_value="available"), \
                patch.object(pipeline.subprocess, "Popen", return_value=child_manager), \
                patch.object(pipeline, "_stop_process") as stop, self.assertRaises(SuspendJob):
            pipeline._narrate_local(self.export, self.work / "audio.storyaudio", self.progress, self.checkpoint)
        stop.assert_called_once_with(child)

    def test_provider_diagnostics_do_not_reach_job_errors_or_trigger_fallback(self):
        diagnostic = "Provider error with private content"
        with patch.object(pipeline.kokoro, "generate", side_effect=RuntimeError(diagnostic)), \
                patch.object(pipeline, "_narrate_local") as local:
            with self.assertRaisesRegex(JobError, "^Kokoro narration failed") as error:
                self.run_job(kokoro="example_voice")
        local.assert_not_called()
        self.assertNotIn(diagnostic, str(error.exception))


class FactoryCliTests(unittest.TestCase):
    def test_help_describes_local_and_hosted_options(self):
        output = StringIO()
        with redirect_stdout(output), self.assertRaises(SystemExit) as caught:
            cli.main(["--help"])
        self.assertEqual(caught.exception.code, 0)
        for flag in ("--output", "--state", "--limit", "--canonical-export", "--serve",
                     "--port", "--kokoro", "--bible-model", "--ledger", "--story-bible"):
            self.assertIn(flag, output.getvalue())

    def test_canonical_export_requires_a_single_input(self):
        with redirect_stderr(StringIO()) as error, self.assertRaises(SystemExit):
            cli.main(["one.epub", "two.mobi", "--canonical-export", "canonical.zip"])
        self.assertIn("requires exactly one input book", error.getvalue())

    def test_serve_owns_queue_lifetime_and_passes_hosted_opt_ins(self):
        state = Path("factory state").resolve()
        output = Path("complete books").resolve()
        queue = Mock()
        with patch.object(cli, "FactoryQueue", return_value=queue), patch.object(cli, "_serve") as serve:
            result = cli.main(["--serve", "--state", str(state), "--output", str(output), "--port", "4321",
                               "--limit", "3", "--kokoro", "example_voice", "--bible-model", "provider/example"])
        self.assertEqual(result, 0)
        queue.configure.assert_called_once_with(limit=3)
        queue.start.assert_called_once()
        serve.assert_called_once_with(queue, state / "inbox", {
            "output": str(output), "kokoro": "example_voice", "bible_model": "provider/example",
        }, 4321)
        queue.close.assert_called_once()

    def test_headless_submits_both_formats_and_waits_for_unique_ids(self):
        queue = Mock()
        queue.add.side_effect = ["same job", "same job"]
        with patch.object(cli, "FactoryQueue", return_value=queue), patch.object(cli, "_wait", return_value=0) as wait:
            result = cli.main(["--state", "factory state", "--output", "complete books", "one.epub", "two.mobi"])
        self.assertEqual(result, 0)
        self.assertEqual([call.args[0].suffix for call in queue.add.call_args_list], [".epub", ".mobi"])
        self.assertTrue(all(set(call.args[1]) == {"output"} for call in queue.add.call_args_list))
        wait.assert_called_once_with(queue, {"same job"})
        queue.close.assert_called_once()


if __name__ == "__main__":
    unittest.main()
