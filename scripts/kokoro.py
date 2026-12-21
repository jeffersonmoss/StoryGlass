"""Generate a resumable .storyaudio with OpenRouter Kokoro and measured PCM cues."""
from __future__ import annotations

import argparse
from bisect import bisect_right
from dataclasses import dataclass
import json
import os
from pathlib import Path
import re
import subprocess
import time
from typing import Any, Callable
import urllib.error
import urllib.request
import zipfile

from scripts import narrate
from scripts.package_complete_book import _json_no_duplicates
from scripts.reading_ledger import digest, encoded, read_export

API_BASE = "https://openrouter.ai/api/v1"
SPEECH_ENDPOINT = f"{API_BASE}/audio/speech"
MODEL = "hexgrad/kokoro-82m"
DEFAULT_VOICE = "bf_lily"
DEFAULT_SPEED = 1.0
RESPONSE_FORMAT = "mp3"
PROVIDER_POLICY = {"zdr": True, "data_collection": "deny"}
SAMPLE_RATE = 24_000
MAX_BATCH_CHARS = 900
TRACK_TARGET_MS = 300_000
MAX_RESPONSE_BYTES = 32 * 1024 * 1024
DEFAULT_TIMEOUT = 180.0
MAX_RETRIES = 3
TRANSIENT_HTTP = frozenset({408, 409, 425, 429, 500, 502, 503, 504})
MAX_CUES = 250_000
MAX_TRACKS = 2_000
MAX_TRACK_BYTES = 4 * 1024**3
MAX_TOTAL_AUDIO_BYTES = 64 * 1024**3
MAX_TRACK_DURATION_MS = 14 * 86_400_000
MAX_TOTAL_DURATION_MS = 30 * 86_400_000
MAX_MANIFEST_BYTES = 64 * 1024**2
SESSION_SCHEMA = "storyglass-kokoro-checkpoint-v1"
BATCH_SCHEMA = "storyglass-kokoro-batch-v1"
VOICE_RE = re.compile(r"[A-Za-z0-9][A-Za-z0-9_-]{0,63}")
HEX_64 = re.compile(r"[0-9a-f]{64}\Z")
BEARER_RE = re.compile(r"(?i)bearer\s+\S+")


@dataclass(frozen=True)
class PhraseBatch:
    index: int
    start: int
    end: int
    chapter: int
    phrase_count: int
    text: str
    input_sha256: str


def _sanitize_text(text: str, secret: str = "") -> str:
    cleaned = BEARER_RE.sub("Bearer [REDACTED]", text)
    if secret:
        cleaned = cleaned.replace(secret, "[REDACTED]")
    cleaned = re.sub(r"[\x00-\x1f\x7f]+", " ", cleaned).strip()
    return cleaned[:240]


def _require_api_key() -> str:
    key = os.environ.get("OPENROUTER_API_KEY", "").strip()
    if not key:
        raise ValueError("OPENROUTER_API_KEY environment variable is required")
    if any(ch.isspace() or ord(ch) < 32 or ord(ch) == 127 for ch in key):
        raise ValueError("OPENROUTER_API_KEY contains invalid characters")
    return key


def _validate_voice(voice: str) -> None:
    if not isinstance(voice, str) or not VOICE_RE.fullmatch(voice):
        raise ValueError("invalid Kokoro voice ID")


