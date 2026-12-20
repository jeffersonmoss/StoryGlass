# Playback for Apple platforms

This Swift package is the playback policy and iOS media-control adapter for a future StoryGlass reader. There is no installable iOS app here. The package contains no player, book importer, account or background-audio entitlement.

- Build `ReadingText` once from the exact edition’s canonical text. Offsets are UTF-16 code units. Previous asks for 25 words back. Next asks for 20 words forward. Both operations clamp at book boundaries.
- Hold one `ReaderMediaControls` for the current edition and its reader scene while listening, even in the background. Release it when closing the book. It registers Previous, Next and the two skip commands, leaving system volume and play/pause alone.
- Supply the live engine offset to `origin`. When a word cannot be located, return `nil`. For recordings, pass the requested offset to `ReadingText.audioTarget` with the live time, duration and two pure cue lookups on one clock across all tracks. Return `nil` for missing timing. Back can check the predicted Next before you make one seek to the returned time. Preserve play state. For speech synthesis, restart at the supplied text offset when playing or save it for the next Play when paused.
- Feed `observe` with each saved checkpoint, including the final pause. Use the reading offset for display and the confirmed position for spoiler boundaries. Pass the latest durable position when the scene reconnects. The `show` callback moves the viewport without starting playback. Call `userDidNavigate()` when the reader deliberately moves. The host still owns persistence, audio session setup and Now Playing metadata.

Run `swift test` in this folder on macOS. Build `StoryGlassPlayback` for a generic iOS device with Xcode to compile the MediaPlayer and UIKit adapter. The host tests cover the shared logic. Actual command delivery and lock-screen behavior still require an iOS app and device.
