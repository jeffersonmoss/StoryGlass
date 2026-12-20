# What stays on the phone and what leaves it

Reading an imported book, playing its attached audio and following the text work without a StoryGlass account or server. Start with [the sample](../README.md#try-the-fourth-bell) and leave the key fields blank to try that path.

## Local storage

- Android’s document picker gives StoryGlass access to files you select. Import creates private copies, including the source, extracted text and installed attachments. Deleting the original in Downloads does not remove those copies. You may need significant free space during import.
- The app’s local database holds library information, reading positions, session history, bookmarks, notes, chat turns and usage records. These records are not individually encrypted by StoryGlass. App backup is disabled in the [manifest](../android/app/src/main/AndroidManifest.xml). Removing the app or clearing its data can lose local progress. Keep your original files separately.
- **Export** creates another copy of the normalized book text and its edition metadata at your chosen destination. A cloud-backed document provider may sync it. The export is not a backup of sessions or bookmarks.
- The preview does not ship the personal dictionary, library, API credentials or a book catalog. The only book in this repository is an original example. Import files from sources you trust. A locally prepared bundle can pass all integrity checks without being signed by a known publisher.

## Optional network operations

| Action | Recipient and data |
| --- | --- |
| Save a key and view Settings | The app can request balance or quota information from OpenRouter or DeepSeek. Gemini model discovery sends a request to Google when selected. These do not require book text. |
| Submit a question | The selected provider receives instructions, your question, recent exchanges and reading context. OpenRouter may route to an inference provider. Direct Gemini and direct DeepSeek use their respective services. |
| Dictate | Android’s configured speech recognition service receives microphone audio. It may use a network service. StoryGlass submits the resulting text when you send it. |
| Choose **Web** or **Wikipedia** on a selection | The app opens a browser with the selected words in a search URL. Browser history and the destination site can retain the query. |
| Choose an Android narrator | A system TTS engine processes the text. StoryGlass filters for embedded voices. Check the engine’s own data settings. An attached recording needs no speech engine. |

Provider access, billing, model names and limits can change. Use a key with a spending limit if available. Credentials are encrypted with a provider-specific Android Keystore key and only a masked identifier is displayed after saving. **Delete** removes the local credential. Revoke it with the provider if it was exposed. A debug APK is inspectable with an authorized debugger. Do not use it to store valuable credentials on a shared device.

## What Ask can send

With **Spoilers** off, a matching Story Bundle limits facts to revelations eligible at the current position. The request builder ranks eligible facts by overlap with the question. It sends at most 40 facts totaling at most 48,000 UTF-16 units, plus available reader context such as a chapter, location and recent excerpt of up to 600 units. The recent transcript is bounded to six exchanges and 12,000 units. With **Spoilers** on, later facts are eligible.

**Without a working Story Bundle**, a book-only question can send the whole extracted text from the beginning up to the current reading point. That may be most of a novel. Long requests can cost more or exceed a provider limit. Markdown alone does not activate the fact filter. If an installed bundle cannot be validated, Ask can also fall back to book text. A failed check of the canonical book itself blocks the request.

Reading boundaries constrain what the app supplies. A ledger can be wrong, and a model can know the ending independently, make a mistake or follow misleading text. Do not rely on the answer as a guarantee against spoilers. A retry is a separate request and can incur a second charge.

## Local visibility

- Playback controls and recent narration text can appear in media metadata, on the lock screen or on connected devices. Android controls how these appear. Screenshots are allowed. Pocket Ask and answer previews have separate settings.
- Copying a selection, book or Story Bible puts text on the system clipboard. A whole-document copy can include spoilers. Large copies use a private file shared by a temporary Android content URI. Some receiving apps only handle inline text. A staged file may remain until another successful export or app data cleanup.
- Optional Ask diagnostics store bounded results and failure categories locally. Debuggable builds also keep a playback event trace in private storage. It can include timing, controller identifiers and playback positions. It is capped at 4,096 records and 2 MiB, with a seven-day retention cutoff during pruning. Inspect crash reports and logs before sharing them. Use the example book for bug reports.

See [the request builder](../android/app/src/main/java/com/storyglass/narration/providers/ProviderPipeline.kt), [credential storage](../android/app/src/main/java/com/storyglass/narration/settings/CredentialStore.kt), [clipboard provider](../android/app/src/main/java/com/storyglass/narration/chat/ClipboardTextProvider.kt) and [debug trace](../android/app/src/main/java/com/storyglass/narration/diagnostics/MediaCommandTrace.kt).

The separate [Book Factory workflow](book-factory.md) can submit an entire book for synthesis and analysis. The [local example tools](build-a-book.md) do not call those services. This document describes the source preview. A consumer release still needs specialist privacy and legal review.
