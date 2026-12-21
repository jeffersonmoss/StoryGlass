"""Mocked, offline unit and integration tests for scripts/kokoro.py."""
from __future__ import annotations

from io import BytesIO
import json
import os
from pathlib import Path
import subprocess
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch
import urllib.error
import zipfile

from scripts import demo, kokoro, narrate
from scripts.package_complete_book import _validate_audiobook, package_complete_book
from scripts.reading_ledger import archive, digest, encoded, paragraphs, units


class _PauseRequested(Exception):
    pass


class _FakeHTTPResponse:
    def __init__(self, body: bytes, headers: dict[str, str] | None = None):
        self._stream = BytesIO(body)
        self.headers = headers or {}

    def read(self, size: int = -1) -> bytes:
        return self._stream.read(size)

    def __enter__(self):
        return self

    def __exit__(self, *args):
        return False


def _canonical_export_bytes(text: str, chapters: list[int] | None = None) -> tuple[dict, bytes]:
    rows = paragraphs(text)
    source = b"synthetic-epub-bytes"
    fields = [
        digest(source),
        digest(text.encode("utf-8")),
        "storyglass-epub-text-nfc-utf16-v1",
        str(units(text)),
        str(len(rows)),
    ]
    identity = {
        "editionId": digest("\n".join(fields).encode("utf-8")),
        "sourceSha256": fields[0],
        "canonicalSha256": fields[1],
        "extractionProfile": fields[2],
        "canonicalLength": units(text),
        "paragraphCount": len(rows),
    }
    members = {
        "canonical.txt": text.encode("utf-8"),
        "edition.json": encoded(identity),
        "title.txt": b"Synthetic Title",
    }
    if chapters is not None:
        members["chapters.json"] = encoded(
            {
                "schema": "storyglass-chapter-index-v1",
                "editionId": identity["editionId"],
                "canonicalSha256": identity["canonicalSha256"],
                "chapters": [{"canonicalStart": offset} for offset in chapters],
            }
        )
    return identity, archive(members)


def _assert_contiguous_cues(test: unittest.TestCase, manifest: dict) -> None:
    tracks_by_id = {track["trackId"]: track for track in manifest["tracks"]}
    seen_tracks: set[str] = set()
    by_track: dict[str, list[dict]] = {}
    prev_text_end = 0
    for cue in manifest["cues"]:
        track = tracks_by_id[cue["trackId"]]
        seen_tracks.add(cue["trackId"])
        by_track.setdefault(cue["trackId"], []).append(cue)
        test.assertEqual(cue["source"], "GENERATED_CANONICAL")
        test.assertEqual(cue["confidencePermille"], 1000)
        test.assertGreaterEqual(cue["canonicalStart"], prev_text_end)
        test.assertGreater(cue["canonicalEndExclusive"], cue["canonicalStart"])
        test.assertGreaterEqual(cue["canonicalStart"], track["canonicalStart"])
        test.assertLessEqual(cue["canonicalEndExclusive"], track["canonicalEndExclusive"])
        prev_text_end = cue["canonicalEndExclusive"]
    test.assertEqual(seen_tracks, set(tracks_by_id))
    for track in manifest["tracks"]:
        track_cues = by_track[track["trackId"]]
        test.assertEqual(track_cues[0]["startMs"], 0)
        for prev, curr in zip(track_cues, track_cues[1:]):
            test.assertEqual(prev["endMs"], curr["startMs"])
            test.assertGreater(curr["endMs"], curr["startMs"])
        test.assertEqual(track_cues[-1]["endMs"], track["durationMs"])
        test.assertEqual(track_cues[0]["canonicalStart"], track["canonicalStart"])
        test.assertEqual(track_cues[-1]["canonicalEndExclusive"], track["canonicalEndExclusive"])


