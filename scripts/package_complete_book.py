#!/usr/bin/env python3
"""Package a source book, its Story Bible, bundle, and audiobook into a .cb."""

from __future__ import annotations

import argparse
import codecs
import hashlib
import json
import os
from pathlib import Path
import re
import stat
import sys
import unicodedata
import zipfile
from typing import BinaryIO, Any


SCHEMA = "storyglass-complete-book-v1"
EDITION_KEYS = (
    "editionId", "sourceSha256", "canonicalSha256", "extractionProfile",
    "canonicalLength", "paragraphCount",
)
MAX_BOOK_BYTES = 64 * 1024 * 1024
MAX_BIBLE_BYTES = 16 * 1024 * 1024
MAX_BUNDLE_BYTES = 64 * 1024 * 1024
MAX_AUDIOBOOK_BYTES = 65 * 1024 * 1024 * 1024
MAX_OUTPUT_BYTES = 66 * 1024 * 1024 * 1024
MAX_MANIFEST_BYTES = 64 * 1024
MAX_AUDIO_MANIFEST_BYTES = 64 * 1024 * 1024
MAX_BUNDLE_ENTRIES = 128
MAX_BUNDLE_ENTRY_BYTES = 4 * 1024 * 1024
MAX_BUNDLE_TOTAL_BYTES = 16 * 1024 * 1024
MAX_CANONICAL_EXPORT_BYTES = 66 * 1024 * 1024
MAX_CANONICAL_TEXT_BYTES = 64 * 1024 * 1024
MAX_CHAPTER_INDEX_BYTES = 1024 * 1024
MAX_CANONICAL_TITLE_BYTES = 4096
COPY_CHUNK = 1024 * 1024
HEX_64 = re.compile(r"[0-9a-f]{64}\Z")
SOURCE_SUFFIX = re.compile(r"[a-z0-9]{1,12}\Z")


def _json_no_duplicates(data: bytes, label: str) -> Any:
    def pairs(items: list[tuple[str, Any]]) -> dict[str, Any]:
        result: dict[str, Any] = {}
        for key, value in items:
            if key in result:
                raise ValueError(f"{label} contains duplicate JSON keys")
            result[key] = value
        return result

    def reject_constant(value: str) -> None:
        raise ValueError(f"{label} contains invalid JSON constant {value}")

    try:
        return json.loads(data.decode("utf-8"), object_pairs_hook=pairs, parse_constant=reject_constant)
    except (UnicodeDecodeError, json.JSONDecodeError) as exc:
        raise ValueError(f"{label} is not valid UTF-8 JSON") from exc


def _sha256_stream(source: BinaryIO, *, maximum: int, label: str) -> tuple[str, int]:
    digest = hashlib.sha256()
    total = 0
    while True:
        block = source.read(COPY_CHUNK)
        if not block:
            break
        total += len(block)
        if total > maximum:
            raise ValueError(f"{label} exceeds its size limit")
        digest.update(block)
    return digest.hexdigest(), total


def _file_identity(path: Path, maximum: int, label: str) -> tuple[str, int]:
    if not path.is_file() or path.is_symlink():
        raise ValueError(f"{label} must be a regular file")
    size = path.stat().st_size
    if size < 1 or size > maximum:
        raise ValueError(f"{label} size is outside its limit")
    with path.open("rb") as source:
        digest, actual_size = _sha256_stream(source, maximum=maximum, label=label)
    if actual_size != size:
        raise ValueError(f"{label} changed while reading")
    return digest, actual_size


def _validate_edition(value: Any, label: str) -> dict[str, Any]:
    if not isinstance(value, dict) or set(value) != set(EDITION_KEYS):
        raise ValueError(f"{label} edition fields are invalid")
    edition = {key: value[key] for key in EDITION_KEYS}
    for key in ("editionId", "sourceSha256", "canonicalSha256"):
        if not isinstance(edition[key], str) or not HEX_64.fullmatch(edition[key]):
            raise ValueError(f"{label} edition {key} is invalid")
    profile = edition["extractionProfile"]
    if (not isinstance(profile, str) or not profile or _utf16_length(profile) > 200
            or any(unicodedata.category(char) == "Cc" for char in profile)):
        raise ValueError(f"{label} edition extractionProfile is invalid")
    for key in ("canonicalLength", "paragraphCount"):
        if (isinstance(edition[key], bool) or not isinstance(edition[key], int)
                or not 1 <= edition[key] <= 2_147_483_647):
            raise ValueError(f"{label} edition {key} is invalid")
    return edition


