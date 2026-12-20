# Inside StoryGlass

A screenful of text, an audio timestamp and a plot revelation each answer a different version of “Where am I?” StoryGlass uses the normalized text of one edition as their common reference. The phone does enough work to resolve that reference during playback. Speech generation, acoustic alignment and long-form analysis can run ahead of time.

## Read the code in this order

All paths below start at [the Android source root](../android/app/src/main/java/com/storyglass/narration). The Kotlin namespace is `com.storyglass.narration`. The installable preview has the separate application ID `com.storyglass.reader`.

| Start here | What to follow |
| --- | --- |
| [MainActivity](../android/app/src/main/java/com/storyglass/narration/MainActivity.kt) | Compose navigation, current book, document pickers and the handoff from Reader to Ask |
| [SafDocumentCoordinator](../android/app/src/main/java/com/storyglass/narration/importer/SafDocumentCoordinator.kt) | Separate book, export, Story Bundle and audio actions |
| [CompleteBookImporter](../android/app/src/main/java/com/storyglass/narration/importer/CompleteBookImporter.kt) | One package, staged and checked before the library changes |
| [StoryGlassDao](../android/app/src/main/java/com/storyglass/narration/persistence/StoryGlassDao.kt) | Room transactions for an edition, sessions, progress, conversations and attachments |
| [NarrationService](../android/app/src/main/java/com/storyglass/narration/playback/NarrationService.kt) | Media3 session, playback, headset commands, interruptions and checkpoints |
| [ReaderFollowController](../android/app/src/main/java/com/storyglass/narration/reader/ReaderFollowController.kt) | When to follow, suspend, resume or recenter |
| [ChatRepository](../android/app/src/main/java/com/storyglass/narration/chat/ChatRepository.kt) | Resolve the book, position, history and allowable evidence before a request |

## Import is a transaction