class KokoroPureLogicTests(unittest.TestCase):
    def setUp(self):
        network_guard = patch.object(
            kokoro.urllib.request,
            "urlopen",
            side_effect=AssertionError("live network call forbidden in tests"),
        )
        network_guard.start()
        self.addCleanup(network_guard.stop)

    def test_phrase_batches_preserve_unmodified_canonical_utf16_and_bounds(self):
        text = (
            "“Hi 🛟!” she said. Second sentence. Third sentence.\n\n"
            "***\n\n"
            + ("Word " * 120).strip() + "."
        )
        rows = paragraphs(text)
        batches = kokoro.phrase_batches(rows, [0], max_chars=40)
        self.assertGreaterEqual(len(batches), 3)
        self.assertEqual(batches[0].text, "“Hi 🛟!” she said. Second sentence.")
        self.assertEqual(batches[0].phrase_count, 3)
        self.assertEqual(batches[1].text, "Third sentence.")
        self.assertEqual(batches[1].phrase_count, 1)
        utf16 = text.encode("utf-16-le")
        total_phrases = sum(1 for _ in narrate.phrases(rows))
        self.assertEqual(sum(b.phrase_count for b in batches), total_phrases)
        for idx, batch in enumerate(batches):
            self.assertEqual(batch.index, idx)
            self.assertEqual(utf16[batch.start * 2 : batch.end * 2].decode("utf-16-le"), batch.text)
            self.assertEqual(batch.input_sha256, digest(batch.text.encode("utf-8")))
            if batch.phrase_count > 1:
                self.assertLessEqual(len(batch.text), 40)

    def test_phrase_batches_split_on_chapter_boundaries_and_skipped_punctuation(self):
        text = "First line. Second line.\n\n" + "Alpha. " + "*" * 500 + " Beta."
        rows = paragraphs(text)
        second_start = units("First line. ")
        batches = kokoro.phrase_batches(rows, [0, second_start], max_chars=900)
        self.assertEqual(batches[0].chapter, 0)
        self.assertEqual(batches[0].text, "First line.")
        self.assertEqual(batches[1].chapter, second_start)
        self.assertEqual(batches[1].text, "Second line.")
        self.assertEqual(batches[2].text, "Alpha.")
        self.assertNotIn("*" * 100, batches[2].text)

    def test_openrouter_request_protocol_headers_payload_and_retries(self):
        captured: list[tuple[str, str, dict[str, str], dict]] = []
        secret = "sk-or-v1-never-expose-this-secret"
        http_429 = urllib.error.HTTPError(
            kokoro.SPEECH_ENDPOINT,
            429,
            "Too Many Requests",
            {"Retry-After": "1"},
            BytesIO(b'{"error":"rate limit"}'),
        )
        ok_response = _FakeHTTPResponse(
            b"ID3-fake-mp3-audio",
            {"Content-Length": "18", "X-Generation-Id": "gen-123", "X-Request-Id": "req-456"},
        )
        responses = [http_429, ok_response]

        def fake_urlopen(req, timeout=None):
            self.assertNotIn("Authorization", req.headers)
            self.assertIn("Authorization", req.unredirected_hdrs)
            captured.append(
                (
                    req.full_url,
                    req.get_method(),
                    {k.lower(): v for k, v in req.header_items()},
                    json.loads(req.data.decode("utf-8")),
                )
            )
            item = responses.pop(0)
            if isinstance(item, Exception):
                raise item
            return item

        sleeps: list[float] = []
        checkpoints: list[int] = []
        with patch.object(kokoro.urllib.request, "urlopen", side_effect=fake_urlopen), \
                patch.object(kokoro.time, "sleep", side_effect=sleeps.append):
            audio, meta = kokoro.request_speech(
                "One bell means the harbor is open.",
                "bf_lily",
                secret,
                checkpoint=lambda: checkpoints.append(1),
            )

        self.assertEqual(audio, b"ID3-fake-mp3-audio")
        self.assertEqual(meta, {"generationId": "gen-123", "requestId": "req-456"})
        self.assertEqual(sleeps, [1.0])
        self.assertEqual(len(checkpoints), 3)
        self.assertEqual(len(captured), 2)
        url, method, headers, body = captured[0]
        self.assertEqual(url, "https://openrouter.ai/api/v1/audio/speech")
        self.assertEqual(method, "POST")
        self.assertEqual(headers["authorization"], f"Bearer {secret}")
        self.assertEqual(headers["content-type"], "application/json")
        self.assertEqual(headers["accept"], "audio/mpeg")
        self.assertEqual(
            body,
            {
                "model": "hexgrad/kokoro-82m",
                "input": "One bell means the harbor is open.",
                "voice": "bf_lily",
                "response_format": "mp3",
                "speed": 1.0,
                "provider": {"zdr": True, "data_collection": "deny"},
            },
        )

    def test_error_messages_never_leak_api_key_or_bearer_tokens(self):
        secret = "sk-or-v1-top-secret-token-value"
        err_body = f"rejected Bearer {secret} for key {secret}".encode("utf-8")
        http_401 = urllib.error.HTTPError(
            kokoro.SPEECH_ENDPOINT, 401, "Unauthorized", {}, BytesIO(err_body)
        )
        with patch.object(kokoro.urllib.request, "urlopen", side_effect=http_401):
            with self.assertRaises(RuntimeError) as ctx:
                kokoro.request_speech("Hello.", "bf_lily", secret)
        self.assertIn("HTTP 401", str(ctx.exception))
        self.assertNotIn(secret, str(ctx.exception))

        url_err = urllib.error.URLError(f"proxy failed with Bearer {secret}")
        with patch.object(kokoro.urllib.request, "urlopen", side_effect=url_err), \
                patch.object(kokoro.time, "sleep"):
            with self.assertRaises(RuntimeError) as ctx:
                kokoro.request_speech("Hello.", "bf_lily", secret)
        self.assertNotIn(secret, str(ctx.exception))

    def test_request_speech_rejects_json_empty_oversized_and_honors_checkpoint_on_retry(self):
        with patch.object(kokoro.urllib.request, "urlopen", return_value=_FakeHTTPResponse(b'{"error":"bad"}')):
            with self.assertRaisesRegex(RuntimeError, "empty or non-audio"):
                kokoro.request_speech("Hello.", "bf_lily", "sk-test")

        with patch.object(kokoro.urllib.request, "urlopen", return_value=_FakeHTTPResponse(b"")):
            with self.assertRaisesRegex(RuntimeError, "empty or non-audio"):
                kokoro.request_speech("Hello.", "bf_lily", "sk-test")

        huge = _FakeHTTPResponse(b"x", {"Content-Length": str(kokoro.MAX_RESPONSE_BYTES + 1)})
        with patch.object(kokoro.urllib.request, "urlopen", return_value=huge):
            with self.assertRaisesRegex(RuntimeError, "exceeds"):
                kokoro.request_speech("Hello.", "bf_lily", "sk-test")

        http_503 = urllib.error.HTTPError(kokoro.SPEECH_ENDPOINT, 503, "Unavailable", {}, BytesIO(b"busy"))
        calls = 0

        def pause_before_sleep():
            nonlocal calls
            calls += 1
            if calls == 2:
                raise _PauseRequested("paused before retry sleep")

        with patch.object(kokoro.urllib.request, "urlopen", side_effect=http_503), \
                patch.object(kokoro.time, "sleep", side_effect=AssertionError("should not sleep when paused")):
            with self.assertRaises(_PauseRequested):
                kokoro.request_speech("Hello.", "bf_lily", "sk-test", checkpoint=pause_before_sleep)

    def test_decode_pcm_uses_ffmpeg_and_validates_pcm_bounds(self):
        valid_pcm = bytes(kokoro.SAMPLE_RATE * 2)  # 1.0s mono 16-bit PCM
        ok = subprocess.CompletedProcess(["ffmpeg"], 0, stdout=valid_pcm, stderr=b"")
        with patch.object(kokoro.subprocess, "run", return_value=ok) as run_mock:
            out = kokoro.decode_pcm(b"fake-mp3")
        self.assertEqual(out, valid_pcm)
        cmd = run_mock.call_args.args[0]
        self.assertEqual(cmd[:3], ["ffmpeg", "-v", "error"])
        self.assertIn("s16le", cmd)
        self.assertIn(str(kokoro.SAMPLE_RATE), cmd)

        bad_exit = subprocess.CompletedProcess(["ffmpeg"], 1, stdout=b"", stderr=b"invalid data")
        with patch.object(kokoro.subprocess, "run", return_value=bad_exit):
            with self.assertRaisesRegex(ValueError, "ffmpeg failed"):
                kokoro.decode_pcm(b"bad-mp3")

        odd_bytes = subprocess.CompletedProcess(["ffmpeg"], 0, stdout=b"\x00" * 501, stderr=b"")
        with patch.object(kokoro.subprocess, "run", return_value=odd_bytes):
            with self.assertRaisesRegex(ValueError, "misaligned"):
                kokoro.decode_pcm(b"odd-mp3")

        too_short = subprocess.CompletedProcess(["ffmpeg"], 0, stdout=b"\x00" * 10, stderr=b"")
        with patch.object(kokoro.subprocess, "run", return_value=too_short):
            with self.assertRaisesRegex(ValueError, "empty, misaligned, or exceeds"):
                kokoro.decode_pcm(b"short-mp3")

        with patch.object(kokoro.subprocess, "run", side_effect=subprocess.TimeoutExpired(["ffmpeg"], 1)):
            with self.assertRaisesRegex(RuntimeError, "timed out"):
                kokoro.decode_pcm(b"slow-mp3")


