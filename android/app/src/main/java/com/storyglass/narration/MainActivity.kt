package com.storyglass.narration

import android.os.Bundle
import android.os.Build
import android.view.View
import android.view.WindowInsetsController
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.compose.currentStateAsState
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.Alignment
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.session.MediaController
import com.storyglass.narration.bundle.*
import com.storyglass.narration.chat.*
import com.storyglass.narration.core.SpeedSetting
import com.storyglass.narration.core.SyntheticFixture
import com.storyglass.narration.diagnostics.RuntimeDiagnostics
import com.storyglass.narration.importer.EpubImportCoordinator
import com.storyglass.narration.importer.ImportFailure
import com.storyglass.narration.importer.ChapterIndex
import com.storyglass.narration.importer.EstimatedPageIndex
import com.storyglass.narration.importer.PageIndex
import com.storyglass.narration.importer.BuildVariantImportCapabilities
import com.storyglass.narration.importer.SafCreateDocumentContract
import com.storyglass.narration.importer.SafCreateDocumentRequest
import com.storyglass.narration.importer.SafDocumentCoordinator
import com.storyglass.narration.importer.SafOpenDocumentContract
import com.storyglass.narration.instructions.InstructionsScreen
import com.storyglass.narration.library.LibraryBook
import com.storyglass.narration.library.LibraryBookCard
import com.storyglass.narration.library.LibraryContract
import com.storyglass.narration.library.LibraryImportBar
import com.storyglass.narration.library.LibraryNotice
import com.storyglass.narration.library.LibraryShelf
import com.storyglass.narration.library.LibraryShelfHeader
import com.storyglass.narration.library.LibrarySort
import com.storyglass.narration.library.LibrarySortStore
import com.storyglass.narration.library.LibraryTopBar
import com.storyglass.narration.navigation.TransientOverlay
import com.storyglass.narration.persistence.*
import com.storyglass.narration.playback.AskCommand
import com.storyglass.narration.playback.PlaybackViewModel
import com.storyglass.narration.playback.imported.CanonicalNarrationEngine
import com.storyglass.narration.providers.LiveChatRuntimeFactory
import com.storyglass.narration.reader.*
import com.storyglass.narration.settings.SettingsScreen
import com.storyglass.narration.settings.SpeedStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import com.storyglass.narration.ui.theme.*