The system picker returns a content URI. The app stages a private copy and uses [format detection](../android/app/src/main/java/com/storyglass/narration/importer/EbookParserRouter.kt), then extracts normalized paragraphs. The text, extraction profile and exact source bytes determine the [edition ID](complete-book.md#edition-identity). The layout engine is free to wrap the text differently at any font size.

| Input | Behavior |
| --- | --- |
| DRM-free EPUB | Primary path. Spine order, chapters and available page information feed the reader. |
| MOBI 6 or KF8 | Native decoder. Hybrid books can fall back to their MOBI 6 section. A filename such as `.azw3` alone cannot establish support. |
| FB2, HTML, Markdown, TXT, RTF, DOCX, ODT | Text extraction, with format-dependent preservation of structure. StoryGlass does not reproduce a publishing layout. |
| `.cb` | Parses the enclosed book and verifies each declared attachment against the edition. |
| Separate `.storybundle` or `.storyaudio` | Attach to the existing matching book through its menu. Sibling files are not discovered automatically. |
| PDF, scanned pages, LIT, DRM-protected files | Outside this preview. There is no OCR or decryption workflow. |

The package path checks archive structure and lengths, streams members through digest checks and validates the nested manifests. The app prepares private files before the Room transaction makes them visible. If publication fails, cleanup targets files prepared by that import. Reimporting the same edition preserves local reading and narration positions and bookmarks. A new extraction profile or different source bytes can create a different edition. Matching on title would silently put some readers in the wrong chapter.

The media service can outlive the reader screen. On opening a book the app compares its edition’s stored audio manifest hash with the player’s hash. A different recording or cue index reloads the player at the saved position. An identical reimport can keep the running session. This check reads one database value without scanning the audio file.

## Reading and listening can disagree

Suppose you pause halfway through a paragraph, then flip back two screens to check a name. The app needs to remember where you looked and where you listened. It also needs to distinguish an estimated highlight from the furthest word it can confirm.

- [PlaybackViewModel](../android/app/src/main/java/com/storyglass/narration/playback/PlaybackViewModel.kt) follows the service via Media3. Background playback is owned by the service, so a disappearing Compose screen does not end narration.
- [Android narration](../android/app/src/main/java/com/storyglass/narration/playback/imported/ImportedNarrationEngine.kt) synthesizes chunks from the canonical text. [Recorded narration](../android/app/src/main/java/com/storyglass/narration/playback/imported/AttachedAudiobookEngine.kt) maps track and timestamp through the [cue map](../android/app/src/main/java/com/storyglass/narration/audiobook/AudiobookCueMap.kt). Both feed a canonical position and a word range to the reader.
- [Progress checkpoints](../android/app/src/main/java/com/storyglass/narration/playback/progress/ProgressCheckpoint.kt) coalesce repeated updates. Explicit navigation may move backward. A monotonic “furthest ever” rule would break rewind. Separate session history preserves previous reading trails.
- [Returning to the book](../android/app/src/main/java/com/storyglass/narration/reader/ReaderBackgroundResume.kt) accounts for two clocks. Android can stop drawing before the screen renders a background frame. The reader records the visible checkpoint on pause. On return, it ignores an unchanged first frame and waits for the newer listening position. The paused reader can recenter without starting playback. A deliberate reading gesture cancels a pending return.
- [Headset navigation](../android/app/src/main/java/com/storyglass/narration/playback/HeadsetSkipPolicy.kt) looks for word boundaries in at most 4,096 UTF-16 units on either side of the playhead. Previous moves back 25 words and Next moves forward 20. An immediate round trip in a well-timed passage repeats five words. The map rejects wrong-direction and implausibly distant cues. For unusable timing the initial fallback is 10 seconds back or 8 seconds forward at the recording’s natural rate. The on-screen arrow still goes to the previous sentence.
- [Scroll](../android/app/src/main/java/com/storyglass/narration/reader/CanonicalTextViewport.kt) and [Pages](../android/app/src/main/java/com/storyglass/narration/reader/ReaderPages.kt) share [selection and highlight painting](../android/app/src/main/java/com/storyglass/narration/reader/ReaderMarks.kt). A moving highlight uses the measured text layout. Rebuilding styled text per word can shift kerning, move a line break and invalidate selection coordinates.
- [Audio focus](../android/app/src/main/java/com/storyglass/narration/playback/NarrationAudioFocus.kt) treats narration as speech. It requests a pause on ducking and observes call modes. A user pause cancels an automatic resume. Hardware-specific routing and actual phone calls still need physical testing.

### Why check the return trip?

In slow speech a 25-word target can exceed the allowed seek distance. Previous can then fall back to 10 seconds, while Next still finds a valid word 15 seconds away. Both commands go in the correct direction, but together they skip five seconds of the story.

The [cue map](../android/app/src/main/java/com/storyglass/narration/audiobook/AudiobookCueMap.kt) previews Next from the proposed rewind point before moving the player. If the return would leave less than one typical word (400 ms) of overlap, it aims for two seconds and checks again. A final distance bound covers an abrupt change of pace. The player receives one seek and keeps no button history. Next always works independently. Near the beginning of the recording, there may be too little audio to rewind far enough. A visible location can also stay fixed during a timing gap while the recording moves.

## Ask has a reading boundary

A Story Bible is human-readable. The [Story Bundle](complete-book.md#story-bible-and-story-bundle) turns evidence into a sequence the app can use. With spoilers off, the app filters facts by reveal sequence **before** it ranks them against the question. Moving backward can invalidate a conversation containing later disclosures. [The DAO](../android/app/src/main/java/com/storyglass/narration/persistence/StoryGlassDao.kt) checks that boundary before reusing history.

If a validated bundle is unavailable but canonical text verifies, in-app Ask can use the book prefix through the confirmed location. This has different [cost and data implications](privacy.md#what-ask-can-send). The model has no role in decoding a ZIP, validating an attachment, advancing playback or determining what text the reader has reached.

## What is portable

The [package format](complete-book.md), [audio index](audio-index.md), example files and producer tools are independent of Android. Another reader could consume those files if it reproduced the canonical extraction profile and UTF-16 offsets exactly. The Compose UI, Room storage, Android media session, speech engines, permissions and Keystore integration are platform-specific. The [Swift package](../apple) implements the word and return policies and binds them to iOS remote commands and scene changes. It has no iOS reader UI, playback engine or storage layer yet.
