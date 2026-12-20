# Complete Book v1

A `.cb` is a ZIP file whose contents belong to **one edition of one book**. The outer version and the versions of the two inner ZIP formats evolve independently. A v1 Complete Book can contain a v3 audio index. This document describes the interoperable writer profile used by the [Python packer](../scripts/package_complete_book.py) and the [Android importer](../android/app/src/main/java/com/storyglass/narration/importer/CompleteBookImporter.kt).

[Structural JSON Schema](complete-book.schema.json) · [Example package](../examples/The%20Fourth%20Bell.cb) · [Build one](build-a-book.md) · [Audio index](audio-index.md)

## Archive layout

Use extension `.cb` and, where supported, media type `application/vnd.storyglass.complete-book`. There is no enclosing folder. Write `manifest.json` first. This lets the Android picker recognize an extensionless stream. Name and MIME detection do not depend on entry order.

| Role in `members` | ZIP path | Required | Maximum uncompressed size |
| --- | --- | --- | --- |
| Outside `members` | `manifest.json` | Yes | 64 KiB |
| `book` | `book.<suffix>` | Yes | 64 MiB |
| `storyBible` | `story-bible.md` | No | 16 MiB |
| `storyBundle` | `story-bible.storybundle` | No | 64 MiB |
| `audiobook` | `audiobook.storyaudio` | No | 65 GiB |

Use the ZIP **stored** method for the outer file, with ZIP64 as needed. The reader also accepts compatible compressed members within its limits. Total archive and expanded content are each bounded by 66 GiB, with five entries at most. These are defensive limits. Actual books must also fit the device’s available staging and private storage. Allow roughly three times the package size during a large audio import.

Use regular files, relative NFC paths, forward slashes and no duplicate names, including case-insensitive collisions. Do not include directory entries, symbolic links, absolute paths, empty path elements, dot segments, encrypted members, undeclared files or platform metadata. Keep uncompressed-to-compressed ratios at or below 100 to 1. The reader stages files and checks their lengths and SHA-256 hashes before activation. Hashes catch changed bytes. They do not tell you who made a book.

## Manifest

Encode JSON as UTF-8 with unique field names. Use decimal integers for offsets and sizes. Write hashes as 64 lowercase hexadecimal characters. The only required top-level fields are `schemaVersion`, `sourceName`, `edition` and `members`. The optional fields are `readingStartOffset` and `readingPosition`. Omit unused fields. Do not add application-specific keys.

Here is a complete **book-only** manifest for the exact [sample EPUB](../examples/The%20Fourth%20Bell.epub). The downloadable full package also declares the other three members.

```json
{
  "schemaVersion": "storyglass-complete-book-v1",
  "sourceName": "The Fourth Bell.epub",
  "edition": {
    "editionId": "3959a53f7a4a716bdad49b9060ff73662b6bb0c1a8dbc9c7df17033f30983cf0",
    "sourceSha256": "6a1a4add29e15710e3fe71398066620cf3a4239906a4b6d1f5d4d7dc5809bb6e",
    "canonicalSha256": "f6f84901864cb2cc7ebd2c9bc04068755e3a5f9382885cca28f8f2a0d5a65786",
    "extractionProfile": "storyglass-epub-text-nfc-utf16-v1",
    "canonicalLength": 203,
    "paragraphCount": 4
  },
  "members": {
    "book": {
      "path": "book.epub",
      "byteLength": 1996,
      "sha256": "6a1a4add29e15710e3fe71398066620cf3a4239906a4b6d1f5d4d7dc5809bb6e"
    }
  }
}
```

- `sourceName` is the original source basename in NFC, 1–200 UTF-16 units, without control characters or path separators. Lowercase its final suffix to derive the internal name. Use 1–12 ASCII letters or digits. `cb`, `sg` and `storyaudio` are reserved.
- Each role maps to exactly `path`, `byteLength` and `sha256`. Hash and count the literal bytes of that member after outer decompression. For an inner ZIP, hash the whole ZIP file. The book hash must equal `edition.sourceSha256`.
- `canonicalLength` and `paragraphCount` are positive signed 32-bit integers. `extractionProfile` is 1–200 UTF-16 units without controls. The app’s book parsers cap canonical text at 8,000,000 UTF-16 units.
- The schema checks JSON shape. It cannot check file membership, UTF-16 lengths, source suffix agreement, offset bounds relative to the book, the inner archives or the edition hash. A successful schema check alone does not imply importability.

## Edition identity

The canonical text is the reader’s extracted Unicode text for this edition. The EPUB profile normalizes paragraphs to NFC and joins them with two LF characters. Use **Export** in the library rather than trying to match HTML extraction independently. Do not trim or reflow `canonical.txt` after export.

