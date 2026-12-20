"""Compile edition-bound paragraph evidence into a local Story Bundle. No model calls."""
from __future__ import annotations

import argparse
from hashlib import sha256
from io import BytesIO
import json
from pathlib import Path
import unicodedata
import zipfile

from scripts.package_complete_book import (
    MAX_BIBLE_BYTES, MAX_BUNDLE_ENTRY_BYTES, MAX_CANONICAL_TEXT_BYTES,
    _canonical_export_edition, _json_no_duplicates,
)

MARKER = "storyglass-debug-local-integrity-v1"


def digest(data: bytes) -> str:
    return sha256(data).hexdigest()


def units(text: str) -> int:
    return len(text.encode("utf-16-le")) // 2


def encoded(value: object) -> bytes:
    return (json.dumps(value, ensure_ascii=False, sort_keys=True, separators=(",", ":")) + "\n").encode()


def archive(members: dict[str, bytes]) -> bytes:
    stream = BytesIO()
    with zipfile.ZipFile(stream, "w") as container:
        for path, contents in members.items():
            info = zipfile.ZipInfo(path)
            info.create_system = 3
            info.external_attr = 0o600 << 16
            container.writestr(info, contents)
    return stream.getvalue()


def paragraphs(text: str) -> list[dict]:
    rows = []
    start = 0
    for i, line in enumerate(text.split("\n\n"), 1):
        if not line.strip():
            raise ValueError("empty canonical paragraph")
        end = start + units(line)
        rows.append(dict(seq=i, start=start, end=end, text=line))
        start = end + 2
    return rows


def read_export(path: Path) -> tuple[dict, list[dict]]:
    identity = _canonical_export_edition(path)
    with zipfile.ZipFile(path) as data:
        if data.getinfo("canonical.txt").file_size > MAX_CANONICAL_TEXT_BYTES:
            raise ValueError("canonical text too large")
        raw = data.read("canonical.txt")
    if digest(raw) != identity["canonicalSha256"]:
        raise ValueError("canonical text changed")
    rows = paragraphs(raw.decode("utf-8"))
    if len(rows) != identity["paragraphCount"] or rows[-1]["end"] != identity["canonicalLength"]:
        raise ValueError("canonical paragraph layout does not match the export")
    return identity, rows


def compile_ledger(identity: dict, rows: list[dict], ledger: dict, bible: bytes) -> bytes:
    """Accept the compact public interchange format. Do not guess missing references."""
    if (not isinstance(ledger, dict) or set(ledger) != {"editionId", "entries"}
            or ledger["editionId"] != identity["editionId"]):
        raise ValueError("ledger must name the exported edition and supply entries")
    entries = ledger["entries"]
    if not isinstance(entries, list) or not 1 <= len(entries) <= 100_000:
        raise ValueError("expected 1 to 100,000 ledger entries")
    if len(bible) > MAX_BIBLE_BYTES or not bible.decode("utf-8").strip():
        raise ValueError("expected a nonempty UTF-8 Story Bible within 16 MiB")

    def end(seq: int) -> int:
        if type(seq) is not int or not 1 <= seq <= len(rows):
            raise ValueError("paragraph reference outside the source")
        return rows[seq-1]["end"]

    claims = []
    previous = 0
    for i, row in enumerate(entries, 1):
        fields = {"reveal_seq", "evidence_seqs", "statement"}
        if not isinstance(row, dict) or set(row) not in (fields, fields | {"reader_safe_at_seq"}):
            raise ValueError(f"unknown or missing fields on entry {i}")
        reveal, evidence, fact = row["reveal_seq"], row["evidence_seqs"], row["statement"]
        offset = end(reveal)
        if reveal < previous or not isinstance(evidence, list) or not evidence or reveal not in evidence:
            raise ValueError(f"out-of-order reveal or missing evidence on entry {i}")
        previous = reveal
        # The model cannot claim a fact early by setting reveal_seq below its last citation.
        safe = max(offset, end(row.get("reader_safe_at_seq", reveal)), max(map(end, evidence)))
        if not isinstance(fact, str):
            raise ValueError(f"entry {i} needs a statement")
        fact = " ".join(unicodedata.normalize("NFC", fact).split())
        if not 1 <= units(fact) <= 8000:
            raise ValueError(f"empty or oversized entry {i}")
        claims.append((safe, fact))
    offsets = sorted({offset for offset, _ in claims})
    if len(offsets) >= 100_000:
        raise ValueError("too many distinct reveal points")
    ordinal = {offset: i for i, offset in enumerate(offsets, 1)}
    boundaries = [dict(canonicalOffset=0, revealSequence=0)]
    boundaries.extend(dict(canonicalOffset=offset, revealSequence=i) for offset, i in ordinal.items())
    facts = [dict(text=text, revealSequence=ordinal[offset]) for offset, text in claims]
    payload = {
        "boundaries.json": encoded(boundaries),
        "facts.json": encoded(facts),
        "provenance.json": encoded(dict(schemaVersion="story-bundle-provenance-v1", edition=identity,
                                        sourceBibleSha256=digest(bible), exportProfile="storyglass-story-bible-export-v1",
                                        bundleSchemaVersion="story-bundle-v1")),
    }
    if any(len(data) > MAX_BUNDLE_ENTRY_BYTES for data in payload.values()):
        raise ValueError("a bundle member exceeds 4 MiB")
    members = [dict(path=name, sha256=digest(data), size=len(data)) for name, data in payload.items()]
    manifest = dict(schemaVersion="story-bundle-v1", edition=identity, signerKeyId=MARKER, members=members,
                    boundariesMember="boundaries.json", factsMember="facts.json", provenanceMember="provenance.json")
    return archive({"manifest.json": encoded(manifest), "manifest.sig": (MARKER + "\n").encode(), **payload})


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest="command", required=True)
    records = commands.add_parser("records", help="Number the paragraphs in an Android export")
    bundle = commands.add_parser("compile", help="Validate a ledger and produce a .storybundle")
    for command in (records, bundle):
        command.add_argument("--canonical-export", type=Path, required=True)
        command.add_argument("--output", type=Path, required=True)
    bundle.add_argument("--ledger", type=Path, required=True)
    bundle.add_argument("--story-bible", type=Path, required=True)
    args = parser.parse_args()
    try:
        identity, rows = read_export(args.canonical_export)
        if args.command == "records":
            output = encoded({"editionId": identity["editionId"], "paragraphs": rows})
        else:
            if args.story_bible.stat().st_size > MAX_BIBLE_BYTES or args.ledger.stat().st_size > 32 * 1024**2:
                raise ValueError("oversized Bible or ledger")
            ledger = _json_no_duplicates(args.ledger.read_bytes(), "ledger")
            output = compile_ledger(identity, rows, ledger, args.story_bible.read_bytes())
        with args.output.open("xb") as stream:
            stream.write(output)
    except (OSError, ValueError, zipfile.BadZipFile) as error:
        parser.error(str(error))


if __name__ == "__main__":
    main()
