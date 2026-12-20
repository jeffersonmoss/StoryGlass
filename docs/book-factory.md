# How I build an audiobook

I start with a DRM-free book I supply. I want to listen to it, pick up the same line on screen, switch to a synthesized voice and ask about a character without turning a page ahead. That takes more than an audio file. I need a reliable connection between the exact book, the recording and what the reader has learned.

This is how my desktop Book Factory works. The [public walkthrough](build-a-book.md) reproduces the file handoffs with a local voice, an original sample and a small ledger. It needs neither a paid model nor my desktop service. This repository includes the Android reader and portable tools. The personal queue, hosted inference workers, acoustic models and device delivery service are separate.

## One book through the factory

| Stage | What runs | What the next stage receives |
| --- | --- | --- |
| Intake | Identify the source, convert MOBI if needed and check for completed work | Exact EPUB bytes plus source hashes |
| Text extraction | Use the reader’s extraction profile, preserve text order and locate the first story paragraph | Canonical text, paragraph and chapter offsets, edition ID |
| Narration | Generate speech in requests small enough to retry, measure the returned audio and encode the track | Audio, request text references, PCM frame ranges and a completion record |
| Story Bible | A reading agent works through source records in order | Markdown plus structured facts with evidence references |
| Alignment | Match recorded speech to the canonical edition and validate timing bounds | A `.storyaudio` with track hashes and cues |
| Compilation | Translate evidence into reveal boundaries | An edition-bound `.storybundle` |
| Assembly | Verify every supplied member and write the outer manifest | One portable `.cb` |

### Intake and identity

The desktop app accepts a dropped EPUB or MOBI. It waits for a stable file before hashing. If the MOBI already has a usable EPUB sibling, I reuse it. Otherwise Calibre converts the source and leaves the validated EPUB next to the original. The conversion record retains both hashes. The original is preserved. Protected content is outside the workflow.

The reader and the factory must agree on a sequence of characters. I get the reader’s normalized text and its edition metadata once and keep that export with the job. The opening offset points to the first page of story. It can skip front matter on first open without deleting it, moving the coordinates or overwriting a returning reader’s place.

### Speech generation

My hosted route uses Kokoro (`hexgrad/kokoro-82m`, Lily `bf_lily`) through OpenRouter at normal speed, requesting zero data retention and denying data collection. Hosted generation sends the text to a provider and incurs charges. Those settings are requests to the service. Check the terms and availability of a route before using it.

I normalize incidental HTML whitespace inside a paragraph. A hard-wrapped source line may fall in the middle of a sentence. Treating every newline as a pause makes the voice stop every few words. Real blocks, explicit breaks and preformatted passages need their own handling. If a normalization change affects spoken text, earlier synthesis checkpoints are no longer interchangeable.

For each completed request I keep its input identity, sample rate and frame count. Summing frame counts gives a clock independent of compressed Opus file size. I encode the final track in mono and keep a hash of the encoded audio. If the job stops late in the book, a verified checkpoint can save hours of synthesis. If it is unclear whether a provider accepted a request, reconciling that request matters because resending can charge twice.

### Reading agents and spoiler boundaries

Narration and analysis can run concurrently. A reading agent gets ordered records, with the book treated as reference material. It maintains a chronology of revelations, entities and aliases, passage evidence, summaries and a full-spoiler Plot Bible. I need a second record when the narrator turns out to be wrong. Rewriting the original statement in light of a later discovery would spoil the earlier scene.

The agent supplies evidence IDs. Ordinary code verifies them and maps them onto the canonical edition. A claim that depends on two scenes cannot be revealed before the later one. If a source passage is ambiguous, a conservative alignment can delay disclosure until a later known boundary or the end. The public [reading brief](story-bible-brief.md) and [ledger compiler](../scripts/reading_ledger.py) use canonical paragraphs directly so the mapping is explicit.

For example, a reader may see a stranger at a gate in paragraph 17 and learn her name in paragraph 82. “A stranger is waiting at the gate” can appear after paragraph 17. A fact naming her at that gate needs both pieces of evidence and has to wait until at least paragraph 82.

### Getting from a timestamp to a word

The cheap approach is to say that 40% of the time means 40% of the text. Changes of pace, dialogue, headings and inserted silence make the error accumulate. The factory samples the recording with Whisper to locate distinctive passages, then uses acoustic forced alignment to measure words in those regions. The v2 index stores sparse measured anchors and known gaps.

There is better evidence available for books I synthesize myself. I know exactly how much audio came back for each request. The v3 index binds those frame intervals to verified ranges of the source text. Between measured words the reader can estimate locally within a request. A slow passage early in a chapter no longer has to distort the rest of the chapter. The reader still distinguishes an estimated highlight from a confirmed reading boundary.

One development experiment held out whole alignment windows from a single recording. On the same 1,849 reference words, median position error fell from 22 words with sparse interpolation to 3 words with request bounds. The 95th percentile fell from 130 words to 9 words. The references came from speech recognition, without independent human annotation. This is a historical one-book comparison. It does not measure performance across a library, and the recording is not distributed here.

A verified generation handoff can make improving an index much cheaper than replacing the audio. Older recordings without that evidence stay on their existing timing path. See [audio versions, gaps and conflict handling](audio-index.md).

## What the scheduler does

The queue runs independently of a chat. File-change events wake idle intake on macOS. A new or changed source gets a five-second stability check. Unchanged completed inputs skip repeated hashing. An explicit submission still validates the source and archive.

I normally admit four books at a time. A one-time force start can exceed that target. As jobs finish, the queue falls back to the configured number. Separate limits allow four narration jobs and two Bible workers, with one heavy alignment job at a time. That keeps long-running analysis from blocking speech generation while avoiding simultaneous memory-heavy alignments.

Every stage has an input identity and a result that can be checked independently. A successful process exit without the expected artifact is a failure. A restarted worker checks existing work against hashes and settings. A changed edition gets a new job. The queue distinguishes retryable failures, missing evidence and uncertain external deliveries. A blocked handoff should never look like a finished book.

## The finished package

I publish the checked archive once in an author folder and leave a symbolic link by the source. The link is a convenience on the desktop. The Android reader needs the actual archive bytes. My complete jobs require all four content roles. The [v1 format](complete-book.md) itself also supports a book without some or all of the optional attachments.

A useful acceptance test is to import a plain EPUB, set a bookmark and a reading position, then import the finished package. The app should add the recording and Bible to that edition without resetting either mark. The [public import test](../android/app/src/test/java/com/storyglass/narration/importer/PublicExampleTest.kt) exercises reimport and preservation against the included story.
