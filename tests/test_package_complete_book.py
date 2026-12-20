import hashlib
import json
import tempfile
import unittest
import zipfile
from pathlib import Path

from scripts import package_complete_book as producer


def sha256(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


class CompleteBookPackageTests(unittest.TestCase):
    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory(prefix="storyglass-complete-book-tests-")
        self.addCleanup(self.temporary.cleanup)
        self.root = Path(self.temporary.name)
        self.edition = {
            "editionId": "a" * 64,
            "sourceSha256": sha256(b"generated book bytes"),
            "canonicalSha256": "c" * 64,
            "extractionProfile": "generated-test-profile",
            "canonicalLength": 42,
            "paragraphCount": 3,
        }
        self.book = self.root / "Generated Edition.EPUB"
        self.book.write_bytes(b"generated book bytes")
        self.bible = self.root / "story bible.md"
        self.bible.write_bytes(b"# Generated Story Bible\n")
        self.bundle = self.root / "story-bible.storybundle"
        self._write_bundle(self.bundle, self.edition, sha256(self.bible.read_bytes()))
        self.audiobook = self.root / "audiobook.storyaudio"
        self._write_audio(self.audiobook)
        self.output = self.root / "complete book.cb"

    def _write_bundle(self, path: Path, edition: dict, bible_sha: str):
        provenance = {
            "bundleSchemaVersion": "story-bundle-v1",
            "edition": edition,
            "exportProfile": "storyglass-story-bible-export-v1",
            "schemaVersion": "story-bundle-provenance-v1",
            "sourceBibleSha256": bible_sha,
        }
        payloads = {
            "boundaries.json": b"[]",
            "facts.json": b"[]",
            "provenance.json": json.dumps(provenance).encode(),
        }
        members = [
            {"path": name, "sha256": sha256(data), "size": len(data)}
            for name, data in payloads.items()
        ]
        manifest = {
            "schemaVersion": "story-bundle-v1",
            "edition": edition,
            "signerKeyId": "generated-test-signer",
            "members": members,
            "boundariesMember": "boundaries.json",
            "factsMember": "facts.json",
            "provenanceMember": "provenance.json",
        }
        with zipfile.ZipFile(path, "w", compression=zipfile.ZIP_STORED) as archive:
            archive.writestr("manifest.json", json.dumps(manifest).encode())
            archive.writestr("manifest.sig", b"signature not authenticated by this producer")
            for name, data in payloads.items():
                archive.writestr(name, data)

    def _write_audio(self, path: Path, *, edition: dict | None = None, track_data: bytes = b"OggS-generated track",
                     declared_sha: str | None = None, schema: str = "storyglass-audiobook-cues-v1",
                     manifest_padding: int = 0):
        edition = edition or self.edition
        cue = (
            [0, 0, 100, 0, edition["canonicalLength"], 0, 0, edition["canonicalLength"], 500]
            if schema == "storyglass-audiobook-words-v2" else {
                "trackId": "track-one",
                "startMs": 0,
                "endMs": 100,
                "canonicalStart": 0,
                "canonicalEndExclusive": edition["canonicalLength"],
                "chapterId": "chapter@0",
                "sentenceId": f"sentence@0:{edition['canonicalLength']}",
                "source": "GENERATED_CANONICAL",
                "confidencePermille": 1000,
            }
        )
        manifest = {
            "schema": schema,
            "editionId": edition["editionId"],
            "canonicalSha256": edition["canonicalSha256"],
            "canonicalLength": edition["canonicalLength"],
            "tracks": [{
                "trackId": "track-one",
                "relativePath": "audio/track-one.opus",
                "mediaType": "audio/ogg",
                "sha256": declared_sha or sha256(track_data),
                "byteLength": len(track_data),
                "durationMs": 100,
                "canonicalStart": 0,
                "canonicalEndExclusive": edition["canonicalLength"],
            }],
            "cues": [cue],
        }
        manifest_bytes = json.dumps(manifest, separators=(",", ":")).encode() + b" " * manifest_padding
        with zipfile.ZipFile(path, "w", compression=zipfile.ZIP_STORED) as archive:
            archive.writestr("manifest.json", manifest_bytes)
            archive.writestr("audio/track-one.opus", track_data)

    def _write_canonical_export(self, path: Path, edition: dict, canonical: str):
        with zipfile.ZipFile(path, "w", compression=zipfile.ZIP_STORED) as archive:
            archive.writestr("edition.json", json.dumps(edition).encode())
            archive.writestr("canonical.txt", canonical.encode())
            archive.writestr("title.txt", b"Generated title")

    def test_round_trip_has_exact_stored_layout_and_manifest(self):
        result = producer.package_complete_book(
            self.book, self.bible, self.bundle, self.audiobook, self.output,
        )
        expected_paths = {
            "manifest.json", "book.epub", "story-bible.md",
            "story-bible.storybundle", "audiobook.storyaudio",
        }
        with zipfile.ZipFile(self.output) as archive:
            self.assertEqual(expected_paths, set(archive.namelist()))
            self.assertTrue(all(info.compress_type == zipfile.ZIP_STORED for info in archive.infolist()))
            manifest_bytes = archive.read("manifest.json")
            manifest = json.loads(manifest_bytes)
            self.assertEqual(producer.SCHEMA, manifest["schemaVersion"])
            self.assertEqual(self.edition, manifest["edition"])
            self.assertEqual(self.book.name, manifest["sourceName"])
            self.assertEqual({"book", "storyBible", "storyBundle", "audiobook"}, set(manifest["members"]))
            for key, item in manifest["members"].items():
                self.assertEqual({"path", "sha256", "byteLength"}, set(item))
                content = archive.read(item["path"])
                self.assertEqual(item["byteLength"], len(content))
                self.assertEqual(item["sha256"], sha256(content))
            self.assertEqual(b"generated book bytes", archive.read("book.epub"))
        self.assertEqual(manifest, result["manifest"])

    def test_progress_is_real_copied_bytes_and_does_not_change_archive(self):
        # Multiple copying blocks prove intermediate progress, not just 0/100.
        self.book.write_bytes(b'x'*(producer.COPY_CHUNK*2+3))
        self.edition['sourceSha256']=sha256(self.book.read_bytes())
        self._write_bundle(self.bundle,self.edition,sha256(self.bible.read_bytes()))
        events=[]
        producer.package_complete_book(self.book,self.bible,self.bundle,self.audiobook,self.output,
                                      on_progress=lambda done,total:events.append((done,total)))
        baseline=self.root/'without observer.cb'
        producer.package_complete_book(self.book,self.bible,self.bundle,self.audiobook,baseline)
        self.assertEqual(self.output.read_bytes(),baseline.read_bytes())
        self.assertEqual(events[0][0],0)
        self.assertGreater(len(events),5)
        self.assertEqual(events[-1][0],events[-1][1])
        self.assertEqual(sorted(x for x,_ in events),[x for x,_ in events])
        with zipfile.ZipFile(self.output) as archive:
            self.assertEqual(events[-1][0],sum(i.file_size for i in archive.infolist()))

    def test_failed_progress_observer_does_not_fail_or_change_package(self):
        def observer(*args):raise OSError('UI telemetry unavailable')
        producer.package_complete_book(self.book,self.bible,self.bundle,self.audiobook,self.output,on_progress=observer)
        baseline=self.root/'without observer.cb'
        producer.package_complete_book(self.book,self.bible,self.bundle,self.audiobook,baseline)
        self.assertEqual(self.output.read_bytes(),baseline.read_bytes())

    def test_rejects_story_bible_or_source_that_breaks_provenance_binding(self):
        self.bible.write_bytes(b"different Bible")
        with self.assertRaisesRegex(ValueError, "Story Bible"):
            producer.package_complete_book(self.book, self.bible, self.bundle, self.audiobook, self.output)
        self.bible.write_bytes(b"# Generated Story Bible\n")
        self.book.write_bytes(b"different source")
        with self.assertRaisesRegex(ValueError, "book source"):
            producer.package_complete_book(self.book, self.bible, self.bundle, self.audiobook, self.output)

    def test_rejects_audiobook_edition_identity_mismatch(self):
        wrong = dict(self.edition, canonicalSha256="d" * 64)
        self._write_audio(self.audiobook, edition=wrong)
        with self.assertRaisesRegex(ValueError, "edition identity"):
            producer.package_complete_book(self.book, self.bible, self.bundle, self.audiobook, self.output)

    def test_rejects_corrupt_audio_track_content(self):
        self._write_audio(self.audiobook, declared_sha="e" * 64)
        with self.assertRaisesRegex(ValueError, "track content"):
            producer.package_complete_book(self.book, self.bible, self.bundle, self.audiobook, self.output)

    def test_accepts_v2_audio_manifest_larger_than_outer_manifest_limit(self):
        self._write_audio(
            self.audiobook, schema="storyglass-audiobook-words-v2", manifest_padding=producer.MAX_MANIFEST_BYTES + 1,
        )
        result = producer.package_complete_book(
            self.book, self.bible, self.bundle, self.audiobook, self.output,
        )
        with zipfile.ZipFile(self.audiobook) as source_audio:
            self.assertGreater(len(source_audio.read("manifest.json")), producer.MAX_MANIFEST_BYTES)
        self.assertEqual(str(self.output), result["output"])
        with zipfile.ZipFile(self.output) as archive:
            self.assertEqual(self.audiobook.read_bytes(), archive.read("audiobook.storyaudio"))

    def test_rejects_bundle_inner_member_hash_mismatch(self):
        with zipfile.ZipFile(self.bundle, "r") as source:
            records = {name: source.read(name) for name in source.namelist()}
        records["boundaries.json"] = b"{}"
        with zipfile.ZipFile(self.bundle, "w", compression=zipfile.ZIP_STORED) as changed:
            for name, data in records.items():
                changed.writestr(name, data)
        with self.assertRaisesRegex(ValueError, "member hash"):
            producer.package_complete_book(self.book, self.bible, self.bundle, self.audiobook, self.output)

    def test_rejects_bundle_extra_member(self):
        with zipfile.ZipFile(self.bundle, "a", compression=zipfile.ZIP_STORED) as archive:
            archive.writestr("undeclared.json", b"extra")
        with self.assertRaisesRegex(ValueError, "undeclared"):
            producer.package_complete_book(self.book, self.bible, self.bundle, self.audiobook, self.output)

    def test_source_only_package_uses_canonical_export_and_has_only_required_role(self):
        canonical = "Generated canonical text."
        edition = dict(
            self.edition,
            canonicalSha256=sha256(canonical.encode()),
            canonicalLength=len(canonical.encode("utf-16-le")) // 2,
            paragraphCount=1,
        )
        canonical_export = self.root / "canonical export.zip"
        self._write_canonical_export(canonical_export, edition, canonical)
        output = self.root / "source only.cb"
        producer.package_complete_book(
            self.book, None, None, None, output, canonical_export=canonical_export,
        )
        with zipfile.ZipFile(output) as archive:
            self.assertEqual({"manifest.json", "book.epub"}, set(archive.namelist()))
            manifest = json.loads(archive.read("manifest.json"))
        self.assertEqual({"book"}, set(manifest["members"]))
        self.assertEqual(edition, manifest["edition"])

    def test_bundle_only_preserves_bundle_without_inventing_bible_or_audio(self):
        output = self.root / "bundle only.cb"
        producer.package_complete_book(self.book, None, self.bundle, None, output)
        with zipfile.ZipFile(output) as archive:
            self.assertEqual({"manifest.json", "book.epub", "story-bible.storybundle"}, set(archive.namelist()))
            manifest = json.loads(archive.read("manifest.json"))
        self.assertEqual({"book", "storyBundle"}, set(manifest["members"]))

    def test_audio_only_package_uses_canonical_export_and_checks_audio_binding(self):
        canonical = "Canonical audio-only edition."
        edition = dict(
            self.edition,
            canonicalSha256=sha256(canonical.encode()),
            canonicalLength=len(canonical.encode("utf-16-le")) // 2,
            paragraphCount=1,
        )
        canonical_export = self.root / "canonical audio export.zip"
        self._write_canonical_export(canonical_export, edition, canonical)
        self._write_audio(self.audiobook, edition=edition)
        output = self.root / "audio only.cb"
        producer.package_complete_book(
            self.book, None, None, self.audiobook, output, canonical_export=canonical_export,
        )
        with zipfile.ZipFile(output) as archive:
            self.assertEqual({"manifest.json", "book.epub", "audiobook.storyaudio"}, set(archive.namelist()))
            manifest = json.loads(archive.read("manifest.json"))
        self.assertEqual({"book", "audiobook"}, set(manifest["members"]))

    def test_rejects_bundle_and_canonical_export_identity_conflict(self):
        canonical = "Conflicting canonical text."
        edition = dict(
            self.edition,
            canonicalSha256=sha256(canonical.encode()),
            canonicalLength=len(canonical.encode("utf-16-le")) // 2,
            paragraphCount=1,
        )
        canonical_export = self.root / "conflicting canonical export.zip"
        self._write_canonical_export(canonical_export, edition, canonical)
        with self.assertRaisesRegex(ValueError, "editions differ"):
            producer.package_complete_book(
                self.book, self.bible, self.bundle, self.audiobook, self.output,
                canonical_export=canonical_export,
            )

    def test_final_no_overwrite_link_preserves_destination_created_during_packaging(self):
        from unittest import mock

        sentinel = b"created by competing destination writer"
        write_member = producer._write_bytes_member

        def create_destination_then_write(archive, name, data):
            self.output.write_bytes(sentinel)
            write_member(archive, name, data)

        with mock.patch.object(producer, "_write_bytes_member", side_effect=create_destination_then_write):
            with self.assertRaises(FileExistsError):
                producer.package_complete_book(self.book, self.bible, self.bundle, self.audiobook, self.output)
        self.assertEqual(sentinel, self.output.read_bytes())
        self.assertEqual([], list(self.root.glob("complete book partial*.cb")))

    def test_existing_output_is_preserved_without_overwrite_and_on_failed_overwrite(self):
        sentinel = b"keep this pre-existing output"
        self.output.write_bytes(sentinel)
        with self.assertRaises(FileExistsError):
            producer.package_complete_book(self.book, self.bible, self.bundle, self.audiobook, self.output)
        self.assertEqual(sentinel, self.output.read_bytes())
        self._write_audio(self.audiobook, declared_sha="f" * 64)
        with self.assertRaisesRegex(ValueError, "track content"):
            producer.package_complete_book(
                self.book, self.bible, self.bundle, self.audiobook, self.output, overwrite=True,
            )
        self.assertEqual(sentinel, self.output.read_bytes())
        self.assertEqual([], list(self.root.glob("complete book partial*.cb")))


if __name__ == "__main__":
    unittest.main()
