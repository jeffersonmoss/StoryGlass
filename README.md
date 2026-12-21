# StoryGlass

An Android reader for switching between a book and its narration without losing your place. Bring a DRM-free EPUB, use an installed Android voice, or attach an indexed audiobook. Ask a question about what you’ve read so far.

I built StoryGlass because I often switch between reading and listening in the middle of a chapter. When I miss a line, I want to glance down at the words I **just heard**. When I come back to a novel after a week away, I want to remember who somebody is without learning what happens to them next.

[Try the example](#try-the-fourth-bell) · [Build for Android](#build-for-android) · [How I make audiobooks](docs/book-factory.md) · [Complete Book specification](docs/complete-book.md) · [Code map](docs/architecture.md)

| Library | Listening | Reader actions |
|:---:|:---:|:---:|
| [![One imported book at 30%](docs/images/library.png)](docs/images/library.png) | [![The current word highlighted during playback](docs/images/reading.png)](docs/images/reading.png) | [![Reading size, audio source, speed, appearance and page layout](docs/images/controls.png)](docs/images/controls.png) |

The screenshots show the included story on an Android 15 emulator. The example recording works even when the emulator has no installed voice.

## One place in the story

StoryGlass normalizes the text of an edition once. A bookmark points into that text. A cue connects an interval of recorded audio to a range in it. A story fact becomes eligible for Ask at a specific point in the same text. Changing the font or switching to horizontal pages leaves all three coordinates intact.

| In the reader | What to try |
| --- | --- |
| Listen and follow | Pick **Android voice** or **Audiobook** in reader actions. Scroll mode keeps recently spoken lines visible. Pages mode advances one screen at a time. |
| Listen with the screen off | Pause from the lock screen and return to the passage you heard. Previous targets 25 words back and Next targets 20 words ahead. Near a book boundary or a gap in timing the actual distance can vary. |
| Go back | Drag away from live narration to reread. Return to playback to follow again, or use reading history to revisit a session. |
| Start here | Hold a word to see an offline definition. Use the separate strip to play from that word, search or copy a selection. Drag the handles to adjust the excerpt. |
| Ask StoryGlass | Double-tap the text. A matching Story Bundle lets the app select facts up to the current point. Ask is optional and uses your own provider key. [Check what gets sent](docs/privacy.md) before enabling it. |

## Try The Fourth Bell

[**Download the example .cb**](examples/The%20Fourth%20Bell.cb) or [the plain EPUB](examples/The%20Fourth%20Bell.epub). On GitHub, open the file and choose **Download raw file**. The example is an original four-paragraph story. Its attached track plays one, two, three and four bells in sequence, so you can check synchronization by ear. For spoken narration, choose an Android voice or [generate a local voice track](docs/build-a-book.md#generate-the-audio).

For a plain EPUB, StoryGlass tries the phone’s default voice if it works offline, then other installed offline voices. To choose your own, open reader actions and tap the voice name. A temporary fallback leaves your saved choice intact. If none are available, install a voice in Android’s text-to-speech settings.

1. Build the app below. Save the `.cb` file to the Android device and choose **Import book** in StoryGlass.
2. Double-tap **The Fourth Bell** to open it. A single tap selects it. Hold the library entry to write book or author notes.
3. Choose **Audiobook** in reader actions and press Play. Each paragraph has a 4.5-second sound cue.
4. Import the plain EPUB as well. The same edition stays in the library with its existing attachments and position.

The example, import, local playback and tests work without a cloud account. The included English dictionary uses [Princeton WordNet](android/THIRD_PARTY_NOTICES.md#princeton-wordnet-30) and works offline.

## Build for Android

Use JDK 17, Android SDK Platform 36 and Build Tools 35.0.0. Set `ANDROID_HOME` to your SDK directory, or open [android](android) in Android Studio and let it configure the SDK. The repository includes the Gradle 8.9 wrapper. The first build downloads dependencies.

```sh
git clone https://github.com/jeffersonmoss/StoryGlass.git
cd StoryGlass/android
./gradlew :app:assembleDebug
```

The APK is at `app/build/outputs/apk/debug/app-debug.apk`. Use Android Studio’s Run action or `adb -s YOUR_TEST_DEVICE install -r app/build/outputs/apk/debug/app-debug.apk`. On Windows use `gradlew.bat`. This preview targets Android 15 and supports Android 8.0 and newer at the manifest level.

The preview uses `com.storyglass.reader`, separate from my development install. It starts with an empty library. No sign-in, shared keys, background computer or Book Factory server is required for reading.

## Build a book

A **Complete Book** (`.cb`) is one ordinary ZIP that can carry a source book, a Story Bible in Markdown, a machine-readable Story Bundle and a time-indexed recording. The envelope also supports partial combinations. Plain EPUBs still open directly. The library’s three-dot menu accepts separate `.storybundle` and `.storyaudio` files for a matching edition.

From the repository root, use Python 3.10 or newer to reproduce the sample without installing Python packages.

```sh
python3 -m scripts.demo demo-output
python3 -m unittest discover -s tests -v
```

Use a fresh output directory. [Build a book](docs/build-a-book.md) takes you from the reader’s canonical export through local speech, a reviewed reading ledger and packaging. To run the [Book Factory dashboard](docs/book-factory.md#run-book-factory), start `python3 -m tools.book_factory --serve` and open the private address it prints. You can also queue a batch from the command line. Local speech is the default. Hosted narration and Story Bible generation are optional and may incur charges.

## Engineering notes

- [Code map and design decisions](docs/architecture.md) covers import transactions, text coordinates, playback and spoiler boundaries.
- [Complete Book v1](docs/complete-book.md) describes the envelope, edition identity, Story Bundle and upgrade behavior. [Audiobook cues](docs/audio-index.md) covers timing versions 1 through 3.
- [Verification](docs/testing.md) explains how to reproduce the checks and what they do not establish.
- [Data and permissions](docs/privacy.md) covers local copies, credentials, browser handoff, lock-screen excerpts and provider requests.

The [Apple playback package](apple) contains the Swift position logic and iOS media commands. The Android app is the only complete reader in this repository.

This is a source preview. There is no hosted content library, signed consumer release or Play Store listing here. Use books and audio you have permission to process. StoryGlass does not acquire books or remove DRM. No project-wide license has been selected. [Third-party notices](android/THIRD_PARTY_NOTICES.md) apply to the included components.
