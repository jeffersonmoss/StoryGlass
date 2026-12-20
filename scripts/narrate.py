"""Generate a local .storyaudio with measured phrase cues using eSpeak NG and FFmpeg."""
from __future__ import annotations

import argparse
from bisect import bisect_right
from io import BytesIO
import os
from pathlib import Path
import re
import subprocess
import sys
import wave
import zipfile

from scripts.package_complete_book import _json_no_duplicates
from scripts.reading_ledger import digest, encoded, read_export, units


def chapter_starts(path: Path, identity: dict) -> list[int]:
    with zipfile.ZipFile(path) as export:
        if "chapters.json" not in export.namelist():
            return [0]
        index = _json_no_duplicates(export.read("chapters.json"), "chapter index")
    if (not isinstance(index, dict) or index.get("schema") != "storyglass-chapter-index-v1"
            or any(index.get(k) != identity[k] for k in ("editionId", "canonicalSha256"))
            or not isinstance(index.get("chapters"), list)):
        raise ValueError("chapter index does not match the edition")
    starts = [item.get("canonicalStart") if isinstance(item, dict) else None for item in index["chapters"]]
    if (any(type(n) is not int or not 0 <= n <= identity["canonicalLength"] for n in starts)
            or starts != sorted(set(starts))):
        raise ValueError("invalid chapter positions")
    return sorted({0, *starts})


def phrases(rows: list[dict]):
    """Split at ordinary sentence ends or a nearby space. Keep UTF-16 book coordinates."""
    for row in rows:
        text = row["text"]
        pos, cursor = 0, row["start"]
        while pos < len(text):
            section = text[pos:pos+480]
            stop = re.search(r"""[.!?…]["')\]”’]*\s+""", section)
            if stop:
                section = section[:stop.end()]
            elif pos + len(section) < len(text):
                cut = section.rfind(" ")
                if cut > 0:
                    section = section[:cut+1]
            spoken = section.strip()
            if spoken and any(c.isalnum() for c in spoken):
                start = cursor + units(section[:len(section) - len(section.lstrip())])
                yield start, start + units(spoken), spoken
            pos += len(section)
            cursor += units(section)


def speak(phrase: str, voice: str, speed: int) -> tuple[int, bytes]:
    # The pipe header uses a placeholder size, so measure actual frames returned.
    result = subprocess.run(
        ["espeak-ng", "--stdin", "--stdout", "-b", "1", "-v", voice, "-s", str(speed)],
        input=phrase.encode(), stdout=subprocess.PIPE, timeout=60, check=True)
    with wave.open(BytesIO(result.stdout)) as wav:
        rate = wav.getframerate()
        if (wav.getnchannels(), wav.getsampwidth(), wav.getcomptype()) != (1, 2, "NONE") or not 8000 <= rate <= 96000:
            raise ValueError("expected mono 16-bit PCM")
        pcm = wav.readframes(rate * 300 + 1)
    if len(pcm) % 2 or not rate // 100 <= len(pcm) // 2 <= rate * 300:
        raise ValueError("synthesizer returned an empty or oversized phrase")
    return rate, pcm


def compress(pcm: bytearray, rate: int) -> bytes:
    result = subprocess.run([
        "ffmpeg", "-v", "error", "-nostdin", "-f", "s16le", "-ar", str(rate), "-ac", "1",
        "-i", "pipe:0", "-threads", "1", "-ar", "24000", "-c:a", "libopus", "-b:a", "32k",
        "-application", "audio", "-f", "opus", "pipe:1"
    ], input=pcm, stdout=subprocess.PIPE, timeout=180, check=True)
    if not result.stdout.startswith(b"OggS") or b"OpusHead" not in result.stdout[:100]:
        raise ValueError("expected Ogg Opus audio")
    return result.stdout