```python
from hashlib import sha256

def edition_id(source_bytes, canonical_text, profile, paragraph_count):
    fields = [
        sha256(source_bytes).hexdigest(),
        sha256(canonical_text.encode("utf-8")).hexdigest(),
        profile,
        str(len(canonical_text.encode("utf-16-le")) // 2),
        str(paragraph_count),
    ]
    return sha256("\n".join(fields).encode("utf-8")).hexdigest()
```

The five fields have exactly four LF separators and no trailing newline. The two hashes bind the exact source and the exact extracted text. A source revision or different extraction profile creates a new edition, even with the same displayed title.

The canonical export ZIP contains `edition.json`, `canonical.txt` and `title.txt`. A current Android export also contains `chapters.json` with `schema` set to `storyglass-chapter-index-v1`, `editionId`, `canonicalSha256` and `chapters`, an array of `{canonicalStart, label}` records. Older three-member exports work. Do not put this ZIP in the `.cb`. Android reconstructs canonical text from the book and compares all six identity fields.

### Coordinates and first open

Offsets count UTF-16 code units from zero. A range includes its start and excludes its end. `A🌊B` occupies four units. The wave occupies `[1, 3)`. Keep endpoints on character boundaries. A printed page, a 344-word estimated page and a screenful of text can all change independently of this coordinate system.

- `readingStartOffset` is an optional first-story offset in `[0, canonicalLength)`. Without it a new import uses the parser’s opening if available, otherwise zero.
- `readingPosition` is an optional object with exactly two integers `canonicalOffset` and `narrationCanonicalOffset`, each from zero through `canonicalLength` inclusive, and a Boolean `manualReadingPosition`. It overrides the opening on a fresh install, even when the saved offset is zero. A distributable package normally omits personal positions.
- On reimport of the same edition, local progress wins. The library can activate supplied attachments and backfill missing metadata. An absent role does not remove an existing attachment. A changed edition cannot inherit the old offsets by title alone.

## Story Bible and Story Bundle

The optional Markdown file is human-readable and can contain the ending. The optional Story Bundle is the edition-bound context that Ask can filter. A standalone Markdown file does not substitute for a compiled bundle.

A `.storybundle` is a ZIP with up to 128 entries, at most 4 MiB each and at most 16 MiB expanded in aggregate. The local writer emits the following five files.

| Path | Contents |
| --- | --- |
| `manifest.json` | `schemaVersion` = `story-bundle-v1`, exact `edition`, `signerKeyId`, a `members` **array** and the three path fields `boundariesMember`, `factsMember`, `provenanceMember`. Payload descriptors use `path`, `sha256` and `size` in bytes. |
| `manifest.sig` | For a self-prepared bundle, the exact ASCII marker `storyglass-debug-local-integrity-v1` followed by one LF. Set `signerKeyId` to that marker without LF. |
| `boundaries.json` | Array of `{canonicalOffset, revealSequence}` pairs. Start at offset zero. Offsets increase strictly, reveal sequence numbers never decrease, and both are nonnegative. |
| `facts.json` | Array of `{revealSequence, text}` facts. Each statement is nonempty after whitespace normalization, at most 8,000 UTF-16 units. |
| `provenance.json` | `schemaVersion` = `story-bundle-provenance-v1`, exact `edition`, `sourceBibleSha256`, `exportProfile` = `storyglass-story-bible-export-v1` and `bundleSchemaVersion` = `story-bundle-v1`. |

The two arrays each contain 1–100,000 items. The three path fields point to the payloads also listed in `members`. When Markdown accompanies the bundle, its hash must equal `sourceBibleSha256`. The local marker explicitly declares integrity-only material. It supplies no publisher authentication. The preview has no trusted publisher keys and rejects an unknown signature.

At position `p` the reader finds the last boundary at or before `p`. Facts with a later sequence cannot be used. The compiler puts a boundary at the **end** of the last required evidence paragraph. In the example, after the second paragraph you can know what two bells mean but the final revelation remains ineligible. See [the reading brief](story-bible-brief.md) and [the compiler](../scripts/reading_ledger.py).

## Compatibility and validation

- A raw EPUB uses the same text extractor as the book member. Separate attachments still work through the library menu. An arbitrary folder of neighboring files is not automatically scanned.
- A complete package needs the original book. Unindexed recordings and uncompiled Markdown cannot supply cue maps or fact boundaries. See [audio versions and migration](audio-index.md).
- Repacking unchanged audio with a new index changes the hash of `audiobook.storyaudio`. Rebuild the outer manifest. Editing just the cue timestamp in an existing ZIP leaves the outer metadata stale.
- Validate **before** exposing a library row. Android checks ZIP structure, expanded sizes, digests, edition identity and nested contents. [The publication transaction](../android/app/src/main/java/com/storyglass/narration/persistence/StoryGlassDao.kt) connects the book, bundle provenance and audio. The [round-trip test](../android/app/src/test/java/com/storyglass/narration/importer/PublicExampleTest.kt) checks attachment identity, bookmarks and both positions.
