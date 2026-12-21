"""Mocked, offline unit and integration tests for scripts/factory_bible.py."""
from __future__ import annotations

from io import BytesIO
import json
import os
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch
import urllib.error
import zipfile

from scripts import demo, factory_bible
from scripts.package_complete_book import package_complete_book
from scripts.reading_ledger import archive, compile_ledger, digest, encoded, paragraphs, units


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


def _canonical_export_bytes(text: str, title: str = "Synthetic Title") -> tuple[dict, bytes]:
    rows = paragraphs(text)
    source = b"synthetic-epub-bytes-" + title.encode("utf-8")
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
        "title.txt": title.encode("utf-8"),
    }
    return identity, archive(members)


def _completion_http_response(
    payload: dict | str,
    *,
    finish_reason: str = "stop",
    gen_id: str = "gen-1",
    headers: dict[str, str] | None = None,
) -> _FakeHTTPResponse:
    content = payload if isinstance(payload, str) else json.dumps(payload, ensure_ascii=False)
    envelope = {
        "id": gen_id,
        "choices": [
            {
                "finish_reason": finish_reason,
                "message": {"role": "assistant", "content": content},
            }
        ],
    }
    raw = json.dumps(envelope, ensure_ascii=False).encode("utf-8")
    merged_headers = {"Content-Length": str(len(raw))}
    if headers:
        merged_headers.update(headers)
    return _FakeHTTPResponse(raw, merged_headers)


