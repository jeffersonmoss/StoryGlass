# StoryGlass privacy policy

Effective December 20, 2026. This first section covers StoryGlass 1.0 for iPhone and iPad. The [Android source preview](#android-source-preview) has different controls.

## On iPhone and iPad

You can read, listen, bookmark and look up English definitions without an account, a StoryGlass server or an internet connection. Import from a cloud drive may first download your file. StoryGlass has no advertising or third-party analytics SDK. The developer does not receive your library, track you across services, sell data or operate a server for your questions.

### What stays on your device

- Import makes a private working copy of the book text, metadata and supported attachments. StoryGlass stores your place, listening history, bookmarks, notes and preferences locally. The original you selected remains separate. Your system backup settings may include app data. Keep your originals.
- Recorded audio plays locally. Apple’s speech synthesizer receives text for the system voice. Voice availability and downloads are managed by your device. The title, author, chapter and playback progress may appear on the Lock Screen or audio accessories.
- Long-pressing a word looks it up in the bundled dictionary. Copy places text on the system clipboard, which can sync between devices through Apple’s Universal Clipboard.
- Delete the app to remove its local files. Offloading retains data. Manage backups separately in system settings. If you saved an API key, use **Remove key** before deleting the app. Keychain items can outlast an installation.

### Optional services

**Ask StoryGlass** lets you use your own provider account. You can read the book without setting it up. Each key is stored separately in this device’s Keychain, available only when unlocked. The app asks permission for the chosen provider before the first send. Typing a question searches your book locally.

Sending shares your question, the current reading limit, selected passages, any relevant Story Bible notes through that limit and up to three recent exchanges from that conversation. The app sends your key to the selected service to authenticate. The service sees your network address and can associate the request with your provider account. OpenRouter forwards the content to a model host. StoryGlass requests zero data retention for those routed prompts. That request does not erase service or billing records.

Providers may charge for use. Their handling of prompts, outputs and account records depends on their terms and the service you use. Review [DeepSeek’s policy](https://cdn.deepseek.com/policies/en-US/deepseek-privacy-policy.html), [OpenRouter’s policy](https://openrouter.ai/privacy) or [Google’s Gemini API terms](https://ai.google.dev/gemini-api/terms) first. Some services may use inputs and outputs for improvement. Do not send sensitive information or material you lack permission to share.

In Ask, choose **Stop sending** for a provider to withdraw permission or **Remove key** to delete its local credential. Neither action recalls a request already sent. Contact the provider to manage retained records or revoke a key. StoryGlass does not save the iOS conversation as a permanent transcript.

**Web search and Wikipedia** open your selected words in a search URL only when you choose those actions. Your browser, [Google](https://policies.google.com/privacy) or [Wikimedia](https://foundation.wikimedia.org/wiki/Policy:Privacy_policy) may keep a record. Links to these support and privacy pages open GitHub, which has its own [privacy statement](https://docs.github.com/en/site-policy/privacy-policies/github-general-privacy-statement).

Apple may share diagnostics according to your device settings. For questions or deletion requests concerning a support report, see [StoryGlass support](support.md). Please keep personal data and book passages out of public issues.

## Android source preview

Reading an imported book, playing its attached audio and following the text work without a StoryGlass account or server. Start with [the sample](../README.md#try-the-fourth-bell) and leave the key fields blank to try that path.

### Local storage

- Android’s document picker gives StoryGlass access to files you select. Import creates private copies, including the source, extracted text and installed attachments. Deleting the original in Downloads does not remove those copies. You may need significant free space during import.
- The app’s local database holds library information, reading positions, session history, bookmarks, notes, chat turns and usage records. These records are not individually encrypted by StoryGlass. App backup is disabled in the [manifest](../android/app/src/main/AndroidManifest.xml). Removing the app or clearing its data can lose local progress. Keep your original files separately.
- **Export** creates another copy of the normalized book text and its edition metadata at your chosen destination. A cloud-backed document provider may sync it. The export is not a backup of sessions or bookmarks.
- The preview ships an offline English dictionary derived from Princeton WordNet. It excludes the developer’s personal library and credentials. The only book in this repository is an original example. Import files from sources you trust. A locally prepared bundle can pass all integrity checks without being signed by a known publisher.

### Optional network operations

| Action | Recipient and data |
| --- | --- |
| Save a key and view Settings | The app can request balance or quota information from OpenRouter or DeepSeek. Gemini model discovery sends a request to Google when selected. These do not require book text. |
| Submit a question | The selected provider receives instructions, your question, recent exchanges and reading context. OpenRouter may route to an inference provider. Direct Gemini and direct DeepSeek use their respective services. |
| Dictate | Android’s configured speech recognition service receives microphone audio. It may use a network service. StoryGlass submits the resulting text when you send it. |
| Choose **Web** or **Wikipedia** on a selection | The app opens a browser with the selected words in a search URL. Browser history and the destination site can retain the query. |
| Choose an Android narrator | A system TTS engine processes the text. StoryGlass filters for embedded voices. Check the engine’s own data settings. An attached recording needs no speech engine. |

Provider access, billing, model names and limits can change. Use a key with a spending limit if available. Credentials are encrypted with a provider-specific Android Keystore key and only a masked identifier is displayed after saving. **Delete** removes the local credential. Revoke it with the provider if it was exposed. A debug APK is inspectable with an authorized debugger. Do not use it to store valuable credentials on a shared device.

### What Ask can send

With **Spoilers** off, a matching Story Bundle limits facts to revelations eligible at the current position. The request builder ranks eligible facts by overlap with the question. It sends at most 40 facts totaling at most 48,000 UTF-16 units, plus available reader context such as a chapter, location and recent excerpt of up to 600 units. The recent transcript is bounded to six exchanges and 12,000 units. With **Spoilers** on, later facts are eligible.

**Without a working Story Bundle**, a book-only question can send the whole extracted text from the beginning up to the current reading point. That may be most of a novel. Long requests can cost more or exceed a provider limit. Markdown alone does not activate the fact filter. If an installed bundle cannot be validated, Ask can also fall back to book text. A failed check of the canonical book itself blocks the request.

Reading boundaries constrain what the app supplies. A ledger can be wrong, and a model can know the ending independently, make a mistake or follow misleading text. Do not rely on the answer as a guarantee against spoilers. A retry is a separate request and can incur a second charge.

## Local visibility

- Playback controls and recent narration text can appear in media metadata, on the lock screen or on connected devices. Android controls how these appear. Screenshots are allowed. Pocket Ask and answer previews have separate settings.
- Copying a selection, book or Story Bible puts text on the system clipboard. A whole-document copy can include spoilers. Large copies use a private file shared by a temporary Android content URI. Some receiving apps only handle inline text. A staged file may remain until another successful export or app data cleanup.
- Optional Ask diagnostics store bounded results and failure categories locally. Debuggable builds also keep a playback event trace in private storage. It can include timing, controller identifiers and playback positions. It is capped at 4,096 records and 2 MiB, with a seven-day retention cutoff during pruning. Inspect crash reports and logs before sharing them. Use the example book for bug reports.

See [the request builder](../android/app/src/main/java/com/storyglass/narration/providers/ProviderPipeline.kt), [credential storage](../android/app/src/main/java/com/storyglass/narration/settings/CredentialStore.kt), [clipboard provider](../android/app/src/main/java/com/storyglass/narration/chat/ClipboardTextProvider.kt) and [debug trace](../android/app/src/main/java/com/storyglass/narration/diagnostics/MediaCommandTrace.kt).

## Desktop Book Factory

[Book Factory](book-factory.md#run-book-factory) runs locally. Its state directory can hold copies of books, audio, notes and generation records. Keep the dashboard address private. Local speech and the [example tools](build-a-book.md) use no inference service. Enabling either hosted option sends book content to OpenRouter and model providers for synthesis or analysis. This can include the entire book and may incur charges. Only process material you have permission to send.