def render(container: zipfile.ZipFile, identity: dict, rows: list[dict], chapters: list[int],
           voice: str, speed: int) -> dict:
    """One generation per cue. Round cumulative frames once per boundary, never per duration."""
    tracks, cues = [], []
    pcm = bytearray()
    rate = duration = 0
    first_cue = 0
    total_ms = 0

    def flush() -> None:
        nonlocal duration, first_cue, total_ms
        if not pcm:
            return
        track_id = cues[first_cue]["trackId"]
        path = f"audio/{track_id}.opus"
        audio = compress(pcm, rate)
        container.writestr(path, audio)
        tracks.append(dict(trackId=track_id, relativePath=path, mediaType="audio/ogg",
                           sha256=digest(audio), byteLength=len(audio), durationMs=duration,
                           canonicalStart=cues[first_cue]["canonicalStart"],
                           canonicalEndExclusive=cues[-1]["canonicalEndExclusive"]))
        total_ms += duration
        print(f"{len(tracks)} tracks, {len(cues)} cues, {total_ms/1000:.1f} seconds", file=sys.stderr)
        pcm.clear()
        duration, first_cue = 0, len(cues)

    for start, end, phrase in phrases(rows):
        if len(cues) >= 250_000 or len(tracks) >= 2_000:
            raise ValueError("audio exceeds v1 limits")
        sample_rate, samples = speak(phrase, voice, speed)
        if rate and sample_rate != rate:
            raise ValueError("synthesizer changed sample rate")
        rate = sample_rate
        pcm.extend(samples)
        stop = (len(pcm) // 2 * 1000 + rate // 2) // rate
        chapter = chapters[bisect_right(chapters, start) - 1]
        cues.append(dict(trackId=f"part-{len(tracks)+1}", startMs=duration, endMs=stop,
                         canonicalStart=start, canonicalEndExclusive=end, chapterId=f"chapter@{chapter}",
                         sentenceId=f"sentence@{start}:{end}", source="GENERATED_CANONICAL",
                         confidencePermille=1000))
        duration = stop
        if duration >= 300_000:
            flush()
    flush()
    if not cues or total_ms > 30 * 86_400_000:
        raise ValueError("no spoken text or book over 30 days")
    manifest = {k: identity[k] for k in ("editionId", "canonicalSha256", "canonicalLength")}
    manifest.update(schema="storyglass-audiobook-cues-v1", tracks=tracks, cues=cues)
    raw = encoded(manifest)
    if len(raw) > 64 * 1024**2:
        raise ValueError("manifest exceeds v1 size limit")
    container.writestr("manifest.json", raw)
    return manifest


def generate(source: Path, output: Path, voice: str = "en-us", speed: int = 155) -> dict:
    if output.suffix.lower() != ".storyaudio" or os.path.lexists(output):
        raise ValueError("use a new .storyaudio output path")
    if not re.fullmatch(r"[A-Za-z0-9][A-Za-z0-9_+-]{0,63}", voice) or not 80 <= speed <= 350:
        raise ValueError("use an eSpeak NG voice ID and a speed of 80 to 350 words per minute")
    identity, rows = read_export(source)
    chapters = chapter_starts(source, identity)
    partial = output.with_name(output.name + ".partial")
    descriptor = os.open(partial, os.O_CREAT | os.O_EXCL | os.O_WRONLY, 0o600)
    try:
        with os.fdopen(descriptor, "wb") as stream:
            with zipfile.ZipFile(stream, "w") as container:
                result = render(container, identity, rows, chapters, voice, speed)
            stream.flush()
            os.fsync(stream.fileno())
        os.link(partial, output)
        return result
    finally:
        partial.unlink(missing_ok=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--canonical-export", type=Path, required=True)
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--voice", default="en-us")
    parser.add_argument("--speed", type=int, default=155, help="words per minute")
    args = parser.parse_args()
    try:
        generate(args.canonical_export, args.output, args.voice, args.speed)
    except (OSError, ValueError, EOFError, subprocess.SubprocessError, zipfile.BadZipFile, wave.Error) as error:
        parser.error(str(error))
