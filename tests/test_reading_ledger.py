import json
from io import BytesIO
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest
from zipfile import ZipFile

from scripts import demo
from scripts.reading_ledger import compile_ledger, paragraphs, read_export


class LedgerTest(unittest.TestCase):
    def setUp(self):
        self.identity = demo.edition(demo.epub())
        self.rows = paragraphs("\n\n".join(demo.LINES))

    def compile(self, entries, edition=None):
        ledger = dict(editionId=edition or self.identity["editionId"], entries=entries)
        return compile_ledger(self.identity, self.rows, ledger, b"# Prototype")

    def test_delayed_facts_use_latest_evidence_and_share_a_boundary(self):
        payload = self.compile([
            dict(reveal_seq=1, evidence_seqs=[1, 3], statement="Depends on later evidence."),
            dict(reveal_seq=2, evidence_seqs=[2], reader_safe_at_seq=3, statement="Explicitly delayed."),
            dict(reveal_seq=2, evidence_seqs=[2], statement="Available sooner."),
        ])
        with ZipFile(BytesIO(payload)) as archive:
            bounds = json.loads(archive.read("boundaries.json"))
            facts = json.loads(archive.read("facts.json"))
        self.assertEqual([row["canonicalOffset"] for row in bounds], [0, self.rows[1]["end"], self.rows[2]["end"]])
        self.assertEqual([row["revealSequence"] for row in facts], [2, 2, 1])

    def test_wrong_edition_unknown_evidence_and_invalid_claims_are_rejected(self):
        row = dict(reveal_seq=2, evidence_seqs=[2], statement="A ship approaches.")
        with self.assertRaises(ValueError):
            self.compile([row], "0" * 64)
        for edit in ({"evidence_seqs": [1]}, {"statement": "  "}, {"evidence_seqs": [2, True]},
                     {"evidence_seqs": [2, 99]}, {"reveal_seq": -1}, {"reader_safe_at_seq": False},
                     {"statement": "🔔" * 4001}, {"extra": "ignored?"}):
            with self.subTest(edit=list(edit)), self.assertRaises(ValueError):
                self.compile([{**row, **edit}])

    def test_uses_utf16_and_exact_export(self):
        self.assertEqual([row["end"] for row in paragraphs("a🔔\n\nb")], [3, 6])
        with TemporaryDirectory(prefix="storyglass-ledger-") as tmp:
            folder = Path(tmp) / "example"
            demo.build(folder)
            self.assertEqual((self.identity, self.rows), read_export(folder / "canonical.zip"))
