"""Build a small EPUB and its complete book offline, including a timed sound score."""
from __future__ import annotations

import argparse
from io import BytesIO
from pathlib import Path
from xml.sax.saxutils import escape

from scripts.package_complete_book import package_complete_book
from scripts.reading_ledger import archive, compile_ledger, digest, encoded, paragraphs, units

TITLE = "The Fourth Bell"
LINES = (
    "One bell means the harbor is open.",
    "Two bells mean a ship is coming in.",
    "Three bells mean the harbor is closed.",
    "The night my brother came home the tower rang four times, though we had buried him at sea.",
)
FACTS = (
    "One bell opens the harbor.",
    "Two bells announce an arriving ship.",
    "Three bells close the harbor.",
    "The narrator's brother returned after his burial at sea, to a signal of four bells.",
)
PER_LINE_MS = 4500


def epub() -> bytes:
    # The EPUB is deliberately tiny. Its only spine document has four plain paragraphs.
    paragraphs = "".join(f"<p>{escape(line)}</p>" for line in LINES)
    return archive({
        "mimetype": b"application/epub+zip",
        "META-INF/container.xml": b"""<container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
  <rootfiles><rootfile full-path="OPS/book.opf" media-type="application/oebps-package+xml"/></rootfiles>
</container>""",
        "OPS/book.opf": f"""<package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="id">
  <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
    <dc:identifier id="id">urn:uuid:bf4f158a-da66-402d-a716-13ada835a499</dc:identifier>
    <dc:title>{TITLE}</dc:title><dc:creator>StoryGlass</dc:creator><dc:language>en</dc:language>
    <meta property="dcterms:modified">2026-12-20T00:00:00Z</meta>
  </metadata>
  <manifest>
    <item id="story" href="story.xhtml" media-type="application/xhtml+xml"/>
    <item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>
  </manifest>
  <spine><itemref idref="story"/></spine>
</package>""".encode(),
        "OPS/nav.xhtml": f"""<html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops">
<head><title>Contents</title></head><body><nav epub:type="toc"><ol><li><a href="story.xhtml">{TITLE}</a></li></ol></nav></body></html>""".encode(),
        "OPS/story.xhtml": f"""<html xmlns="http://www.w3.org/1999/xhtml" xml:lang="en">
<head><title>{TITLE}</title></head><body>{paragraphs}</body></html>""".encode(),
    })


def edition(book: bytes) -> dict:
    # Only for this known fixture. For general inputs, use the reader's canonical export.
    text = "\n\n".join(LINES)
    fields = [digest(book), digest(text.encode()), "storyglass-epub-text-nfc-utf16-v1",
              str(units(text)), str(len(LINES))]
    return dict(editionId=digest("\n".join(fields).encode()), sourceSha256=fields[0],
                canonicalSha256=fields[1], extractionProfile=fields[2],
                canonicalLength=units(text), paragraphCount=len(LINES))


def score() -> bytes:
    """Four sets of quiet chimes, generated using integer PCM so rebuilds are stable."""
    import struct
    import wave

    rate = 8000
    frames_per_line = rate * PER_LINE_MS // 1000
    frames = bytearray(frames_per_line * len(LINES) * 2)
    def tone(tick: int, hz: int) -> int:
        return abs((tick * hz) % rate - rate // 2) - rate // 4

    for verse in range(len(LINES)):
        for strike in range(verse + 1):
            start = verse * frames_per_line + rate // 5 + strike * rate
            for tick in range(rate):
                # Damped triangle waves at 440 Hz and 660 Hz.
                signal = 2 * tone(tick, 440) + tone(tick, 660)
                sample = signal * min(tick, 40) * (rate - tick) ** 4 // (40 * rate ** 4)
                struct.pack_into("<h", frames, (start + tick) * 2, sample)
    out = BytesIO()
    with wave.open(out, "wb") as wav:
        wav.setparams((1, 2, rate, 0, "NONE", "not compressed"))
        wav.writeframes(frames)
    return out.getvalue()


def storyaudio(identity: dict) -> bytes:
    audio = score()
    track = dict(trackId="bells", relativePath="audio/bells.wav", mediaType="audio/wav",
                 byteLength=len(audio), sha256=digest(audio), durationMs=len(LINES) * PER_LINE_MS,
                 canonicalStart=0, canonicalEndExclusive=identity["canonicalLength"])
    cues = []
    start = 0
    for index, line in enumerate(LINES):
        end = start + units(line)
        cues.append(dict(trackId="bells", startMs=index * PER_LINE_MS, endMs=(index + 1) * PER_LINE_MS,
                         canonicalStart=start, canonicalEndExclusive=end, source="GENERATED_CANONICAL",
                         confidencePermille=1000, chapterId="chapter@0", sentenceId=f"sentence@{start}:{end}"))
        start = end + 2
    manifest = {k: identity[k] for k in ("editionId", "canonicalSha256", "canonicalLength")}
    manifest.update(schema="storyglass-audiobook-cues-v1", tracks=[track], cues=cues)
    return archive({"manifest.json": encoded(manifest), track["relativePath"]: audio})


def build(directory: Path) -> Path:
    directory.mkdir(parents=True, exist_ok=False)
    source = epub()
    identity = edition(source)
    bible = (f"# {TITLE}\n\n" + "\n".join(f"{i}. {fact}" for i, fact in enumerate(FACTS, 1)) + "\n").encode()
    claims = [dict(statement=fact, evidence_seqs=[i], reveal_seq=i) for i, fact in enumerate(FACTS, 1)]
    ledger = dict(editionId=identity["editionId"], entries=claims)
    (directory / "ledger.json").write_bytes(encoded(ledger))
    bundle = compile_ledger(identity, paragraphs("\n\n".join(LINES)), ledger, bible)
    book_file = directory / f"{TITLE}.epub"
    bible_file = directory / f"{TITLE} Plot Bible.md"
    bundle_file = directory / f"{TITLE}.storybundle"
    audio_file = directory / f"{TITLE}.storyaudio"
    book_file.write_bytes(source)
    bible_file.write_bytes(bible)
    bundle_file.write_bytes(bundle)
    audio_file.write_bytes(storyaudio(identity))
    canonical = archive({"canonical.txt": "\n\n".join(LINES).encode(),
                         "edition.json": encoded(identity), "title.txt": TITLE.encode()})
    export = directory / "canonical.zip"
    export.write_bytes(canonical)
    target = directory / f"{TITLE}.cb"
    package_complete_book(book_file, bible_file, bundle_file, audio_file, target, canonical_export=export)
    return target


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("directory", type=Path, help="A new output directory, never overwritten")
    print(build(parser.parse_args().directory))
