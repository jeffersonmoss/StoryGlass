"""The demonstration must be reproducible without a network, credentials, or books."""
import hashlib
from io import BytesIO
import json
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest
import wave
from zipfile import ZipFile

from scripts import demo


class DemoTest(unittest.TestCase):
    def test_demo_and_published_members(self):
        with TemporaryDirectory(prefix="storyglass-demo-") as root:
            target = demo.build(Path(root) / "book")
            with self.assertRaises(FileExistsError):
                demo.build(target.parent)
            with ZipFile(target) as book:
                self.assertIsNone(book.testzip())
                outer = json.loads(book.read("manifest.json"))
                identity = outer["edition"]
                source = book.read("book.epub")
                self.assertEqual(identity, demo.edition(source))
                self.assertEqual(set(outer["members"]), {"book", "audiobook", "storyBible", "storyBundle"})
                for entry in outer["members"].values():
                    data = book.read(entry["path"])
                    self.assertEqual(len(data), entry["byteLength"])
                    self.assertEqual(hashlib.sha256(data).hexdigest(), entry["sha256"])
                with ZipFile(BytesIO(book.read("story-bible.storybundle"))) as bundle:
                    bounds = json.loads(bundle.read("boundaries.json"))
                    facts = json.loads(bundle.read("facts.json"))
                    self.assertEqual(len(bounds), len(facts) + 1)
                    self.assertEqual(bounds[0], {"canonicalOffset": 0, "revealSequence": 0})
                    for index, fact in enumerate(facts, 1):
                        end = demo.units("\n\n".join(demo.LINES[:index]))
                        self.assertEqual(bounds[index]["revealSequence"], fact["revealSequence"])
                        self.assertEqual(bounds[index]["canonicalOffset"], end)
                with ZipFile(BytesIO(book.read("audiobook.storyaudio"))) as audio:
                    manifest = json.loads(audio.read("manifest.json"))
                    track, = manifest["tracks"]
                    with wave.open(BytesIO(audio.read(track["relativePath"]))) as pcm:
                        self.assertEqual(pcm.getnframes() * 1000, track["durationMs"] * pcm.getframerate())
                        self.assertNotEqual(set(pcm.readframes(pcm.getnframes())), {0})
                    self.assertEqual(manifest["cues"][-1]["canonicalEndExclusive"], identity["canonicalLength"])
                    self.assertEqual(manifest["cues"][-1]["endMs"], track["durationMs"])
                with ZipFile(Path(__file__).resolve().parents[1] / "examples" / target.name) as published:
                    self.assertEqual(set(published.namelist()), set(book.namelist()))
                    for name in book.namelist():
                        self.assertEqual(published.read(name), book.read(name))
                self.assertEqual(source, (Path(__file__).resolve().parents[1] /
                                          "examples" / outer["sourceName"]).read_bytes())

    def test_utf16_units(self):
        self.assertEqual(demo.units("⛵🔔"), 3)