def _frames_to_ms(frames: int, sample_rate: int = SAMPLE_RATE) -> int:
    return (frames * 1000 + sample_rate // 2) // sample_rate


def phrase_batches(
    rows: list[dict[str, Any]],
    chapters: list[int],
    max_chars: int = MAX_BATCH_CHARS,
) -> list[PhraseBatch]:
    """Group consecutive phrases into bounded batches using exact canonical text."""
    if type(max_chars) is not int or max_chars < 1:
        raise ValueError("max_chars must be a positive integer")
    batches: list[PhraseBatch] = []
    for row in rows:
        row_start = row["start"]
        utf16 = row["text"].encode("utf-16-le")
        cur_start: int | None = None
        cur_end: int | None = None
        cur_chapter: int | None = None
        cur_count = 0

        def emit() -> None:
            nonlocal cur_start, cur_end, cur_chapter, cur_count
            if cur_start is None or cur_end is None or cur_chapter is None:
                return
            text = utf16[(cur_start - row_start) * 2 : (cur_end - row_start) * 2].decode("utf-16-le")
            batches.append(
                PhraseBatch(
                    index=len(batches),
                    start=cur_start,
                    end=cur_end,
                    chapter=cur_chapter,
                    phrase_count=cur_count,
                    text=text,
                    input_sha256=digest(text.encode("utf-8")),
                )
            )
            cur_start = cur_end = cur_chapter = None
            cur_count = 0

        for start, end, _spoken in narrate.phrases([row]):
            chapter = chapters[bisect_right(chapters, start) - 1]
            if cur_start is None:
                cur_start, cur_end, cur_chapter, cur_count = start, end, chapter, 1
                continue
            gap = utf16[(cur_end - row_start) * 2 : (start - row_start) * 2].decode("utf-16-le")
            candidate = utf16[(cur_start - row_start) * 2 : (end - row_start) * 2].decode("utf-16-le")
            if chapter != cur_chapter or gap.strip() or len(candidate) > max_chars:
                emit()
                cur_start, cur_end, cur_chapter, cur_count = start, end, chapter, 1
            else:
                cur_end = end
                cur_count += 1
        emit()
    return batches


def speech_payload(text: str, voice: str, speed: float = DEFAULT_SPEED) -> dict[str, Any]:
    return {
        "model": MODEL,
        "input": text,
        "voice": voice,
        "response_format": RESPONSE_FORMAT,
        "speed": speed,
        "provider": dict(PROVIDER_POLICY),
    }


def _read_bounded(response: Any, maximum: int) -> bytes:
    header_len = response.headers.get("Content-Length") if getattr(response, "headers", None) else None
    if header_len is not None:
        try:
            declared = int(header_len)
        except ValueError as exc:
            raise RuntimeError("OpenRouter returned invalid Content-Length") from exc
        if declared < 0 or declared > maximum:
            raise RuntimeError(f"OpenRouter response exceeds {maximum} bytes")
    body = bytearray()
    while True:
        chunk = response.read(min(262_144, maximum + 1 - len(body)))
        if not chunk:
            break
        body.extend(chunk)
        if len(body) > maximum:
            raise RuntimeError(f"OpenRouter response exceeds {maximum} bytes")
    return bytes(body)


def request_speech(
    text: str,
    voice: str,
    api_key: str,
    *,
    speed: float = DEFAULT_SPEED,
    timeout: float = DEFAULT_TIMEOUT,
    checkpoint: Callable[[], None] | None = None,
) -> tuple[bytes, dict[str, str]]:
    """Request Kokoro speech audio from OpenRouter with secret-safe error handling."""
    payload = json.dumps(speech_payload(text, voice, speed), ensure_ascii=False, separators=(",", ":")).encode("utf-8")
    headers = {
        "Content-Type": "application/json",
        "Accept": "audio/mpeg",
        "User-Agent": "StoryGlass-kokoro/1.0",
    }
    req = urllib.request.Request(SPEECH_ENDPOINT, data=payload, headers=headers, method="POST")
    # Authenticate only the original OpenRouter URL, never a redirect target.
    req.add_unredirected_header("Authorization", f"Bearer {api_key}")
    last_error: RuntimeError | None = None
    for attempt in range(1, MAX_RETRIES + 1):
        if checkpoint is not None:
            checkpoint()
        try:
            with urllib.request.urlopen(req, timeout=timeout) as response:
                audio = _read_bounded(response, MAX_RESPONSE_BYTES)
                resp_headers = {
                    str(k).lower(): str(v) for k, v in (response.headers.items() if response.headers else ())
                }
        except urllib.error.HTTPError as exc:
            try:
                retry_after = exc.headers.get("Retry-After", "") if exc.headers else ""
                code = exc.code
            finally:
                exc.close()
            last_error = RuntimeError(f"OpenRouter speech request failed (HTTP {code})")
            if code not in TRANSIENT_HTTP or attempt == MAX_RETRIES:
                raise last_error from None
            try:
                delay = min(15.0, max(1.0, float(retry_after)))
            except ValueError:
                delay = min(15.0, float(2 ** (attempt - 1)))
        except (urllib.error.URLError, TimeoutError, OSError) as exc:
            detail = _sanitize_text(str(getattr(exc, "reason", exc)), api_key)
            last_error = RuntimeError(f"OpenRouter transport error: {detail}" if detail else "OpenRouter transport error")
            if attempt == MAX_RETRIES:
                raise last_error from None
            delay = min(15.0, float(2 ** (attempt - 1)))
        else:
            stripped = audio.lstrip()
            if not stripped or stripped[:1] in (b"{", b"[", b"<"):
                raise RuntimeError("OpenRouter returned empty or non-audio response")
            meta: dict[str, str] = {}
            for src, dst in (
                ("x-generation-id", "generationId"),
                ("x-request-id", "requestId"),
                ("request-id", "requestId"),
            ):
                if dst not in meta and resp_headers.get(src):
                    meta[dst] = _sanitize_text(resp_headers[src], api_key)
            return audio, meta
        if checkpoint is not None:
            checkpoint()
        time.sleep(delay)
    raise last_error or RuntimeError("OpenRouter speech request failed")


def decode_pcm(mp3: bytes, *, sample_rate: int = SAMPLE_RATE, timeout: float = DEFAULT_TIMEOUT) -> bytes:
    """Decode hosted audio bytes to verified mono 16-bit PCM using FFmpeg."""
    if not mp3:
        raise ValueError("cannot decode empty audio")
    try:
        result = subprocess.run(
            [
                "ffmpeg", "-v", "error", "-nostdin", "-i", "pipe:0",
                "-f", "s16le", "-ac", "1", "-ar", str(sample_rate), "pipe:1",
            ],
            input=mp3,
            stdout=subprocess.PIPE,
            stderr=subprocess.PIPE,
            timeout=timeout,
            check=False,
        )
    except subprocess.TimeoutExpired as exc:
        raise RuntimeError("ffmpeg audio decode timed out") from exc
    if result.returncode != 0:
        detail = _sanitize_text(result.stderr.decode("utf-8", "replace"))
        raise ValueError(f"ffmpeg failed to decode audio{': ' + detail if detail else ''}")
    pcm = result.stdout
    if len(pcm) % 2 or not sample_rate // 100 <= len(pcm) // 2 <= sample_rate * 300:
        raise ValueError("decoded audio is empty, misaligned, or exceeds 300 seconds")
    return pcm


def compress(pcm: bytearray, rate: int) -> bytes:
    return narrate.compress(pcm, rate)


def _atomic_write(path: Path, data: bytes) -> None:
    tmp = path.with_name(f".{path.name}.{os.getpid()}.{time.monotonic_ns()}.tmp")
    fd = os.open(tmp, os.O_CREAT | os.O_EXCL | os.O_WRONLY, 0o600)
    try:
        with os.fdopen(fd, "wb") as handle:
            handle.write(data)
            handle.flush()
            os.fsync(handle.fileno())
        os.replace(tmp, path)
    except BaseException:
        tmp.unlink(missing_ok=True)
        raise


def _checkpoint_dir(output: Path) -> Path:
    return output.with_name(output.name + ".kokoro-work")


def _session_record(identity: dict[str, Any], voice: str, batches: list[PhraseBatch], max_chars: int) -> dict[str, Any]:
    plan = [
        [b.index, b.start, b.end, b.chapter, b.phrase_count, b.input_sha256]
        for b in batches
    ]
    return {
        "schema": SESSION_SCHEMA,
        "editionId": identity["editionId"],
        "sourceSha256": identity["sourceSha256"],
        "canonicalSha256": identity["canonicalSha256"],
        "canonicalLength": identity["canonicalLength"],
        "paragraphCount": identity["paragraphCount"],
        "model": MODEL,
        "voice": voice,
        "speed": DEFAULT_SPEED,
        "responseFormat": RESPONSE_FORMAT,
        "sampleRate": SAMPLE_RATE,
        "batchChars": max_chars,
        "provider": dict(PROVIDER_POLICY),
        "batchCount": len(batches),
        "phraseCount": sum(b.phrase_count for b in batches),
        "planSha256": digest(encoded(plan)),
    }


def _batch_paths(work_dir: Path, index: int) -> tuple[Path, Path]:
    stem = f"batch-{index:06d}"
    return work_dir / f"{stem}.mp3", work_dir / f"{stem}.json"


def _verify_session(work_dir: Path, expected: dict[str, Any]) -> None:
    if os.path.islink(work_dir):
        raise ValueError("checkpoint directory must not be a symlink")
    if work_dir.exists() and not work_dir.is_dir():
        raise ValueError("checkpoint path is not a directory")
    session_path = work_dir / "session.json"
    if os.path.islink(session_path):
        raise ValueError("checkpoint session must be a regular file")
    if session_path.exists():
        saved = _json_no_duplicates(session_path.read_bytes(), "checkpoint session")
        if saved != expected:
            raise ValueError("existing checkpoint does not match edition or generation settings")


def _load_verified_batch(
    work_dir: Path,
    batch: PhraseBatch,
    identity: dict[str, Any],
    voice: str,
) -> bytes | None:
    audio_path, sidecar_path = _batch_paths(work_dir, batch.index)
    if os.path.islink(sidecar_path) or os.path.islink(audio_path):
        raise ValueError(f"checkpoint batch {batch.index} must be a regular file")
    if not sidecar_path.exists():
        return None
    meta = _json_no_duplicates(sidecar_path.read_bytes(), f"checkpoint batch {batch.index}")
    if not isinstance(meta, dict):
        raise ValueError(f"checkpoint batch {batch.index} metadata is invalid")
    expected_fields = {
        "schema": BATCH_SCHEMA,
        "index": batch.index,
        "editionId": identity["editionId"],
        "canonicalSha256": identity["canonicalSha256"],
        "model": MODEL,
        "voice": voice,
        "speed": DEFAULT_SPEED,
        "provider": PROVIDER_POLICY,
        "responseFormat": RESPONSE_FORMAT,
        "canonicalStart": batch.start,
        "canonicalEndExclusive": batch.end,
        "chapter": batch.chapter,
        "phraseCount": batch.phrase_count,
        "inputSha256": batch.input_sha256,
        "audioFile": audio_path.name,
        "sampleRate": SAMPLE_RATE,
        "channels": 1,
        "sampleWidthBytes": 2,
    }
    for key, value in expected_fields.items():
        actual = meta.get(key)
        if type(actual) is not type(value) or actual != value:
            raise ValueError(f"checkpoint batch {batch.index} does not match expected {key}")
    if type(meta["provider"].get("zdr")) is not bool:
        raise ValueError(f"checkpoint batch {batch.index} has invalid provider metadata")
    pcm_frames = meta.get("pcmFrames")
    audio_bytes = meta.get("audioBytes")
    audio_sha256 = meta.get("audioSha256")
    duration_ms = meta.get("durationMs")
    if (
        type(pcm_frames) is not int
        or not SAMPLE_RATE // 100 <= pcm_frames <= SAMPLE_RATE * 300
        or type(audio_bytes) is not int
        or audio_bytes < 1
        or not isinstance(audio_sha256, str)
        or not HEX_64.fullmatch(audio_sha256)
        or type(duration_ms) is not int
        or duration_ms != _frames_to_ms(pcm_frames)
    ):
        raise ValueError(f"checkpoint batch {batch.index} has invalid audio or duration metadata")
    if not audio_path.is_file():
        raise ValueError(f"checkpoint batch {batch.index} audio file is missing")
    mp3 = audio_path.read_bytes()
    if len(mp3) != audio_bytes or digest(mp3) != audio_sha256:
        raise ValueError(f"checkpoint batch {batch.index} audio hash mismatch")
    pcm = decode_pcm(mp3)
    if len(pcm) // 2 != pcm_frames:
        raise ValueError(f"checkpoint batch {batch.index} decoded duration mismatch")
    return pcm


def _save_batch(
    work_dir: Path,
    batch: PhraseBatch,
    identity: dict[str, Any],
    voice: str,
    mp3: bytes,
    pcm: bytes,
    response_meta: dict[str, str],
) -> None:
    audio_path, sidecar_path = _batch_paths(work_dir, batch.index)
    pcm_frames = len(pcm) // 2
    record: dict[str, Any] = {
        "schema": BATCH_SCHEMA,
        "index": batch.index,
        "editionId": identity["editionId"],
        "canonicalSha256": identity["canonicalSha256"],
        "model": MODEL,
        "voice": voice,
        "speed": DEFAULT_SPEED,
        "provider": dict(PROVIDER_POLICY),
        "responseFormat": RESPONSE_FORMAT,
        "canonicalStart": batch.start,
        "canonicalEndExclusive": batch.end,
        "chapter": batch.chapter,
        "phraseCount": batch.phrase_count,
        "inputSha256": batch.input_sha256,
        "audioFile": audio_path.name,
        "audioBytes": len(mp3),
        "audioSha256": digest(mp3),
        "sampleRate": SAMPLE_RATE,
        "channels": 1,
        "sampleWidthBytes": 2,
        "pcmFrames": pcm_frames,
        "durationMs": _frames_to_ms(pcm_frames),
    }
    for key in ("generationId", "requestId"):
        if response_meta.get(key):
            record[key] = response_meta[key]
    _atomic_write(audio_path, mp3)
    _atomic_write(sidecar_path, encoded(record))


def _write_stored(container: zipfile.ZipFile, name: str, data: bytes) -> None:
    info = zipfile.ZipInfo(name, date_time=(1980, 1, 1, 0, 0, 0))
    info.create_system = 3
    info.compress_type = zipfile.ZIP_STORED
    info.external_attr = 0o600 << 16
    container.writestr(info, data)


def _cleanup_work_dir(work_dir: Path, batch_count: int) -> None:
    if not work_dir.is_dir() or os.path.islink(work_dir):
        return
    for index in range(batch_count):
        audio_path, sidecar_path = _batch_paths(work_dir, index)
        sidecar_path.unlink(missing_ok=True)
        audio_path.unlink(missing_ok=True)
    (work_dir / "session.json").unlink(missing_ok=True)
    try:
        work_dir.rmdir()
    except OSError:
        pass


def render(
    container: zipfile.ZipFile,
    identity: dict[str, Any],
    batches: list[PhraseBatch],
    voice: str,
    work_dir: Path,
    api_key: str | None,
    *,
    progress: Callable[[int, int], None] | None = None,
    checkpoint: Callable[[], None] | None = None,
) -> dict[str, Any]:
    """Synthesize or resume verified phrase batches and write v1 .storyaudio tracks/cues."""
    tracks: list[dict[str, Any]] = []
    cues: list[dict[str, Any]] = []
    pcm = bytearray()
    duration = 0
    first_cue = 0
    total_ms = 0
    total_audio_bytes = 0
    total_phrases = sum(b.phrase_count for b in batches)
    done_phrases = 0

    if progress is not None:
        progress(0, total_phrases)

    def flush() -> None:
        nonlocal duration, first_cue, total_ms, total_audio_bytes
        if not pcm:
            return
        if len(tracks) >= MAX_TRACKS:
            raise ValueError("audio exceeds v1 track limit")
        if duration > MAX_TRACK_DURATION_MS:
            raise ValueError("track exceeds v1 duration limit")
        track_id = cues[first_cue]["trackId"]
        rel_path = f"audio/{track_id}.opus"
        audio = compress(pcm, SAMPLE_RATE)
        if not 1 <= len(audio) <= MAX_TRACK_BYTES:
            raise ValueError("track exceeds v1 size limit")
        total_audio_bytes += len(audio)
        total_ms += duration
        if total_audio_bytes > MAX_TOTAL_AUDIO_BYTES or total_ms > MAX_TOTAL_DURATION_MS:
            raise ValueError("audio exceeds v1 total limits")
        _write_stored(container, rel_path, audio)
        tracks.append(
            {
                "trackId": track_id,
                "relativePath": rel_path,
                "mediaType": "audio/ogg",
                "sha256": digest(audio),
                "byteLength": len(audio),
                "durationMs": duration,
                "canonicalStart": cues[first_cue]["canonicalStart"],
                "canonicalEndExclusive": cues[-1]["canonicalEndExclusive"],
            }
        )
        pcm.clear()
        duration, first_cue = 0, len(cues)

    for batch in batches:
        if checkpoint is not None:
            checkpoint()
        if len(cues) >= MAX_CUES or len(tracks) >= MAX_TRACKS:
            raise ValueError("audio exceeds v1 limits")
        samples = _load_verified_batch(work_dir, batch, identity, voice)
        if samples is None:
            if not api_key:
                api_key = _require_api_key()
            mp3, response_meta = request_speech(batch.text, voice, api_key, checkpoint=checkpoint)
            samples = decode_pcm(mp3)
            _save_batch(work_dir, batch, identity, voice, mp3, samples, response_meta)
        pcm.extend(samples)
        stop = _frames_to_ms(len(pcm) // 2)
        if stop <= duration:
            raise ValueError("non-advancing measured audio span")
        cues.append(
            {
                "trackId": f"part-{len(tracks) + 1}",
                "startMs": duration,
                "endMs": stop,
                "canonicalStart": batch.start,
                "canonicalEndExclusive": batch.end,
                "chapterId": f"chapter@{batch.chapter}",
                "sentenceId": f"sentence@{batch.start}:{batch.end}",
                "source": "GENERATED_CANONICAL",
                "confidencePermille": 1000,
            }
        )
        duration = stop
        if duration >= TRACK_TARGET_MS:
            flush()
        done_phrases += batch.phrase_count
        if progress is not None:
            progress(done_phrases, total_phrases)

    if checkpoint is not None:
        checkpoint()
    flush()
    if not cues or not tracks:
        raise ValueError("no spoken text")
    manifest: dict[str, Any] = {
        "schema": "storyglass-audiobook-cues-v1",
        "editionId": identity["editionId"],
        "canonicalSha256": identity["canonicalSha256"],
        "canonicalLength": identity["canonicalLength"],
        "tracks": tracks,
        "cues": cues,
    }
    raw = encoded(manifest)
    if len(raw) > MAX_MANIFEST_BYTES:
        raise ValueError("manifest exceeds v1 size limit")
    _write_stored(container, "manifest.json", raw)
    return manifest


def generate(
    source: Path,
    output: Path,
    voice: str = DEFAULT_VOICE,
    *,
    progress: Callable[[int, int], None] | None = None,
    checkpoint: Callable[[], None] | None = None,
) -> dict[str, Any]:
    """Generate or resume a .storyaudio from a canonical export using OpenRouter Kokoro."""
    source, output = Path(source), Path(output)
    if output.suffix.lower() != ".storyaudio" or os.path.lexists(output):
        raise ValueError("use a new .storyaudio output path")
    if not output.parent.is_dir():
        raise ValueError("output parent directory must already exist")
    _validate_voice(voice)
    identity, rows = read_export(source)
    chapters = narrate.chapter_starts(source, identity)
    batches = phrase_batches(rows, chapters)
    if not batches:
        raise ValueError("no spoken text")

    work_dir = _checkpoint_dir(output)
    session = _session_record(identity, voice, batches, MAX_BATCH_CHARS)
    _verify_session(work_dir, session)

    needs_synthesis = any(not _batch_paths(work_dir, b.index)[1].exists() for b in batches)
    api_key = _require_api_key() if needs_synthesis else None

    partial = output.with_name(output.name + ".partial")
    descriptor = os.open(partial, os.O_CREAT | os.O_EXCL | os.O_WRONLY, 0o600)
    published = False
    try:
        work_dir.mkdir(exist_ok=True)
        session_path = work_dir / "session.json"
        if not session_path.exists():
            _atomic_write(session_path, encoded(session))
        with os.fdopen(descriptor, "wb") as stream:
            descriptor = -1
            with zipfile.ZipFile(stream, "w", compression=zipfile.ZIP_STORED, allowZip64=True) as container:
                result = render(
                    container,
                    identity,
                    batches,
                    voice,
                    work_dir,
                    api_key,
                    progress=progress,
                    checkpoint=checkpoint,
                )
            stream.flush()
            os.fsync(stream.fileno())
        os.link(partial, output)
        published = True
        return result
    finally:
        if descriptor >= 0:
            os.close(descriptor)
        partial.unlink(missing_ok=True)
        if published:
            _cleanup_work_dir(work_dir, len(batches))


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--canonical-export", type=Path, required=True)
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--voice", default=DEFAULT_VOICE)
    args = parser.parse_args(argv)
    try:
        generate(args.canonical_export, args.output, args.voice)
    except (OSError, ValueError, RuntimeError, EOFError, subprocess.SubprocessError, zipfile.BadZipFile) as error:
        parser.error(str(error))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