class MainActivity : ComponentActivity() {
    val playbackViewModel: PlaybackViewModel by viewModels()
    private val libraryReviews: com.storyglass.narration.library.reviews.LibraryReviewViewModel by viewModels {
        object : androidx.lifecycle.ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : androidx.lifecycle.ViewModel> create(modelClass: Class<T>): T =
                com.storyglass.narration.library.reviews.LibraryReviewViewModel(
                    com.storyglass.narration.library.reviews.LibraryReviewStore(applicationContext)) as T
        }
    }
    private val notificationPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }
    private lateinit var themeController: ThemeModeController
    private val chargingScreenAwake by lazy { ChargingScreenAwake(this) }
    private val safStatus = mutableStateOf<String?>(null)
    private var pendingCanonicalBookId: String? = null
    private var pendingBundleBookId: String? = null
    private var pendingAudiobookBookId: String? = null
    private val safCoordinator by lazy {
        SafDocumentCoordinator(applicationContext, StoryGlassDatabase.get(applicationContext).storyGlassDao())
    }
    private val openBookDocument = registerForActivityResult(SafOpenDocumentContract()) { uri ->
        if (uri != null) lifecycleScope.launch {
            safStatus.value = runCatching { safCoordinator.importBook(uri) }
                .fold(
                    { "Book imported" },
                    { failure -> (failure as? ImportFailure)?.message ?: "Book import failed" }
                )
        }
    }
    private val createCanonicalDocument = registerForActivityResult(SafCreateDocumentContract()) { uri ->
        val bookId = pendingCanonicalBookId.also { pendingCanonicalBookId = null }
        if (uri != null && bookId != null) lifecycleScope.launch {
            safStatus.value = runCatching { safCoordinator.exportCanonical(bookId, uri) }
                .fold({ "Canonical text exported" }, { "Canonical export failed" })
        }
    }
    private val openBundleDocument = registerForActivityResult(SafOpenDocumentContract()) { uri ->
        val bookId = pendingBundleBookId.also { pendingBundleBookId = null }
        if (uri != null && bookId != null) lifecycleScope.launch {
            safStatus.value = runCatching { safCoordinator.attachBundle(bookId, uri) }
                .fold({ "Story Bible attached" }, { "Story Bible attachment failed" })
        }
    }
    private val openAudiobookDocument = registerForActivityResult(SafOpenDocumentContract()) { uri ->
        val bookId = pendingAudiobookBookId.also { pendingAudiobookBookId = null }
        if (uri != null && bookId != null) lifecycleScope.launch {
            safStatus.value = runCatching { safCoordinator.attachAudiobook(bookId, uri) }
                .fold({ "Audiobook attached" }, { "Audiobook attachment failed" })
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 33) setRecentsScreenshotEnabled(false)
        themeController = ThemeModeController(ThemeModeStore(applicationContext), lifecycleScope)
        setContent {
            val themeState by themeController.state.collectAsState()
            StoryGlassTheme(themeState.mode) {
                SideEffect { applySystemBars(themeState.mode) }
                StoryGlassApp(themeState)
            }
        }
    }
    override fun onResume() {
        super.onResume()
        chargingScreenAwake.resume()
    }

    override fun onPause() {
        chargingScreenAwake.pause()
        playbackViewModel.checkpoint()
        super.onPause()
    }

    @Composable private fun StoryGlassApp(themeState: ThemeModeState) {
        val dao = remember { StoryGlassDatabase.get(applicationContext).storyGlassDao() }
        val repository = remember { LibraryRepository(dao,
            readingStart = com.storyglass.narration.importer.ReadingStartStore(this)::firstOpenOffset) }
        val scope = rememberCoroutineScope()
        val safMessage = safStatus.value
        val durableState by remember(repository) { repository.readerState() }.collectAsStateWithLifecycle(initialValue = null)
        // A playback checkpoint updates the books table. Only observe the entire
        // shelf when it's visible, and keep each Room flow stable across frames.
        val loadedLibraryRows = if (durableState?.route == ReaderStateEntity.LIBRARY) {
            remember(repository) { repository.libraryBooks() }.collectAsStateWithLifecycle(initialValue = null).value
        } else null
        val activeBookId = durableState?.activeBookId.orEmpty()
        val book by key(activeBookId) {
            remember(repository) { repository.book(activeBookId) }.collectAsStateWithLifecycle(initialValue = null)
        }
        val bookmarks by key(activeBookId) {
            remember(repository) { repository.bookmarks(activeBookId) }.collectAsStateWithLifecycle(initialValue = emptyList())
        }
        val sessions by key(activeBookId) {
            remember(repository) { repository.sessions(activeBookId) }.collectAsStateWithLifecycle(initialValue = emptyList())
        }
        val controller by playbackViewModel.controller.collectAsState()
        var overlay by remember { mutableStateOf<TransientOverlay?>(null) }
        fun jumpFromSettingsHistory(offset: Int) {
            val selected = book ?: return
            val target = offset.coerceIn(0, selected.canonicalLength)
            controller?.pause()
            scope.launch {
                if (repository.navigateSessionHistory(selected.bookId, target)) {
                    // Do not remount Reader from a stale independently collected book.
                    snapshotFlow { book }.first {
                        it?.bookId == selected.bookId && it.currentCanonicalOffset == target && it.manualReadingPosition
                    }
                    overlay = null
                }
            }
        }
        var chatOpen by remember { mutableStateOf(false) }
        var chatOffset by remember { mutableIntStateOf(0) }
        var chatReaderContext by remember { mutableStateOf<ReaderPromptContext?>(null) }
        val chatPreferences = remember { ChatPreferences(applicationContext) }
        val importCoordinator = remember { EpubImportCoordinator(applicationContext, dao) }
        val bundleRepository = remember { StoryBundleRepository(applicationContext, dao, BuildVariantTrustedSignerCatalog) }
        val clipboardDataSource = remember { AskClipboardDataSource(dao, importCoordinator, bundleRepository) }
        val clipboardExporter = remember {
            AskClipboardExporter(
                AndroidClipboardWriter(applicationContext),
                clipboardDataSource::bookText,
                clipboardDataSource::storyBible
            )
        }
        val askAuthority = remember { AskAvailabilityAuthority(applicationContext, dao, bundleRepository) }
        val chatCoordinator = remember {
            ChatCoordinator(ChatRepository(dao,
                transportRouter = LiveChatRuntimeFactory.inApp(applicationContext),
                authenticatedContext = bundleRepository::validatedContext,
                askAvailability = askAuthority::fresh,
                bookText = clipboardDataSource::bookText,
                diagnostics = RuntimeDiagnostics(applicationContext, chatPreferences)))
        }

        LaunchedEffect(Unit) {
            repository.retireSyntheticFixture()
            repository.restore()
        }
        BackHandler {
            when {
                chatOpen -> { chatOpen = false; chatReaderContext = null }
                overlay != null -> overlay = null
                durableState?.route == ReaderStateEntity.READER -> if (controller != null) playbackViewModel.readerBack { }
                    else scope.launch { book?.let { repository.readerBack(it.bookId, it.currentCanonicalOffset) } }
                else -> finish()
            }
        }

        val readerRoute = durableState?.route == ReaderStateEntity.READER
        val rootModifier = if (readerRoute) Modifier.fillMaxSize() else
            Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)
        Column(rootModifier) {
            if (durableState?.route != ReaderStateEntity.READER) LibraryTopBar(
                onSettings = { overlay = TransientOverlay.SETTINGS },
                onInstructions = { overlay = TransientOverlay.INSTRUCTIONS }
            )
            when (overlay) {
                TransientOverlay.SETTINGS -> SettingsScreen(
                    context = applicationContext,
                    canonicalLength = book?.canonicalLength ?: 0,
                    requestNotificationPermission = {
                        if (android.os.Build.VERSION.SDK_INT >= 33) notificationPermission.launch(android.Manifest.permission.POST_NOTIFICATIONS)
                    },
                    sessions = sessions.map { ReaderSessionHistory(
                        stableId = it.sessionId,
                        startCanonicalOffset = it.startCanonicalOffset,
                        startedAtEpochMs = it.startedAtEpochMs,
                        lastCanonicalOffset = it.lastCanonicalOffset,
                        lastCheckpointAtEpochMs = it.lastCheckpointAtEpochMs,
                        endedAtEpochMs = it.endedAtEpochMs,
                        active = it.sessionId == durableState?.activeSessionId && it.endedAtEpochMs == null && !it.legacyEndUnknown,
                        legacyEndUnknown = it.legacyEndUnknown
                    ) },
                    onSessionStart = ::jumpFromSettingsHistory,
                    onSessionLatest = ::jumpFromSettingsHistory
                )
                TransientOverlay.INSTRUCTIONS -> InstructionsScreen()
                null -> if (chatOpen && book != null) {
                    val chatBookId = book!!.bookId
                    ChatScreen(
                        context = applicationContext,
                        coordinator = chatCoordinator,
                        bookId = chatBookId,
                        canonicalOffset = chatOffset,
                        models = remember { com.storyglass.narration.models.ModelRegistry(applicationContext).all() },
                        preferences = chatPreferences,
                        readerContext = chatReaderContext,
                        onCopyStoryBible = { copyScope ->
                            clipboardExporter.copyStoryBible(chatBookId, copyScope, chatOffset)
                        },
                        onCopyBookText = { copyScope ->
                            clipboardExporter.copyBookText(chatBookId, copyScope, chatOffset)
                        },
                        onReturnToReader = {
                            chatOpen = false
                            chatReaderContext = null
                        }
                    )
                } else if (durableState?.route == ReaderStateEntity.READER && book != null) {
                    Reader(controller, book!!, bookmarks, sessions, durableState?.activeSessionId, repository, importCoordinator, askAuthority,
                    themeState,
                        { overlay = TransientOverlay.SETTINGS }, { overlay = TransientOverlay.INSTRUCTIONS }) { offset, context ->
                        chatOffset = offset
                        chatReaderContext = context
                        chatOpen = true
                    }
                } else Library(
                    books = loadedLibraryRows.orEmpty(),
                    booksLoaded = loadedLibraryRows != null,
                    status = safMessage,
                    importBook = if (BuildVariantImportCapabilities.enabled) ({
                        safStatus.value = null
                        openBookDocument.launch(arrayOf("*/*"))
                    }) else null,
                    exportCanonical = if (BuildVariantImportCapabilities.enabled) ({ selectedBookId ->
                        pendingCanonicalBookId = selectedBookId
                        val editionId = selectedBookId.removePrefix("imported:")
                        createCanonicalDocument.launch(SafCreateDocumentRequest(
                            "application/zip", "canonical-$editionId.zip"
                        ))
                    }) else null,
                    attachBundle = if (BuildVariantImportCapabilities.enabled) ({ selectedBookId ->
                        pendingBundleBookId = selectedBookId
                        openBundleDocument.launch(arrayOf("application/zip", "application/octet-stream"))
                    }) else null,
                    attachAudiobook = if (BuildVariantImportCapabilities.enabled) ({ selectedBookId ->
                        pendingAudiobookBookId = selectedBookId
                        openAudiobookDocument.launch(arrayOf(
                            "application/zip", "application/octet-stream", "application/vnd.storyglass.storyaudio"
                        ))
                    }) else null
                ) { selectedBookId -> scope.launch {
                    repository.openBookFromLibrary(selectedBookId)
                } }
            }
        }
    }

    /**
     * This composable owns the lazy shelf, the
     * Story Bible mapping, and the pinned import action; `library/` owns the visual system.
     * The shelf stays inside the non-Reader safeDrawing root, so the bottom import bar clears
     * the navigation bar without taking inset ownership away from the root.
     */
    @Composable private fun Library(
        books: List<LibraryBookRow>,
        booksLoaded: Boolean,
        status: String?,
        importBook: (() -> Unit)?,
        exportCanonical: ((String) -> Unit)?,
        attachBundle: ((String) -> Unit)?,
        attachAudiobook: ((String) -> Unit)?,
        openBook: (String) -> Unit
    ) {
        val libraryBooks = remember(books) {
            books.map { row ->
                val book = row.book
                val editionId = book.bookId.removePrefix("imported:").takeIf { book.bookId.startsWith("imported:") }
                val ready = editionId != null && editionId == row.linkedBibleEditionId
                LibraryBook(book.bookId, book.title, book.author, book.currentCanonicalOffset,
                    book.canonicalLength, row.recencyAtEpochMs, editionId, ready,
                    if (ready) LibraryContract.BIBLE_READY else LibraryContract.BIBLE_MISSING)
            }
        }
        val sortStore = remember { LibrarySortStore(applicationContext) }
        com.storyglass.narration.library.LibraryShelfView(
            libraryBooks, status, sortStore.load(), sortStore::save,
            onOpen = openBook, onReview = { libraryReviews.open(it) }, importBook = importBook,
            exportCanonical = exportCanonical, attachBundle = attachBundle, attachAudiobook = attachAudiobook,
            booksLoaded = booksLoaded)
        libraryReviews.session?.let { session ->
            key(session.origin.bookId) {
                com.storyglass.narration.library.LibraryReviewHost(libraryReviews)
            }
        }
    }

    @Composable private fun Reader(
        controller: MediaController?, book: BookEntity, bookmarks: List<BookmarkEntity>,
        sessions: List<ReadingSessionEntity>, activeSessionId: String?, repository: LibraryRepository,
        importCoordinator: EpubImportCoordinator, askAuthority: AskAvailabilityAuthority,
        themeState: ThemeModeState,
        openSettings: () -> Unit, openInstructions: () -> Unit,
        openChat: (Int, ReaderPromptContext) -> Unit
    ) {
        val scope = rememberCoroutineScope()
        val selectionClipboard = remember { AndroidClipboardWriter(applicationContext) }
        val selectionLookup = remember {
            ReaderSelectedTextLookup(AndroidReaderBrowserPlatform(applicationContext))
        }
        fun openReference(text: String, start: Int, end: Int, wikipedia: Boolean) {
            val selected = ReaderSelectedTextRange(start, end).exactTextFrom(text)
            val error = when (selectionLookup.search(selected, wikipedia)) {
                ReaderLookupResult.EMPTY -> "Select some text first"
                ReaderLookupResult.TOO_LONG -> "Select up to ${ReaderSelectedTextLookup.MAX_SEARCH_CHARS} characters to search"
                ReaderLookupResult.NO_BROWSER -> "No web browser available"
                else -> return
            }
            Toast.makeText(applicationContext, error, Toast.LENGTH_SHORT).show()
        }
        var canonical by remember(book.bookId) {
            mutableStateOf<String?>(if (book.bookId == SyntheticFixture.BOOK_ID) SyntheticFixture.text else null)
        }
        var readerItalics by remember(book.bookId) {
            mutableStateOf<List<com.storyglass.narration.importer.CanonicalItalicSpan>>(emptyList())
        }
        var canonicalLoading by remember(book.bookId) { mutableStateOf(book.bookId != SyntheticFixture.BOOK_ID) }
        var preparedParagraphs by remember(book.bookId) { mutableStateOf<List<CanonicalParagraph>?>(null) }
        var initialTextReady by remember(book.bookId) { mutableStateOf(false) }
        var chapterIndex by remember(book.bookId) { mutableStateOf<ChapterIndex?>(null) }
        var pageIndex by remember(book.bookId) {
            mutableStateOf<PageIndex?>(if (book.bookId == SyntheticFixture.BOOK_ID) EstimatedPageIndex.from(SyntheticFixture.text) else null)
        }
        val playback by playbackViewModel.canonicalState.collectAsState()
        val narrationPlaying by com.storyglass.narration.reader.rememberNarrationPlaying(controller)
        val voiceState by playbackViewModel.voiceState.collectAsState()
        val sourceUiState by playbackViewModel.sourceUiState.collectAsState()
        val outputState by playbackViewModel.outputState.collectAsState()
        val outputChanging by playbackViewModel.outputChanging.collectAsState()
        val keepAwakeStore = remember { ReaderKeepAwakeStore(applicationContext) }
        var keepAwake by remember { mutableStateOf(keepAwakeStore.load()) }
        val scaleStore = remember { ReaderTextScaleStore(applicationContext) }
        var textScale by remember { mutableIntStateOf(scaleStore.load()) }
        val progressModeStore = remember { ReaderProgressModeStore(applicationContext) }
        var paged by remember { mutableStateOf(progressModeStore.paged()) }
        var progressMode by remember { mutableStateOf(progressModeStore.load()) }
        val returnControlStore = remember { ReturnControlVisibilityStore(applicationContext) }
        var returnControlHidden by remember(book.bookId) { mutableStateOf(returnControlStore.load(book.bookId)) }
        val viewportStore = remember { ReaderViewportStore(applicationContext) }
        var initialViewportAnchor by remember(book.bookId, book.canonicalLength) { mutableStateOf(
            viewportStore.loadForReading(book.bookId, book.canonicalLength, book.manualReadingPosition)
        ) }
        val follow = remember(book.bookId) {
            ReaderFollowController().also {
                if (initialViewportAnchor?.followSuspended == true || book.manualReadingPosition) it.onUserScroll(false)
            }
        }
        val lifecycleState by lifecycle.currentStateAsState()
        var visibleReadingOffset by remember(book.bookId) { mutableStateOf<Int?>(null) }
        var viewportOffset by remember(book.bookId) {
            mutableIntStateOf(initialViewportAnchor?.visibleCanonicalOffset ?: book.currentCanonicalOffset)
        }
        var visualReadingMode by remember(book.bookId) { mutableStateOf(book.manualReadingPosition) }
        var viewportNavigationTarget by remember(book.bookId) { mutableStateOf<Int?>(null) }
        var locationTrail by remember(book.bookId) { mutableStateOf(ReaderLocationTrail()) }
        var scrubOrigin by remember(book.bookId) { mutableStateOf<Int?>(null) }
        val explorationPeaksBySession = remember(book.bookId) { mutableMapOf<String, Int>() }
        // Reader state and book progress arrive on independent Room flows.
        // The synchronous viewport target is authoritative across a history jump.
        var explorationPeak by remember(book.bookId, activeSessionId) { mutableIntStateOf(viewportOffset) }
        var acceptManualPosition by remember(book.bookId) { mutableStateOf(true) }
        var manualNavigationToken by remember(book.bookId) { mutableIntStateOf(0) }
        var recenterToken by remember(book.bookId) { mutableIntStateOf(0) }
        val backgroundResume = remember(book.bookId) { ReaderBackgroundResume() }
        val currentBook by rememberUpdatedState(book)
        val readerForeground = lifecycleState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED) &&
            androidx.compose.ui.platform.LocalWindowInfo.current.isWindowFocused
        var resumeRevision by remember(book.bookId) { mutableIntStateOf(0) }
        // A stopped recomposer may never render a background frame. Capture the visible row
        // synchronously on pause, before Room's lifecycle-aware collection suspends.
        DisposableEffect(book.bookId, lifecycle) {
            val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
                when (event) {
                    androidx.lifecycle.Lifecycle.Event.ON_PAUSE -> currentBook.let {
                        backgroundResume.leave(it.currentCanonicalOffset, it.narrationResumeOffset, it.manualReadingPosition)
                    }
                    androidx.lifecycle.Lifecycle.Event.ON_RESUME -> {
                        resumeRevision++
                        playbackViewModel.refreshImportedState()
                    }
                    else -> Unit
                }
            }
            lifecycle.addObserver(observer)
            onDispose { lifecycle.removeObserver(observer) }
        }
        fun readerSeek(offset: Int, playAfterSeek: Boolean = false, recordTrail: Boolean = true) {
            backgroundResume.cancel()
            if (recordTrail) locationTrail = locationTrail.visit(viewportOffset, offset)
            viewportStore.clear(book.bookId)
            acceptManualPosition = false
            visibleReadingOffset = offset
            // The requested page wins immediately, even while the media service
            // is starting. A confirmed seek takes over once the checkpoint lands.
            viewportNavigationTarget = offset
            viewportOffset = offset
            manualNavigationToken++
            visualReadingMode = false
            returnControlHidden = false
            returnControlStore.save(book.bookId, false)
            follow.recenter()
            recenterToken++
            lifecycleScope.launch {
                repository.checkpointManualReadingPosition(book.bookId, offset)
                seek(book, offset, playAfterSeek)
            }
        }
        fun visualJump(offset: Int, newSession: Boolean = false, recordTrail: Boolean = true) {
            backgroundResume.cancel()
            val target = offset.coerceIn(0, book.canonicalLength)
            if (recordTrail) locationTrail = locationTrail.visit(viewportOffset, target)
            controller?.pause()
            acceptManualPosition = false
            visibleReadingOffset = target
            viewportNavigationTarget = target
            viewportOffset = target
            visualReadingMode = true
            returnControlHidden = true
            returnControlStore.save(book.bookId, true)
            viewportStore.clear(book.bookId)
            manualNavigationToken++
            follow.onUserScroll(false)
            recenterToken++
            scope.launch {
                repository.checkpointExploredPosition(book.bookId, explorationPeak, activeSessionId)
                if (newSession) repository.navigateSessionHistory(book.bookId, target)
                else repository.checkpointManualReadingPosition(book.bookId, target)
            }
        }
        fun browseJump(offset: Int) {
            backgroundResume.cancel()
            if (visualReadingMode) {
                visualJump(offset, recordTrail = false)
                return
            }
            viewportOffset = offset.coerceIn(0, book.canonicalLength)
            viewportNavigationTarget = viewportOffset
            acceptManualPosition = false
            viewportStore.clear(book.bookId)
            manualNavigationToken++
            follow.onUserScroll()
            returnControlHidden = false
            returnControlStore.save(book.bookId, false)
            recenterToken++
        }
        LaunchedEffect(book.bookId, activeSessionId, explorationPeak) {
            val peak = explorationPeak
            delay(500)
            repository.checkpointExploredPosition(book.bookId, peak, activeSessionId)
        }
        DisposableEffect(book.bookId, activeSessionId) {
            onDispose {
                // A new session can arrive before disposal; never read its peak
                // while flushing the outgoing record.
                val peak = explorationPeaksBySession[activeSessionId]
                if (peak != null) lifecycleScope.launch {
                    repository.checkpointExploredPosition(book.bookId, peak, activeSessionId)
                }
            }
        }
        val seekObservation = remember(book.bookId) { ReaderSeekObservation() }
        val speedStore = remember { SpeedStore(applicationContext) }
        var speedTwentieths by remember { mutableIntStateOf(speedStore.load()) }
        val haptic = LocalHapticFeedback.current
        LaunchedEffect(book.bookId) {
            playbackViewModel.observeReader(book.bookId)
            val loaded = canonical ?: importCoordinator.canonicalText(book.bookId)
            if (loaded != null) {
                val window = if (paged) null else withContext(Dispatchers.Default) {
                    ReaderInitialWindowBuilder.around(loaded, initialViewportAnchor?.visibleCanonicalOffset ?: book.currentCanonicalOffset)
                }
                preparedParagraphs = window?.paragraphs
                canonical = loaded
                canonicalLoading = false
                // Give the small saved section a committed frame before any
                // audio/bundle validation or full-book paragraph materialization.
                withFrameNanos { }
                withFrameNanos { }
                initialTextReady = true
                playbackViewModel.openBook(
                    book.bookId, book.narrationResumeOffset, repository.audiobookManifestForBook(book.bookId)
                )
            } else {
                canonicalLoading = false
            }
        }
        LaunchedEffect(book.bookId, initialTextReady) {
            if (initialTextReady && book.bookId != SyntheticFixture.BOOK_ID) {
                chapterIndex = importCoordinator.chapterIndex(book.bookId)
                pageIndex = importCoordinator.pageIndex(book.bookId)
            }
        }
        LaunchedEffect(book.bookId, initialTextReady) {
            if (initialTextReady && book.bookId != SyntheticFixture.BOOK_ID)
                readerItalics = importCoordinator.readerItalicSpans(book.bookId)
        }
        LaunchedEffect(book.bookId, initialTextReady, paged) {
            if (!initialTextReady || paged) return@LaunchedEffect
            val loaded = canonical ?: return@LaunchedEffect
            preparedParagraphs = withContext(Dispatchers.Default) { CanonicalParagraphs.from(loaded) }
        }
        val state = playback?.takeIf { it.bookId == book.bookId }
        val targetReached = viewportNavigationTarget != null && state?.canonicalOffset == viewportNavigationTarget
        LaunchedEffect(readerForeground, resumeRevision, book.currentCanonicalOffset, book.narrationResumeOffset,
            book.manualReadingPosition, state?.playing, targetReached) {
            val target = backgroundResume.observe(
                foreground = readerForeground,
                readingOffset = book.currentCanonicalOffset,
                confirmedOffset = book.narrationResumeOffset,
                manualReading = book.manualReadingPosition
            )
            val playbackTookOver = readerForeground && state?.playing == true && !book.manualReadingPosition &&
                (visibleReadingOffset == null || visualReadingMode) &&
                (visualReadingMode || viewportNavigationTarget != null)
            if (target != null || playbackTookOver) {
                viewportStore.clear(book.bookId)
                acceptManualPosition = false
                visibleReadingOffset = null
                visualReadingMode = false
                viewportNavigationTarget = target?.takeUnless { state?.canonicalOffset == it }
                target?.let {
                    viewportOffset = it
                    initialViewportAnchor = null
                }
                manualNavigationToken++
                follow.recenter()
                recenterToken++
            } else if (readerForeground && targetReached && !visualReadingMode && !book.manualReadingPosition) {
                // The service has caught up with the saved pause. Show its highlight now,
                // even if the user never taps Play again.
                viewportNavigationTarget = null
            }
        }
        LaunchedEffect(state?.seekSequence, state?.sourceKind, book.manualReadingPosition) {
            val sequence = state?.seekSequence ?: return@LaunchedEffect
            // The first service snapshot after recreation is existing state,
            // not a new navigation. Only subsequent commands take the screen.
            val newNavigation = seekObservation.observe(
                sequence = sequence,
                sourceReady = book.bookId == SyntheticFixture.BOOK_ID || !state.sourceKind.isNullOrBlank(),
                navigationAllowed = !book.manualReadingPosition
            )
            if (!newNavigation) return@LaunchedEffect
            viewportStore.clear(book.bookId)
            // A playback seek (including external MediaSession Play after a
            // read-ahead catch-up) owns the viewport again. Invalidate any
            // live manual offset and cancel its pending durable callback.
            acceptManualPosition = false
            visibleReadingOffset = null
            viewportNavigationTarget = null
            visualReadingMode = false
            returnControlHidden = false
            returnControlStore.save(book.bookId, false)
            manualNavigationToken++
            follow.recenter()
            recenterToken++
        }
        val manualPosition = visualReadingMode || visibleReadingOffset != null || book.manualReadingPosition
        ReaderKeepAwake(
            enabled = keepAwake,
            narrationPlaying = narrationPlaying,
            followingNarration = initialTextReady && !manualPosition && viewportNavigationTarget == null && !follow.suspended
        )
        val confirmedOffset = if (manualPosition) visibleReadingOffset ?: book.currentCanonicalOffset
            else state?.confirmedCanonicalOffset ?: book.narrationResumeOffset
        val confirmedEnd = if (manualPosition) confirmedOffset else state?.confirmedWordEnd ?: confirmedOffset
        val confirmedAskEnd = confirmedEnd.coerceIn(0, book.canonicalLength)
        val displayOffset = if (follow.suspended) viewportOffset else if (manualPosition) confirmedOffset
            else viewportNavigationTarget ?: state?.canonicalOffset ?: book.currentCanonicalOffset
        val displayChapter = chapterIndex?.labelAt(displayOffset, book.title) ?: book.title
        val displayPage = pageIndex?.at(displayOffset)?.label
        // Footer progress describes the visible page, independently of saved/listening
        // progress and the confirmed spoiler boundary used by Ask.
        val progressOffset = viewportOffset.coerceIn(0, book.canonicalLength)
        val progressPage = pageIndex?.at(progressOffset)?.label
        val progressLabel = ReaderProgressPresentation.label(
            progressMode, progressOffset, book.canonicalLength, progressPage
        )
        fun readerContext(): ReaderPromptContext? = canonical?.let { text ->
            ReaderPromptContext(
                book.title,
                chapterIndex?.labelAt(confirmedAskEnd, book.title) ?: book.title,
                confirmedAskEnd.coerceIn(0, text.length),
                text.length,
                ReaderExcerpt.around(text, confirmedEnd)
            )
        }
        fun launchAsk() {
            val context = readerContext() ?: return
            val resumeIfUnavailable = controller?.isPlaying == true
            controller?.pause()
            if (book.bookId == SyntheticFixture.BOOK_ID) {
                controller?.sendCustomCommand(AskCommand.command, Bundle.EMPTY)
                openChat(confirmedAskEnd, context)
            } else scope.launch {
                if (askAuthority.fresh(book.bookId).foregroundAvailable) openChat(confirmedAskEnd, context)
                else if (resumeIfUnavailable) controller?.play()
            }
        }
        ReaderChrome(
            readerTitle = displayChapter, bookTitle = book.title,
            playing = narrationPlaying, textScalePercent = textScale,
            bookmarked = bookmarks.any { it.canonicalOffset == displayOffset },
            followSuspended = follow.suspended,
            progressLabel = progressLabel,
            progressContentDescription = ReaderProgressPresentation.contentDescription(progressMode, progressLabel),
            onProgressDisplayTap = {
                progressMode = progressModeStore.save(ReaderProgressPresentation.next(progressMode, progressPage != null))
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            },
            onPreviousSentence = playbackViewModel::previousSentence,
            onPlayPause = {
                if (controller?.isPlaying == true) controller.pause() else scope.launch {
                    val visual = visibleReadingOffset
                    acceptManualPosition = false
                    manualNavigationToken++
                    if (visual != null) repository.checkpointManualReadingPosition(book.bookId, visual)
                    if (!visualReadingMode && !book.manualReadingPosition) {
                        viewportNavigationTarget = null
                        follow.recenter()
                        recenterToken++
                    }
                    playbackViewModel.connect()
                    val player = controller ?: playbackViewModel.controller.filterNotNull().first()
                    if (book.bookId != SyntheticFixture.BOOK_ID) {
                        playbackViewModel.canonicalState.first {
                            it?.bookId == book.bookId && !it.sourceKind.isNullOrBlank()
                        }
                    }
                    player.prepare()
                    player.play()
                }
            },
            canNavigateBack = locationTrail.canGoBack,
            canNavigateForward = locationTrail.canGoForward,
            onNavigateBack = {
                locationTrail = locationTrail.captureCurrent(viewportOffset).back()
                locationTrail.currentOffset?.let(::browseJump)
            },
            onNavigateForward = {
                locationTrail = locationTrail.captureCurrent(viewportOffset).forward()
                locationTrail.currentOffset?.let(::browseJump)
            },
            onDismissNarrationPosition = {
                backgroundResume.cancel()
                val readingOffset = viewportOffset
                val narrationOffset = state?.confirmedCanonicalOffset ?: book.narrationResumeOffset
                locationTrail = locationTrail.visit(narrationOffset, readingOffset)
                controller?.pause()
                visualReadingMode = true
                visibleReadingOffset = readingOffset
                returnControlHidden = true
                returnControlStore.save(book.bookId, true)
                acceptManualPosition = true
                scope.launch {
                    repository.takeVisualReadingPosition(book.bookId, readingOffset, narrationOffset)
                }
            },
            onBackToPlayback = { scope.launch {
                viewportStore.clear(book.bookId)
                acceptManualPosition = false
                manualNavigationToken++
                val audioOffset = state?.confirmedCanonicalOffset ?: book.narrationResumeOffset
                locationTrail = locationTrail.visit(viewportOffset, audioOffset)
                repository.navigateReaderPosition(book.bookId, audioOffset)
                visibleReadingOffset = null
                viewportNavigationTarget = null
                visualReadingMode = false
                follow.recenter()
                recenterToken++
            } },
            onBookmark = { scope.launch {
                repository.toggleBookmark(book.bookId, displayOffset)
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            } },
            onAsk = ::launchAsk,
            onScaleDown = { textScale = scaleStore.step(textScale, -1) },
            onScaleUp = { textScale = scaleStore.step(textScale, 1) },
            onScaleReset = { textScale = scaleStore.reset() },
            installedVoices = voiceState.voices,
            selectedVoice = voiceState.selected,
            voiceMessage = voiceState.message,
            onPreviewVoice = playbackViewModel::previewVoice,
            onSelectVoice = playbackViewModel::selectVoice,
            narrationSource = if (state?.sourceKind == CanonicalNarrationEngine.SOURCE_ATTACHED_AUDIOBOOK) {
                ReaderNarrationSource.AUDIOBOOK
            } else {
                ReaderNarrationSource.ANDROID_VOICE
            },
            androidNarratorAvailable = state?.androidNarratorAvailable == true,
            audiobookAvailable = state?.audiobookAvailable == true,
            narrationSourceSwitching = sourceUiState.switching ||
                (book.bookId != SyntheticFixture.BOOK_ID && state?.sourceKind.isNullOrBlank()),
            narrationSourceMessage = sourceUiState.message,
            onNarrationSource = { selected ->
                playbackViewModel.selectImportedSource(
                    if (selected == ReaderNarrationSource.AUDIOBOOK) {
                        CanonicalNarrationEngine.SOURCE_ATTACHED_AUDIOBOOK
                    } else {
                        CanonicalNarrationEngine.SOURCE_GENERATED_TTS
                    }
                )
            },
            onPreviousWord = { canonical?.let { CanonicalWordIndex.previous(it, displayOffset)?.let { offset -> readerSeek(offset) } } },
            onNextWord = { canonical?.let { CanonicalWordIndex.next(it, displayOffset)?.let { offset -> readerSeek(offset) } } },
            canonicalText = canonical.orEmpty(),
            currentOffset = displayOffset,
            pageIndex = pageIndex,
            onLocationJump = { offset ->
                follow.recenter()
                recenterToken++
                readerSeek(offset)
            },
            themeMode = themeState.mode,
            themeSaving = themeState.saving,
            themeError = themeState.errorMessage,
            onThemeMode = themeController::select,
            onClearThemeError = themeController::clearError,
            speedContent = {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "Speed",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(
                        onClick = {
                            speedTwentieths = speedStore.save(SpeedSetting.step(speedTwentieths, -1))
                            controller?.setPlaybackSpeed(SpeedSetting.multiplier(speedTwentieths))
                        },
                        enabled = speedTwentieths > SpeedSetting.MIN,
                        modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                            .semantics { contentDescription = "Slower narration" }
                    ) { Text("\u2212", fontSize = 24.sp, color = MaterialTheme.colorScheme.onSurface) }
                    Text(
                        SpeedSetting.label(speedTwentieths),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        textAlign = TextAlign.Center,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.widthIn(min = 52.dp)
                    )
                    IconButton(
                        onClick = {
                            speedTwentieths = speedStore.save(SpeedSetting.step(speedTwentieths, 1))
                            controller?.setPlaybackSpeed(SpeedSetting.multiplier(speedTwentieths))
                        },
                        enabled = speedTwentieths < SpeedSetting.MAX,
                        modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                            .semantics { contentDescription = "Faster narration" }
                    ) { Text("+", fontSize = 24.sp, color = MaterialTheme.colorScheme.onSurface) }
                }
            },
            bookmarks = bookmarks.map { ReaderBookmarkHistory(
                stableId = it.bookmarkRowId.toString(), canonicalOffset = it.canonicalOffset,
                createdAtEpochMs = it.createdAtEpochMs
            ) },
            sessions = sessions.map { ReaderSessionHistory(
                stableId = it.sessionId,
                startCanonicalOffset = it.startCanonicalOffset,
                startedAtEpochMs = it.startedAtEpochMs,
                lastCanonicalOffset = it.lastCanonicalOffset,
                lastCheckpointAtEpochMs = it.lastCheckpointAtEpochMs,
                endedAtEpochMs = it.endedAtEpochMs,
                active = it.sessionId == activeSessionId && it.endedAtEpochMs == null && !it.legacyEndUnknown,
                legacyEndUnknown = it.legacyEndUnknown,
                furthestExploredCanonicalOffset = it.furthestExploredCanonicalOffset,
                narrationCanonicalOffset = it.narrationCanonicalOffset
            ) },
            onBookmarkHistoryJump = { readerSeek(it) },
            onSessionStartJump = { visualJump(it, newSession = true) },
            onSessionCheckpointJump = { visualJump(it, newSession = true) },
            onSettings = openSettings,
            onHowToUse = openInstructions,
            onActionsOpen = { playbackViewModel.refreshVoices(); playbackViewModel.refreshOutput() },
            outputState = outputState,
            outputChanging = outputChanging,
            onSpeakerOutput = playbackViewModel::selectSpeakerOutput,
            paged = paged,
            onPagedChange = { enabled ->
                if (enabled != paged) {
                    // Changing layouts immediately after a pause must keep the spoken word
                    // visible. The footer can describe a much later line on the same screen.
                    val target = if (manualPosition || follow.suspended) viewportOffset else displayOffset
                    initialViewportAnchor = ReaderViewportAnchor(
                        target, 0, target, 0f, 0, textScale, 1f, 1f, follow.suspended
                    )
                    if (enabled) {
                        preparedParagraphs = null
                    } else {
                        // The user may be many chapters away from the old scroll window.
                        canonical?.let { preparedParagraphs = ReaderInitialWindowBuilder.around(it, target).paragraphs }
                    }
                    paged = enabled
                    progressModeStore.setPaged(enabled)
                }
            },
            keepAwake = keepAwake,
            onKeepAwakeChange = { enabled ->
                keepAwake = enabled
                keepAwakeStore.save(enabled)
            },
            returnControlHidden = returnControlHidden,
            onReturnControlHiddenChange = { hidden ->
                returnControlHidden = hidden
                returnControlStore.save(book.bookId, hidden)
            }
        ) {
            val text = canonical
            if (text == null) Text(
                if (canonicalLoading) "Loading book…" else "Imported edition failed private integrity validation.",
                Modifier.padding(20.dp)
            )
            else CanonicalTextViewport(
                italicSpans = readerItalics,
                paged = paged,
                preparedParagraphs = preparedParagraphs,
                canonicalText = text, highlight = state?.highlight.takeUnless { manualPosition || viewportNavigationTarget != null },
                currentOffset = viewportNavigationTarget ?: if (visualReadingMode) confirmedOffset
                    else state?.canonicalOffset ?: book.currentCanonicalOffset,
                playing = state?.playing == true && !manualPosition, textScalePercent = textScale, followController = follow,
                recenterToken = recenterToken,
                foreground = readerForeground,
                initialViewportAnchor = initialViewportAnchor,
                onViewportAnchorChange = { viewportStore.save(book.bookId, book.canonicalLength, it) },
                manualNavigationToken = manualNavigationToken,
                scrollbarVisible = follow.suspended || visualReadingMode,
                onViewportPosition = { viewportOffset = it },
                onExploredPosition = {
                    explorationPeak = maxOf(explorationPeak, it)
                    activeSessionId?.let { id ->
                        explorationPeaksBySession[id] = maxOf(explorationPeaksBySession[id] ?: 0, it)
                    }
                },
                onScrubStart = { backgroundResume.cancel(); scrubOrigin = viewportOffset },
                onScrubFinished = { offset ->
                    locationTrail = locationTrail.visit(scrubOrigin ?: viewportOffset, offset)
                    scrubOrigin = null
                    viewportOffset = offset
                    if (visualReadingMode) {
                        visibleReadingOffset = offset
                        scope.launch { repository.checkpointManualReadingPosition(book.bookId, offset) }
                    }
                },
                onVisibleReadingPosition = { offset ->
                    if (readerForeground) backgroundResume.cancel()
                    acceptManualPosition = true
                    viewportNavigationTarget = null
                    viewportOffset = offset
                    if (paged && !narrationPlaying && !visualReadingMode) {
                        visualReadingMode = true
                        returnControlHidden = true
                        returnControlStore.save(book.bookId, true)
                    }
                    if (visualReadingMode) visibleReadingOffset = offset
                },
                onManualReadingPosition = { offset ->
                    if (acceptManualPosition && visualReadingMode) lifecycleScope.launch {
                        repository.checkpointManualReadingPosition(book.bookId, offset)
                    }
                },
                onPinch = { zoom, pointers, touchExploration ->
                    textScale = scaleStore.pinchOnRelease(textScale, zoom, pointers, touchExploration)
                },
                onDoubleTap = ::launchAsk,
                onCopySelection = { start, end ->
                    val result = ReaderSelectedTextActions.copy(
                        text, ReaderSelectedTextRange(start, end), selectionClipboard
                    )
                    val message = when (result) {
                        is ClipboardCopyResult.Copied -> "Selection copied"
                        ClipboardCopyResult.Empty -> "Select some text first"
                        is ClipboardCopyResult.TooLarge -> "Selection too large to copy; select a shorter excerpt"
                        is ClipboardCopyResult.Failed -> result.reason
                    }
                    Toast.makeText(applicationContext, message, Toast.LENGTH_SHORT).show()
                },
                onLookupSelection = { start, end -> openReference(text, start, end, false) },
                onWikipediaSelection = { start, end -> openReference(text, start, end, true) },
                onWordLongPress = {
                    readerSeek(it, playAfterSeek = true)
                }
            )
        }
    }

    /** Keeps a disabled capability null instead of handing the shelf a no-op action. */
    private fun ((String) -> Unit)?.bind(bookId: String): (() -> Unit)? =
        this?.let { action -> { action(bookId) } }

    private fun seek(book: BookEntity, offset: Int, playAfterSeek: Boolean = false) {
        if (book.bookId == SyntheticFixture.BOOK_ID) playbackViewModel.seekCanonical(offset, playAfterSeek)
        else playbackViewModel.seekImportedCanonical(offset, playAfterSeek)
    }

    @Suppress("DEPRECATION")
    private fun applySystemBars(mode: ThemeMode) {
        val light = mode == ThemeMode.LIGHT
        val background = android.graphics.Color.parseColor(if (light) "#FFF8F2" else "#14110F")
        window.statusBarColor = background
        window.navigationBarColor = background
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val mask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
                WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
            window.insetsController?.setSystemBarsAppearance(if (light) mask else 0, mask)
        } else {
            var flags = window.decorView.systemUiVisibility
            flags = if (light) flags or View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
            else flags and View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR.inv() and View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR.inv()
            window.decorView.systemUiVisibility = flags
        }
    }

    // Reader layout uses lazy canonical paragraphs.
}
