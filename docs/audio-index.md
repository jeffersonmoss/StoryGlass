# Audiobook index

A `.storyaudio` is a ZIP with a UTF-8 `manifest.json` and exactly the audio files listed in `tracks`. It can be attached on its own or nested inside a [Complete Book](complete-book.md). The manifest maps audio back to the exact edition displayed in the reader. All three index versions work in this preview.

| Schema in `manifest.json` | What the producer knows | What the reader can show |
| --- | --- | --- |
| `storyglass-audiobook-cues-v1` | A generated or aligned range and its duration | The range with approximate word movement inside it |
| `storyglass-audiobook-words-v2` | Individual words located in the recording | Measured words, with gaps when evidence is missing |
| `storyglass-audiobook-bounded-v3` | Word measurements plus the audio frames produced for each synthesis request | Measured words and estimates constrained by the actual request boundaries |

For a new offline producer, start with [the v1 generator](../scripts/narrate.py). A v1 file can represent a sentence, a short phrase or a single word per cue. A five-minute block tagged as a single cue would be a poor reading experience even if structurally valid.

## Shared fields

All versions require `schema`, `editionId`, `canonicalSha256`, `canonicalLength`, `tracks` and `cues`. Copy the three identity fields from the canonical export. Write integer values as decimal JSON integers. Use unique keys and omit unsupported fields. Text offsets are zero-based UTF-16 code units in the **whole edition**. Times are milliseconds from the start of the **individual track**. Intervals include the start and exclude the end.

A track from the [example](../examples/The%20Fourth%20Bell.cb) looks like this.

```json
{
  "trackId": "bells",
  "relativePath": "audio/bells.wav",
  "mediaType": "audio/wav",
  "sha256": "a753c8fdf27e73dc17bd4649e1abd9dbe06fd90c79d3c84c26cb6a834e0b9c44",
  "byteLength": 288044,
  "durationMs": 18000,
  "canonicalStart": 0,
  "canonicalEndExclusive": 203
}
```

- Use unique IDs matching `[A-Za-z0-9][A-Za-z0-9._-]{0,63}` and unique relative paths under `audio/`, at most 240 UTF-16 units long. Use regular files and forward slashes. Follow the [outer ZIP hygiene rules](complete-book.md#archive-layout).
- `mediaType` must match `audio/[a-z0-9][a-z0-9.+-]{0,63}`. Pick a codec and container the target device can decode. A valid MIME string alone cannot establish playability.
- Hash the actual encoded file. Use 64 lowercase hexadecimal characters for SHA-256 values. Keep audio files stored without ZIP recompression.
- Order tracks by text range. Order cues by track, then by time. Keep all text and time spans inside the track. Neither dimension may move backward or overlap. Every track needs a usable cue. A track does not need to start at the book’s first character.
- Maximums are 64 MiB of manifest data, 2,000 tracks, 4 GiB or 14 days per track, and 64 GiB or 30 days overall. The reader accepts up to 250,000 v1 cues or 500,000 v2/v3 cues.

## v1 · timed ranges

The first cue in the example covers the entire first paragraph. Its four and a half seconds include the decay of a bell.

```json
{
  "trackId": "bells",
  "startMs": 0,
  "endMs": 4500,
  "canonicalStart": 0,
  "canonicalEndExclusive": 34,
  "chapterId": "chapter@0",
  "sentenceId": "sentence@0:34",
  "source": "GENERATED_CANONICAL",
  "confidencePermille": 1000
}
```

The chapter identifier is `chapter@<start>`. The enclosing sentence identifier is `sentence@<start>:<endExclusive>`. Use offsets in the canonical text, with the chapter start at or before the cue and the sentence containing the cue. For `GENERATED_CANONICAL`, confidence is 1000. For `OFFLINE_ALIGNED` it must be 950–1000. Even perfect knowledge of a phrase’s endpoints does not tell you the exact instant the speaker said each word.

## v2 · measured words

Replace each cue object with an array of nine integers in this order.

```text
[trackIndex, startMs, endMs, canonicalStart, canonicalEndExclusive,
 chapterStart, sentenceStart, sentenceEndExclusive, scorePermille]
```

The track index is zero-based. Each row represents one acoustic word anchor. `scorePermille` is the mean CTC token emission score scaled to 0–1000. The accepted range is 250–1000. A value of 900 does **not** establish a 90% chance that the word is correct.

An optional `timingGaps` array can mark intervals without reliable alignment. Each row is `[trackIndex, startMs, endMs, canonicalStart, canonicalEndExclusive]`. Time must advance. The text interval may be empty. Abut adjacent cues or track edges in both dimensions. Gaps must be ordered for writing and may not overlap one another or cues. Do not fill a missing scene by spreading a few guessed timestamps over it.

## v3 · generation bounds

Keep the v2 arrays and add `generationTiming`, an object containing all of these fields.

| Field | Meaning |
| --- | --- |
| `schema` | `storyglass-generator-timing-v1` |
| `sourceSha256` | The SHA-256 of the source book bytes, checked against the imported edition |
| `bindingSha256`, `handoffSha256` | SHA-256 identifiers of the producer’s alignment binding and generation handoff. Keep those original records with the producer. The reader checks their shape, but cannot reconstruct them from this ZIP. |
| `sampleRate` | PCM frames per second, 8,000–192,000 |
| `spans` | An array of 1–100,000 rows, one per bounded generation range |

```text
[trackIndex, startFrame, endFrameExclusive, canonicalStart, canonicalEndExclusive]
```

Frame numbers are track-local, on the recorded PCM clock. Account for inserted silence and resampling when writing them. One second at 24 kHz occupies 24,000 frames regardless of the compressed byte count. Each span covers positive text and time, at most 300 seconds. Order spans by track, time and text without overlaps. Keep each final frame within the declared duration, allowing 1 ms for rounding.

The reader compares each measured word with the request that could have spoken it. When the text belongs to a single request but the measured cue spills outside its time by up to 2,000 ms, the index retains the row and the reader suppresses it. Larger contradictions, ambiguous ownership of a conflicting word and tracks left without usable measured words invalidate the index. This tolerance is a rejection rule, **not** a guarantee of two-second accuracy.

During an unmeasured stretch, the reader can estimate the display position inside a known request. It keeps the confirmed position separate so that an estimate alone cannot reveal later facts. Inserted silence can hold the display at a request boundary.

## Reindexing

If you still have the exact source, original generation records, measured word cues and a verified mapping to the same encoded audio, you can add bounds without synthesizing new audio. Validate the result and rebuild both ZIP manifests. The audio payload can be byte-identical while the `.storyaudio` hash changes. Without reliable generation records, keep v2. Do not manufacture PCM times from file size, average reading speed or a new run of the voice.

The source preview includes the [v3 consistency checks](../tools/storyaudio/bounded_manifest.py), [Android decoder](../android/app/src/main/java/com/storyglass/narration/audiobook/AudiobookCueManifestCodec.kt), [validation rules](../android/app/src/main/java/com/storyglass/narration/audiobook/AudiobookCueManifest.kt) and [playback map](../android/app/src/main/java/com/storyglass/narration/audiobook/AudiobookCueMap.kt). The acoustic alignment jobs described in [Book Factory](book-factory.md) run separately.