def _utf16_length(value: str) -> int:
    return len(value.encode("utf-16-le")) // 2


def _safe_member_name(name: str) -> bool:
    if (not name or "\\" in name or name.startswith("/") or "\x00" in name
            or any(part in {"", ".", ".."} for part in name.split("/"))):
        return False
    return True


def _check_zip_infos(archive: zipfile.ZipFile, *, max_total: int, label: str,
                     max_entries: int | None = None, max_entry_bytes: int | None = None,
                     max_compression_ratio: int | None = None) -> dict[str, zipfile.ZipInfo]:
    found: dict[str, zipfile.ZipInfo] = {}
    collision_keys: set[str] = set()
    total = 0
    entries = archive.infolist()
    if max_entries is not None and len(entries) > max_entries:
        raise ValueError(f"{label} contains too many members")
    for info in entries:
        name = info.filename
        mode = info.external_attr >> 16
        collision_key = unicodedata.normalize("NFC", name.replace("\\", "/")).lower()
        if (not _safe_member_name(name) or name.endswith("/") or name in found
                or collision_key in collision_keys or stat.S_ISLNK(mode) or info.is_dir()):
            raise ValueError(f"{label} contains an unsafe, duplicate, or non-file member")
        collision_keys.add(collision_key)
        if info.flag_bits & 0x1:
            raise ValueError(f"{label} contains an encrypted member")
        if (info.file_size < 0 or info.file_size > max_total
                or (max_entry_bytes is not None and info.file_size > max_entry_bytes)):
            raise ValueError(f"{label} member exceeds its size limit")
        if (max_compression_ratio is not None and info.file_size > 0
                and (info.compress_size == 0 or info.file_size // info.compress_size > max_compression_ratio)):
            raise ValueError(f"{label} member exceeds its compression-ratio limit")
        total += info.file_size
        if total > max_total:
            raise ValueError(f"{label} uncompressed contents exceed their size limit")
        found[name] = info
    return found


def _read_zip_member(archive: zipfile.ZipFile, info: zipfile.ZipInfo, *, maximum: int, label: str) -> bytes:
    if info.file_size > maximum:
        raise ValueError(f"{label} exceeds its size limit")
    chunks: list[bytes] = []
    total = 0
    with archive.open(info, "r") as source:
        while True:
            block = source.read(min(COPY_CHUNK, maximum + 1 - total))
            if not block:
                break
            total += len(block)
            if total > maximum:
                raise ValueError(f"{label} exceeds its size limit")
            chunks.append(block)
    if total != info.file_size:
        raise ValueError(f"{label} length does not match ZIP metadata")
    return b"".join(chunks)


def _load_bundle_edition(bundle_path: Path, expected_bible_sha: str | None = None) -> dict[str, Any]:
    if bundle_path.stat().st_size < 1 or bundle_path.stat().st_size > MAX_BUNDLE_BYTES:
        raise ValueError("Story Bundle archive size is outside its limit")
    try:
        with zipfile.ZipFile(bundle_path, "r") as archive:
            infos = _check_zip_infos(
                archive, max_total=MAX_BUNDLE_TOTAL_BYTES, label="Story Bundle",
                max_entries=MAX_BUNDLE_ENTRIES, max_entry_bytes=MAX_BUNDLE_ENTRY_BYTES,
                max_compression_ratio=100,
            )
            manifest_info = infos.get("manifest.json")
            signature_info = infos.get("manifest.sig")
            if manifest_info is None or signature_info is None:
                raise ValueError("Story Bundle lacks its manifest or signature member")
            if signature_info.file_size < 1:
                raise ValueError("Story Bundle signature member is empty")
            bundle_manifest = _json_no_duplicates(
                _read_zip_member(archive, manifest_info, maximum=MAX_BUNDLE_ENTRY_BYTES, label="Story Bundle manifest"),
                "Story Bundle manifest",
            )
            expected_root_keys = {
                "schemaVersion", "edition", "signerKeyId", "members",
                "boundariesMember", "factsMember", "provenanceMember",
            }
            if (not isinstance(bundle_manifest, dict) or set(bundle_manifest) != expected_root_keys
                    or bundle_manifest.get("schemaVersion") != "story-bundle-v1"):
                raise ValueError("Story Bundle manifest schema is invalid")
            manifest_edition = _validate_edition(bundle_manifest.get("edition"), "Story Bundle manifest")
            signer = bundle_manifest.get("signerKeyId")
            if not isinstance(signer, str) or not re.fullmatch(r"[A-Za-z0-9._-]{1,80}", signer):
                raise ValueError("Story Bundle signer id is invalid")
            members = bundle_manifest.get("members")
            if not isinstance(members, list) or not 2 <= len(members) <= MAX_BUNDLE_ENTRIES - 2:
                raise ValueError("Story Bundle manifest members are invalid")
            declared: dict[str, tuple[str, int]] = {}
            for member in members:
                if not isinstance(member, dict) or set(member) != {"path", "sha256", "size"}:
                    raise ValueError("Story Bundle member record is invalid")
                name, digest, size = member["path"], member["sha256"], member["size"]
                if (not isinstance(name, str) or not _safe_member_name(name) or name in declared
                        or name in {"manifest.json", "manifest.sig"}):
                    raise ValueError("Story Bundle member path is invalid")
                if not isinstance(digest, str) or not HEX_64.fullmatch(digest):
                    raise ValueError("Story Bundle member hash is invalid")
                if isinstance(size, bool) or not isinstance(size, int) or not 1 <= size <= MAX_BUNDLE_ENTRY_BYTES:
                    raise ValueError("Story Bundle member size is invalid")
                declared[name] = (digest, size)
            if set(infos) != set(declared) | {"manifest.json", "manifest.sig"}:
                raise ValueError("Story Bundle contains missing or undeclared members")
            for reference_key in ("boundariesMember", "factsMember", "provenanceMember"):
                name = bundle_manifest[reference_key]
                if not isinstance(name, str) or name not in declared:
                    raise ValueError("Story Bundle manifest references an undeclared member")
            verified: dict[str, bytes] = {}
            for name, (expected_sha, expected_size) in declared.items():
                member_info = infos[name]
                if member_info.file_size != expected_size:
                    raise ValueError("Story Bundle member size does not match its manifest")
                member_bytes = _read_zip_member(
                    archive, member_info, maximum=MAX_BUNDLE_ENTRY_BYTES, label="Story Bundle member",
                )
                if hashlib.sha256(member_bytes).hexdigest() != expected_sha:
                    raise ValueError("Story Bundle member hash does not match its manifest")
                verified[name] = member_bytes
            provenance_name = bundle_manifest["provenanceMember"]
            provenance = _json_no_duplicates(
                verified[provenance_name],
                "Story Bundle provenance",
            )
    except zipfile.BadZipFile as exc:
        raise ValueError("Story Bundle is not a valid ZIP archive") from exc
    provenance_keys = {
        "schemaVersion", "edition", "sourceBibleSha256", "exportProfile", "bundleSchemaVersion",
    }
    if (not isinstance(provenance, dict) or set(provenance) != provenance_keys
            or provenance.get("schemaVersion") != "story-bundle-provenance-v1"
            or provenance.get("exportProfile") != "storyglass-story-bible-export-v1"
            or provenance.get("bundleSchemaVersion") != "story-bundle-v1"):
        raise ValueError("Story Bundle provenance schema is invalid")
    edition = _validate_edition(provenance.get("edition"), "Story Bundle")
    if edition != manifest_edition:
        raise ValueError("Story Bundle manifest and provenance editions differ")
    bible_sha = provenance.get("sourceBibleSha256")
    if not isinstance(bible_sha, str) or not HEX_64.fullmatch(bible_sha):
        raise ValueError("Story Bundle provenance Bible hash is invalid")
    if expected_bible_sha is not None and bible_sha != expected_bible_sha:
        raise ValueError("Story Bible does not match the Story Bundle provenance")
    return edition


def _canonical_export_edition(path: Path) -> dict[str, Any]:
    if not path.is_file() or path.is_symlink():
        raise ValueError("canonical export must be a regular file")
    if path.stat().st_size < 1 or path.stat().st_size > MAX_CANONICAL_EXPORT_BYTES:
        raise ValueError("canonical export archive size is outside its limit")
    try:
        with zipfile.ZipFile(path, "r") as archive:
            infos = _check_zip_infos(
                archive, max_total=MAX_CANONICAL_EXPORT_BYTES, label="canonical export", max_entries=4,
            )
            required = {"edition.json", "canonical.txt", "title.txt"}
            allowed = required | {"chapters.json"}
            if not required <= set(infos) or not set(infos) <= allowed:
                raise ValueError("canonical export members are invalid")
            edition_bytes = _read_zip_member(
                archive, infos["edition.json"], maximum=MAX_MANIFEST_BYTES, label="canonical export edition",
            )
            canonical_info = infos["canonical.txt"]
            title_info = infos["title.txt"]
            chapters_info = infos.get("chapters.json")
            if (canonical_info.file_size < 1 or canonical_info.file_size > MAX_CANONICAL_TEXT_BYTES
                    or title_info.file_size < 1 or title_info.file_size > MAX_CANONICAL_TITLE_BYTES
                    or chapters_info is not None and chapters_info.file_size > MAX_CHAPTER_INDEX_BYTES):
                raise ValueError("canonical export member size is outside its limit")
            edition = _validate_edition(_json_no_duplicates(edition_bytes, "canonical export edition"), "canonical export")
            digest = hashlib.sha256()
            decoder = codecs.getincrementaldecoder("utf-8")("strict")
            canonical_length = 0
            canonical_size = 0
            with archive.open(canonical_info, "r") as source:
                while True:
                    block = source.read(COPY_CHUNK)
                    if not block:
                        break
                    canonical_size += len(block)
                    digest.update(block)
                    canonical_length += _utf16_length(decoder.decode(block))
                canonical_length += _utf16_length(decoder.decode(b"", final=True))
            if canonical_size != canonical_info.file_size:
                raise ValueError("canonical export text length does not match ZIP metadata")
            if digest.hexdigest() != edition["canonicalSha256"]:
                raise ValueError("canonical export text hash does not match its edition")
            if canonical_length != edition["canonicalLength"]:
                raise ValueError("canonical export text length does not match its edition")
    except zipfile.BadZipFile as exc:
        raise ValueError("canonical export is not a valid ZIP archive") from exc
    except UnicodeDecodeError as exc:
        raise ValueError("canonical export text is not valid UTF-8") from exc
    return edition


def _validate_audiobook(path: Path, expected_edition: dict[str, Any]) -> tuple[dict[str, zipfile.ZipInfo], bytes]:
    if path.stat().st_size < 1 or path.stat().st_size > MAX_AUDIOBOOK_BYTES:
        raise ValueError("audiobook archive size is outside its limit")
    try:
        archive = zipfile.ZipFile(path, "r")
    except (OSError, zipfile.BadZipFile) as exc:
        raise ValueError("audiobook is not a valid ZIP archive") from exc
    with archive:
        infos = _check_zip_infos(archive, max_total=MAX_AUDIOBOOK_BYTES, label="audiobook")
        manifest_info = infos.get("manifest.json")
        if manifest_info is None:
            raise ValueError("audiobook lacks manifest.json")
        manifest_bytes = _read_zip_member(
            archive, manifest_info, maximum=MAX_AUDIO_MANIFEST_BYTES, label="audiobook manifest",
        )
        manifest = _json_no_duplicates(manifest_bytes, "audiobook manifest")
        if (not isinstance(manifest, dict) or manifest.get("schema") not in {
                "storyglass-audiobook-cues-v1", "storyglass-audiobook-words-v2", "storyglass-audiobook-bounded-v3",
        }):
            raise ValueError("audiobook manifest schema is invalid")
        for key in ("editionId", "canonicalSha256", "canonicalLength"):
            if manifest.get(key) != expected_edition[key]:
                raise ValueError("audiobook edition identity does not match Story Bundle")
        if manifest["schema"] == "storyglass-audiobook-bounded-v3":
            from tools.storyaudio.bounded_manifest import validate
            validate(manifest, source_sha256=expected_edition["sourceSha256"])
        tracks = manifest.get("tracks")
        if not isinstance(tracks, list) or not tracks:
            raise ValueError("audiobook manifest tracks are invalid")
        declared: set[str] = {"manifest.json"}
        total_tracks = 0
        for track in tracks:
            if not isinstance(track, dict):
                raise ValueError("audiobook track record is invalid")
            name, expected_sha, expected_size = track.get("relativePath"), track.get("sha256"), track.get("byteLength")
            if (not isinstance(name, str) or not _safe_member_name(name) or name == "manifest.json"
                    or name in declared):
                raise ValueError("audiobook track path is unsafe or duplicated")
            if not isinstance(expected_sha, str) or not HEX_64.fullmatch(expected_sha):
                raise ValueError("audiobook track hash is invalid")
            if isinstance(expected_size, bool) or not isinstance(expected_size, int) or expected_size < 1:
                raise ValueError("audiobook track byteLength is invalid")
            info = infos.get(name)
            if info is None or info.file_size != expected_size:
                raise ValueError("audiobook track membership or byteLength mismatch")
            with archive.open(info, "r") as source:
                actual_sha, actual_size = _sha256_stream(
                    source, maximum=MAX_AUDIOBOOK_BYTES, label="audiobook track",
                )
            if actual_sha != expected_sha or actual_size != expected_size:
                raise ValueError("audiobook track content does not match its manifest")
            total_tracks += actual_size
            if total_tracks > MAX_AUDIOBOOK_BYTES:
                raise ValueError("audiobook tracks exceed the size limit")
            declared.add(name)
        if declared != set(infos):
            raise ValueError("audiobook contains undeclared or missing members")
    return infos, manifest_bytes


def _member_hash_while_copying(archive: zipfile.ZipFile, name: str, source: BinaryIO,
                               expected_sha: str, expected_size: int, label: str, copied=None) -> None:
    info = zipfile.ZipInfo(name, date_time=(1980, 1, 1, 0, 0, 0))
    info.create_system = 3
    info.compress_type = zipfile.ZIP_STORED
    info.external_attr = 0o600 << 16
    digest = hashlib.sha256()
    count = 0
    with archive.open(info, "w", force_zip64=True) as destination:
        while True:
            block = source.read(COPY_CHUNK)
            if not block:
                break
            count += len(block)
            if count > expected_size:
                raise ValueError(f"{label} changed while packaging")
            digest.update(block)
            destination.write(block)
            if copied is not None:
                copied(len(block))
    if count != expected_size or digest.hexdigest() != expected_sha:
        raise ValueError(f"{label} changed while packaging")


def _write_bytes_member(archive: zipfile.ZipFile, name: str, data: bytes) -> None:
    info = zipfile.ZipInfo(name, date_time=(1980, 1, 1, 0, 0, 0))
    info.create_system = 3
    info.compress_type = zipfile.ZIP_STORED
    info.external_attr = 0o600 << 16
    archive.writestr(info, data)


def _claim_partial_path(output: Path) -> tuple[Path, int]:
    candidate = output.with_name(f"{output.stem} partial.cb")
    index = 2
    while True:
        try:
            descriptor = os.open(candidate, os.O_CREAT | os.O_EXCL | os.O_WRONLY, 0o600)
            return candidate, descriptor
        except FileExistsError:
            candidate = output.with_name(f"{output.stem} partial {index}.cb")
            index += 1


def package_complete_book(book: Path, story_bible: Path | None, story_bundle: Path | None,
                          audiobook: Path | None, output: Path, *,
                          canonical_export: Path | None = None, overwrite: bool = False,
                          reading_position: dict[str, Any] | None = None,
                          reading_start_offset: int | None = None,
                          on_progress=None) -> dict[str, Any]:
    paths = [path for path in (book, story_bible, story_bundle, audiobook, canonical_export) if path is not None]
    if output.suffix.lower() != ".cb":
        raise ValueError("output filename must end in .cb")
    if not output.parent.is_dir():
        raise ValueError("output parent directory must already exist")
    resolved_output = output.resolve()
    if any(path.resolve() == resolved_output for path in paths):
        raise ValueError("output must not replace an input file")
    if output.exists() and not overwrite:
        raise FileExistsError(f"output already exists: {output}")

    source_sha, source_size = _file_identity(book, MAX_BOOK_BYTES, "book")
    bible_sha: str | None = None
    bible_size: int | None = None
    if story_bible is not None:
        bible_sha, bible_size = _file_identity(story_bible, MAX_BIBLE_BYTES, "Story Bible")
    if story_bundle is None and canonical_export is None:
        raise ValueError("canonical export is required when no Story Bundle is supplied")
    edition = _load_bundle_edition(story_bundle, bible_sha) if story_bundle is not None else None
    canonical_edition = _canonical_export_edition(canonical_export) if canonical_export is not None else None
    if edition is not None and canonical_edition is not None and edition != canonical_edition:
        raise ValueError("canonical export and Story Bundle editions differ")
    edition = edition or canonical_edition
    if edition is None:
        raise ValueError("complete book edition could not be established")
    if source_sha != edition["sourceSha256"]:
        raise ValueError("book source does not match the edition identity")
    audio_sha: str | None = None
    audio_size: int | None = None
    if audiobook is not None:
        _validate_audiobook(audiobook, edition)
        audio_sha, audio_size = _file_identity(audiobook, MAX_AUDIOBOOK_BYTES, "audiobook")

    source_name = book.name
    suffix = source_name.rsplit(".", 1)[-1].lower() if "." in source_name else ""
    if (_utf16_length(source_name) not in range(1, 201)
            or unicodedata.normalize("NFC", source_name) != source_name
            or any(unicodedata.category(char) == "Cc" for char in source_name)
            or "/" in source_name or "\\" in source_name
            or not SOURCE_SUFFIX.fullmatch(suffix) or suffix in {"cb", "sg", "storyaudio"}):
        raise ValueError("book source name is invalid for the StoryGlass importer")
    source_suffix = suffix
    member_records: dict[str, dict[str, Any]] = {
        "book": {"path": f"book.{source_suffix}", "sha256": source_sha, "byteLength": source_size},
    }
    input_members: list[tuple[str, Path]] = [("book", book)]
    if story_bible is not None:
        member_records["storyBible"] = {
            "path": "story-bible.md", "sha256": bible_sha, "byteLength": bible_size,
        }
        input_members.append(("storyBible", story_bible))
    if story_bundle is not None:
        bundle_sha, bundle_size = _file_identity(story_bundle, MAX_BUNDLE_BYTES, "Story Bundle")
        member_records["storyBundle"] = {
            "path": "story-bible.storybundle", "sha256": bundle_sha, "byteLength": bundle_size,
        }
        input_members.append(("storyBundle", story_bundle))
    if audiobook is not None:
        member_records["audiobook"] = {
            "path": "audiobook.storyaudio", "sha256": audio_sha, "byteLength": audio_size,
        }
        input_members.append(("audiobook", audiobook))
    manifest = {
        "schemaVersion": SCHEMA,
        "edition": edition,
        "sourceName": book.name,
        "members": member_records,
    }
    if reading_start_offset is not None:
        if (isinstance(reading_start_offset, bool) or not isinstance(reading_start_offset, int)
                or not 0 <= reading_start_offset < edition["canonicalLength"]):
            raise ValueError("reading start lies outside the canonical edition")
        manifest["readingStartOffset"] = reading_start_offset
    if reading_position is not None:
        if (set(reading_position) != {"canonicalOffset", "narrationCanonicalOffset", "manualReadingPosition"}
                or not isinstance(reading_position["manualReadingPosition"], bool)):
            raise ValueError("reading position fields are invalid")
        for key in ("canonicalOffset", "narrationCanonicalOffset"):
            value = reading_position[key]
            if isinstance(value, bool) or not isinstance(value, int) or not 0 <= value <= edition["canonicalLength"]:
                raise ValueError("reading position lies outside the canonical edition")
        manifest["readingPosition"] = dict(reading_position)
    manifest_bytes = (json.dumps(manifest, ensure_ascii=False, sort_keys=True, separators=(",", ":")) + "\n").encode("utf-8")
    if len(manifest_bytes) > MAX_MANIFEST_BYTES:
        raise ValueError("complete-book manifest exceeds 64 KiB")
    estimated = sum(record["byteLength"] for record in member_records.values()) + len(manifest_bytes) + 1024 * 1024
    if estimated > MAX_OUTPUT_BYTES:
        raise ValueError("complete-book output would exceed 66 GiB")

    # Optional observational callback. Bytes and archive format are identical
    # with or without it; a failed UI observer cannot fail package creation.
    total_bytes = sum(record['byteLength'] for record in member_records.values()) + len(manifest_bytes)
    copied_bytes = 0
    def copied(count):
        nonlocal copied_bytes
        copied_bytes += count
        if on_progress is not None:
            try:
                on_progress(copied_bytes, total_bytes)
            except Exception:
                pass
    copied(0)

    temporary, descriptor = _claim_partial_path(output)
    owns_temporary = True
    try:
        os.close(descriptor)
        with zipfile.ZipFile(temporary, "w", compression=zipfile.ZIP_STORED, allowZip64=True) as archive:
            _write_bytes_member(archive, "manifest.json", manifest_bytes)
            copied(len(manifest_bytes))
            for key, path in input_members:
                record = member_records[key]
                with path.open("rb") as source:
                    _member_hash_while_copying(
                        archive, record["path"], source, record["sha256"], record["byteLength"], key,
                        copied=copied,
                    )
        if temporary.stat().st_size > MAX_OUTPUT_BYTES:
            raise ValueError("complete-book output exceeds 66 GiB")
        with temporary.open("rb") as handle:
            os.fsync(handle.fileno())
        if overwrite:
            os.replace(temporary, output)
        else:
            os.link(temporary, output)
    finally:
        if owns_temporary:
            try:
                temporary.unlink(missing_ok=True)
            except OSError:
                pass
    return {"output": str(output), "manifest": manifest}


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--book", required=True, type=Path)
    parser.add_argument("--story-bible", type=Path)
    parser.add_argument("--story-bundle", type=Path)
    parser.add_argument("--audiobook", type=Path)
    parser.add_argument("--canonical-export", type=Path)
    parser.add_argument("--output", required=True, type=Path)
    parser.add_argument("--overwrite", action="store_true", help="replace an existing output only after successful packaging")
    parser.add_argument("--reading-start-offset", type=int, help="verified first-narrative UTF-16 offset; saved reading position wins")
    args = parser.parse_args(argv)
    try:
        result = package_complete_book(
            args.book, args.story_bible, args.story_bundle, args.audiobook, args.output,
            canonical_export=args.canonical_export, overwrite=args.overwrite, reading_start_offset=args.reading_start_offset,
        )
    except (OSError, ValueError, zipfile.BadZipFile, zipfile.LargeZipFile) as exc:
        print(f"package_complete_book: {exc}", file=sys.stderr)
        return 2
    print(json.dumps(result, ensure_ascii=False, sort_keys=True))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