class FactoryBiblePureLogicTests(unittest.TestCase):
    def setUp(self):
        network_guard = patch.object(
            factory_bible.urllib.request,
            "urlopen",
            side_effect=AssertionError("live network call forbidden in tests"),
        )
        network_guard.start()
        self.addCleanup(network_guard.stop)

    def test_paragraph_chunks_preserve_exact_canonical_sources_and_bounds(self):
        long_para = "A" * 60 + "🔔"
        text = "\n\n".join(
            [
                "First line with  exact spacing.",
                "Second line.",
                long_para,
                "Fourth line.",
                "Fifth line.",
            ]
        )
        rows = paragraphs(text)
        chunks = factory_bible.paragraph_chunks(rows, max_chars=50, max_paragraphs=2)
        self.assertEqual(len(chunks), 3)
        self.assertEqual([(c.index, c.start_seq, c.end_seq, c.paragraph_count) for c in chunks], [
            (0, 1, 2, 2),
            (1, 3, 3, 1),
            (2, 4, 5, 2),
        ])
        reconstructed = [row for chunk in chunks for row in chunk.rows]
        self.assertEqual(reconstructed, rows)
        self.assertEqual(chunks[0].rows[0]["text"], "First line with  exact spacing.")
        self.assertEqual(chunks[1].rows[0]["text"], long_para)
        expected_fp = [[r["seq"], r["start"], r["end"], r["text"]] for r in chunks[0].rows]
        self.assertEqual(chunks[0].input_sha256, digest(encoded(expected_fp)))

    def test_openrouter_request_protocol_headers_payload_no_fallback_and_retries(self):
        captured: list[tuple[str, str, dict[str, str], dict]] = []
        secret = "sk-or-v1-never-expose-this-secret"
        http_429 = urllib.error.HTTPError(
            factory_bible.CHAT_ENDPOINT,
            429,
            "Too Many Requests",
            {"Retry-After": "1"},
            BytesIO(b'{"error":"rate limit"}'),
        )
        ok_response = _completion_http_response(
            {"editionId": "abc", "markdown": "# Bible"},
            gen_id="gen-123",
            headers={"X-Request-Id": "req-456"},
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
        messages = [
            {"role": "system", "content": "sys"},
            {"role": "user", "content": "usr"},
        ]
        with patch.object(factory_bible.urllib.request, "urlopen", side_effect=fake_urlopen), \
                patch.object(factory_bible.time, "sleep", side_effect=sleeps.append):
            parsed, meta = factory_bible.request_completion(
                messages,
                "openai/gpt-4o-mini",
                secret,
                checkpoint=lambda: checkpoints.append(1),
            )

        self.assertEqual(parsed, {"editionId": "abc", "markdown": "# Bible"})
        self.assertEqual(meta, {"generationId": "gen-123", "requestId": "req-456"})
        self.assertEqual(sleeps, [1.0])
        self.assertEqual(len(checkpoints), 3)
        self.assertEqual(len(captured), 2)
        url, method, headers, body = captured[0]
        self.assertEqual(url, "https://openrouter.ai/api/v1/chat/completions")
        self.assertEqual(method, "POST")
        self.assertEqual(headers["authorization"], f"Bearer {secret}")
        self.assertEqual(headers["content-type"], "application/json")
        self.assertEqual(headers["accept"], "application/json")
        self.assertEqual(
            body,
            {
                "model": "openai/gpt-4o-mini",
                "messages": messages,
                "temperature": 0,
                "stream": False,
                "response_format": {"type": "json_object"},
                "provider": {"allow_fallbacks": False, "data_collection": "deny", "zdr": True},
            },
        )

    def test_minimal_safe_errors_never_leak_api_key_bearer_or_body(self):
        secret = "sk-or-v1-top-secret-token-value"
        err_body = f"rejected Bearer {secret} with SECRET_MANUSCRIPT_EXCERPT".encode("utf-8")
        http_401 = urllib.error.HTTPError(
            factory_bible.CHAT_ENDPOINT, 401, "Unauthorized", {}, BytesIO(err_body)
        )
        with patch.object(factory_bible.urllib.request, "urlopen", side_effect=http_401):
            with self.assertRaises(RuntimeError) as ctx:
                factory_bible.request_completion(
                    [{"role": "user", "content": "hi"}], "openai/gpt-4o-mini", secret
                )
        self.assertEqual(str(ctx.exception), "OpenRouter request failed (HTTP 401)")
        self.assertNotIn(secret, str(ctx.exception))
        self.assertNotIn("SECRET_MANUSCRIPT_EXCERPT", str(ctx.exception))

        url_err = urllib.error.URLError(f"proxy failed with Bearer {secret}")
        with patch.object(factory_bible.urllib.request, "urlopen", side_effect=url_err), \
                patch.object(factory_bible.time, "sleep"):
            with self.assertRaises(RuntimeError) as ctx:
                factory_bible.request_completion(
                    [{"role": "user", "content": "hi"}], "openai/gpt-4o-mini", secret
                )
        self.assertEqual(str(ctx.exception), "OpenRouter transport error")
        self.assertNotIn(secret, str(ctx.exception))

        with patch.object(factory_bible.urllib.request, "urlopen", side_effect=TimeoutError("secret timeout")), \
                patch.object(factory_bible.time, "sleep"):
            with self.assertRaises(RuntimeError) as ctx:
                factory_bible.request_completion(
                    [{"role": "user", "content": "hi"}], "openai/gpt-4o-mini", secret
                )
        self.assertEqual(str(ctx.exception), "OpenRouter request timed out")

    def test_request_completion_rejects_incomplete_error_non_json_oversized_and_honors_checkpoint(self):
        msgs = [{"role": "user", "content": "hi"}]

        truncated = _completion_http_response({"editionId": "x"}, finish_reason="length")
        with patch.object(factory_bible.urllib.request, "urlopen", return_value=truncated):
            with self.assertRaisesRegex(RuntimeError, "did not finish cleanly"):
                factory_bible.request_completion(msgs, "openai/gpt-4o-mini", "sk-test")

        err_envelope = _FakeHTTPResponse(b'{"error":{"message":"overloaded"}}')
        with patch.object(factory_bible.urllib.request, "urlopen", return_value=err_envelope):
            with self.assertRaisesRegex(RuntimeError, "error response"):
                factory_bible.request_completion(msgs, "openai/gpt-4o-mini", "sk-test")

        prose_wrapped = _completion_http_response('Here is your JSON: {"editionId": "x"}')
        with patch.object(factory_bible.urllib.request, "urlopen", return_value=prose_wrapped):
            with self.assertRaisesRegex(ValueError, "valid UTF-8 JSON"):
                factory_bible.request_completion(msgs, "openai/gpt-4o-mini", "sk-test")

        dup_keys = _completion_http_response('{"editionId":"a","editionId":"b"}')
        with patch.object(factory_bible.urllib.request, "urlopen", return_value=dup_keys):
            with self.assertRaisesRegex(ValueError, "duplicate JSON keys"):
                factory_bible.request_completion(msgs, "openai/gpt-4o-mini", "sk-test")

        huge = _FakeHTTPResponse(b"x", {"Content-Length": str(factory_bible.MAX_RESPONSE_BYTES + 1)})
        with patch.object(factory_bible.urllib.request, "urlopen", return_value=huge):
            with self.assertRaisesRegex(RuntimeError, "exceeds"):
                factory_bible.request_completion(msgs, "openai/gpt-4o-mini", "sk-test")

        http_503 = urllib.error.HTTPError(factory_bible.CHAT_ENDPOINT, 503, "Unavailable", {}, BytesIO(b"busy"))
        calls = 0

        def pause_before_sleep():
            nonlocal calls
            calls += 1
            if calls == 2:
                raise _PauseRequested("paused before retry sleep")

        with patch.object(factory_bible.urllib.request, "urlopen", side_effect=http_503), \
                patch.object(factory_bible.time, "sleep", side_effect=AssertionError("should not sleep when paused")):
            with self.assertRaises(_PauseRequested):
                factory_bible.request_completion(msgs, "openai/gpt-4o-mini", "sk-test", checkpoint=pause_before_sleep)

    def test_chunk_validation_enforces_shape_source_bounds_and_no_future_leakage(self):
        text = "\n\n".join(f"Paragraph {i} event." for i in range(1, 7))
        identity, _ = _canonical_export_bytes(text)
        rows = paragraphs(text)
        chunks = factory_bible.paragraph_chunks(rows, max_paragraphs=2)
        chunk0, chunk1 = chunks[0], chunks[1]

        base = {
            "editionId": identity["editionId"],
            "summary": "Established through paragraph 2.",
            "notes": "- Event 1\n- Event 2",
            "entries": [
                {"reveal_seq": 1, "evidence_seqs": [1], "statement": "Paragraph one establishes fact one."},
            ],
        }
        validated0 = factory_bible._validate_chunk_result(base, identity, chunk0, len(rows))
        self.assertEqual(validated0["entries"][0]["reveal_seq"], 1)

        # Top-level shape / edition checks
        for bad_top in (
            {**base, "editionId": "0" * 64},
            {**base, "extra": 1},
            {"editionId": identity["editionId"], "summary": "ok", "entries": []},
            {**base, "summary": "   "},
        ):
            with self.subTest(bad_top=list(bad_top)), self.assertRaises(ValueError):
                factory_bible._validate_chunk_result(bad_top, identity, chunk0, len(rows))

        # Entry shape, source bounds, and future leakage checks on chunk 0 (paragraphs 1..2)
        valid_entry = {"reveal_seq": 1, "evidence_seqs": [1], "statement": "Valid fact."}
        bad_entries = [
            {**valid_entry, "extra": "nope"},
            {**valid_entry, "reveal_seq": True},
            {**valid_entry, "reveal_seq": 0},
            {**valid_entry, "reveal_seq": 99},
            {**valid_entry, "reveal_seq": 3, "evidence_seqs": [3]},  # future paragraph!
            {**valid_entry, "evidence_seqs": []},
            {**valid_entry, "evidence_seqs": [1, True]},
            {**valid_entry, "evidence_seqs": [1, 0]},
            {**valid_entry, "evidence_seqs": [1, 99]},
            {**valid_entry, "evidence_seqs": [1, 3]},  # future paragraph evidence!
            {**valid_entry, "evidence_seqs": [2]},  # missing reveal_seq
            {**valid_entry, "reader_safe_at_seq": False},
            {**valid_entry, "reader_safe_at_seq": 3},  # future reader_safe_at_seq!
            {"reveal_seq": 1, "evidence_seqs": [1, 2], "reader_safe_at_seq": 1, "statement": "Early safe."},
            {**valid_entry, "statement": "   "},
            {**valid_entry, "statement": "🔔" * 4001},
        ]
        for bad_entry in bad_entries:
            with self.subTest(bad_entry=bad_entry), self.assertRaises(ValueError):
                factory_bible._validate_chunk_result({**base, "entries": [bad_entry]}, identity, chunk0, len(rows))

        # Out-of-order reveals inside chunk 0
        with self.assertRaisesRegex(ValueError, "out of order"):
            factory_bible._validate_chunk_result(
                {
                    **base,
                    "entries": [
                        {"reveal_seq": 2, "evidence_seqs": [2], "statement": "Second."},
                        {"reveal_seq": 1, "evidence_seqs": [1], "statement": "First."},
                    ],
                },
                identity,
                chunk0,
                len(rows),
            )

        # Retroactive hindsight from chunk 1 (paragraphs 3..4) into chunk 0 is rejected
        with self.assertRaisesRegex(ValueError, "precedes current chunk"):
            factory_bible._validate_chunk_result(
                {
                    **base,
                    "entries": [{"reveal_seq": 2, "evidence_seqs": [2], "statement": "Retroactive fact."}],
                },
                identity,
                chunk1,
                len(rows),
            )

        # Valid backward cross-chunk evidence and delayed safe disclosure inside chunk 1 are accepted
        validated1 = factory_bible._validate_chunk_result(
            {
                "editionId": identity["editionId"],
                "summary": "Established through paragraph 4.",
                "notes": "- Cross-chunk connection",
                "entries": [
                    {"reveal_seq": 3, "evidence_seqs": [3, 1], "statement": "Links paragraph 1 and 3."},
                    {
                        "reveal_seq": 3,
                        "evidence_seqs": [3],
                        "reader_safe_at_seq": 4,
                        "statement": "Safely revealed at paragraph 4.",
                    },
                ],
            },
            identity,
            chunk1,
            len(rows),
        )
        self.assertEqual(validated1["entries"][0]["evidence_seqs"], [1, 3])
        self.assertEqual(validated1["entries"][1]["reader_safe_at_seq"], 4)

    def test_model_validation_rejects_invalid_and_auto_fallback_models(self):
        self.assertEqual(factory_bible._validate_model("openai/gpt-4o-mini"), "openai/gpt-4o-mini")
        self.assertEqual(
            factory_bible._validate_model("~deepseek/deepseek-flash-latest:nitro"),
            "~deepseek/deepseek-flash-latest:nitro",
        )
        for bad in ("", "gpt-4o", "openai/gpt 4o", "openai/gpt-4o\nX: 1", "../evil/model", "openrouter/auto", "OpenRouter/Auto"):
            with self.subTest(model=bad), self.assertRaises(ValueError):
                factory_bible._validate_model(bad)


class FactoryBibleGenerationAndResumeTests(unittest.TestCase):
    def setUp(self):
        tmp = TemporaryDirectory(prefix="storyglass-factory-bible-test-")
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name) / "book"
        demo.build(self.root)
        self.export = self.root / "canonical.zip"
        self.edition = demo.edition(demo.epub())
        self.out_dir = self.root / "bible-out"
        network_guard = patch.object(
            factory_bible.urllib.request,
            "urlopen",
            side_effect=AssertionError("live network call forbidden in tests"),
        )
        network_guard.start()
        self.addCleanup(network_guard.stop)

    def _fake_llm_router(self, *, custom_entries: dict[int, list[dict]] | None = None):
        """Deterministic mocked OpenRouter completion handler inspecting stage payloads."""
        calls: list[tuple[str, dict]] = []

        def fake_request(messages: list[dict[str, str]], model: str, api_key: str, *, checkpoint=None, **kwargs):
            if checkpoint is not None:
                checkpoint()
            payload = json.loads(messages[1]["content"])
            edition_id = payload["editionId"]
            if "chunk" in payload:
                chunk_meta = payload["chunk"]
                idx = chunk_meta["index"]
                calls.append(("chunk", payload))
                if custom_entries is not None and idx in custom_entries:
                    entries = custom_entries[idx]
                else:
                    entries = [
                        {
                            "reveal_seq": p["seq"],
                            "evidence_seqs": [p["seq"]],
                            "statement": f"Fact from paragraph {p['seq']}: {p['text']}",
                        }
                        for p in payload["paragraphs"]
                    ]
                return (
                    {
                        "editionId": edition_id,
                        "summary": f"Summary through paragraph {chunk_meta['end_seq']}.",
                        "notes": f"Notes for paragraphs {chunk_meta['start_seq']}-{chunk_meta['end_seq']}.",
                        "entries": entries,
                    },
                    {"generationId": f"gen-chunk-{idx}"},
                )
            if "sections" in payload:
                calls.append(("fold", payload))
                span = payload["span"]
                return (
                    {
                        "editionId": edition_id,
                        "notes": f"Folded notes {span['start_seq']}-{span['end_seq']}.",
                    },
                    {"generationId": f"gen-fold-{len(calls)}"},
                )
            calls.append(("bible", payload))
            lines = [f"# {payload['title']}", "", "## Orientation", payload["final_summary"], "", "## Chronology"]
            for item in payload["chunk_notes"]:
                lines.append(f"- {item['start_seq']}-{item['end_seq']}: {item['notes']}")
            return (
                {"editionId": edition_id, "markdown": "\n".join(lines)},
                {"generationId": "gen-bible"},
            )

        return calls, fake_request

    def test_missing_or_invalid_api_key_and_bad_args_fail_safely_without_side_effects(self):
        with patch.dict(os.environ, {}, clear=True):
            with self.assertRaisesRegex(ValueError, "OPENROUTER_API_KEY"):
                factory_bible.generate(self.export, self.out_dir, "openai/gpt-4o-mini")
        self.assertFalse(self.out_dir.exists())

        with patch.dict(os.environ, {"OPENROUTER_API_KEY": "bad key\nheader"}, clear=True):
            with self.assertRaisesRegex(ValueError, "invalid characters"):
                factory_bible.generate(self.export, self.out_dir, "openai/gpt-4o-mini")
        self.assertFalse(self.out_dir.exists())

        with patch.dict(os.environ, {"OPENROUTER_API_KEY": "sk-test"}, clear=True):
            with self.assertRaisesRegex(ValueError, "model"):
                factory_bible.generate(self.export, self.out_dir, "bad model!")
            with self.assertRaisesRegex(ValueError, "fallback"):
                factory_bible.generate(self.export, self.out_dir, "openrouter/auto")

        self.out_dir.mkdir()
        (self.out_dir / "ledger.json").write_bytes(b"{}")
        with patch.dict(os.environ, {"OPENROUTER_API_KEY": "sk-test"}, clear=True):
            with self.assertRaisesRegex(ValueError, "already exists"):
                factory_bible.generate(self.export, self.out_dir, "openai/gpt-4o-mini")

    def test_full_generation_compiles_with_reading_ledger_and_packages_complete_book(self):
        calls, fake_req = self._fake_llm_router()
        progress_events: list[tuple[int, int]] = []
        with patch.dict(os.environ, {"OPENROUTER_API_KEY": "sk-test"}, clear=True), \
                patch.object(factory_bible, "request_completion", side_effect=fake_req):
            bible_path, ledger_path = factory_bible.generate(
                self.export,
                self.out_dir,
                "openai/gpt-4o-mini",
                progress=lambda done, total: progress_events.append((done, total)),
            )

        self.assertEqual(bible_path, self.out_dir / f"{demo.TITLE} Plot Bible.md")
        self.assertEqual(ledger_path, self.out_dir / "ledger.json")
        self.assertTrue(bible_path.is_file())
        self.assertTrue(ledger_path.is_file())
        self.assertEqual([kind for kind, _ in calls], ["chunk", "bible"])
        self.assertEqual(progress_events, [(0, 4), (4, 4)])
        self.assertFalse(factory_bible._checkpoint_dir(self.out_dir).exists())

        bible_bytes = bible_path.read_bytes()
        self.assertIn(f"# {demo.TITLE}", bible_bytes.decode("utf-8"))
        ledger = json.loads(ledger_path.read_bytes().decode("utf-8"))
        self.assertEqual(set(ledger), {"editionId", "entries"})
        self.assertEqual(ledger["editionId"], self.edition["editionId"])
        self.assertEqual(len(ledger["entries"]), 4)

        rows = paragraphs("\n\n".join(demo.LINES))
        bundle_bytes = compile_ledger(self.edition, rows, ledger, bible_bytes)
        bundle_path = self.out_dir / "compiled.storybundle"
        bundle_path.write_bytes(bundle_bytes)
        cb_path = self.out_dir / "Generated.cb"
        packaged = package_complete_book(
            self.root / f"{demo.TITLE}.epub",
            bible_path,
            bundle_path,
            self.root / f"{demo.TITLE}.storyaudio",
            cb_path,
            canonical_export=self.export,
        )
        self.assertEqual(packaged["manifest"]["edition"], self.edition)

    def test_multi_chunk_manuscript_enforces_no_future_leakage_and_paragraph_progress(self):
        paras = [
            "Paragraph 1: A stranger arrives at the harbor gate.",
            "Paragraph 2: The lighthouse keeper locks the iron door.",
            "Paragraph 3: FUTURE_TOKEN_3 appears in the ledger book.",
            "Paragraph 4: FUTURE_TOKEN_4 reveals a hidden cellar key.",
            "Paragraph 5: FUTURE_TOKEN_5 names the stranger as Mara.",
            "Paragraph 6: FUTURE_TOKEN_6 resolves the harbor mystery.",
        ]
        text = "\n\n".join(paras)
        identity, export_bytes = _canonical_export_bytes(text, title="Harbor Mystery")
        export_path = self.root / "manuscript.zip"
        export_path.write_bytes(export_bytes)

        custom_entries = {
            0: [
                {"reveal_seq": 1, "evidence_seqs": [1], "statement": "A stranger arrives at the harbor gate."},
                {"reveal_seq": 2, "evidence_seqs": [2], "statement": "The keeper locks the iron door."},
            ],
            1: [
                {"reveal_seq": 4, "evidence_seqs": [3, 4], "statement": "A cellar key is tied to the ledger."},
            ],
            2: [
                {
                    "reveal_seq": 5,
                    "evidence_seqs": [1, 5],
                    "statement": "The stranger from the gate is named Mara.",
                },
                {
                    "reveal_seq": 5,
                    "evidence_seqs": [5],
                    "reader_safe_at_seq": 6,
                    "statement": "Mara's motive is safely known after paragraph 6.",
                },
            ],
        }
        calls, fake_req = self._fake_llm_router(custom_entries=custom_entries)
        progress_events: list[tuple[int, int]] = []
        with patch.dict(os.environ, {"OPENROUTER_API_KEY": "sk-test"}, clear=True), \
                patch.object(factory_bible, "MAX_CHUNK_PARAGRAPHS", 2), \
                patch.object(factory_bible, "request_completion", side_effect=fake_req):
            bible_path, ledger_path = factory_bible.generate(
                export_path,
                self.out_dir,
                "openai/gpt-4o-mini",
                progress=lambda done, total: progress_events.append((done, total)),
            )

        self.assertEqual(progress_events, [(0, 6), (2, 6), (4, 6), (6, 6)])
        chunk_calls = [payload for kind, payload in calls if kind == "chunk"]
        self.assertEqual(len(chunk_calls), 3)

        # Verify strict no-future-leakage in every chunk request payload
        c0_wire = json.dumps(chunk_calls[0])
        self.assertEqual(chunk_calls[0]["established_summary"], "")
        self.assertEqual([p["seq"] for p in chunk_calls[0]["paragraphs"]], [1, 2])
        for token in ("FUTURE_TOKEN_3", "FUTURE_TOKEN_4", "FUTURE_TOKEN_5", "FUTURE_TOKEN_6"):
            self.assertNotIn(token, c0_wire)

        c1_wire = json.dumps(chunk_calls[1])
        self.assertEqual(chunk_calls[1]["established_summary"], "Summary through paragraph 2.")
        self.assertEqual([p["seq"] for p in chunk_calls[1]["paragraphs"]], [3, 4])
        for token in ("FUTURE_TOKEN_5", "FUTURE_TOKEN_6"):
            self.assertNotIn(token, c1_wire)

        self.assertEqual(chunk_calls[2]["established_summary"], "Summary through paragraph 4.")
        self.assertEqual([p["seq"] for p in chunk_calls[2]["paragraphs"]], [5, 6])

        # Verify compiled Story Bundle matches reading_ledger.py exactly
        rows = paragraphs(text)
        ledger = json.loads(ledger_path.read_bytes().decode("utf-8"))
        bundle_bytes = compile_ledger(identity, rows, ledger, bible_path.read_bytes())
        with zipfile.ZipFile(BytesIO(bundle_bytes)) as zf:
            bounds = json.loads(zf.read("boundaries.json"))
            facts = json.loads(zf.read("facts.json"))
        self.assertEqual(
            [row["canonicalOffset"] for row in bounds],
            [0, rows[0]["end"], rows[1]["end"], rows[3]["end"], rows[4]["end"], rows[5]["end"]],
        )
        self.assertEqual([row["revealSequence"] for row in facts], [1, 2, 3, 4, 5])

    def test_checkpoint_pause_and_settings_bound_resume_skips_completed_chunks(self):
        text = "\n\n".join(f"Chapter paragraph {i}." for i in range(1, 7))
        _, export_bytes = _canonical_export_bytes(text, title="Resumable Novel")
        export_path = self.root / "resumable.zip"
        export_path.write_bytes(export_bytes)

        secret = "sk-or-v1-secret-must-not-touch-disk"
        calls_run1, fake_req1 = self._fake_llm_router()
        progress_run1: list[tuple[int, int]] = []
        done_so_far = 0

        def pause_after_four():
            if done_so_far >= 4:
                raise _PauseRequested("paused after chunk 1")

        def track1(done: int, total: int):
            nonlocal done_so_far
            done_so_far = done
            progress_run1.append((done, total))

        with patch.dict(os.environ, {"OPENROUTER_API_KEY": secret}, clear=True), \
                patch.object(factory_bible, "MAX_CHUNK_PARAGRAPHS", 2), \
                patch.object(factory_bible, "request_completion", side_effect=fake_req1):
            with self.assertRaises(_PauseRequested):
                factory_bible.generate(
                    export_path,
                    self.out_dir,
                    "openai/gpt-4o-mini",
                    progress=track1,
                    checkpoint=pause_after_four,
                )

        self.assertEqual([kind for kind, _ in calls_run1], ["chunk", "chunk"])
        self.assertEqual(progress_run1, [(0, 6), (2, 6), (4, 6)])
        bible_target, ledger_target = factory_bible._output_paths(self.out_dir, "Resumable Novel")
        self.assertFalse(bible_target.exists())
        self.assertFalse(ledger_target.exists())
        self.assertFalse(bible_target.with_name(bible_target.name + ".partial").exists())
        self.assertFalse(ledger_target.with_name(ledger_target.name + ".partial").exists())
        work_dir = factory_bible._checkpoint_dir(self.out_dir)
        self.assertTrue(work_dir.is_dir())
        for item in work_dir.iterdir():
            self.assertNotIn(secret.encode("utf-8"), item.read_bytes())

        # Resume run must reuse chunks 0 and 1 with zero API calls for them
        calls_run2, fake_req2 = self._fake_llm_router()
        progress_run2: list[tuple[int, int]] = []
        with patch.dict(os.environ, {"OPENROUTER_API_KEY": secret}, clear=True), \
                patch.object(factory_bible, "MAX_CHUNK_PARAGRAPHS", 2), \
                patch.object(factory_bible, "request_completion", side_effect=fake_req2):
            resumed_bible, resumed_ledger = factory_bible.generate(
                export_path,
                self.out_dir,
                "openai/gpt-4o-mini",
                progress=lambda done, total: progress_run2.append((done, total)),
            )

        self.assertEqual([kind for kind, _ in calls_run2], ["chunk", "bible"])
        self.assertEqual(calls_run2[0][1]["chunk"]["index"], 2)
        self.assertEqual(progress_run2, [(0, 6), (2, 6), (4, 6), (6, 6)])
        self.assertFalse(work_dir.exists())

        # Compare resumed outputs against an uninterrupted fresh run: exact byte match
        baseline_dir = self.root / "baseline-out"
        _, fake_req3 = self._fake_llm_router()
        with patch.dict(os.environ, {"OPENROUTER_API_KEY": secret}, clear=True), \
                patch.object(factory_bible, "MAX_CHUNK_PARAGRAPHS", 2), \
                patch.object(factory_bible, "request_completion", side_effect=fake_req3):
            baseline_bible, baseline_ledger = factory_bible.generate(
                export_path,
                baseline_dir,
                "openai/gpt-4o-mini",
            )

        self.assertEqual(resumed_bible.read_bytes(), baseline_bible.read_bytes())
        self.assertEqual(resumed_ledger.read_bytes(), baseline_ledger.read_bytes())

    def test_resume_rejects_mismatched_model_edition_and_tampered_chunk(self):
        text = "\n\n".join(f"Scene {i} occurs." for i in range(1, 7))
        _, export_bytes = _canonical_export_bytes(text, title="Settings Bound")
        export_path = self.root / "settings.zip"
        export_path.write_bytes(export_bytes)

        _, fake_req = self._fake_llm_router()
        done_count = 0

        def pause_after_two():
            if done_count >= 2:
                raise _PauseRequested()

        def track(done: int, total: int):
            nonlocal done_count
            done_count = done

        with patch.dict(os.environ, {"OPENROUTER_API_KEY": "sk-test"}, clear=True), \
                patch.object(factory_bible, "MAX_CHUNK_PARAGRAPHS", 2), \
                patch.object(factory_bible, "request_completion", side_effect=fake_req):
            with self.assertRaises(_PauseRequested):
                factory_bible.generate(
                    export_path,
                    self.out_dir,
                    "openai/gpt-4o-mini",
                    progress=track,
                    checkpoint=pause_after_two,
                )

        # 1) Different model against existing checkpoint is rejected before any API call
        with patch.dict(os.environ, {"OPENROUTER_API_KEY": "sk-test"}, clear=True), \
                patch.object(factory_bible, "MAX_CHUNK_PARAGRAPHS", 2), \
                patch.object(factory_bible, "request_completion", side_effect=AssertionError("must not call API")):
            with self.assertRaisesRegex(ValueError, "does not match edition or generation settings"):
                factory_bible.generate(export_path, self.out_dir, "anthropic/claude-sonnet-4")

        # 2) Different canonical export against existing checkpoint is rejected
        _, other_bytes = _canonical_export_bytes("Different book text.", title="Settings Bound")
        other_export = self.root / "other.zip"
        other_export.write_bytes(other_bytes)
        with patch.dict(os.environ, {"OPENROUTER_API_KEY": "sk-test"}, clear=True), \
                patch.object(factory_bible, "MAX_CHUNK_PARAGRAPHS", 2), \
                patch.object(factory_bible, "request_completion", side_effect=AssertionError("must not call API")):
            with self.assertRaisesRegex(ValueError, "does not match edition or generation settings"):
                factory_bible.generate(other_export, self.out_dir, "openai/gpt-4o-mini")

        # 3) Tampered chunk statement fails result hash verification without re-paying API
        work_dir = factory_bible._checkpoint_dir(self.out_dir)
        chunk0_path = factory_bible._chunk_path(work_dir, 0)
        orig_chunk0 = chunk0_path.read_bytes()
        tampered = json.loads(orig_chunk0)
        tampered["entries"][0]["statement"] = "Tampered statement."
        chunk0_path.write_bytes(encoded(tampered))
        with patch.dict(os.environ, {"OPENROUTER_API_KEY": "sk-test"}, clear=True), \
                patch.object(factory_bible, "MAX_CHUNK_PARAGRAPHS", 2), \
                patch.object(factory_bible, "request_completion", side_effect=AssertionError("must not double-pay")):
            with self.assertRaisesRegex(ValueError, "result hash mismatch"):
                factory_bible.generate(export_path, self.out_dir, "openai/gpt-4o-mini")

        # 4) Tampered chunk with recomputed hash but future-leaking citation fails validation
        leaked = json.loads(orig_chunk0)
        leaked["entries"][0]["evidence_seqs"] = [1, 3]
        leaked["resultSha256"] = digest(
            encoded({"summary": leaked["summary"], "notes": leaked["notes"], "entries": leaked["entries"]})
        )
        chunk0_path.write_bytes(encoded(leaked))
        with patch.dict(os.environ, {"OPENROUTER_API_KEY": "sk-test"}, clear=True), \
                patch.object(factory_bible, "MAX_CHUNK_PARAGRAPHS", 2), \
                patch.object(factory_bible, "request_completion", side_effect=AssertionError("must not double-pay")):
            with self.assertRaisesRegex(ValueError, "future paragraph"):
                factory_bible.generate(export_path, self.out_dir, "openai/gpt-4o-mini")
        chunk0_path.write_bytes(orig_chunk0)

    def test_resume_after_all_calls_completes_without_network_or_api_key(self):
        calls, fake_req = self._fake_llm_router()
        work_dir = factory_bible._checkpoint_dir(self.out_dir)

        def pause_before_publish():
            if factory_bible._bible_checkpoint_path(work_dir).exists():
                raise _PauseRequested("paused right before publish")

        with patch.dict(os.environ, {"OPENROUTER_API_KEY": "sk-test"}, clear=True), \
                patch.object(factory_bible, "request_completion", side_effect=fake_req):
            with self.assertRaises(_PauseRequested):
                factory_bible.generate(
                    self.export,
                    self.out_dir,
                    "openai/gpt-4o-mini",
                    checkpoint=pause_before_publish,
                )

        self.assertEqual([kind for kind, _ in calls], ["chunk", "bible"])
        self.assertFalse((self.out_dir / "ledger.json").exists())

        with patch.dict(os.environ, {}, clear=True), \
                patch.object(factory_bible, "request_completion", side_effect=AssertionError("no API needed")):
            bible_path, ledger_path = factory_bible.generate(
                self.export,
                self.out_dir,
                "openai/gpt-4o-mini",
            )

        self.assertTrue(bible_path.is_file())
        self.assertTrue(ledger_path.is_file())
        self.assertFalse(work_dir.exists())
        rows = paragraphs("\n\n".join(demo.LINES))
        ledger = json.loads(ledger_path.read_bytes().decode("utf-8"))
        compile_ledger(self.edition, rows, ledger, bible_path.read_bytes())

    def test_hierarchical_folding_and_failure_preserves_existing_partial(self):
        text = "\n\n".join(f"Long manuscript paragraph {i}." for i in range(1, 7))
        identity, export_bytes = _canonical_export_bytes(text, title="Long Epic")
        export_path = self.root / "epic.zip"
        export_path.write_bytes(export_bytes)

        calls, fake_req = self._fake_llm_router()
        with patch.dict(os.environ, {"OPENROUTER_API_KEY": "sk-test"}, clear=True), \
                patch.object(factory_bible, "MAX_CHUNK_PARAGRAPHS", 2), \
                patch.object(factory_bible, "MAX_SYNTHESIS_CHARS", 120), \
                patch.object(factory_bible, "request_completion", side_effect=fake_req):
            bible_path, ledger_path = factory_bible.generate(
                export_path,
                self.out_dir,
                "openai/gpt-4o-mini",
            )

        kinds = [kind for kind, _ in calls]
        self.assertIn("fold", kinds)
        self.assertEqual(kinds[-1], "bible")
        self.assertFalse(factory_bible._checkpoint_dir(self.out_dir).exists())
        ledger = json.loads(ledger_path.read_bytes().decode("utf-8"))
        self.assertEqual(len(ledger["entries"]), 6)
        compile_ledger(identity, paragraphs(text), ledger, bible_path.read_bytes())

        # Failure cleans own partial files and preserves pre-existing partial files
        fail_dir = self.root / "fail-out"
        bible_target, ledger_target = factory_bible._output_paths(fail_dir, demo.TITLE)
        bible_partial = bible_target.with_name(bible_target.name + ".partial")
        ledger_partial = ledger_target.with_name(ledger_target.name + ".partial")
        with patch.dict(os.environ, {"OPENROUTER_API_KEY": "sk-test"}, clear=True), \
                patch.object(factory_bible, "request_completion", side_effect=RuntimeError("provider failure")):
            with self.assertRaisesRegex(RuntimeError, "provider failure"):
                factory_bible.generate(self.export, fail_dir, "openai/gpt-4o-mini")
            self.assertFalse(bible_target.exists())
            self.assertFalse(ledger_target.exists())
            self.assertFalse(bible_partial.exists())
            self.assertFalse(ledger_partial.exists())

            ledger_partial.write_bytes(b"in use")
            with self.assertRaises(FileExistsError):
                factory_bible.generate(self.export, fail_dir, "openai/gpt-4o-mini")
            self.assertEqual(ledger_partial.read_bytes(), b"in use")
            self.assertFalse(bible_partial.exists())


if __name__ == "__main__":
    unittest.main()