class KokoroGenerationAndResumeTests(unittest.TestCase):
    def setUp(self):
        tmp = TemporaryDirectory(prefix="storyglass-kokoro-test-")
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name) / "book"
        demo.build(self.root)
        self.export = self.root / "canonical.zip"
        self.output = self.root / "kokoro.storyaudio"
        self.edition = demo.edition(demo.epub())
        network_guard = patch.object(
            kokoro.urllib.request,
            "urlopen",
            side_effect=AssertionError("live network call forbidden in tests"),
        )
        network_guard.start()
        self.addCleanup(network_guard.stop)

    def _fake_audio_pipeline(self, frame_counts: dict[str, int] | int):
        """Return deterministic fake request_speech, decode_pcm, and compress hooks."""
        calls: list[str] = []

        def fake_request(text: str, voice: str, api_key: str, *, checkpoint=None, **kwargs):
            if checkpoint is not None:
                checkpoint()
            calls.append(text)
            payload = f"MP3:{voice}:{text}".encode("utf-8")
            return payload, {"generationId": f"gen-{len(calls)}"}

        def fake_decode(mp3: bytes, **kwargs) -> bytes:
            text = mp3.decode("utf-8").split(":", 2)[2]
            frames = frame_counts if isinstance(frame_counts, int) else frame_counts[text]
            return bytes(frames * 2)

        def fake_compress(pcm: bytearray, rate: int) -> bytes:
            return b"OggS\x00OpusHead" + digest(bytes(pcm)).encode("ascii")

        return calls, fake_request, fake_decode, fake_compress

    def test_missing_or_invalid_api_key_and_bad_args_fail_safely(self):
        with patch.dict(os.environ, {}, clear=True):
            with self.assertRaisesRegex(ValueError, "OPENROUTER_API_KEY"):
                kokoro.generate(self.export, self.output)
        self.assertFalse(self.output.exists())
        self.assertFalse(self.output.with_name(self.output.name + ".partial").exists())
        self.assertFalse(kokoro._checkpoint_dir(self.output).exists())

        with patch.dict(os.environ, {"OPENROUTER_API_KEY": "bad key\nheader"}, clear=True):
            with self.assertRaisesRegex(ValueError, "invalid characters"):
                kokoro.generate(self.export, self.output)

        with patch.dict(os.environ, {"OPENROUTER_API_KEY": "sk-test"}, clear=True):
            with self.assertRaisesRegex(ValueError, "voice"):
                kokoro.generate(self.export, self.output, voice="bad voice!")
            with self.assertRaisesRegex(ValueError, ".storyaudio"):
                kokoro.generate(self.export, self.root / "wrong.mp3")

    def test_multi_phrase_batch_emits_single_measured_cue_no_hallucinated_alignment(self):
        text = "First sentence. Second sentence. Third sentence.\n\nFourth sentence."
        identity, export_bytes = _canonical_export_bytes(text)
        export_path = self.root / "multi.zip"
        export_path.write_bytes(export_bytes)

        # 24_010 frames at 24_000 Hz = 1000.4167 ms per batch -> cumulative [1000, 2001]
        calls, fake_req, fake_dec, fake_cmp = self._fake_audio_pipeline(24_010)
        progress_events: list[tuple[int, int]] = []
        with patch.dict(os.environ, {"OPENROUTER_API_KEY": "sk-test"}, clear=True), \
                patch.object(kokoro, "request_speech", side_effect=fake_req), \
                patch.object(kokoro, "decode_pcm", side_effect=fake_dec), \
                patch.object(kokoro, "compress", side_effect=fake_cmp):
            manifest = kokoro.generate(
                export_path,
                self.output,
                progress=lambda done, total: progress_events.append((done, total)),
            )

        self.assertEqual(len(calls), 2)
        self.assertEqual(calls[0], "First sentence. Second sentence. Third sentence.")
        self.assertEqual(calls[1], "Fourth sentence.")
        # One cue per measured batch (no fabricated sub-phrase alignment inside batch 0).
        self.assertEqual(len(manifest["cues"]), 2)
        self.assertEqual([(c["startMs"], c["endMs"]) for c in manifest["cues"]], [(0, 1000), (1000, 2001)])
        self.assertEqual(manifest["cues"][0]["canonicalStart"], 0)
        self.assertEqual(manifest["cues"][0]["canonicalEndExclusive"], units(calls[0]))
        self.assertEqual(manifest["cues"][1]["canonicalEndExclusive"], identity["canonicalLength"])
        self.assertEqual(manifest["tracks"][0]["durationMs"], 2001)
        # Progress reported in phrases: 0 -> 3 -> 4 (not batches).
        self.assertEqual(progress_events, [(0, 4), (3, 4), (4, 4)])
        _assert_contiguous_cues(self, manifest)
        _validate_audiobook(self.output, identity)
        self.assertFalse(kokoro._checkpoint_dir(self.output).exists())

    def test_sample_clock_rounding_multi_track_chapters_and_package_complete_book(self):
        with zipfile.ZipFile(self.export) as zf:
            files = {name: zf.read(name) for name in zf.namelist()}
        chapter_index = json.loads(files["edition.json"])
        chapter_index.update(schema="storyglass-chapter-index-v1", chapters=[{"canonicalStart": 35}])
        files["chapters.json"] = encoded(chapter_index)
        modified_export = self.root / "chapters.zip"
        modified_export.write_bytes(archive(files))

        # 151 seconds per batch -> track 1 flushes after 2 batches (302s), track 2 holds remaining 2 batches.
        calls, fake_req, fake_dec, fake_cmp = self._fake_audio_pipeline(kokoro.SAMPLE_RATE * 151)
        with patch.dict(os.environ, {"OPENROUTER_API_KEY": "sk-test"}, clear=True), \
                patch.object(kokoro, "request_speech", side_effect=fake_req), \
                patch.object(kokoro, "decode_pcm", side_effect=fake_dec), \
                patch.object(kokoro, "compress", side_effect=fake_cmp):
            manifest = kokoro.generate(modified_export, self.output, voice="bf_lily")

        self.assertEqual(len(calls), 4)
        self.assertEqual(len(manifest["tracks"]), 2)
        self.assertEqual(manifest["cues"][0]["chapterId"], "chapter@0")
        self.assertEqual(manifest["cues"][1]["chapterId"], "chapter@35")
        self.assertEqual(manifest["cues"][2]["trackId"], "part-2")
        self.assertEqual(manifest["cues"][2]["startMs"], 0)
        _assert_contiguous_cues(self, manifest)
        _validate_audiobook(self.output, self.edition)

        # Verify end-to-end integration with package_complete_book.py
        cb_output = self.root / "Kokoro Book.cb"
        packaged = package_complete_book(
            self.root / f"{demo.TITLE}.epub",
            self.root / f"{demo.TITLE} Plot Bible.md",
            self.root / f"{demo.TITLE}.storybundle",
            self.output,
            cb_output,
            canonical_export=self.export,
        )
        self.assertEqual(packaged["manifest"]["edition"], self.edition)
        with zipfile.ZipFile(cb_output) as cb:
            self.assertIn("audiobook.storyaudio", cb.namelist())

    def test_checkpoint_pause_and_verified_resume_skips_completed_requests(self):
        frame_map = {
            demo.LINES[0]: 24_007,
            demo.LINES[1]: 36_005,
            demo.LINES[2]: 48_009,
            demo.LINES[3]: 60_003,
        }
        secret = "sk-or-v1-secret-must-not-touch-disk"
        calls_run1, fake_req1, fake_dec1, fake_cmp1 = self._fake_audio_pipeline(frame_map)
        progress_run1: list[tuple[int, int]] = []
        completed_before_pause = 0

        def pause_after_two():
            if completed_before_pause >= 2:
                raise _PauseRequested("user paused")

        def track_progress1(done: int, total: int):
            nonlocal completed_before_pause
            completed_before_pause = done
            progress_run1.append((done, total))

        with patch.dict(os.environ, {"OPENROUTER_API_KEY": secret}, clear=True), \
                patch.object(kokoro, "request_speech", side_effect=fake_req1), \
                patch.object(kokoro, "decode_pcm", side_effect=fake_dec1), \
                patch.object(kokoro, "compress", side_effect=fake_cmp1):
            with self.assertRaises(_PauseRequested):
                kokoro.generate(
                    self.export,
                    self.output,
                    voice="bf_lily",
                    progress=track_progress1,
                    checkpoint=pause_after_two,
                )

        self.assertEqual(calls_run1, list(demo.LINES[:2]))
        self.assertEqual(progress_run1, [(0, 4), (1, 4), (2, 4)])
        self.assertFalse(self.output.exists())
        self.assertFalse(self.output.with_name(self.output.name + ".partial").exists())
        work_dir = kokoro._checkpoint_dir(self.output)
        self.assertTrue(work_dir.is_dir())
        # Ensure API key was never written to any checkpoint file.
        for item in work_dir.iterdir():
            self.assertNotIn(secret.encode("utf-8"), item.read_bytes())

        # Resume run: batches 0 and 1 must be verified & reused with zero OpenRouter calls.
        calls_run2, fake_req2, fake_dec2, fake_cmp2 = self._fake_audio_pipeline(frame_map)
        progress_run2: list[tuple[int, int]] = []
        with patch.dict(os.environ, {"OPENROUTER_API_KEY": secret}, clear=True), \
                patch.object(kokoro, "request_speech", side_effect=fake_req2), \
                patch.object(kokoro, "decode_pcm", side_effect=fake_dec2), \
                patch.object(kokoro, "compress", side_effect=fake_cmp2):
            resumed_manifest = kokoro.generate(
                self.export,
                self.output,
                voice="bf_lily",
                progress=lambda done, total: progress_run2.append((done, total)),
            )

        self.assertEqual(calls_run2, list(demo.LINES[2:]))
        self.assertEqual(progress_run2, [(0, 4), (1, 4), (2, 4), (3, 4), (4, 4)])
        self.assertFalse(work_dir.exists())
        _assert_contiguous_cues(self, resumed_manifest)
        _validate_audiobook(self.output, self.edition)

        # Compare resumed output against an uninterrupted fresh run: manifests must match exactly.
        baseline_output = self.root / "baseline.storyaudio"
        _, fake_req3, fake_dec3, fake_cmp3 = self._fake_audio_pipeline(frame_map)
        with patch.dict(os.environ, {"OPENROUTER_API_KEY": secret}, clear=True), \
                patch.object(kokoro, "request_speech", side_effect=fake_req3), \
                patch.object(kokoro, "decode_pcm", side_effect=fake_dec3), \
                patch.object(kokoro, "compress", side_effect=fake_cmp3):
            baseline_manifest = kokoro.generate(self.export, baseline_output, voice="bf_lily")

        self.assertEqual(resumed_manifest, baseline_manifest)

    def test_resume_rejects_corrupted_audio_tampered_duration_and_mismatched_voice(self):
        _, fake_req, fake_dec, fake_cmp = self._fake_audio_pipeline(24_000)
        done_count = 0

        def pause_after_one():
            if done_count >= 1:
                raise _PauseRequested()

        def on_progress(done: int, total: int):
            nonlocal done_count
            done_count = done

        with patch.dict(os.environ, {"OPENROUTER_API_KEY": "sk-test"}, clear=True), \
                patch.object(kokoro, "request_speech", side_effect=fake_req), \
                patch.object(kokoro, "decode_pcm", side_effect=fake_dec), \
                patch.object(kokoro, "compress", side_effect=fake_cmp):
            with self.assertRaises(_PauseRequested):
                kokoro.generate(self.export, self.output, progress=on_progress, checkpoint=pause_after_one)

        work_dir = kokoro._checkpoint_dir(self.output)
        audio_path, sidecar_path = kokoro._batch_paths(work_dir, 0)
        orig_audio = audio_path.read_bytes()
        orig_sidecar = sidecar_path.read_bytes()

        # 1) Different voice against existing checkpoint is rejected before any synthesis.
        with patch.dict(os.environ, {"OPENROUTER_API_KEY": "sk-test"}, clear=True), \
                patch.object(kokoro, "request_speech", side_effect=AssertionError("must not call API")):
            with self.assertRaisesRegex(ValueError, "does not match edition or generation settings"):
                kokoro.generate(self.export, self.output, voice="af_heart")

        # 2) Corrupted cached audio bytes fail hash check.
        audio_path.write_bytes(orig_audio + b"tampered")
        with patch.dict(os.environ, {"OPENROUTER_API_KEY": "sk-test"}, clear=True), \
                patch.object(kokoro, "request_speech", side_effect=AssertionError("must not double-pay")), \
                patch.object(kokoro, "decode_pcm", side_effect=fake_dec), \
                patch.object(kokoro, "compress", side_effect=fake_cmp):
            with self.assertRaisesRegex(ValueError, "audio hash mismatch"):
                kokoro.generate(self.export, self.output)
        audio_path.write_bytes(orig_audio)

        # 3) Tampered sidecar pcmFrames / duration fails decoded PCM duration verification.
        tampered = json.loads(orig_sidecar)
        tampered["pcmFrames"] = 48_000
        tampered["durationMs"] = 2_000
        sidecar_path.write_bytes(encoded(tampered))
        with patch.dict(os.environ, {"OPENROUTER_API_KEY": "sk-test"}, clear=True), \
                patch.object(kokoro, "request_speech", side_effect=AssertionError("must not double-pay")), \
                patch.object(kokoro, "decode_pcm", side_effect=fake_dec), \
                patch.object(kokoro, "compress", side_effect=fake_cmp):
            with self.assertRaisesRegex(ValueError, "decoded duration mismatch"):
                kokoro.generate(self.export, self.output)
        sidecar_path.write_bytes(orig_sidecar)

        # 4) Different canonical edition against existing checkpoint is rejected.
        _, other_export_bytes = _canonical_export_bytes("Different canonical book text.")
        other_export = self.root / "other.zip"
        other_export.write_bytes(other_export_bytes)
        with patch.dict(os.environ, {"OPENROUTER_API_KEY": "sk-test"}, clear=True), \
                patch.object(kokoro, "request_speech", side_effect=AssertionError("must not call API")):
            with self.assertRaisesRegex(ValueError, "does not match edition or generation settings"):
                kokoro.generate(other_export, self.output)

    def test_resume_after_all_batches_completes_without_network_or_api_key(self):
        calls, fake_req, fake_dec, fake_cmp = self._fake_audio_pipeline(24_000)
        done_count = 0

        def pause_before_publish():
            if done_count >= 4:
                raise _PauseRequested("paused after final batch")

        def on_progress(done: int, total: int):
            nonlocal done_count
            done_count = done

        with patch.dict(os.environ, {"OPENROUTER_API_KEY": "sk-test"}, clear=True), \
                patch.object(kokoro, "request_speech", side_effect=fake_req), \
                patch.object(kokoro, "decode_pcm", side_effect=fake_dec), \
                patch.object(kokoro, "compress", side_effect=fake_cmp):
            with self.assertRaises(_PauseRequested):
                kokoro.generate(self.export, self.output, progress=on_progress, checkpoint=pause_before_publish)

        self.assertEqual(len(calls), 4)
        self.assertFalse(self.output.exists())

        with patch.dict(os.environ, {}, clear=True), \
                patch.object(kokoro, "request_speech", side_effect=AssertionError("no network needed")), \
                patch.object(kokoro, "decode_pcm", side_effect=fake_dec), \
                patch.object(kokoro, "compress", side_effect=fake_cmp):
            manifest = kokoro.generate(self.export, self.output)

        _assert_contiguous_cues(self, manifest)
        _validate_audiobook(self.output, self.edition)
        self.assertFalse(kokoro._checkpoint_dir(self.output).exists())

    def test_failure_cleans_own_partial_and_preserves_existing_partial(self):
        partial = self.output.with_name(self.output.name + ".partial")
        with patch.dict(os.environ, {"OPENROUTER_API_KEY": "sk-test"}, clear=True), \
                patch.object(kokoro, "request_speech", side_effect=RuntimeError("provider failure")):
            with self.assertRaisesRegex(RuntimeError, "provider failure"):
                kokoro.generate(self.export, self.output)
            self.assertFalse(self.output.exists())
            self.assertFalse(partial.exists())

            partial.write_bytes(b"in use")
            with self.assertRaises(FileExistsError):
                kokoro.generate(self.export, self.output)
            self.assertEqual(partial.read_bytes(), b"in use")


if __name__ == "__main__":
    unittest.main()
