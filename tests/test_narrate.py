import json
from pathlib import Path
import shutil
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch
import zipfile

from scripts import demo, narrate
from scripts.package_complete_book import _validate_audiobook
from scripts.reading_ledger import archive, encoded, paragraphs, units


class LocalNarrationTest(unittest.TestCase):
    def setUp(self):
        tmp = TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name) / "sample"
        demo.build(self.root)
        self.export = self.root / "canonical.zip"
        self.output = self.root / "spoken.storyaudio"

    def test_utf16_offsets_known_sentences_and_long_tokens(self):
        text = "“Hi 🛟!” she said. Second sentence.\n\n***\n\n" + "x" * 990
        chunks = list(narrate.phrases(paragraphs(text)))
        self.assertEqual("“Hi 🛟!”", chunks[0][2])
        self.assertEqual(len(chunks), 6)
        for a, b, line in chunks:
            self.assertEqual(text.encode("utf-16-le")[a*2:b*2].decode("utf-16-le"), line)
            self.assertTrue(0 < len(line) <= 480)
        self.assertEqual(chunks[-1][1], units(text))

    def test_clock_accumulates_samples_without_rounding_each_duration(self):
        with patch.object(narrate, "speak", return_value=(8000, bytes(16006))), \
                patch.object(narrate, "compress", return_value=b"test-audio"):
            m = narrate.generate(self.export, self.output)
        self.assertEqual([1000, 2001, 3001, 4002], [cue["endMs"] for cue in m["cues"]])
        self.assertEqual(4002, m["tracks"][0]["durationMs"])
        self.assertEqual(0, m["cues"][0]["canonicalStart"])
        self.assertEqual(203, m["cues"][-1]["canonicalEndExclusive"])
        _validate_audiobook(self.output, demo.edition(demo.epub()))
        with self.assertRaises(ValueError):
            narrate.generate(self.export, self.output)

    def test_chapters_and_track_clock_reset(self):
        with zipfile.ZipFile(self.export) as z:
            files = {n:z.read(n) for n in z.namelist()}
        idx = json.loads(files["edition.json"])
        idx.update(schema="storyglass-chapter-index-v1", chapters=[{"canonicalStart": 35}])
        files["chapters.json"] = encoded(idx)
        modified = self.root / "chapters.zip"
        modified.write_bytes(archive(files))
        with patch.object(narrate, "speak", return_value=(8000, bytes(16000*151))), \
                patch.object(narrate, "compress", return_value=b"test-audio"):
            m = narrate.generate(modified, self.output)
        self.assertEqual(2, len(m["tracks"]))
        self.assertEqual("chapter@35", m["cues"][1]["chapterId"])
        self.assertEqual(0, m["cues"][2]["startMs"])
        self.assertEqual(m["tracks"][1]["canonicalStart"], m["cues"][2]["canonicalStart"])

    def test_failure_cleans_own_partial_and_never_overwrites_existing_one(self):
        partial = self.output.with_name(self.output.name + ".partial")
        with patch.object(narrate, "speak", side_effect=ValueError("failed")):
            with self.assertRaisesRegex(ValueError, "failed"):
                narrate.generate(self.export, self.output)
            self.assertFalse(self.output.exists())
            self.assertFalse(partial.exists())
            partial.write_bytes(b"in use")
            with self.assertRaises(FileExistsError):
                narrate.generate(self.export, self.output)
            self.assertEqual(b"in use", partial.read_bytes())

    @unittest.skipUnless(shutil.which("espeak-ng") and shutil.which("ffmpeg"), "install eSpeak NG and FFmpeg for local speech")
    def test_local_voice_to_ogg_opus_manifest_and_track_hash(self):
        m = narrate.generate(self.export, self.output)
        self.assertEqual(len(demo.LINES), len(m["cues"]))
        self.assertGreater(m["tracks"][0]["durationMs"], 2000)
        _validate_audiobook(self.output, demo.edition(demo.epub()))
        with zipfile.ZipFile(self.output) as output:
            audio = output.read(m["tracks"][0]["relativePath"])
            self.assertIn(b"OpusHead", audio[:100])
