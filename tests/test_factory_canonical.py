from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

from scripts import demo
from tools.book_factory import canonical, JobError


class CanonicalPreparationTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory(prefix="storyglass-export-tests-")
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name).absolute()
        self.work = self.root / "work"
        demo.build(self.work)
        self.export = self.work / "canonical.zip"
        self.book = self.root / "My copy.epub"
        self.book.write_bytes(demo.epub())

    def prepare(self, book, export=None):
        return canonical.prepare(book, self.work, lambda: None, export=export)

    def test_supplied_export_matches_exact_bytes(self):
        with patch.object(canonical, "_run") as run:
            self.assertEqual((self.book, self.export), self.prepare(self.book, self.export))
            self.book.write_bytes(self.book.read_bytes() + b"changed")
            with self.assertRaisesRegex(JobError, "exact EPUB"):
                self.prepare(self.book, self.export)
            run.assert_not_called()

    def test_uses_matching_epub_and_preserves_both_originals(self):
        mobi = self.book.with_suffix(".mobi")
        mobi.write_bytes(b"original")
        with patch.object(canonical, "_run") as run:
            self.assertEqual((self.book, self.export), self.prepare(mobi, self.export))
            run.assert_not_called()
        self.assertEqual(b"original", mobi.read_bytes())
        self.assertEqual(demo.epub(), self.book.read_bytes())

    def test_conversion_first_time_only(self):
        mobi = self.root / "New copy.mobi"
        mobi.write_bytes(b"original")
        def convert(command, *_):
            Path(command[-1]).write_bytes(demo.epub())
        with patch.object(canonical.shutil, "which", return_value="ebook-convert"), \
                patch.object(canonical, "_run", side_effect=convert) as run:
            for _ in range(2):
                self.assertEqual(self.prepare(mobi, self.export)[0], mobi.with_suffix(".epub"))
            self.assertEqual(1, run.call_count)
        self.assertEqual(b"original", mobi.read_bytes())

    def test_racing_writer_wins(self):
        mobi = self.root / "Race.mobi"
        mobi.write_bytes(b"original")
        def convert(command, *_):
            Path(command[-1]).write_bytes(demo.epub())
            mobi.with_suffix(".epub").write_bytes(b"new work")
        with patch.object(canonical.shutil, "which", return_value="ebook-convert"), \
                patch.object(canonical, "_run", side_effect=convert), self.assertRaises(JobError):
            self.prepare(mobi, self.export)
        self.assertEqual(b"new work", mobi.with_suffix(".epub").read_bytes())

    def test_host_export_cached_only_for_identical_input(self):
        def build(*args, extra):
            self.assertEqual(extra["STORYGLASS_EXPORT_SOURCE"], str(self.book))
            Path(extra["STORYGLASS_EXPORT_DESTINATION"]).write_bytes(self.export.read_bytes())
        with patch.object(canonical, "_run", side_effect=build) as run:
            _, path = self.prepare(self.book)
            self.assertEqual(self.export.read_bytes(), path.read_bytes())
            self.assertEqual((self.book, path), self.prepare(self.book))
            self.assertEqual(1, run.call_count)
            self.book.write_bytes(self.book.read_bytes() + b"changed")
            with self.assertRaises(JobError):
                self.prepare(self.book)
            self.assertEqual(2, run.call_count)
            self.assertEqual(self.export.read_bytes(), path.read_bytes())
