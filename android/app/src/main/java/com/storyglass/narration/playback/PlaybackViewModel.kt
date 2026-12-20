package com.storyglass.narration.playback

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.media3.session.MediaController
import androidx.media3.session.SessionResult
import com.storyglass.narration.core.OffsetMapper
import com.storyglass.narration.core.SyntheticFixture
import com.storyglass.narration.playback.progress.ProgressCommands
import com.storyglass.narration.playback.imported.ImportedPlaybackCommands
import com.storyglass.narration.playback.imported.ImportedPlaybackSnapshot
import com.storyglass.narration.core.WordRange
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.Executor
import android.os.Handler
import android.os.Looper
import androidx.media3.common.Player
import com.storyglass.narration.voice.InstalledVoiceIdentity
import com.storyglass.narration.voice.VoiceCommands

data class CanonicalPlaybackSnapshot(
    val bookId: String,
    val canonicalOffset: Int,
    val highlight: WordRange?,
    val playing: Boolean,
    val confirmedCanonicalOffset: Int = canonicalOffset,
    val confirmedWordEnd: Int = highlight?.endExclusive ?: confirmedCanonicalOffset,
    val editionId: String? = null,
    val canonicalSha256: String? = null,
    val sourceKind: String? = null,
    val androidNarratorAvailable: Boolean = false,
    val audiobookAvailable: Boolean = false,
    val seekSequence: Long = 0
)

data class InstalledVoiceUiState(
    val voices: List<InstalledVoiceIdentity> = emptyList(),
    val selected: InstalledVoiceIdentity? = null,
    val message: String = "Installed voices loading"
)

data class NarrationSourceUiState(
    val switching: Boolean = false,
    val message: String? = null
)

