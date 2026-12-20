# Checking a StoryGlass build

Use a clean checkout, a disposable Android emulator and the original example in [examples](../examples). These checks do not need real books, a provider key or a phone. Dependency downloads need a network connection the first time.

## Package tools

Run from the repository root with Python 3.10 or later. Choose an output folder that does not yet exist.

```sh
python3 -m unittest discover -s tests -v
python3 -m scripts.demo demo-output
python3 -m zipfile -t 'demo-output/The Fourth Bell.cb'
```

The tests exercise malformed members, edition matching, package assembly, cue validation and the reading ledger. A ZIP integrity check alone cannot establish that a recording narrates the right edition. To exercise the optional local voice path with eSpeak NG and FFmpeg installed, follow [Generate the audio](build-a-book.md#generate-the-audio).

## Android

Use the [build prerequisites](../README.md#build-for-android). The shell commands below run from `android/`.

```sh
export STORYGLASS_CB_SMOKE_DIRECTORY="$PWD/../examples"
./gradlew :app:testDebugUnitTest :app:testReleaseUnitTest \
  :app:assembleDebug :app:assembleDebugAndroidTest :app:assembleRelease
```

Reports are under `app/build/reports/tests/`. Release assembly produces an unsigned APK. Debug and release test counts include many of the same cases.

[PublicExampleTest](../android/app/src/test/java/com/storyglass/narration/importer/PublicExampleTest.kt) imports a bare EPUB, exports its text, attaches the separate bundle and audio, then imports the combined file. Check that the edition, position and bookmark survive. The host import smoke test additionally reads the top-level `.cb` files in the directory above. Give it only distinct editions with both attachments. If the environment variable is unset, that extra test is skipped.

An optional regression test accepts `STORYGLASS_EXPLICIT_GAP_PACKAGES`, a JSON array of objects with `packagePath` (a `.storyaudio` archive) and `canonicalPath` (its UTF-8 `canonical.txt`). It checks declared timing gaps in local recordings. Without that variable, this single fixture-dependent test is skipped. The synthetic cue tests still run.

### Exercise the UI

Start an empty Android 15 emulator with Android Studio. Use its serial from `adb devices`. The test suite creates and changes local data, so use a test installation.

```sh
serial=emulator-5554
adb -s "$serial" install -r -t app/build/outputs/apk/debug/app-debug.apk
adb -s "$serial" install -r -t app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb -s "$serial" shell am instrument -w \
  com.storyglass.reader.test/androidx.test.runner.AndroidJUnitRunner
```

For a manual pass, import [The Fourth Bell](../README.md#try-the-fourth-bell). Check that the word highlight advances as the number of bells increases. Change the font and switch between Scroll and Pages while paused. The word you paused on should stay in view. Close and reopen the reader to check persistence.

### Replace a recording while the app stays open

1. Follow [Build a Complete Book](build-a-book.md) to make the spoken example. Import the plain example EPUB and use its menu to attach `compiled.storybundle` and `spoken.storyaudio` separately.
2. Play a few seconds of speech, pause, add a bookmark and return to the library. Keep the app running.
3. Import the [bell recording package](../examples/The%20Fourth%20Bell.cb). The library should show one copy at the prior progress. Reopen it. Playback should still be paused and the bookmark should still exist.
4. Press Play. Expect bells instead of speech. Reimport the plain EPUB and verify that both attachments remain. Switch back by importing `Spoken.cb`.

### Listen with the screen off

Use a longer indexed recording for this check. The bell example lasts only 18 seconds.

1. Begin listening well inside the book. Note the highlighted passage and turn off the screen. Let the recording advance by more than a screenful.
2. Pause from the media controls. Unlock and return to the reader without pressing Play. The latest passage should be visible and the audio should remain paused. Repeat in the other layout.
3. From a well-timed passage, use Previous, then Next immediately. Expect about five words of overlap. Check the audio time as well as the visible passage. Close to the start, Previous can run out of words. A later Next still moves its normal distance.
4. Move the text by hand while paused and check that the reader leaves it there. A stale playback update should not pull you back to the narration.

With a single active media session, `adb -s "$serial" shell cmd media_session dispatch previous` can exercise a command. Substitute `next`, `play` or `pause` as needed. This tests the Android command path. Bluetooth firmware, call interruptions and routing to actual speakers still need a physical device.

## Apple playback code

On macOS, run `swift test --package-path apple`. Use the [Swift package](../apple) with the iOS SDK to compile its remote-command and scene adapter. Host tests cover the position and word rules. They cannot establish iPhone lock-screen behavior without an iOS reader and playback engine.
