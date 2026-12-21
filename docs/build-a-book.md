# Build a Complete Book

For an automatic run from EPUB or MOBI, use the [Book Factory queue](book-factory.md#run-book-factory). This guide walks through each step by hand. It uses the same edition identity, bundle and package contracts as [Book Factory](book-factory.md). You can do it by hand without an AI account.

## Run a round trip first

Use Python 3.10+ from the repository root. These commands use a POSIX shell. The packer publishes by creating a hard link in the destination directory, so use a normal local filesystem that supports hard links.

```sh
python3 -m scripts.demo demo-output
cd demo-output
python3 -m zipfile -l 'The Fourth Bell.cb'
python3 -m zipfile -l 'The Fourth Bell.storyaudio'
cd ..
```

This generates the source EPUB, canonical export, editable ledger, Markdown, Story Bundle, indexed sound track and complete package. The four paragraphs in the example are deliberately simple enough for the fixture generator to predict Android’s text exactly. For any other book, get the export from the Android app or let Book Factory run its parser on your computer.

## Start with your own text

1. Choose **Import book** and select the original EPUB. On the library row open **⋮ → Export**. Save the ZIP as `canonical.zip` and copy it back to your working folder.
2. Keep the **identical source file** you imported. Even rezipping unchanged XHTML can change the edition ID. The export contains plain text and metadata. Keep it outside version control.
3. Run the commands below from the repository root. For the example, keep `D=demo-output`. For a new book, set `D` to a private directory containing its export and source. Substitute the actual filenames.

```sh
D=demo-output
python3 -m scripts.reading_ledger records \
  --canonical-export "$D/canonical.zip" --output "$D/records.json"
```

`records.json` gives each paragraph a one-based `seq` and a half-open UTF-16 range. The app and scripts compute the offsets. A human or model cites paragraph numbers.

## Make a Story Bible

The Markdown is for people. The ledger is for programs. Keep each entry small enough to remain true without its later consequences. Do not describe a person’s eventual identity in a fact revealed when that person first appears.

Here is one entry for the example. The checked-in [generator](../scripts/demo.py) produces the complete ledger in `demo-output/ledger.json`.

```json
{
  "editionId": "3959a53f7a4a716bdad49b9060ff73662b6bb0c1a8dbc9c7df17033f30983cf0",
  "entries": [
    {
      "reveal_seq": 2,
      "evidence_seqs": [2],
      "statement": "Two bells announce an arriving ship."
    }
  ]
}
```

For an agent-assisted pass, use the [reading brief](story-bible-brief.md). Review the result. The compiler rejects missing references, wrong editions and out-of-order reveals. It cannot tell if a cited paragraph actually supports a claim. If a fact depends on paragraphs 3 and 8, the text is eligible only after paragraph 8, even if `reveal_seq` is 3. Add `reader_safe_at_seq` to delay it further.

```sh
python3 -m scripts.reading_ledger compile \
  --canonical-export "$D/canonical.zip" --ledger "$D/ledger.json" \
  --story-bible "$D/The Fourth Bell Plot Bible.md" \
  --output "$D/compiled.storybundle"
```

Compile again after editing the Markdown. The bundle records the exact Markdown hash. To skip the Bible, omit both `--story-bible` and `--story-bundle` when packaging.

## Generate the audio

If you want speech in place of the bell tones, make `espeak-ng` and `ffmpeg` with the `libopus` encoder available on your PATH. This route runs offline. It makes a plain synthetic reading so you can exercise the entire pipeline without buying inference or downloading a neural model.

```sh
python3 -m scripts.narrate \
  --canonical-export "$D/canonical.zip" \
  --voice en-us --speed 155 --output "$D/spoken.storyaudio"
```

The script splits paragraphs at common sentence endings, bounds long phrases, skips punctuation-only spans and measures the PCM frames returned for each utterance. Each track closes after roughly five minutes at a phrase boundary. Each phrase gets a v1 cue. The phrase timing is measured, while word movement inside a phrase is approximate. The script reads the canonical text, including front matter. A first-reading offset in the outer package changes where a new reader opens.

The local tool deliberately differs from the hosted neural narration and acoustic alignment used in the full [production workflow](book-factory.md). Either can supply the audio member. A raw MP3 or Opus file by itself has no text map. It cannot be renamed to `.storyaudio`.

## Assemble and use it

```sh
python3 -m scripts.package_complete_book \
  --book "$D/The Fourth Bell.epub" \
  --canonical-export "$D/canonical.zip" \
  --story-bible "$D/The Fourth Bell Plot Bible.md" \
  --story-bundle "$D/compiled.storybundle" \
  --audiobook "$D/spoken.storyaudio" \
  --output "$D/Spoken.cb"
```

For an all-standard-library test, use `"$D/The Fourth Bell.storyaudio"` instead. With the example inputs this reproduces the checked-in `.cb` byte for byte. Add `--reading-start-offset N` only after verifying the first story paragraph in the export. With no audio, omit `--audiobook`. The header needs an edition from at least one of `--canonical-export` and `--story-bundle`.

Copy the finished `.cb` to Android and choose **Import book**. A matching edition picks up the new attachments without resetting your saved place. Alternatively, attach the bundle and indexed audio separately using **Attach Bible** and **Attach audiobook** in the book’s menu. Markdown alone does not activate Ask facts.

## If something fails

| Message or symptom | Next check |
| --- | --- |
| Existing output | Use a fresh name. Only the final packer supports explicit `--overwrite`. |
| Book source mismatch | Export again from the edition created from these exact bytes. A renamed file can still match. A revised EPUB may not. |
| Story Bible hash mismatch | Recompile the reviewed ledger against the current Markdown. |
| Audio edition mismatch | Regenerate the audio or rebind it with verified timing evidence for the right text. Editing an ID is unsafe. |
| Android rejects a file that the packer wrote | Check the nested [cue contract](audio-index.md), storage and supported book format. Android independently parses the book, cue map and bundle. It has the final say. |
| No voice available | Install an offline Android voice through system settings or attach a valid recording. |