class PlaybackViewModel(application: Application) : AndroidViewModel(application) {
    private var controllerFuture: ListenableFuture<MediaController>? = null
    private val released = AtomicBoolean(false)
    private val _controller = MutableStateFlow<MediaController?>(null)
    val controller: StateFlow<MediaController?> = _controller.asStateFlow()
    private val _importedState = MutableStateFlow<ImportedPlaybackSnapshot?>(null)
    val importedState: StateFlow<ImportedPlaybackSnapshot?> = _importedState.asStateFlow()
    private val _canonicalState = MutableStateFlow<CanonicalPlaybackSnapshot?>(null)
    val canonicalState: StateFlow<CanonicalPlaybackSnapshot?> = _canonicalState.asStateFlow()
    private val _voiceState = MutableStateFlow(InstalledVoiceUiState())
    val voiceState: StateFlow<InstalledVoiceUiState> = _voiceState.asStateFlow()
    private val _sourceUiState = MutableStateFlow(NarrationSourceUiState())
    val sourceUiState: StateFlow<NarrationSourceUiState> = _sourceUiState.asStateFlow()
    private val _outputState = MutableStateFlow(NarrationOutputState())
    val outputState: StateFlow<NarrationOutputState> = _outputState.asStateFlow()
    private val _outputChanging = MutableStateFlow(false)
    val outputChanging: StateFlow<Boolean> = _outputChanging.asStateFlow()
    private var outputRequestGeneration = 0L
    private val mainHandler = Handler(Looper.getMainLooper())
    private val mainExecutor = Executor(mainHandler::post)
    private val importedStateRequestInFlight = AtomicBoolean(false)
    private val importedStateRefreshPending = AtomicBoolean(false)
    private var voiceRefreshGeneration = 0
    private var observedBookId: String? = null
    private var pendingOpen: PendingOpen? = null
    private var pendingImportedSeek: PendingImportedSeek? = null
    private var inFlightImportedSeek: PendingImportedSeek? = null
    private var openRequestGeneration = 0L
    private val activeTick = object : Runnable {
        override fun run() {
            publishCanonicalState()
            if (_controller.value?.isPlaying == true) mainHandler.postDelayed(this, ACTIVE_TICK_MS)
        }
    }
    private val listener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            publishCanonicalState()
            startActiveTickIfPlaying()
        }
        override fun onMediaItemTransition(mediaItem: androidx.media3.common.MediaItem?, reason: Int) = publishCanonicalState()
        override fun onPlaybackStateChanged(playbackState: Int) = publishCanonicalState()
        override fun onPositionDiscontinuity(
            oldPosition: Player.PositionInfo,
            newPosition: Player.PositionInfo,
            reason: Int
        ) = publishCanonicalState()
    }

    /** Connect after the reader's first text frame so audio validation cannot delay reading. */
    fun connect() {
        if (controllerFuture != null || released.get()) return
        val future = PlaybackConnection.build(getApplication())
        controllerFuture = future
        future.addListener({
            if (!released.get() && !future.isCancelled) {
                runCatching { future.get() }.onSuccess { controller ->
                    _controller.value = controller
                    controller.addListener(listener)
                    publishCanonicalState()
                    startActiveTickIfPlaying()
                    refreshVoices()
                    refreshOutput()
                    dispatchPendingOpen()
                }
            }
        }, mainExecutor)
    }

    fun seekCanonical(offset: Int, playAfterSeek: Boolean = false) {
        val controller = _controller.value ?: return
        if (controller.mediaItemCount == 0) return
        val index = OffsetMapper.segmentForCanonical(offset, SyntheticFixture.segments)
            .coerceIn(0, controller.mediaItemCount - 1)
        val duration = if (index == controller.currentMediaItemIndex) controller.duration.coerceAtLeast(0L) else 0L
        val position = OffsetMapper.positionForCanonical(offset, SyntheticFixture.segments[index], duration)
        controller.seekTo(index, position)
        if (playAfterSeek) {
            controller.prepare()
            controller.play()
        }
    }

    fun openBook(bookId: String, offset: Int, audiobookManifest: String?) {
        connect()
        clearPendingImportedSeekIfBookChanged(bookId)
        observedBookId = bookId
        if (_canonicalState.value?.bookId != bookId) {
            _importedState.value = null
            _canonicalState.value = null
        }
        pendingOpen = PendingOpen(bookId, offset, audiobookManifest)
        openRequestGeneration++
        dispatchPendingOpen()
    }

    fun observeReader(bookId: String) {
        clearPendingImportedSeekIfBookChanged(bookId)
        observedBookId = bookId
        publishCanonicalState()
        startActiveTickIfPlaying()
    }

    private fun clearPendingImportedSeekIfBookChanged(bookId: String) {
        if (observedBookId != null && observedBookId != bookId) {
            pendingImportedSeek = null
        }
    }

    private fun startActiveTickIfPlaying() {
        mainHandler.removeCallbacks(activeTick)
        if (_controller.value?.isPlaying == true) mainHandler.post(activeTick)
    }

    private fun dispatchPendingOpen() {
        val controller = _controller.value ?: return
        val request = pendingOpen ?: return
        val generation = openRequestGeneration
        val stateFuture = controller.sendCustomCommand(ImportedPlaybackCommands.state, android.os.Bundle.EMPTY)
        stateFuture.addListener(stateResult@{
            if (generation != openRequestGeneration || pendingOpen != request) return@stateResult
            val alreadyActive = runCatching { stateFuture.get() }.getOrNull()?.let { result ->
                result.resultCode == SessionResult.RESULT_SUCCESS &&
                    request.matches(
                        result.extras.getString(ImportedPlaybackCommands.BOOK_ID),
                        result.extras.getString(ImportedPlaybackCommands.AUDIOBOOK_MANIFEST)
                    )
            } == true
            if (alreadyActive) {
                pendingOpen = null
                refreshImportedState()
                return@stateResult
            }
            val openFuture = controller.sendCustomCommand(ImportedPlaybackCommands.openBook, android.os.Bundle().apply {
                putString(ImportedPlaybackCommands.BOOK_ID, request.bookId)
                putInt(ImportedPlaybackCommands.OFFSET, request.offset)
            })
            openFuture.addListener(openResult@{
                if (generation != openRequestGeneration || pendingOpen != request) return@openResult
                if (runCatching { openFuture.get() }.getOrNull()?.resultCode == SessionResult.RESULT_SUCCESS) {
                    pendingOpen = null
                    refreshImportedState()
                }
            }, mainExecutor)
        }, mainExecutor)
    }

    fun seekImportedCanonical(offset: Int, playAfterSeek: Boolean = false) {
        val bookId = observedBookId ?: return
        pendingImportedSeek = PendingImportedSeek(bookId, offset, playAfterSeek)
        dispatchPendingImportedSeekIfReady()
    }

    private fun dispatchPendingImportedSeekIfReady() {
        val request = pendingImportedSeek ?: return
        if (inFlightImportedSeek != null) return
        val state = _canonicalState.value ?: return
        if (state.bookId != request.bookId || state.sourceKind.isNullOrBlank()) return
        val controller = _controller.value ?: return
        inFlightImportedSeek = request
        val future = controller.sendCustomCommand(ImportedPlaybackCommands.seekCanonical, android.os.Bundle().apply {
            putInt(ImportedPlaybackCommands.OFFSET, request.offset)
            putBoolean(ImportedPlaybackCommands.PLAY_AFTER_SEEK, request.playAfterSeek)
        })
        future.addListener({
            val succeeded = runCatching { future.get().resultCode == SessionResult.RESULT_SUCCESS }.getOrDefault(false)
            val isCurrentRequest = pendingImportedSeek == request
            if (inFlightImportedSeek == request) inFlightImportedSeek = null
            if (succeeded && isCurrentRequest) {
                pendingImportedSeek = null
                refreshImportedState()
            }
            // A newer request may replace this one while it is in flight. A
            // failed current request remains queued for the next state refresh.
            if (!isCurrentRequest) dispatchPendingImportedSeekIfReady()
        }, mainExecutor)
    }

    fun previousSentence() {
        _controller.value?.sendCustomCommand(ImportedPlaybackCommands.previousSentence, android.os.Bundle.EMPTY)
    }

    fun selectImportedSource(sourceKind: String) {
        _sourceUiState.value = NarrationSourceUiState(switching = true)
        val future = _controller.value?.sendCustomCommand(
            ImportedPlaybackCommands.selectSource,
            android.os.Bundle().apply { putString(ImportedPlaybackCommands.SOURCE_KIND, sourceKind) }
        ) ?: run {
            _sourceUiState.value = NarrationSourceUiState(message = "Narration source unavailable")
            return
        }
        future.addListener({
            runCatching { future.get() }.onSuccess { result ->
                if (result.resultCode == SessionResult.RESULT_SUCCESS) {
                    _sourceUiState.value = NarrationSourceUiState()
                    refreshImportedState()
                    mainHandler.postDelayed(::refreshImportedState, SOURCE_SWITCH_REFRESH_DELAY_MS)
                } else {
                    _sourceUiState.value = NarrationSourceUiState(message = "Narration source unavailable")
                }
            }.onFailure {
                _sourceUiState.value = NarrationSourceUiState(message = "Narration source unavailable")
            }
        }, mainExecutor)
    }

    fun refreshOutput() {
        if (_outputChanging.value) return
        requestOutput(null)
    }

    fun selectSpeakerOutput(enabled: Boolean) {
        if (_outputChanging.value) return
        requestOutput(enabled)
    }

    private fun requestOutput(enabled: Boolean?) {
        val controller = _controller.value ?: return
        val generation = ++outputRequestGeneration
        if (enabled != null) _outputChanging.value = true
        val command = if (enabled == null) NarrationOutputCommands.get else NarrationOutputCommands.set
        val args = android.os.Bundle().apply {
            enabled?.let { putBoolean(NarrationOutputCommands.SPEAKER, it) }
        }
        val future = controller.sendCustomCommand(command, args)
        future.addListener({
            if (released.get() || generation != outputRequestGeneration) return@addListener
            try {
                val result = future.get()
                if (result.extras.containsKey(NarrationOutputCommands.SPEAKER)) {
                    _outputState.value = NarrationOutputState.fromBundle(result.extras)
                } else {
                    _outputState.value = _outputState.value.copy(message = "Audio output unavailable")
                }
            } catch (_: Exception) {
                _outputState.value = _outputState.value.copy(message = "Could not change audio output")
            } finally {
                _outputChanging.value = false
            }
        }, mainExecutor)
    }

    fun refreshImportedState() {
        val controller = _controller.value ?: return
        if (!importedStateRequestInFlight.compareAndSet(false, true)) {
            importedStateRefreshPending.set(true)
            return
        }
        val future = controller.sendCustomCommand(ImportedPlaybackCommands.state, android.os.Bundle.EMPTY)
        future.addListener({
            try { runCatching { future.get() }.onSuccess { result ->
                if (result.resultCode == SessionResult.RESULT_SUCCESS) {
                    val extras = result.extras
                    val expectedBookId = observedBookId ?: return@onSuccess
                    val stateBookId = extras.getString(ImportedPlaybackCommands.BOOK_ID).orEmpty()
                    if (stateBookId != expectedBookId) return@onSuccess
                    val start = extras.getInt(ImportedPlaybackCommands.HIGHLIGHT_START, -1)
                    val end = extras.getInt(ImportedPlaybackCommands.HIGHLIGHT_END, -1)
                    _importedState.value = ImportedPlaybackSnapshot(
                        extras.getLong(ImportedPlaybackCommands.GENERATION, -1),
                        extras.getInt(ImportedPlaybackCommands.OFFSET, 0),
                        if (start >= 0 && end > start) WordRange(start, end) else null,
                        extras.getBoolean(ImportedPlaybackCommands.READY),
                        extras.getBoolean(ImportedPlaybackCommands.PLAYING),
                        confirmedCanonicalOffset = extras.getInt(
                            ImportedPlaybackCommands.CONFIRMED_OFFSET,
                            extras.getInt(ImportedPlaybackCommands.OFFSET, 0)
                        ),
                        confirmedWordEnd = extras.getInt(
                            ImportedPlaybackCommands.CONFIRMED_WORD_END,
                            extras.getInt(ImportedPlaybackCommands.OFFSET, 0)
                        )
                    )
                    _canonicalState.value = CanonicalPlaybackSnapshot(
                        expectedBookId,
                        extras.getInt(ImportedPlaybackCommands.OFFSET, 0),
                        if (start >= 0 && end > start) WordRange(start, end) else null,
                        extras.getBoolean(ImportedPlaybackCommands.PLAYING),
                        extras.getInt(
                            ImportedPlaybackCommands.CONFIRMED_OFFSET,
                            extras.getInt(ImportedPlaybackCommands.OFFSET, 0)
                        ),
                        extras.getInt(
                            ImportedPlaybackCommands.CONFIRMED_WORD_END,
                            extras.getInt(ImportedPlaybackCommands.OFFSET, 0)
                        ),
                        extras.getString(ImportedPlaybackCommands.EDITION_ID)?.takeIf(String::isNotBlank),
                        extras.getString(ImportedPlaybackCommands.CANONICAL_SHA256)?.takeIf(String::isNotBlank),
                        extras.getString(ImportedPlaybackCommands.SOURCE_KIND)?.takeIf(String::isNotBlank),
                        extras.getBoolean(ImportedPlaybackCommands.ANDROID_NARRATOR_AVAILABLE),
                        extras.getBoolean(ImportedPlaybackCommands.AUDIOBOOK_AVAILABLE),
                        extras.getLong(ImportedPlaybackCommands.SEEK_SEQUENCE, 0)
                    )
                    dispatchPendingImportedSeekIfReady()
                }
            } } finally {
                importedStateRequestInFlight.set(false)
                if (importedStateRefreshPending.getAndSet(false)) mainHandler.post(::refreshImportedState)
            }
        }, mainExecutor)
    }

    private fun publishCanonicalState() {
        val controller = _controller.value ?: return
        val bookId = observedBookId ?: return
        if (bookId != SyntheticFixture.BOOK_ID) {
            refreshImportedState()
            return
        }
        if (controller.mediaItemCount == 0) return
        val index = controller.currentMediaItemIndex.coerceIn(SyntheticFixture.segments.indices)
        val segment = SyntheticFixture.segments[index]
        val duration = controller.duration.coerceAtLeast(0L)
        val offset = OffsetMapper.canonicalOffset(segment, controller.currentPosition, duration)
        _canonicalState.value = CanonicalPlaybackSnapshot(bookId, offset,
            OffsetMapper.estimatedWord(segment, controller.currentPosition, duration), controller.isPlaying)
    }

    fun checkpoint() {
        _controller.value?.sendCustomCommand(ProgressCommands.checkpoint, android.os.Bundle.EMPTY)
    }

    fun refreshVoices() {
        voiceRefreshGeneration++
        requestVoices(voiceRefreshGeneration, VOICE_REFRESH_ATTEMPTS)
    }

    private fun requestVoices(generation: Int, attemptsRemaining: Int) {
        val future = _controller.value?.sendCustomCommand(VoiceCommands.list, android.os.Bundle.EMPTY) ?: return
        future.addListener({
            runCatching { future.get() }.onSuccess { result ->
                if (generation != voiceRefreshGeneration) return@onSuccess
                val state = voiceState(result)
                _voiceState.value = state
                refreshImportedState()
                if (state.message == "Installed voices loading" && attemptsRemaining > 1) {
                    mainHandler.postDelayed({ requestVoices(generation, attemptsRemaining - 1) }, VOICE_REFRESH_DELAY_MS)
                }
            }
        }, mainExecutor)
    }

    fun selectVoice(identity: InstalledVoiceIdentity) = sendVoiceCommand(VoiceCommands.select, android.os.Bundle().apply {
        putString(VoiceCommands.ENGINE, identity.enginePackage)
        putString(VoiceCommands.NAME, identity.voiceName)
        putString(VoiceCommands.LOCALE, identity.localeTag)
    })

    fun previewVoice(identity: InstalledVoiceIdentity? = null) {
        _controller.value?.sendCustomCommand(VoiceCommands.preview, android.os.Bundle().apply {
            identity?.let {
                putString(VoiceCommands.ENGINE, it.enginePackage)
                putString(VoiceCommands.NAME, it.voiceName)
                putString(VoiceCommands.LOCALE, it.localeTag)
            }
        })
    }

    private fun sendVoiceCommand(command: androidx.media3.session.SessionCommand, args: android.os.Bundle) {
        val future = _controller.value?.sendCustomCommand(command, args) ?: return
        future.addListener({ runCatching { future.get() }.onSuccess { result ->
            _voiceState.value = voiceState(result)
        } }, mainExecutor)
    }

    private fun voiceState(result: SessionResult): InstalledVoiceUiState {
        val values = result.extras.getStringArrayList(VoiceCommands.VOICES).orEmpty().mapNotNull(::parseVoiceIdentity)
        return InstalledVoiceUiState(
            values,
            parseVoiceIdentity(result.extras.getString(VoiceCommands.SELECTED)),
            result.extras.getString(VoiceCommands.MESSAGE).orEmpty().ifBlank { "Installed voice unavailable" }
        )
    }

    private fun parseVoiceIdentity(value: String?): InstalledVoiceIdentity? {
        val parts = value?.split('\n') ?: return null
        return if (parts.size == 3) runCatching { InstalledVoiceIdentity(parts[0], parts[1], parts[2]) }.getOrNull() else null
    }

    fun readerBack(onComplete: (Boolean) -> Unit) {
        val controller = _controller.value ?: return onComplete(false)
        val future = controller.sendCustomCommand(ProgressCommands.readerBack, android.os.Bundle.EMPTY)
        future.addListener({
            val success = runCatching { future.get().resultCode == SessionResult.RESULT_SUCCESS }.getOrDefault(false)
            onComplete(success)
        }, mainExecutor)
    }

    override fun onCleared() {
        voiceRefreshGeneration++
        pendingImportedSeek = null
        inFlightImportedSeek = null
        mainHandler.removeCallbacks(activeTick)
        _controller.value?.removeListener(listener)
        _controller.value = null
        if (released.compareAndSet(false, true)) controllerFuture?.let(PlaybackConnection::release)
        super.onCleared()
    }

    companion object {
        private const val ACTIVE_TICK_MS = 250L
        private const val VOICE_REFRESH_ATTEMPTS = 6
        private const val VOICE_REFRESH_DELAY_MS = 400L
        private const val SOURCE_SWITCH_REFRESH_DELAY_MS = 500L
    }

    // The service outlives the reader. A replacement recording or cue index can
    // belong to the same edition while the old player is still paused in memory.
    internal data class PendingOpen(val bookId: String, val offset: Int, val audiobookManifest: String?) {
        fun matches(activeBookId: String?, activeManifest: String?) =
            bookId == activeBookId && audiobookManifest == activeManifest
    }
    private data class PendingImportedSeek(val bookId: String, val offset: Int, val playAfterSeek: Boolean)
}
