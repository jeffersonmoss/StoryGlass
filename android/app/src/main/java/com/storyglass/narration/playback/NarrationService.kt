package com.storyglass.narration.playback

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioManager
import android.media.AudioFocusRequest
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.view.KeyEvent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.annotation.OptIn
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.PlaybackException
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.CommandButton
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionError
import androidx.media3.session.SessionResult
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import com.storyglass.narration.R
import com.storyglass.narration.diagnostics.MediaCommandTrace
import com.storyglass.narration.caption.CaptionActivity
import com.storyglass.narration.bundle.AskAvailabilityAuthority
import com.storyglass.narration.bundle.BuildVariantTrustedSignerCatalog
import com.storyglass.narration.bundle.StoryBundleRepository
import com.storyglass.narration.audiobook.AudiobookRepository
import com.storyglass.narration.cache.InternalAudioCache
import com.storyglass.narration.chat.ChatNotifications
import com.storyglass.narration.chat.ChatPreferences
import com.storyglass.narration.chat.AndroidSpeechSession
import com.storyglass.narration.chat.AskVoiceEvent
import com.storyglass.narration.chat.AskVoiceFailure
import com.storyglass.narration.chat.ConversationKey
import com.storyglass.narration.chat.LockScreenAskRetention
import com.storyglass.narration.chat.NormalizedAnswer
import com.storyglass.narration.chat.PendingAskEnvelope
import com.storyglass.narration.chat.PendingAskState
import com.storyglass.narration.chat.PendingAskStore
import com.storyglass.narration.chat.SpoilerMode
import com.storyglass.narration.chat.SyntheticEdition
import com.storyglass.narration.chat.TextNormalizer
import com.storyglass.narration.core.OffsetMapper
import com.storyglass.narration.core.SyntheticFixture
import com.storyglass.narration.importer.EpubImportCoordinator
import com.storyglass.narration.importer.EstimatedPageIndex
import com.storyglass.narration.importer.PageIndex
import com.storyglass.narration.models.ModelRegistry
import com.storyglass.narration.persistence.LibraryRepository
import com.storyglass.narration.persistence.narrationResumeOffset
import com.storyglass.narration.persistence.StoryGlassDatabase
import com.storyglass.narration.playback.imported.ImportedNarrationEngine
import com.storyglass.narration.playback.imported.ImportedChunker
import com.storyglass.narration.playback.imported.AttachedAudiobookEngine
import com.storyglass.narration.playback.imported.AttachedAudioResumeStore
import com.storyglass.narration.playback.imported.CanonicalNarrationEngine
import com.storyglass.narration.playback.imported.ImportedPlaybackCommands
import com.storyglass.narration.playback.imported.NarrationSourcePreferenceStore
import com.storyglass.narration.playback.imported.NarrationSourceSelection
import com.storyglass.narration.playback.imported.shouldCheckpointAttachedAudio
import com.storyglass.narration.playback.progress.ProgressCheckpoint
import com.storyglass.narration.playback.progress.ProgressCommands
import com.storyglass.narration.playback.sentence.PreviousSentenceChain
import com.storyglass.narration.playback.sentence.SentenceBoundaryIndex
import com.storyglass.narration.settings.SpeedStore
import com.storyglass.narration.settings.CredentialStore
import com.storyglass.narration.settings.LockScreenAskConsentStore
import com.storyglass.narration.providers.PocketAskRuntimeFactory
import com.storyglass.narration.providers.ProviderPipelineException
import com.storyglass.narration.voice.InstalledVoiceBackend
import com.storyglass.narration.voice.InstalledVoiceCatalog
import com.storyglass.narration.voice.InstalledVoiceDescriptor
import com.storyglass.narration.voice.InstalledVoiceIdentity
import com.storyglass.narration.voice.VoiceCommands
import com.storyglass.narration.voice.VoiceCoordinator
import com.storyglass.narration.voice.VoiceSelectionResult
import com.storyglass.narration.voice.VoiceSelectionStore
import com.storyglass.narration.voice.VoiceRoleContract
import kotlinx.coroutines.runBlocking
import java.util.UUID
import java.util.concurrent.Future
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong

@OptIn(UnstableApi::class)
class NarrationService : MediaSessionService() {
    private lateinit var player: ExoPlayer
    private lateinit var sessionPlayer: PocketCommandPlayer
    private lateinit var session: MediaSession
    private var tts: TextToSpeech? = null
    @Volatile private var ttsReady = false
    private var ttsInitialized = false
    private var waitingForVoice = false
    private lateinit var cache: InternalAudioCache
    private lateinit var repository: LibraryRepository
    private lateinit var importer: EpubImportCoordinator
    private lateinit var audiobooks: AudiobookRepository
    private val mainHandler = Handler(Looper.getMainLooper())
    private val lifecycleGate = ServiceLifecycleGate()
    private lateinit var progress: ProgressCheckpoint
    private var narrationAdvancing = false
    private var activeBookId: String? = null
    private var activeBookTitle = ""
    private var activeLength = 0
    private var source = Source.NONE
    private var importedEngine: CanonicalNarrationEngine? = null
    private var lastObservedCanonicalOffset = 0
    private var applyingCanonicalNavigation = false
    private var sourceGeneration = 0L
    @Volatile private var seekSequence = 0L
    @Volatile private var userCommandRevision = 0L
    @Volatile private var navigationCommandRevision = 0L
    private var readAheadNavigationPending = false
    private var pendingActivation: Activation? = null
    private val activationRequests = ActivationRequestGate<Activation>()
    private var pendingSyntheticOffset = -1
    private lateinit var voiceStore: VoiceSelectionStore
    private lateinit var voiceCoordinator: VoiceCoordinator
    private lateinit var sourcePreferenceStore: NarrationSourcePreferenceStore
    private lateinit var attachedAudioResumeStore: AttachedAudioResumeStore
    private var attachedAudioResumeWriteBlocked = false
    private var lastAttachedResumeAtMs: Long? = null
    private var installedVoices: List<InstalledVoiceDescriptor> = emptyList()
    private var voiceMessage = "Installed voices loading"
    private val previousSentenceChain = PreviousSentenceChain()
    private var sentenceIndex: SentenceBoundaryIndex? = null
    private var activeCanonicalText: String? = null
    private var activePageIndex: PageIndex? = null
    private var lockScreenExcerpt = ""
    private var activeAudiobookManifest: String? = null
    private var screenOnReceiverRegistered = false
    private val screenOnReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == Intent.ACTION_SCREEN_ON) {
                traceMediaCommand(MediaCommandTrace.Kind.SCREEN_ON)
                snapshotLockScreenExcerpt()
                requestCaptionSnapshot()
            }
        }
    }
    private var noisyReceiverRegistered = false
    private val noisyReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) {
                traceMediaCommand(MediaCommandTrace.Kind.NOISY_AUDIO)
                if (!narrationOutput.prefersSpeaker()) narrationAudioFocus.cancelResume()
                cancelPocketAsk(resume = false)
            }
        }
    }
    private val pocketAsk = PocketAskStateOwner()
    private val pocketOperationIds = AtomicLong()
    private lateinit var pocketCues: PocketAskCues
    private lateinit var pocketAnswerSpeaker: PocketAnswerSpeaker
    private lateinit var pocketCommunicationRoute: PocketCommunicationRoute
    private lateinit var audioManager: AudioManager
    private lateinit var narrationAudioFocus: NarrationAudioFocus
    private lateinit var narrationOutput: NarrationOutputRoute
    private lateinit var mediaCommandTrace: MediaCommandTrace
    private var captureDiagnostics: NarrationCaptureDiagnostics? = null
    private var diagnosticRecordingCount = -1
    private lateinit var powerManager: PowerManager
    private lateinit var pocketAudioFocus: AudioFocusRequest
    private var pocketSpeech: AndroidSpeechSession? = null
    private var pocketDispatch: Future<*>? = null
    private val pocketNetworkExecutor: ExecutorService = Executors.newSingleThreadExecutor()
    private var pendingAskJobId: String? = null
    private var pendingResumption: SettableFuture<MediaSession.MediaItemsWithStartPosition>? = null
    private var pendingResumptionRevision = -1L
    private var captionRevision = 0L
    private var lastCaptionPublishAtMs = Long.MIN_VALUE
    private val captionPublish = Runnable { publishCaptionSnapshotNow(requireSubscriber = true) }
    private var pocketWatchdog: Runnable? = null
    private var pocketFinalizationWatchdog: Runnable? = null
    private var pocketReadyExpiry: Runnable? = null
    private val playbackResumptionTimeout = Runnable {
        abortPendingPlaybackResumption("Narration restore timed out")
    }
    private val coldMediaStartTimeout = Runnable {
        if (player.mediaItemCount == 0 && pendingResumption == null) {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        }
    }
    private val progressPoll = object : Runnable {
        override fun run() {
            if (lifecycleGate.permit() == null) return
            if (!player.isPlaying) return
            observeProgress(final = false)
            persistAttachedAudioResume(force = false)
            requestCaptionSnapshot()
            mainHandler.postDelayed(this, 500L)
        }
    }

    override fun onCreate() {
        super.onCreate()
        setMediaNotificationProvider(
            StoryGlassMediaNotificationProvider(this) { lockScreenExcerpt }
        )
        ContextCompat.registerReceiver(
            this,
            screenOnReceiver,
            IntentFilter(Intent.ACTION_SCREEN_ON),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        screenOnReceiverRegistered = true
        ContextCompat.registerReceiver(
            this,
            noisyReceiver,
            IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        noisyReceiverRegistered = true
        val dao = StoryGlassDatabase.get(this).storyGlassDao()
        repository = LibraryRepository(dao,
            readingStart = com.storyglass.narration.importer.ReadingStartStore(this)::firstOpenOffset)
        importer = EpubImportCoordinator(this, dao)
        audiobooks = AudiobookRepository(this, dao)
        cache = InternalAudioCache(this)
        voiceStore = VoiceSelectionStore(this)
        sourcePreferenceStore = NarrationSourcePreferenceStore(this)
        attachedAudioResumeStore = AttachedAudioResumeStore(this)
        mediaCommandTrace = MediaCommandTrace.create(this)
        pocketCues = PocketAskCues()
        pocketAnswerSpeaker = PocketAnswerSpeaker(this)
        audioManager = getSystemService(AudioManager::class.java)
        narrationAudioFocus = NarrationAudioFocus(audioManager, mainHandler,
            playbackRequested = { player.playWhenReady || pendingActivation?.playAfterLoad == true ||
                importedEngine?.pendingPlayRequested() == true },
            pause = {
                tracePause(MediaCommandTrace.PauseReason.AUDIO_FOCUS)
                userCommandRevision++
                abortPendingPlaybackResumption("Restore cancelled by audio interruption")
                cancelPocketAsk(resume = false)
                pendingActivation?.playAfterLoad = false
                importedEngine?.cancelPendingPlay()
                player.pause()
                observeProgress(final = true)
            },
            resume = {
                pendingActivation?.playAfterLoad = true
                (importedEngine as? ImportedNarrationEngine)?.retryMissingAudio()
                player.play()
            },
            onFocusChange = { traceMediaCommand(MediaCommandTrace.Kind.FOCUS_CHANGE, parameter = it) },
            onResumeCancelled = {
                // The player is already paused, so it may not send Media3 another state change.
                if (!player.playWhenReady && isSessionAdded(session)) onUpdateNotification(session, false)
            },
            ownsCommunicationMode = { pocketCommunicationRoute.ownsCommunicationMode },
            onAudioModeChange = { traceMediaCommand(MediaCommandTrace.Kind.AUDIO_MODE_CHANGED, parameter = it) })
        powerManager = getSystemService(PowerManager::class.java)
        pocketCommunicationRoute = PocketCommunicationRoute(this, audioManager, mainHandler)
        ServiceCaptionState.bindRefresh {
            mainHandler.post { publishCaptionSnapshotNow(requireSubscriber = false) }
        }
        pocketAudioFocus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
            .setAudioAttributes(
                android.media.AudioAttributes.Builder()
                    .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                    .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .setOnAudioFocusChangeListener { change ->
                if (change == AudioManager.AUDIOFOCUS_LOSS ||
                    change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT ||
                    change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK) {
                    mainHandler.post { cancelPocketAsk(resume = false) }
                }
            }
            .build()
        progress = ProgressCheckpoint { position ->
            val permit = lifecycleGate.permit() ?: return@ProgressCheckpoint
            lifecycleGate.submit(permit) { runBlocking {
                repository.checkpointPlaybackPosition(position.bookId, position.readingOffset,
                    position.confirmedOffset, position.narrationAdvancing, position.observedAtEpochMs)
            } }
        }
        val servicePermit = requireNotNull(lifecycleGate.permit())
        player = ExoPlayer.Builder(this)
            .setSeekBackIncrementMs(-HeadsetSkipPolicy.BACK.fallbackMs)
            .setSeekForwardIncrementMs(HeadsetSkipPolicy.FORWARD.fallbackMs)
            .build().apply {
            // The service owns focus so loss cancels deferred Play as well as pausing the clock.
            setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_SPEECH).build(), false)
            setWakeMode(C.WAKE_MODE_LOCAL)
            setPlaybackSpeed(SpeedStore(this@NarrationService).loadMultiplier())
            addListener(object : Player.Listener {
                override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                    if (!lifecycleGate.accepts(servicePermit)) return
                    traceMediaCommand(MediaCommandTrace.Kind.PLAY_WHEN_READY, parameter = reason)
                    if (playWhenReady) {
                        permitNarrationPlayback()
                    }
                }
                override fun onIsPlayingChanged(isPlaying: Boolean) {
                    if (!lifecycleGate.accepts(servicePermit)) return
                    traceMediaCommand(MediaCommandTrace.Kind.PLAYING_CHANGED)
                    mainHandler.removeCallbacks(progressPoll)
                    if (isPlaying && !permitNarrationPlayback()) return
                    if (isPlaying) {
                        narrationAdvancing = true
                        ensurePlaybackSession()
                        observeProgress(final = true)
                        mainHandler.post(progressPoll)
                    } else {
                        persistAttachedAudioResume(force = true)
                        observeProgress(final = true)
                        narrationAdvancing = false
                        snapshotLockScreenExcerpt()
                    }
                    requestCaptionSnapshot()
                }
                override fun onPlaybackSuppressionReasonChanged(playbackSuppressionReason: Int) {
                    if (!lifecycleGate.accepts(servicePermit)) return
                    traceMediaCommand(MediaCommandTrace.Kind.SUPPRESSION_CHANGED, parameter = playbackSuppressionReason)
                }
                override fun onPlayerError(error: PlaybackException) {
                    if (!lifecycleGate.accepts(servicePermit)) return
                    traceMediaCommand(MediaCommandTrace.Kind.PLAYER_ERROR, parameter = error.errorCode)
                }
                override fun onTimelineChanged(timeline: Timeline, reason: Int) {
                    if (!lifecycleGate.accepts(servicePermit)) return
                    traceMediaCommand(MediaCommandTrace.Kind.TIMELINE_CHANGED, parameter = reason)
                    (importedEngine as? ImportedNarrationEngine)?.onTimelineUpdated()
                }
                override fun onPlaybackStateChanged(playbackState: Int) {
                    if (!lifecycleGate.accepts(servicePermit)) return
                    traceMediaCommand(MediaCommandTrace.Kind.PLAYBACK_STATE)
                    importedEngine?.onPlaybackStateChanged(playbackState)
                    if (source == Source.SYNTHETIC && playbackState == Player.STATE_READY && pendingSyntheticOffset >= 0) {
                        val index = OffsetMapper.segmentForCanonical(pendingSyntheticOffset, SyntheticFixture.segments)
                        val position = OffsetMapper.positionForCanonical(pendingSyntheticOffset, SyntheticFixture.segments[index], player.duration)
                        pendingSyntheticOffset = -1
                        player.seekTo(index, position)
                    }
                    if (playbackState == Player.STATE_READY && !player.playWhenReady) {
                        // A paused cross-track skip may have been buffering when it was requested.
                        // Keep the physical time as well as the last confirmed spoiler boundary.
                        persistAttachedAudioResume(force = true)
                        snapshotLockScreenExcerpt()
                    }
                    if (playbackState == Player.STATE_READY) completePendingPlaybackResumption()
                    if (playbackState == Player.STATE_ENDED) {
                        persistAttachedAudioResume(force = true)
                        observeProgress(final = true)
                        if (PlaybackCompletionPolicy.endsReadingSession(
                                importedEngine?.identity?.sourceKind,
                                currentConfirmedOffset(),
                                activeLength
                            )) {
                            endCurrentSession()
                        }
                    }
                    requestCaptionSnapshot()
                }
                override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                    if (!lifecycleGate.accepts(servicePermit)) return
                    traceMediaCommand(MediaCommandTrace.Kind.ITEM_TRANSITION, parameter = reason)
                    observeProgress(final = true)
                    if (reason != Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED) {
                        importedEngine?.onMediaItemTransition(reason)
                        if (!player.playWhenReady && lockScreenExcerpt.isNotBlank()) {
                            LockScreenNarrationMetadata.updateCurrent(player, lockScreenExcerpt)
                        }
                    }
                    requestCaptionSnapshot()
                }
                override fun onPositionDiscontinuity(
                    oldPosition: Player.PositionInfo,
                    newPosition: Player.PositionInfo,
                    reason: Int
                ) {
                    if (!lifecycleGate.accepts(servicePermit)) return
                    traceMediaCommand(MediaCommandTrace.Kind.POSITION_CHANGED, parameter = reason)
                    if (reason == Player.DISCONTINUITY_REASON_SEEK ||
                        reason == Player.DISCONTINUITY_REASON_SEEK_ADJUSTMENT) {
                        seekSequence++
                    }
                    importedEngine?.onPositionDiscontinuity(reason)
                    observeProgress(final = true)
                    if (!player.playWhenReady) snapshotLockScreenExcerpt()
                    requestCaptionSnapshot()
                }
            })
        }
        narrationOutput = NarrationOutputRoute(this, audioManager, mainHandler, player::setPreferredAudioDevice,
            onDevicesChanged = { traceMediaCommand(MediaCommandTrace.Kind.OUTPUT_DEVICES_CHANGED, parameter = it) })
        narrationOutput.start()
        traceMediaCommand(MediaCommandTrace.Kind.SERVICE_CREATED)
        if (mediaCommandTrace.isCapturing()) {
            captureDiagnostics = NarrationCaptureDiagnostics(audioManager, mainHandler) { count ->
                diagnosticRecordingCount = count
                traceMediaCommand(MediaCommandTrace.Kind.RECORDING_CHANGED, parameter = count)
            }.also { it.start() }
        }
        sessionPlayer = PocketCommandPlayer(player, mediaCommandOwner())
        val captionIntent = PendingIntent.getActivity(this, 0,
            Intent(this, CaptionActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        session = MediaSession.Builder(this, sessionPlayer)
            .setCallback(sessionCallback())
            .setSessionActivity(captionIntent)
            .build()
        session.setCustomLayout(listOf(CommandButton.Builder(CommandButton.ICON_UNDEFINED)
            .setDisplayName("Ask StoryGlass").setIconResId(R.drawable.ic_ask).setSessionCommand(AskCommand.command).build()))
        narrationAudioFocus.startMonitoringAudioMode()
        tts = TextToSpeech(this) { status ->
            postIfOpen(servicePermit) {
                ttsInitialized = true
                if (status == TextToSpeech.SUCCESS) configureInstalledVoices(servicePermit)
                if (waitingForVoice && !ttsReady) failPendingPlaybackResumption("Android voice unavailable")
            }
        }
        val restoreGeneration = sourceGeneration
        lifecycleGate.submit(servicePermit) {
            runBlocking {
                repository.retireSyntheticFixture()
                repository.restore().book?.let { book ->
                    postIfOpen(servicePermit) {
                        // A delayed database restore must not replace a newer explicit activation.
                        if (restoreGeneration == sourceGeneration && activeBookId == null && pendingActivation == null) {
                            requestActivation(Activation(book.bookId, book.narrationResumeOffset))
                        }
                    }
                }
            }
        }
    }

    override fun onUpdateNotification(mediaSession: MediaSession, startInForegroundRequired: Boolean) {
        // Media3 1.5 drops foreground status on Pause. A transient focus loss pauses the
        // narration clock, but the running service must survive to receive focus gain.
        if (keepForegroundForFocusInterruption()) return
        super.onUpdateNotification(mediaSession, startInForegroundRequired)
        if (pocketAsk.snapshot().phase in MICROPHONE_PHASES) {
            mainHandler.post(::promotePocketMicrophoneForeground)
        }
    }

    private fun keepForegroundForFocusInterruption(): Boolean =
        narrationAudioFocus.awaitingFocusToResume && isPlaybackOngoing() &&
            (player.playbackState == Player.STATE_READY || player.playbackState == Player.STATE_BUFFERING)

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == Intent.ACTION_MEDIA_BUTTON && player.mediaItemCount == 0) {
            promotePlaybackLoadingForeground()
            mainHandler.removeCallbacks(coldMediaStartTimeout)
            mainHandler.postDelayed(coldMediaStartTimeout, PLAYBACK_RESUMPTION_TIMEOUT_MS)
        }
        return super.onStartCommand(intent, flags, startId)
    }

    private fun promotePocketMicrophoneForeground() {
        if (pocketAsk.snapshot().phase !in MICROPHONE_PHASES) return
        val manager = getSystemService(NotificationManager::class.java)
        val notification = manager.activeNotifications
            .firstOrNull { it.id == DefaultMediaNotificationProvider.DEFAULT_NOTIFICATION_ID }
            ?.notification ?: run {
                manager.createNotificationChannel(
                    NotificationChannel(
                        DefaultMediaNotificationProvider.DEFAULT_CHANNEL_ID,
                        "StoryGlass playback",
                        NotificationManager.IMPORTANCE_LOW
                    )
                )
                NotificationCompat.Builder(this, DefaultMediaNotificationProvider.DEFAULT_CHANNEL_ID)
                    .setSmallIcon(R.drawable.ic_ask)
                    .setContentTitle("StoryGlass")
                    .setContentText("Listening for one question")
                    .setOngoing(true)
                    .setCategory(NotificationCompat.CATEGORY_SERVICE)
                    .build()
            }
        val operationId = pocketAsk.snapshot().frozen?.operationId ?: return
        try {
            ServiceCompat.startForeground(
                this,
                DefaultMediaNotificationProvider.DEFAULT_NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK or
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            )
        } catch (_: IllegalStateException) {
            // Foreground starts disallowed by Android are reported as IllegalStateException.
            failPocketAsk(operationId, AskVoiceFailure.OTHER, resume = true)
        } catch (_: SecurityException) {
            failPocketAsk(operationId, AskVoiceFailure.OTHER, resume = true)
        }
    }

    private fun configureInstalledVoices(permit: ServiceLifecycleGate.Permit) {
        if (!lifecycleGate.accepts(permit)) return
        val engine = tts ?: return
        installedVoices = InstalledVoiceCatalog.from(engine)
        voiceCoordinator = VoiceCoordinator(voiceStore, voiceBackend())
        var saved = voiceStore.load()
        if (voiceStore.loadRoles() == null) {
            VoiceRoleContract.eligible(installedVoices)?.let { roles ->
                val nativePrimary = engine.voices.orEmpty().firstOrNull {
                    it.name == roles.primary.voiceName && it.locale.toLanguageTag().equals(roles.primary.localeTag, true) && !it.isNetworkConnectionRequired
                }
                if (nativePrimary != null && engine.setVoice(nativePrimary) == TextToSpeech.SUCCESS && engine.voice?.name == roles.primary.voiceName) {
                    voiceStore.saveRoles(roles)
                    voiceStore.saveAccepted(roles.primary)
                    saved = roles.primary
                }
            }
        }
        val descriptor = saved?.let { wanted -> installedVoices.firstOrNull { it.identity == wanted } }
        val voice = descriptor?.let { chosen -> engine.voices.orEmpty().firstOrNull {
            it.name == chosen.identity.voiceName && it.locale.toLanguageTag() == chosen.identity.localeTag && !it.isNetworkConnectionRequired
        } }
        if (descriptor == null || voice == null || engine.setVoice(voice) != TextToSpeech.SUCCESS) {
            ttsReady = false
            voiceMessage = if (saved == null) "Exact primary and liked backup voices are required" else "Saved installed voice is unavailable; choose another voice"
            return
        }
        ttsReady = true
        voiceMessage = "Installed voice ready"
        pendingActivation?.also(::requestActivation)
    }

    private fun voiceBackend() = object : InstalledVoiceBackend {
        override fun confirmedOffsetAndPause(): Int {
            val offset = currentConfirmedOffset()
            if (lifecycleGate.permit() == null) return offset
            tracePause(MediaCommandTrace.PauseReason.VOICE_SELECTION)
            player.pause(); sourceGeneration++; tts?.stop(); importedEngine?.destroy(); importedEngine = null
            return offset
        }
        override fun accept(identity: InstalledVoiceIdentity): Boolean {
            if (lifecycleGate.permit() == null) return false
            val engine = tts ?: return false
            if (identity.enginePackage != engine.defaultEngine) {
                return false
            }
            val descriptor = installedVoices.firstOrNull { it.identity == identity } ?: return false
            val voice = engine.voices.orEmpty().firstOrNull {
                it.name == descriptor.identity.voiceName && it.locale.toLanguageTag() == identity.localeTag && !it.isNetworkConnectionRequired
            } ?: return false
            return engine.setVoice(voice) == TextToSpeech.SUCCESS && engine.voice?.name == identity.voiceName
        }
        override fun rebuildPausedAt(confirmedOffset: Int) {
            if (lifecycleGate.permit() == null) return
            activeBookId?.let { requestActivation(Activation(it, confirmedOffset)) }
        }
        override fun previewGenerated(identity: InstalledVoiceIdentity?, phrase: String, completion: () -> Unit): Boolean {
            val permit = lifecycleGate.permit() ?: return false
            val engine = tts ?: return false
            val restore = currentVoiceIdentity()
            if (identity != null && !accept(identity)) return false
            val previewGeneration = ++sourceGeneration
            val previewId = "generated-installed-preview-$previewGeneration"
            engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) = Unit
                override fun onDone(utteranceId: String?) { if (utteranceId == previewId) postIfOpen(permit) {
                    if (previewGeneration == sourceGeneration) { restore?.let(::accept); completion() }
                } }
                @Deprecated("Deprecated in Java") override fun onError(utteranceId: String?) { if (utteranceId == previewId) postIfOpen(permit) {
                    if (previewGeneration == sourceGeneration) { restore?.let(::accept); completion() }
                } }
                override fun onError(utteranceId: String?, errorCode: Int) { if (utteranceId == previewId) postIfOpen(permit) {
                    if (previewGeneration == sourceGeneration) { restore?.let(::accept); completion() }
                } }
            })
            val accepted = engine.speak(phrase, TextToSpeech.QUEUE_FLUSH, Bundle(), previewId) == TextToSpeech.SUCCESS
            if (!accepted) restore?.let(::accept)
            return accepted
        }
    }

    private fun handleVoiceSelection(args: Bundle): ListenableFuture<SessionResult> {
        if (lifecycleGate.permit() == null) return closedResult()
        userCommandRevision++
        cancelPocketAsk(resume = false)
        if (!::voiceCoordinator.isInitialized) return Futures.immediateFuture(SessionResult(SessionError.ERROR_INVALID_STATE))
        val identity = runCatching { InstalledVoiceIdentity(
            args.getString(VoiceCommands.ENGINE).orEmpty(), args.getString(VoiceCommands.NAME).orEmpty(), args.getString(VoiceCommands.LOCALE).orEmpty()
        ) }.getOrNull() ?: return Futures.immediateFuture(SessionResult(SessionError.ERROR_BAD_VALUE))
        return when (val result = voiceCoordinator.select(identity)) {
            is VoiceSelectionResult.Accepted -> {
                ttsReady = true; voiceMessage = "Installed voice selected"
                pendingActivation?.also(::requestActivation)
                Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS, voiceBundle()))
            }
            is VoiceSelectionResult.Unavailable -> {
                voiceMessage = result.message
                Futures.immediateFuture(SessionResult(SessionError.ERROR_INVALID_STATE, voiceBundle()))
            }
        }
    }

    private fun handleVoicePreview(args: Bundle): ListenableFuture<SessionResult> {
        if (lifecycleGate.permit() == null) return closedResult()
        userCommandRevision++
        cancelPocketAsk(resume = false)
        val identity = args.getString(VoiceCommands.NAME)?.let {
            runCatching { InstalledVoiceIdentity(
                args.getString(VoiceCommands.ENGINE).orEmpty(), it, args.getString(VoiceCommands.LOCALE).orEmpty()
            ) }.getOrNull()
        }
        return if (::voiceCoordinator.isInitialized && voiceCoordinator.preview(identity)) Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
        else Futures.immediateFuture(SessionResult(SessionError.ERROR_INVALID_STATE))
    }

    private fun voiceBundle() = Bundle().apply {
        putStringArrayList(VoiceCommands.VOICES, ArrayList(installedVoices.map { it.identity.stableKey }))
        putString(VoiceCommands.SELECTED, tts?.voice?.let { current -> installedVoices.firstOrNull { it.identity.voiceName == current.name }?.identity?.stableKey }.orEmpty())
        putString(VoiceCommands.MESSAGE, voiceMessage)
    }

    private fun permitNarrationPlayback(): Boolean {
        val permitted = narrationAudioFocus.permitPlayback()
        traceMediaCommand(MediaCommandTrace.Kind.FOCUS_GATE, parameter = if (permitted) 1 else 0)
        if (!permitted) {
            tracePause(MediaCommandTrace.PauseReason.FOCUS_DENIED)
            pendingActivation?.playAfterLoad = false
            importedEngine?.cancelPendingPlay()
            player.pause()
        }
        return permitted
    }

    private fun tracePause(reason: MediaCommandTrace.PauseReason) =
        traceMediaCommand(MediaCommandTrace.Kind.INTERNAL_PAUSE, parameter = reason.ordinal)

    private fun traceMediaCommand(
        kind: MediaCommandTrace.Kind, key: KeyEvent? = null, parameter: Int = 0,
        controller: MediaSession.ControllerInfo? = null, diagnosticError: Int? = null
    ) {
        if (!::player.isInitialized || !::mediaCommandTrace.isInitialized || !mediaCommandTrace.isCapturing()) return
        // Diagnostics must never change the result of a transport command, even at teardown.
        runCatching {
        val event = MediaCommandTrace.Event(
            kind = kind, observedAtEpochMs = System.currentTimeMillis(), uptimeMs = SystemClock.uptimeMillis(),
            playWhenReady = player.playWhenReady, playing = player.isPlaying, playbackState = player.playbackState,
            speakerPreferred = ::narrationOutput.isInitialized && narrationOutput.prefersSpeaker(),
            parameter = parameter, keyCode = key?.keyCode ?: -1, keyAction = key?.action ?: -1,
            keyRepeat = key?.repeatCount ?: 0, keyFlags = key?.flags ?: 0, keySource = key?.source ?: 0,
            keyDeviceId = key?.deviceId ?: -1, keyDownTimeMs = key?.downTime ?: -1,
            keyEventTimeMs = key?.eventTime ?: -1,
            positionMs = player.currentPosition, itemIndex = player.currentMediaItemIndex,
            processId = android.os.Process.myPid(),
            sourceKind = when (importedEngine?.identity?.sourceKind) {
                CanonicalNarrationEngine.SOURCE_ATTACHED_AUDIOBOOK -> 1
                CanonicalNarrationEngine.SOURCE_GENERATED_TTS -> 2
                else -> if (source == Source.SYNTHETIC) 3 else 0
            },
            sourceGeneration = sourceGeneration, canonicalOffset = lastObservedCanonicalOffset,
            mediaItemCount = player.mediaItemCount, bufferedMs = player.totalBufferedDuration,
            durationMs = player.duration, suppressionReason = player.playbackSuppressionReason,
            pendingPlay = importedEngine?.pendingPlayRequested() == true,
            pendingActivationPlay = pendingActivation?.playAfterLoad == true,
            pendingRestore = pendingResumption != null, speed = player.playbackParameters.speed,
            errorCode = diagnosticError ?: player.playerError?.errorCode ?: 0,
            controllerUid = controller?.uid ?: -1, controllerPackage = controller?.packageName.orEmpty(),
            recordingCount = diagnosticRecordingCount,
            audioMode = runCatching { audioManager.mode }.getOrDefault(-1),
            musicMuted = runCatching { if (audioManager.isStreamMute(AudioManager.STREAM_MUSIC)) 1 else 0 }.getOrDefault(-1),
            musicVolume = runCatching { audioManager.getStreamVolume(AudioManager.STREAM_MUSIC) }.getOrDefault(-1),
            editionId = importedEngine?.identity?.editionId.orEmpty()
        )
        mediaCommandTrace.enqueue(event)
        }
    }

    private fun mediaCommandOwner() = object : PocketMediaCommandOwner {
        override fun requestPlay() {
            traceMediaCommand(MediaCommandTrace.Kind.PLAY_REQUEST)
            narrationAudioFocus.userPlay()
            handleReadAheadAction(resume = true) {
                pendingActivation?.playAfterLoad = true
                (importedEngine as? ImportedNarrationEngine)?.retryMissingAudio()
                player.play()
                Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
            }
        }

        override fun requestPause() {
            traceMediaCommand(MediaCommandTrace.Kind.PAUSE_REQUEST)
            narrationAudioFocus.userPause()
            importedEngine?.cancelPendingPlay()
            userCommandRevision++
            abortPendingPlaybackResumption("Restore cancelled by Pause")
            cancelPocketAsk(resume = false)
            pendingActivation?.playAfterLoad = false
            persistAttachedAudioResume(force = true)
            player.pause()
            observeProgress(final = true)
        }

        override fun requestStop() {
            traceMediaCommand(MediaCommandTrace.Kind.STOP_REQUEST)
            narrationAudioFocus.userPause()
            importedEngine?.cancelPendingPlay()
            userCommandRevision++
            abortPendingPlaybackResumption("Restore cancelled by Stop")
            cancelPocketAsk(resume = false)
            pendingActivation?.playAfterLoad = false
            persistAttachedAudioResume(force = true)
            observeProgress(final = true)
            endCurrentSession()
            player.pause()
            player.stop()
        }

        override fun requestRewind() {
            traceMediaCommand(MediaCommandTrace.Kind.SKIP_REQUEST, parameter = HeadsetSkipPolicy.BACK.words)
            userCommandRevision++
            navigationCommandRevision++
            abortPendingPlaybackResumption("Restore cancelled by Rewind")
            cancelPocketAsk(resume = false)
            clearAttachedAudioResume()
            skipNarration(HeadsetSkipPolicy.BACK)
            attachedAudioResumeWriteBlocked = false
        }

        override fun requestAskToggle() {
            togglePocketAsk()
        }

        override fun requestForward() {
            traceMediaCommand(MediaCommandTrace.Kind.SKIP_REQUEST, parameter = HeadsetSkipPolicy.FORWARD.words)
            userCommandRevision++
            navigationCommandRevision++
            abortPendingPlaybackResumption("Restore cancelled by Forward")
            cancelPocketAsk(resume = false)
            clearAttachedAudioResume()
            skipNarration(HeadsetSkipPolicy.FORWARD)
            attachedAudioResumeWriteBlocked = false
        }

        override fun requestDirectSeek(mediaItemIndex: Int?, positionMs: Long) {
            userCommandRevision++
            navigationCommandRevision++
            abortPendingPlaybackResumption("Restore cancelled by Seek")
            cancelPocketAsk(resume = false)
            clearAttachedAudioResume()
            importedEngine?.prepareExternalSeek()
            if (mediaItemIndex == null) player.seekTo(positionMs)
            else player.seekTo(mediaItemIndex, positionMs)
            recordExplicitNavigation(currentConfirmedOffset())
            checkpointNavigation()
            attachedAudioResumeWriteBlocked = false
        }

        override fun requestPlaybackParameters(parameters: androidx.media3.common.PlaybackParameters) {
            userCommandRevision++
            cancelPocketAsk(resume = false)
            player.playbackParameters = parameters
        }
    }

    private fun controllerAccess(controller: MediaSession.ControllerInfo) =
        ControllerAccess.forCaller(android.os.Process.myUid(), controller.uid, controller.isTrusted)

    private fun sessionCallback() = object : MediaSession.Callback {
        override fun onMediaButtonEvent(
            session: MediaSession, controllerInfo: MediaSession.ControllerInfo, intent: Intent
        ): Boolean {
            val event = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_KEY_EVENT, KeyEvent::class.java)
            traceMediaCommand(MediaCommandTrace.Kind.MEDIA_BUTTON, event, controller = controllerInfo)
            // Observe only: preserve Media3's command handling and click timing.
            return false
        }
        override fun onConnect(session: MediaSession, controller: MediaSession.ControllerInfo): MediaSession.ConnectionResult {
            when (controllerAccess(controller)) {
                ControllerAccess.DENIED -> return MediaSession.ConnectionResult.reject()
                ControllerAccess.TRANSPORT -> {
                    val transport = MediaSession.ConnectionResult.DEFAULT_PLAYER_COMMANDS.buildUpon()
                        .remove(Player.COMMAND_CHANGE_MEDIA_ITEMS)
                        .remove(Player.COMMAND_SET_MEDIA_ITEM)
                        .build()
                    return MediaSession.ConnectionResult.AcceptedResultBuilder(session)
                        .setAvailableSessionCommands(MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS)
                        .setAvailablePlayerCommands(transport)
                        .build()
                }
                ControllerAccess.READER -> Unit
            }
            val commands = MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS.buildUpon()
                .add(AskCommand.command).add(ProgressCommands.checkpoint).add(ProgressCommands.readerBack)
                .add(ImportedPlaybackCommands.openBook).add(ImportedPlaybackCommands.seekCanonical).add(ImportedPlaybackCommands.state)
                .add(ImportedPlaybackCommands.previousSentence).add(ImportedPlaybackCommands.selectSource)
                .add(VoiceCommands.list).add(VoiceCommands.select).add(VoiceCommands.preview)
                .add(NarrationOutputCommands.get).add(NarrationOutputCommands.set).build()
            return MediaSession.ConnectionResult.AcceptedResultBuilder(session)
                .setAvailableSessionCommands(commands)
                .setAvailablePlayerCommands(MediaSession.ConnectionResult.DEFAULT_PLAYER_COMMANDS)
                .build()
        }
        override fun onPlayerCommandRequest(session: MediaSession, controller: MediaSession.ControllerInfo, playerCommand: Int): Int {
            traceMediaCommand(MediaCommandTrace.Kind.CONTROLLER_COMMAND, parameter = playerCommand, controller = controller)
            return if (lifecycleGate.permit() == null) SessionError.ERROR_INVALID_STATE
            else SessionResult.RESULT_SUCCESS
        }

        override fun onPlaybackResumption(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> = playbackResumption()
        override fun onCustomCommand(session: MediaSession, controller: MediaSession.ControllerInfo, command: SessionCommand, args: Bundle): ListenableFuture<SessionResult> {
            if (lifecycleGate.permit() == null) return closedResult()
            if (controllerAccess(controller) != ControllerAccess.READER) {
                return Futures.immediateFuture(SessionResult(SessionError.ERROR_PERMISSION_DENIED))
            }
            return when (command.customAction) {
                ImportedPlaybackCommands.OPEN_BOOK -> handleOpen(args)
                ImportedPlaybackCommands.SEEK_CANONICAL -> handleSeek(args)
                ImportedPlaybackCommands.STATE -> Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS, stateBundle()))
                ImportedPlaybackCommands.PREVIOUS_SENTENCE -> handlePreviousSentence()
                ImportedPlaybackCommands.SELECT_SOURCE -> handleSelectSource(args)
                ProgressCommands.CHECKPOINT -> Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS)).also { observeProgress(final = true) }
                ProgressCommands.READER_BACK -> handleReaderBack()
                AskCommand.ACTION -> handleAsk(args)
                VoiceCommands.LIST -> Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS, voiceBundle()))
                VoiceCommands.SELECT -> handleVoiceSelection(args)
                VoiceCommands.PREVIEW -> handleVoicePreview(args)
                NarrationOutputCommands.GET -> Futures.immediateFuture(
                    SessionResult(SessionResult.RESULT_SUCCESS, narrationOutput.state().toBundle()))
                NarrationOutputCommands.SET -> {
                    traceMediaCommand(MediaCommandTrace.Kind.OUTPUT_SELECTION,
                        parameter = if (args.getBoolean(NarrationOutputCommands.SPEAKER)) 1 else 0, controller = controller)
                    val success = args.containsKey(NarrationOutputCommands.SPEAKER) &&
                        narrationOutput.select(args.getBoolean(NarrationOutputCommands.SPEAKER))
                    Futures.immediateFuture(SessionResult(
                        if (success) SessionResult.RESULT_SUCCESS else SessionError.ERROR_BAD_VALUE,
                        narrationOutput.state().toBundle()))
                }
                else -> Futures.immediateFuture(SessionResult(SessionError.ERROR_BAD_VALUE))
            }
        }
    }

    private fun handleOpen(args: Bundle): ListenableFuture<SessionResult> {
        if (lifecycleGate.permit() == null) return closedResult()
        val bookId = args.getString(ImportedPlaybackCommands.BOOK_ID) ?: return Futures.immediateFuture(SessionResult(SessionError.ERROR_BAD_VALUE))
        val offset = args.getInt(ImportedPlaybackCommands.OFFSET, -1)
        if (offset < 0) return Futures.immediateFuture(SessionResult(SessionError.ERROR_BAD_VALUE))
        userCommandRevision++
        navigationCommandRevision++
        cancelPocketAsk(resume = false)
        observeProgress(final = true)
        if (activeBookId != null && activeBookId != bookId) endCurrentSession()
        // An in-place audio replacement can reopen the current edition while it plays.
        val continuePlaying = activeBookId == bookId && source == Source.IMPORTED && player.isPlaying
        requestActivation(Activation(bookId, if (continuePlaying) currentConfirmedOffset() else offset, continuePlaying))
        return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
    }

    private fun handleSeek(args: Bundle): ListenableFuture<SessionResult> {
        if (lifecycleGate.permit() == null) return closedResult()
        val offset = args.getInt(ImportedPlaybackCommands.OFFSET, -1)
        if (source != Source.IMPORTED || offset !in 0..activeLength) return Futures.immediateFuture(SessionResult(SessionError.ERROR_INVALID_STATE))
        val engine = importedEngine
            ?: return Futures.immediateFuture(SessionResult(SessionError.ERROR_INVALID_STATE))
        userCommandRevision++
        cancelPocketAsk(resume = false)
        observeProgress(final = true)
        clearAttachedAudioResume()
        val playAfterSeek = args.getBoolean(ImportedPlaybackCommands.PLAY_AFTER_SEEK, false)
        if (playAfterSeek) narrationAudioFocus.userPlay() else narrationAudioFocus.cancelResume()
        recordExplicitNavigation(offset)
        applyingCanonicalNavigation = true
        try {
            if (engine.canSeekToCanonical(offset)) engine.load(offset, playAfterSeek)
            else requestActivation(Activation(requireNotNull(activeBookId), offset, playAfterSeek,
                CanonicalNarrationEngine.SOURCE_GENERATED_TTS))
        } finally {
            applyingCanonicalNavigation = false
        }
        if (playAfterSeek) onUpdateNotification(session, true)
        attachedAudioResumeWriteBlocked = false
        lastObservedCanonicalOffset = offset
        requestCaptionSnapshot()
        return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
    }

    private fun handlePreviousSentence(): ListenableFuture<SessionResult> =
        handleReadAheadAction(resume = false, fallback = ::handlePreviousSentenceNormally)

    /** Play catches up to visual reading; the next back command can undo that catch-up once. */
    private fun handleReadAheadAction(
        resume: Boolean, fallback: () -> ListenableFuture<SessionResult>
    ): ListenableFuture<SessionResult> {
        val permit = lifecycleGate.permit() ?: return closedResult()
        val bookId = activeBookId ?: return fallback()
        val revision = ++userCommandRevision
        cancelPocketAsk(resume = false)
        observeProgress(final = true)
        val priorAudioOffset = currentConfirmedOffset()
        val wasPlaying = player.playWhenReady
        val originalSourceGeneration = sourceGeneration
        val originalSeekSequence = seekSequence
        val originalNavigationRevision = navigationCommandRevision
        val result = SettableFuture.create<SessionResult>()
        lifecycleGate.submit(permit) {
            val book = runBlocking { repository.currentBook(bookId) }
            postIfOpen(permit) {
                if (revision != userCommandRevision || activeBookId != bookId) {
                    result.set(SessionResult(SessionError.ERROR_INVALID_STATE))
                    return@postIfOpen
                }
                val target = if (resume) book?.takeIf { it.manualReadingPosition }?.currentCanonicalOffset
                    else book?.readAheadReturnOffset
                if (target == null) {
                    result.setFuture(fallback())
                    return@postIfOpen
                }
                if (source == Source.NONE || (source == Source.IMPORTED && importedEngine == null)) {
                    result.set(SessionResult(SessionError.ERROR_NOT_SUPPORTED))
                    return@postIfOpen
                }
                // Once the visual position is committed, old audio callbacks
                // must not overwrite it while its engine seek is queued.
                readAheadNavigationPending = true
                lifecycleGate.submit(permit) {
                    val committed = runBlocking {
                        if (revision != userCommandRevision || activeBookId != bookId) null
                        else if (resume) repository.prepareReadAheadResume(bookId, priorAudioOffset)
                        else repository.consumeReadAheadReturn(bookId)
                    }
                    postIfOpen(permit) committedResult@{
                        readAheadNavigationPending = false
                        if (activeBookId != bookId || committed == null ||
                            sourceGeneration != originalSourceGeneration || seekSequence != originalSeekSequence ||
                            navigationCommandRevision != originalNavigationRevision) {
                            result.set(SessionResult(SessionError.ERROR_INVALID_STATE))
                            return@committedResult
                        }
                        clearAttachedAudioResume()
                        // A later Pause/Stop cancels playback, not an already
                        // committed position change. New seeks/sources win above.
                        val playAfter = if (revision == userCommandRevision) resume || wasPlaying
                            else player.playWhenReady
                        applyingCanonicalNavigation = true
                        try {
                            when (source) {
                                Source.IMPORTED -> if (importedEngine?.canSeekToCanonical(committed) == true) {
                                    importedEngine?.load(committed, playAfter)
                                } else requestActivation(Activation(bookId, committed, playAfter,
                                    CanonicalNarrationEngine.SOURCE_GENERATED_TTS))
                                Source.SYNTHETIC -> {
                                    pendingSyntheticOffset = committed
                                    player.seekTo(OffsetMapper.segmentForCanonical(committed, SyntheticFixture.segments), 0L)
                                    player.playWhenReady = playAfter
                                }
                                Source.NONE -> Unit
                            }
                        } finally { applyingCanonicalNavigation = false }
                        previousSentenceChain.reset()
                        lastObservedCanonicalOffset = committed
                        attachedAudioResumeWriteBlocked = false
                        if (playAfter) onUpdateNotification(session, true)
                        requestCaptionSnapshot()
                        result.set(SessionResult(SessionResult.RESULT_SUCCESS))
                    }
                } ?: run {
                    readAheadNavigationPending = false
                    result.set(SessionResult(SessionError.ERROR_INVALID_STATE))
                }
            }
        } ?: result.set(SessionResult(SessionError.ERROR_INVALID_STATE))
        return result
    }

    private fun handlePreviousSentenceNormally(): ListenableFuture<SessionResult> {
        if (lifecycleGate.permit() == null) return closedResult()
        val index = sentenceIndex ?: return Futures.immediateFuture(SessionResult(SessionError.ERROR_INVALID_STATE))
        val target = previousSentenceChain.target(index, currentConfirmedOffset(), android.os.SystemClock.elapsedRealtime())
        val engine = importedEngine
        if (source == Source.IMPORTED && (engine == null || !engine.canSeekToCanonical(target))) {
            previousSentenceChain.reset()
            return Futures.immediateFuture(SessionResult(SessionError.ERROR_NOT_SUPPORTED))
        }
        userCommandRevision++
        cancelPocketAsk(resume = false)
        observeProgress(final = true)
        clearAttachedAudioResume()
        recordExplicitNavigation(target)
        when (source) {
            Source.IMPORTED -> engine?.load(target, player.playWhenReady)
            Source.SYNTHETIC -> {
                val segment = OffsetMapper.segmentForCanonical(target, SyntheticFixture.segments)
                pendingSyntheticOffset = target
                player.seekTo(segment, 0L)
            }
            Source.NONE -> return Futures.immediateFuture(SessionResult(SessionError.ERROR_INVALID_STATE))
        }
        attachedAudioResumeWriteBlocked = false
        lastObservedCanonicalOffset = target
        checkpointNavigation()
        return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
    }

    private fun handleSelectSource(args: Bundle): ListenableFuture<SessionResult> {
        val permit = lifecycleGate.permit() ?: return closedResult()
        val requested = args.getString(ImportedPlaybackCommands.SOURCE_KIND).orEmpty()
        if (!NarrationSourceSelection.isSupported(requested) || source != Source.IMPORTED) {
            return Futures.immediateFuture(SessionResult(SessionError.ERROR_BAD_VALUE))
        }
        val engine = importedEngine ?: return Futures.immediateFuture(SessionResult(SessionError.ERROR_INVALID_STATE))
        if (engine.identity.sourceKind == requested) {
            return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS, stateBundle()))
        }
        if (requested == CanonicalNarrationEngine.SOURCE_GENERATED_TTS && !ttsReady) {
            return Futures.immediateFuture(SessionResult(SessionError.ERROR_INVALID_STATE))
        }
        val bookId = engine.identity.bookId
        val editionId = engine.identity.editionId
        val offset = currentConfirmedOffset()
        val canonical = activeCanonicalText
            ?: return Futures.immediateFuture(SessionResult(SessionError.ERROR_INVALID_STATE))
        return lifecycleGate.submit(permit) {
            val attached = if (requested == CanonicalNarrationEngine.SOURCE_ATTACHED_AUDIOBOOK) {
                runBlocking { audiobooks.validatedForBook(bookId) }
            } else null
            val available = requested != CanonicalNarrationEngine.SOURCE_ATTACHED_AUDIOBOOK ||
                attached?.let { AttachedAudiobookEngine(player, it, canonical).canResumeAtCanonical(offset) } == true
            if (!available || !lifecycleGate.accepts(permit)) {
                return@submit SessionResult(SessionError.ERROR_NOT_SUPPORTED)
            }
            postIfOpen(permit) {
                if (source != Source.IMPORTED || importedEngine !== engine) return@postIfOpen
                userCommandRevision++
                navigationCommandRevision++
                cancelPocketAsk(resume = false)
                val playAfterLoad = player.playWhenReady
                observeProgress(final = true)
                clearAttachedAudioResume()
                sourcePreferenceStore.save(editionId, requested)
                requestActivation(Activation(bookId, offset, playAfterLoad, requested))
            }
            SessionResult(SessionResult.RESULT_SUCCESS)
        } ?: closedResult()
    }

    private fun handleReaderBack(): ListenableFuture<SessionResult> {
        val permit = lifecycleGate.permit() ?: return closedResult()
        userCommandRevision++
        cancelPocketAsk(resume = false)
        observeProgress(final = true)
        val bookId = activeBookId
        val offset = currentReadingOffset()
        val confirmed = currentConfirmedOffset()
        return lifecycleGate.submit(permit) {
            if (bookId != null) runBlocking { repository.readerBack(bookId, offset, confirmed) }
            SessionResult(SessionResult.RESULT_SUCCESS)
        } ?: closedResult()
    }

    private fun handleAsk(args: Bundle): ListenableFuture<SessionResult> {
        if (lifecycleGate.permit() == null) return closedResult()
        if (!AskCommand.isContentFree(args)) return Futures.immediateFuture(SessionResult(SessionError.ERROR_BAD_VALUE))
        return Futures.immediateFuture(
            SessionResult(if (togglePocketAsk()) SessionResult.RESULT_SUCCESS else SessionError.ERROR_INVALID_STATE)
        )
    }

    private fun togglePocketAsk(): Boolean {
        val status = pocketAsk.snapshot()
        if (status.phase != PocketAskPhase.IDLE) {
            val operationId = status.frozen?.operationId ?: return false
            return when (pocketAsk.secondPress(operationId)) {
                true -> {
                    if (pocketAsk.snapshot().phase == PocketAskPhase.FINALIZING) {
                        pocketCues.stopped()
                        pocketSpeech?.stop()
                        clearPocketWatchdog()
                        schedulePocketFinalizationWatchdog(operationId)
                    }
                    true
                }
                false -> pocketAsk.heldFinal(operationId)?.let {
                    clearPocketReadyExpiry()
                    dispatchPocketAsk(operationId, it)
                    true
                } ?: false
                null -> false
            }
        }

        val permit = lifecycleGate.permit() ?: return false
        val bookId = activeBookId ?: return false
        val preferences = ChatPreferences(this)
        val privacy = preferences.lockScreen()
        val model = ModelRegistry(this).all().firstOrNull { it.id == preferences.selectedModelId() }
            ?: return rejectPocketAsk()
        if (!privacy.pocketVoiceEnabled || !LockScreenAskConsentStore(this).accepted() || !model.builtIn ||
            CredentialStore(this).metadata(model.provider) == null ||
            checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED ||
            !runCatching { SpeechRecognizer.isRecognitionAvailable(this) }.getOrDefault(false)) {
            return rejectPocketAsk()
        }
        val identity = importedEngine?.identity
        val canonicalOffset = currentConfirmedOffset()
        val wordEnd = currentConfirmedWordEnd().coerceAtLeast(canonicalOffset)
        val frozen = FrozenPocketAsk(
            operationId = pocketOperationIds.incrementAndGet(),
            bookId = bookId,
            editionId = identity?.editionId ?: SyntheticFixture.BOOK_ID,
            sourceKind = identity?.sourceKind ?: SOURCE_SYNTHETIC,
            canonicalOffset = canonicalOffset,
            confirmedWordEnd = wordEnd,
            capturedRevealSequence = null,
            modelStableId = model.id,
            spoilerMode = preferences.spoilerMode(),
            wasPlaying = player.playWhenReady || importedEngine?.pendingPlayRequested() == true,
            userCommandRevision = userCommandRevision,
            seekSequence = seekSequence
        )
        if (!pocketAsk.begin(frozen)) return false
        observeProgress(final = true)
        // Pocket Ask has its own focus lifetime and guarded resume; do not interrupt ourselves.
        narrationAudioFocus.userPause()
        importedEngine?.cancelPendingPlay()
        tracePause(MediaCommandTrace.PauseReason.POCKET_ASK)
        player.pause()
        if (audioManager.requestAudioFocus(pocketAudioFocus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            failPocketAsk(frozen.operationId, AskVoiceFailure.BUSY, resume = true)
            return false
        }
        requestCaptionSnapshot()
        onUpdateNotification(session, true)
        lifecycleGate.submit(permit) {
            val dao = StoryGlassDatabase.get(this@NarrationService).storyGlassDao()
            val bundles = StoryBundleRepository(this@NarrationService, dao, BuildVariantTrustedSignerCatalog)
            val availability = runBlocking {
                AskAvailabilityAuthority(this@NarrationService, dao, bundles).fresh(bookId)
            }
            val mapper = if (bookId.startsWith("imported:")) {
                runBlocking { bundles.validatedContext(bookId) }?.boundaryMapper
            } else SyntheticEdition.boundaryMapper
            val boundary = mapper?.revealSequenceAt(wordEnd)
            postIfOpen(permit) {
                if (!pocketAsk.owns(frozen.operationId)) return@postIfOpen
                if (!availability.available || boundary == null || !samePocketContext(frozen)) {
                    failPocketAsk(frozen.operationId, AskVoiceFailure.OTHER, resume = true)
                } else {
                    startPocketRecognition(frozen.operationId, boundary)
                }
            }
        } ?: run {
            failPocketAsk(frozen.operationId, AskVoiceFailure.OTHER, resume = true)
            return false
        }
        return true
    }

    private fun startPocketRecognition(operationId: Long, revealSequence: Int) {
        if (!pocketAsk.startRecognition(operationId, revealSequence)) return
        pocketSpeech?.destroy()
        pocketSpeech = AndroidSpeechSession(this) { event -> onPocketSpeechEvent(operationId, event) }
        clearPocketWatchdog()
        pocketCommunicationRoute.acquire {
            if (!pocketAsk.owns(operationId) ||
                pocketAsk.snapshot().phase != PocketAskPhase.STARTING) return@acquire
            pocketCues.started()
            mainHandler.postDelayed({
                if (pocketAsk.owns(operationId) &&
                    pocketAsk.snapshot().phase == PocketAskPhase.STARTING) pocketSpeech?.start()
            }, POCKET_CUE_GUARD_MS)
            schedulePocketWatchdog(operationId)
        }
        requestCaptionSnapshot()
    }

    private fun onPocketSpeechEvent(operationId: Long, event: AskVoiceEvent) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { onPocketSpeechEvent(operationId, event) }
            return
        }
        if (!pocketAsk.owns(operationId)) return
        when (event) {
            AskVoiceEvent.RecognizerReady -> {
                if (pocketAsk.recognizerReady(operationId) == PocketAskPhase.FINALIZING) {
                    pocketCues.stopped()
                    pocketSpeech?.stop()
                    clearPocketWatchdog()
                    schedulePocketFinalizationWatchdog(operationId)
                }
                requestCaptionSnapshot()
            }
            is AskVoiceEvent.Partial -> pocketAsk.partial(operationId, event.text.take(1_000))
            is AskVoiceEvent.Final -> {
                if (event.text.isBlank()) return failPocketAsk(operationId, AskVoiceFailure.NO_MATCH, resume = true)
                pocketCues.stopped()
                pocketCommunicationRoute.release()
                val submit = pocketAsk.finalResult(operationId, event.text)
                clearPocketWatchdog()
                clearPocketFinalizationWatchdog()
                onUpdateNotification(session, false)
                if (submit != null) dispatchPocketAsk(operationId, submit)
                else schedulePocketReadyExpiry(operationId)
                requestCaptionSnapshot()
            }
            is AskVoiceEvent.Failed -> failPocketAsk(operationId, event.code, resume = true)
            else -> Unit
        }
    }

    private fun dispatchPocketAsk(operationId: Long, rawPrompt: String) {
        val permit = lifecycleGate.permit() ?: return failPocketAsk(operationId, AskVoiceFailure.OTHER, resume = true)
        val frozen = pocketAsk.snapshot().frozen?.takeIf { it.operationId == operationId } ?: return
        val boundary = frozen.capturedRevealSequence ?: return failPocketAsk(operationId, AskVoiceFailure.OTHER, resume = true)
        val prompt = runCatching { TextNormalizer.prompt(rawPrompt).text }.getOrNull()
            ?: return failPocketAsk(operationId, AskVoiceFailure.NO_MATCH, resume = true)
        val model = ModelRegistry(this).all().firstOrNull {
            it.id == frozen.modelStableId && it.builtIn
        } ?: return failPocketAsk(operationId, AskVoiceFailure.OTHER, resume = true)
        val envelope = PendingAskEnvelope(
            UUID.randomUUID().toString().replace("-", ""), prompt, frozen.bookId, model.id,
            frozen.spoilerMode, boundary, frozen.confirmedWordEnd,
            System.currentTimeMillis(), PendingAskState.READY
        )
        val store = PendingAskStore(this)
        val dispatching = runCatching {
            store.create(envelope)
            store.transition(envelope.jobId, PendingAskState.READY, PendingAskState.DISPATCHING)
        }.getOrNull()
        if (dispatching == null) return failPocketAsk(operationId, AskVoiceFailure.OTHER, resume = true)
        pendingAskJobId = envelope.jobId
        pocketSpeech?.destroy()
        pocketSpeech = null
        clearPocketReadyExpiry()
        clearPocketWatchdog()
        clearPocketFinalizationWatchdog()
        pocketDispatch = runCatching { pocketNetworkExecutor.submit {
            val dao = StoryGlassDatabase.get(this@NarrationService).storyGlassDao()
            val bundles = StoryBundleRepository(this@NarrationService, dao, BuildVariantTrustedSignerCatalog)
            val availability = AskAvailabilityAuthority(this@NarrationService, dao, bundles)
            try {
                val currentContext = if (frozen.bookId.startsWith("imported:")) {
                    runBlocking { bundles.validatedContext(frozen.bookId) }
                } else null
                val currentBoundary = if (currentContext != null) {
                    currentContext.boundaryMapper.revealSequenceAt(frozen.confirmedWordEnd)
                } else if (!frozen.bookId.startsWith("imported:")) {
                    SyntheticEdition.boundaryMapper.revealSequenceAt(frozen.confirmedWordEnd)
                } else null
                if (currentBoundary != frozen.capturedRevealSequence) throw SecurityException("Ask boundary changed")
                val repository = com.storyglass.narration.chat.ChatRepository(
                    dao,
                    transportRouter = PocketAskRuntimeFactory.narrow(this@NarrationService),
                    authenticatedContext = bundles::validatedContext,
                    askAvailability = availability::fresh
                )
                val result = runBlocking {
                    repository.ask(
                        ConversationKey(frozen.bookId, model.id, envelope.spoilerMode),
                        frozen.confirmedWordEnd,
                        model,
                        prompt,
                        readerContext = null,
                        acceptResult = { pocketAsk.owns(operationId) },
                        successReceiptJobId = envelope.jobId
                    )
                }
                store.transition(envelope.jobId, PendingAskState.DISPATCHING, PendingAskState.SUCCEEDED)
                store.delete(envelope.jobId)
                val answer = result.turns.lastOrNull { it.role == "ASSISTANT" }?.normalizedText
                    ?: throw IllegalStateException("Missing answer")
                postIfOpen(permit) { finishPocketAnswer(operationId, answer) }
            } catch (_: ProviderPipelineException) {
                store.transition(envelope.jobId, PendingAskState.DISPATCHING, PendingAskState.FINAL_FAILURE)
                postIfOpen(permit) { failPocketAsk(operationId, AskVoiceFailure.NETWORK, resume = true) }
            } catch (_: SecurityException) {
                store.transition(envelope.jobId, PendingAskState.DISPATCHING, PendingAskState.FINAL_FAILURE)
                postIfOpen(permit) { failPocketAsk(operationId, AskVoiceFailure.OTHER, resume = true) }
            } catch (_: Throwable) {
                store.transition(envelope.jobId, PendingAskState.DISPATCHING, PendingAskState.FINAL_FAILURE)
                postIfOpen(permit) { failPocketAsk(operationId, AskVoiceFailure.OTHER, resume = true) }
            }
        } }.getOrNull()
        if (pocketDispatch == null) failPocketAsk(operationId, AskVoiceFailure.OTHER, resume = true)
        requestCaptionSnapshot()
    }

    private fun finishPocketAnswer(operationId: Long, answer: String) {
        if (!pocketAsk.owns(operationId)) return
        pendingAskJobId = null
        pocketDispatch = null
        val privacy = ChatPreferences(this).lockScreen()
        if (privacy.textEnabled || privacy.answerPreviewEnabled) {
            ChatNotifications.show(this, if (privacy.answerPreviewEnabled) NormalizedAnswer(answer) else null)
        }
        if (privacy.answerSpeechEnabled && pocketAsk.speaking(operationId)) {
            val started = pocketAnswerSpeaker.speak(answer, currentVoiceIdentity()) {
                mainHandler.post { completePocketAsk(operationId, resume = true) }
            }
            if (started) {
                requestCaptionSnapshot()
                return
            }
        }
        completePocketAsk(operationId, resume = true)
    }

    private fun completePocketAsk(operationId: Long, resume: Boolean) {
        val frozen = pocketAsk.clear(operationId) ?: return
        clearPocketReadyExpiry()
        pocketCommunicationRoute.release()
        pocketAnswerSpeaker.cancel()
        audioManager.abandonAudioFocusRequest(pocketAudioFocus)
        if (resume) resumePocketNarration(frozen)
        requestCaptionSnapshot()
        onUpdateNotification(session, isPlaybackOngoing() || player.playWhenReady)
    }

    private fun failPocketAsk(operationId: Long, failure: AskVoiceFailure, resume: Boolean) {
        if (!pocketAsk.owns(operationId)) return
        val frozen = pocketAsk.cancel() ?: return
        clearPocketTimers()
        pocketSpeech?.cancel()
        pocketSpeech?.destroy()
        pocketSpeech = null
        pocketCommunicationRoute.release()
        pocketAnswerSpeaker.cancel()
        audioManager.abandonAudioFocusRequest(pocketAudioFocus)
        settlePendingAsk(cancelled = failure != AskVoiceFailure.NETWORK)
        pocketCues.failed()
        if (resume) resumePocketNarration(frozen)
        requestCaptionSnapshot()
        onUpdateNotification(session, isPlaybackOngoing() || player.playWhenReady)
    }

    private fun cancelPocketAsk(resume: Boolean) {
        val frozen = pocketAsk.cancel() ?: return
        clearPocketTimers()
        pocketSpeech?.cancel()
        pocketSpeech?.destroy()
        pocketSpeech = null
        pocketCommunicationRoute.release()
        pocketAnswerSpeaker.cancel()
        audioManager.abandonAudioFocusRequest(pocketAudioFocus)
        pocketDispatch?.cancel(true)
        pocketDispatch = null
        settlePendingAsk(cancelled = true)
        if (resume) resumePocketNarration(frozen)
        requestCaptionSnapshot()
        onUpdateNotification(session, isPlaybackOngoing() || player.playWhenReady)
    }

    private fun clearPocketTimers() {
        clearPocketWatchdog()
        clearPocketFinalizationWatchdog()
        clearPocketReadyExpiry()
    }

    private fun clearPocketWatchdog() {
        pocketWatchdog?.let(mainHandler::removeCallbacks)
        pocketWatchdog = null
    }

    private fun clearPocketFinalizationWatchdog() {
        pocketFinalizationWatchdog?.let(mainHandler::removeCallbacks)
        pocketFinalizationWatchdog = null
    }

    private fun clearPocketReadyExpiry() {
        pocketReadyExpiry?.let(mainHandler::removeCallbacks)
        pocketReadyExpiry = null
    }

    private fun schedulePocketWatchdog(operationId: Long) {
        clearPocketWatchdog()
        pocketWatchdog = Runnable {
            failPocketAsk(operationId, AskVoiceFailure.SPEECH_TIMEOUT, resume = true)
        }.also { mainHandler.postDelayed(it, POCKET_WATCHDOG_MS) }
    }

    private fun schedulePocketFinalizationWatchdog(operationId: Long) {
        clearPocketFinalizationWatchdog()
        pocketFinalizationWatchdog = Runnable {
            failPocketAsk(operationId, AskVoiceFailure.SPEECH_TIMEOUT, resume = true)
        }.also { mainHandler.postDelayed(it, POCKET_FINALIZATION_TIMEOUT_MS) }
    }

    private fun schedulePocketReadyExpiry(operationId: Long) {
        clearPocketReadyExpiry()
        pocketReadyExpiry = Runnable {
            if (pocketAsk.snapshot().phase == PocketAskPhase.READY) {
                failPocketAsk(operationId, AskVoiceFailure.SPEECH_TIMEOUT, resume = true)
            }
        }.also { mainHandler.postDelayed(it, LockScreenAskRetention.READY_MS) }
    }

    private fun settlePendingAsk(cancelled: Boolean) {
        val jobId = pendingAskJobId ?: return
        pendingAskJobId = null
        runCatching {
            val store = PendingAskStore(this)
            when (store.load(jobId)?.state) {
                PendingAskState.READY -> {
                    store.transition(jobId, PendingAskState.READY,
                        if (cancelled) PendingAskState.CANCELLED else PendingAskState.FINAL_FAILURE)
                    store.delete(jobId)
                }
                PendingAskState.DISPATCHING ->
                    store.transition(jobId, PendingAskState.DISPATCHING, PendingAskState.INDETERMINATE)
                else -> Unit
            }
        }
    }

    private fun resumePocketNarration(frozen: FrozenPocketAsk) {
        if (frozen.wasPlaying && frozen.userCommandRevision == userCommandRevision &&
            frozen.seekSequence == seekSequence && samePocketContext(frozen)) {
            traceMediaCommand(MediaCommandTrace.Kind.POCKET_RESUME)
            player.play()
        }
    }

    private fun samePocketContext(frozen: FrozenPocketAsk): Boolean {
        if (activeBookId != frozen.bookId || seekSequence != frozen.seekSequence) return false
        val identity = importedEngine?.identity
        return if (identity == null) {
            source == Source.SYNTHETIC && frozen.sourceKind == SOURCE_SYNTHETIC
        } else identity.editionId == frozen.editionId && identity.sourceKind == frozen.sourceKind
    }

    private fun rejectPocketAsk(): Boolean {
        pocketCues.failed()
        return false
    }

    private fun requestActivation(activation: Activation) {
        val permit = lifecycleGate.permit() ?: return
        if (activationRequests.isInFlight(activation, sourceGeneration)) return
        waitingForVoice = false
        pendingActivation = activation
        activate(activation, permit)
    }

    private fun waitForVoice(activation: Activation, token: Long) {
        if (token != sourceGeneration || pendingActivation != activation) return
        activationRequests.finish(activation, token)
        waitingForVoice = true
        if (ttsReady) requestActivation(activation)
        else if (ttsInitialized) failPendingPlaybackResumption("Android voice unavailable")
    }

    private fun activate(activation: Activation, permit: ServiceLifecycleGate.Permit) {
        if (!lifecycleGate.accepts(permit) || pendingActivation != activation) return
        narrationAudioFocus.cancelResume()
        sourceGeneration++
        val token = sourceGeneration
        activationRequests.begin(activation, token)
        traceMediaCommand(MediaCommandTrace.Kind.SOURCE_ACTIVATION)
        tts?.stop()
        importedEngine?.destroy()
        importedEngine = null
        tracePause(MediaCommandTrace.PauseReason.SOURCE_ACTIVATION)
        player.pause()
        player.clearMediaItems()
        source = Source.NONE
        activeLength = 0
        activeAudiobookManifest = null
        sentenceIndex = null
        activeCanonicalText = null
        activePageIndex = null
        clearLockScreenExcerpt()
        activeBookId = activation.bookId
        previousSentenceChain.reset()
        lastObservedCanonicalOffset = activation.offset
        lifecycleGate.submit(permit) {
            try {
                runBlocking {
                val edition = repository.importedEdition(activation.bookId)
                if (syntheticBookId(activation.bookId) != null && edition == null) {
                    postIfOpen(permit) {
                        if (token != sourceGeneration || pendingActivation != activation) return@postIfOpen
                        if (!ttsReady) return@postIfOpen waitForVoice(activation, token)
                        activationRequests.complete(activation, token)
                        pendingActivation = null
                        activeBookTitle = SyntheticFixture.TITLE
                        activateSynthetic(activation.offset, token, permit)
                    }
                } else if (edition != null) {
                    val title = StoryGlassDatabase.get(this@NarrationService).storyGlassDao()
                        .book(activation.bookId)?.title.orEmpty()
                    val preference = activation.sourceOverride ?: sourcePreferenceStore.load(edition.editionId)
                    val androidVoice = preference == CanonicalNarrationEngine.SOURCE_GENERATED_TTS
                    val attached = if (androidVoice) null else audiobooks.validatedForBook(activation.bookId)
                    if (attached == null && !ttsReady) {
                        postIfOpen(permit) { waitForVoice(activation, token) }
                        return@runBlocking
                    }
                    val canonical = importer.canonicalText(activation.bookId)
                    val preparedPageIndex = importer.pageIndex(activation.bookId)
                        ?: canonical?.let(EstimatedPageIndex::from)
                    val preparedSentenceIndex = canonical
                        ?.takeIf { it.length == edition.canonicalLength }
                        ?.let(::SentenceBoundaryIndex)
                    val audioManifest = if (androidVoice) repository.audiobookManifestForBook(activation.bookId)
                        else attached?.entity?.manifestSha256
                    val selectedSource = NarrationSourceSelection.resolve(preference, attached != null)
                    val preparedAttachedEngine = if (
                        selectedSource == CanonicalNarrationEngine.SOURCE_ATTACHED_AUDIOBOOK &&
                        attached != null && canonical != null && canonical.length == edition.canonicalLength
                    ) AttachedAudiobookEngine(player, attached, canonical) else null
                    val storedResume = if (activation.sourceOverride == null) {
                        attachedAudioResumeStore.load(edition.editionId, activation.offset)
                    } else null
                    val effectiveSource = if (
                        selectedSource == CanonicalNarrationEngine.SOURCE_ATTACHED_AUDIOBOOK &&
                        preparedAttachedEngine?.let { engine ->
                            storedResume?.let(engine::canRestore) == true ||
                                engine.canResumeAtCanonical(activation.offset)
                        } != true
                    ) CanonicalNarrationEngine.SOURCE_GENERATED_TTS else selectedSource
                    // Whole-book preparation belongs to the lifecycle worker. The
                    // engine is installed on main only after its chunks are ready.
                    val preparedChunks = if (
                        effectiveSource == CanonicalNarrationEngine.SOURCE_GENERATED_TTS &&
                        canonical != null && canonical.length == edition.canonicalLength
                    ) ImportedChunker.chunk(canonical, TextToSpeech.getMaxSpeechInputLength()) else null
                    postIfOpen(permit) {
                        if (token != sourceGeneration || activeBookId != activation.bookId) return@postIfOpen
                        if (canonical == null || canonical.length != edition.canonicalLength) return@postIfOpen failClosedSource()
                        if (effectiveSource == CanonicalNarrationEngine.SOURCE_GENERATED_TTS && !ttsReady) {
                            return@postIfOpen waitForVoice(activation, token)
                        }
                        activationRequests.complete(activation, token)
                        pendingActivation = null
                        source = Source.IMPORTED
                        activeBookTitle = title.ifBlank { "StoryGlass" }
                        activeCanonicalText = canonical
                        activePageIndex = preparedPageIndex
                        sentenceIndex = preparedSentenceIndex
                        activeLength = edition.canonicalLength
                        activeAudiobookManifest = audioManifest
                        val engine = if (effectiveSource == CanonicalNarrationEngine.SOURCE_ATTACHED_AUDIOBOOK) {
                            requireNotNull(preparedAttachedEngine)
                        } else {
                            ImportedNarrationEngine(
                                this@NarrationService, player, requireNotNull(tts), cache, edition,
                                requireNotNull(preparedChunks), activation.offset, token,
                                onDiagnostic = { stage, error ->
                                    traceMediaCommand(MediaCommandTrace.Kind.SYNTHESIS_STAGE,
                                        parameter = stage.ordinal, diagnosticError = error)
                                }
                            )
                        }
                        importedEngine = engine
                        traceMediaCommand(MediaCommandTrace.Kind.SOURCE_READY)
                        if (engine is AttachedAudiobookEngine) {
                            if (storedResume?.let(engine::canRestore) == true) {
                                engine.restore(storedResume, activation.playAfterLoad)
                            } else {
                                engine.loadForActivation(activation.offset, activation.playAfterLoad)
                            }
                        } else {
                            engine.load(activation.offset, activation.playAfterLoad)
                        }
                        attachedAudioResumeWriteBlocked = false
                        if (!activation.playAfterLoad) player.pause()
                        requestCaptionSnapshot()
                    }
                } else postIfOpen(permit) {
                    if (token != sourceGeneration || pendingActivation != activation) return@postIfOpen
                    failClosedSource()
                }
                }
            } catch (_: Exception) {
                postIfOpen(permit) {
                    if (token != sourceGeneration || pendingActivation != activation) return@postIfOpen
                    activationRequests.finish(activation, token)
                    failClosedSource()
                }
            }
        }
    }

    private fun activateSynthetic(offset: Int, token: Long, permit: ServiceLifecycleGate.Permit) {
        if (!lifecycleGate.accepts(permit) || token != sourceGeneration || activeBookId != SyntheticFixture.BOOK_ID) return
        source = Source.SYNTHETIC
        activeCanonicalText = SyntheticFixture.text
        activePageIndex = EstimatedPageIndex.from(SyntheticFixture.text)
        sentenceIndex = SentenceBoundaryIndex(SyntheticFixture.text)
        activeLength = SyntheticFixture.text.length
        synthesizeSynthetic(0, token, permit) {
            val index = OffsetMapper.segmentForCanonical(offset, SyntheticFixture.segments)
            pendingSyntheticOffset = offset
            player.seekTo(index, 0)
            player.pause()
        }
    }

    private fun synthesizeSynthetic(index: Int, token: Long, permit: ServiceLifecycleGate.Permit, ready: () -> Unit) {
        if (!lifecycleGate.accepts(permit) || token != sourceGeneration || source != Source.SYNTHETIC) return
        if (index >= SyntheticFixture.segments.size) {
            val voiceDigest = currentVoiceIdentity()?.digest ?: return
            player.setMediaItems(SyntheticFixture.segments.indices.map { i ->
                val segment = SyntheticFixture.segments[i]
                MediaItem.Builder().setUri(cache.installedVoiceFileFor(
                    SyntheticFixture.VERSION, SyntheticFixture.CONTENT_IDENTITY, i, segment.canonicalStart,
                    segment.canonicalStart + segment.text.length, segment.text, voiceDigest
                ).toURI().toString())
                .setMediaId("synthetic-segment-$i").setMediaMetadata(MediaMetadata.Builder().setTitle("StoryGlass narration").setArtist("Synthetic fixture").build()).build() })
            player.prepare(); ready(); cache.trimInstalled(); return
        }
        val voiceDigest = currentVoiceIdentity()?.digest ?: return
        val segment = SyntheticFixture.segments[index]
        val file = cache.installedVoiceFileFor(
            SyntheticFixture.VERSION, SyntheticFixture.CONTENT_IDENTITY, index, segment.canonicalStart,
            segment.canonicalStart + segment.text.length, segment.text, voiceDigest
        )
        if (file.isFile && file.length() > 0) return synthesizeSynthetic(index + 1, token, permit, ready)
        val utteranceId = "synthetic-$token-$index"
        tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String?) = Unit
            override fun onDone(id: String?) { if (id == utteranceId) postIfOpen(permit) { synthesizeSynthetic(index + 1, token, permit, ready) } }
            @Deprecated("Deprecated in Java") override fun onError(id: String?) = Unit
            override fun onError(id: String?, errorCode: Int) = Unit
        })
        tts?.synthesizeToFile(SyntheticFixture.segments[index].text, Bundle(), file, utteranceId)
    }

    private fun currentVoiceIdentity(): InstalledVoiceIdentity? {
        val engine = tts ?: return null
        val voice = engine.voice ?: return null
        val defaultEngine = engine.defaultEngine ?: return null
        return InstalledVoiceIdentity(defaultEngine, voice.name, voice.locale.toLanguageTag())
    }

    private fun observeProgress(final: Boolean) {
        if (activeBookId == null || applyingCanonicalNavigation || readAheadNavigationPending) return
        val (offset, confirmed) = when (source) {
            Source.SYNTHETIC -> syntheticOffset().let { it to it }
            Source.IMPORTED -> importedEngine?.snapshot()?.takeIf { it.ready }
                ?.let { it.canonicalOffset to it.confirmedCanonicalOffset } ?: return
            Source.NONE -> return
        }
        lastObservedCanonicalOffset = confirmed
        val bookId = activeBookId ?: return
        progress.observe(bookId, offset, confirmed, activeLength, System.currentTimeMillis(), narrationAdvancing, final)
    }

    private fun persistAttachedAudioResume(force: Boolean) {
        val engine = importedEngine as? AttachedAudiobookEngine ?: return
        if (attachedAudioResumeWriteBlocked) return
        val now = android.os.SystemClock.elapsedRealtime()
        if (!shouldCheckpointAttachedAudio(
                lastAttachedResumeAtMs, now, force, ATTACHED_AUDIO_RESUME_INTERVAL_MS
            )) return
        val receipt = engine.resumeReceipt() ?: return
        attachedAudioResumeStore.save(receipt)
        lastAttachedResumeAtMs = now
    }

    private fun clearAttachedAudioResume() {
        (importedEngine as? AttachedAudiobookEngine)?.identity?.editionId?.let(attachedAudioResumeStore::clear)
        attachedAudioResumeWriteBlocked = true
        lastAttachedResumeAtMs = null
    }

    private fun checkpointNavigation() {
        observeProgress(final = true)
    }

    private fun recordExplicitNavigation(offset: Int, confirmedOffset: Int = offset) {
        navigationCommandRevision++
        val permit = lifecycleGate.permit() ?: return
        val bookId = activeBookId ?: return
        lifecycleGate.submit(permit) { runBlocking { repository.navigateReaderPosition(bookId, offset, confirmedOffset) } }
    }

    private fun currentConfirmedOffset(): Int = confirmedCanonicalOffset(when (source) {
        Source.SYNTHETIC -> syntheticOffset()
        Source.IMPORTED -> importedEngine?.snapshot()?.confirmedCanonicalOffset ?: lastObservedCanonicalOffset
        Source.NONE -> lastObservedCanonicalOffset
    }, activeLength.takeIf { source != Source.NONE })

    private fun currentReadingOffset(): Int = when (source) {
        Source.IMPORTED -> importedEngine?.snapshot()?.canonicalOffset ?: lastObservedCanonicalOffset
        Source.SYNTHETIC -> syntheticOffset()
        Source.NONE -> lastObservedCanonicalOffset
    }.coerceIn(0, activeLength)

    private fun syntheticOffset(): Int {
        if (pendingSyntheticOffset >= 0) return pendingSyntheticOffset.coerceIn(0, SyntheticFixture.text.length)
        if (player.mediaItemCount == 0) return lastObservedCanonicalOffset
        val index = player.currentMediaItemIndex.coerceIn(SyntheticFixture.segments.indices)
        return OffsetMapper.canonicalOffset(SyntheticFixture.segments[index], player.currentPosition, player.duration).coerceIn(0, SyntheticFixture.text.length)
    }

    private fun snapshotLockScreenExcerpt() {
        if (!::session.isInitialized || !isSessionAdded(session) || activeBookId == null) return
        val canonicalText = activeCanonicalText ?: return
        val spokenEnd = when (source) {
            Source.IMPORTED -> importedEngine?.snapshot()?.confirmedWordEnd ?: lastObservedCanonicalOffset
            Source.SYNTHETIC -> syntheticHighlightEnd() ?: syntheticOffset()
            Source.NONE -> return
        }
        val next = LockScreenNarrationExcerpt.from(canonicalText, spokenEnd)
        if (next == lockScreenExcerpt) return
        lockScreenExcerpt = next
        LockScreenNarrationMetadata.updateCurrent(player, next)
        onUpdateNotification(session, isPlaybackOngoing() || player.playWhenReady)
    }

    private fun syntheticHighlightEnd(): Int? {
        if (player.mediaItemCount == 0) return null
        val index = player.currentMediaItemIndex.coerceIn(SyntheticFixture.segments.indices)
        return OffsetMapper.estimatedWord(
            SyntheticFixture.segments[index], player.currentPosition, player.duration
        )?.endExclusive
    }

    private fun currentDisplayWordRange(): Pair<Int, Int> {
        val fallback = currentConfirmedOffset()
        return when (source) {
            Source.IMPORTED -> importedEngine?.snapshot()?.highlight?.let { it.start to it.endExclusive }
                ?: (fallback to fallback)
            Source.SYNTHETIC -> if (player.mediaItemCount == 0) fallback to fallback else {
                val requested = pendingSyntheticOffset.takeIf { it >= 0 }
                val index = requested?.let { OffsetMapper.segmentForCanonical(it, SyntheticFixture.segments) }
                    ?: player.currentMediaItemIndex.coerceIn(SyntheticFixture.segments.indices)
                val range = requested?.let { target ->
                    OffsetMapper.words(SyntheticFixture.segments[index]).firstOrNull { it.start >= target }
                } ?: OffsetMapper.estimatedWord(SyntheticFixture.segments[index], player.currentPosition, player.duration)
                range?.let { it.start to it.endExclusive } ?: (fallback to fallback)
            }
            Source.NONE -> fallback to fallback
        }
    }

    private fun currentConfirmedWordEnd(): Int = when (source) {
        Source.IMPORTED -> importedEngine?.snapshot()?.confirmedWordEnd ?: currentConfirmedOffset()
        Source.SYNTHETIC -> currentDisplayWordRange().second
        Source.NONE -> currentConfirmedOffset()
    }

    private fun requestCaptionSnapshot() {
        mainHandler.removeCallbacks(captionPublish)
        val now = android.os.SystemClock.elapsedRealtime()
        val elapsed = if (lastCaptionPublishAtMs == Long.MIN_VALUE) CAPTION_INTERVAL_MS
            else now - lastCaptionPublishAtMs
        if (elapsed >= CAPTION_INTERVAL_MS) captionPublish.run()
        else mainHandler.postDelayed(captionPublish, CAPTION_INTERVAL_MS - elapsed)
    }

    private fun publishCaptionSnapshotNow(requireSubscriber: Boolean) {
        if (!powerManager.isInteractive ||
            (requireSubscriber && !ServiceCaptionState.hasSubscribers())) return
        val bookId = activeBookId
        val text = activeCanonicalText
        if (bookId == null || text == null || activeBookTitle.isBlank() || source == Source.NONE) {
            ServiceCaptionState.clear()
            return
        }
        val (wordStart, wordEnd) = currentDisplayWordRange()
        val hasCurrentWord = source != Source.IMPORTED || importedEngine?.snapshot()?.isTimingGap != true
        lastCaptionPublishAtMs = android.os.SystemClock.elapsedRealtime()
        ServiceCaptionState.publish(
            ServiceCaptionSnapshotBuilder.build(
                bookId, activeBookTitle, text, wordStart, wordEnd,
                player.isPlaying, pocketAsk.snapshot().phase, ++captionRevision, hasCurrentWord
            )
        )
    }

    private fun ensurePlaybackSession() {
        if (applyingCanonicalNavigation || readAheadNavigationPending) return
        val permit = lifecycleGate.permit() ?: return
        val bookId = activeBookId ?: return
        val reading = currentReadingOffset()
        val confirmed = currentConfirmedOffset()
        lifecycleGate.submit(permit) { runBlocking { repository.ensurePlaybackSession(bookId, reading, confirmed) } }
    }

    private fun endCurrentSession() {
        val permit = lifecycleGate.permit() ?: return
        val bookId = activeBookId ?: return
        val offset = currentReadingOffset()
        val preserveCommittedPosition = readAheadNavigationPending
        lifecycleGate.submit(permit) { runBlocking {
            val endpoint = if (preserveCommittedPosition) repository.currentBook(bookId)?.currentCanonicalOffset ?: offset
                else offset
            repository.endActiveSession(bookId, endpoint)
        } }
    }

    private fun skipNarration(step: HeadsetSkipPolicy) {
        if (activeBookId == null) return
        observeProgress(final = true)
        applyingCanonicalNavigation = true
        try {
            when (source) {
                Source.IMPORTED -> {
                    val engine = importedEngine ?: return
                    val current = engine.snapshot()
                    // Use the same coordinate that the inverse seek consumes. Older paragraph
                    // cues estimate highlighting by word index but map time by character offset.
                    val offset = current.canonicalOffset
                    val target = activeCanonicalText?.takeUnless { current.isTimingGap }?.let { step.target(it, offset) }
                    engine.skip(step, target)
                }
                Source.SYNTHETIC -> seekSyntheticBy(step.fallbackMs)
                Source.NONE -> return
            }
        } finally { applyingCanonicalNavigation = false }
        previousSentenceChain.reset()
        recordExplicitNavigation(currentReadingOffset(), currentConfirmedOffset())
        attachedAudioResumeWriteBlocked = false
        persistAttachedAudioResume(force = true)
        checkpointNavigation()
        requestCaptionSnapshot()
    }

    private fun seekSyntheticBy(deltaMs: Long) {
        if (player.mediaItemCount == 0 || deltaMs == 0L) return
        var index = player.currentMediaItemIndex.coerceIn(0, player.mediaItemCount - 1)
        var target = player.currentPosition + deltaMs
        val window = androidx.media3.common.Timeline.Window()
        while (target < 0L && index > 0) {
            index--
            val duration = player.currentTimeline.getWindow(index, window).durationMs
                .takeIf { it != C.TIME_UNSET && it > 0 } ?: 0L
            target += duration
        }
        while (target > 0L) {
            val duration = player.currentTimeline.getWindow(index, window).durationMs
                .takeIf { it != C.TIME_UNSET && it > 0 } ?: break
            if (target <= duration) break
            if (index + 1 >= player.mediaItemCount) {
                target = duration
                break
            }
            target -= duration
            index++
        }
        player.seekTo(index, target.coerceAtLeast(0L))
    }

    private fun playbackResumption(): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
        val permit = lifecycleGate.permit()
            ?: return Futures.immediateFailedFuture(IllegalStateException("Service closed"))
        if (player.mediaItemCount > 0) return Futures.immediateFuture(currentResumptionItems())
        pendingResumption?.let { return it }
        val future = SettableFuture.create<MediaSession.MediaItemsWithStartPosition>()
        pendingResumption = future
        pendingResumptionRevision = userCommandRevision
        promotePlaybackLoadingForeground()
        mainHandler.postDelayed(playbackResumptionTimeout, PLAYBACK_RESUMPTION_TIMEOUT_MS)
        lifecycleGate.submit(permit) {
            val restored = runBlocking { repository.restore().book }
            postIfOpen(permit) {
                if (pendingResumption !== future) return@postIfOpen
                if (restored == null) {
                    failPendingPlaybackResumption("No resumable book")
                } else if (player.mediaItemCount > 0 && activeBookId == restored.bookId) {
                    completePendingPlaybackResumption()
                } else {
                    requestActivation(Activation(restored.bookId, restored.narrationResumeOffset))
                }
            }
        } ?: failPendingPlaybackResumption("Service closed")
        return future
    }

    private fun currentResumptionItems(): MediaSession.MediaItemsWithStartPosition {
        val items = (0 until player.mediaItemCount).map(player::getMediaItemAt)
        return MediaSession.MediaItemsWithStartPosition(
            items,
            player.currentMediaItemIndex.coerceIn(items.indices),
            player.currentPosition.coerceAtLeast(0L)
        )
    }

    private fun completePendingPlaybackResumption() {
        val future = pendingResumption ?: return
        if (player.mediaItemCount == 0 || player.playbackState != Player.STATE_READY) return
        if (pendingResumptionRevision != userCommandRevision) {
            abortPendingPlaybackResumption("Restore cancelled by a newer command")
            return
        }
        mainHandler.removeCallbacks(playbackResumptionTimeout)
        mainHandler.removeCallbacks(coldMediaStartTimeout)
        pendingResumption = null
        pendingResumptionRevision = -1L
        future.set(currentResumptionItems())
    }

    private fun failPendingPlaybackResumption(message: String) {
        val future = pendingResumption ?: return
        mainHandler.removeCallbacks(playbackResumptionTimeout)
        mainHandler.removeCallbacks(coldMediaStartTimeout)
        pendingResumption = null
        pendingResumptionRevision = -1L
        future.setException(IllegalStateException(message))
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
    }

    private fun abortPendingPlaybackResumption(message: String) {
        if (pendingResumption == null) return
        pendingActivation = null
        activationRequests.clear()
        sourceGeneration++
        failPendingPlaybackResumption(message)
    }

    private fun promotePlaybackLoadingForeground() {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(
                DefaultMediaNotificationProvider.DEFAULT_CHANNEL_ID,
                "StoryGlass playback",
                NotificationManager.IMPORTANCE_LOW
            )
        )
        val notification = NotificationCompat.Builder(this, DefaultMediaNotificationProvider.DEFAULT_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_ask)
            .setContentTitle("StoryGlass")
            .setContentText("Preparing narration")
            .setOngoing(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .build()
        ServiceCompat.startForeground(
            this,
            DefaultMediaNotificationProvider.DEFAULT_NOTIFICATION_ID,
            notification,
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
        )
    }

    private fun syntheticBookId(bookId: String?): String? = bookId?.takeIf { it == SyntheticFixture.BOOK_ID }

    private fun stateBundle(): Bundle {
        val snapshot = importedEngine?.snapshot()
        return Bundle().apply {
            putLong(ImportedPlaybackCommands.GENERATION, snapshot?.generation ?: -1)
            putInt(ImportedPlaybackCommands.OFFSET, snapshot?.canonicalOffset ?: lastObservedCanonicalOffset)
            putInt(ImportedPlaybackCommands.HIGHLIGHT_START, snapshot?.highlight?.start ?: -1)
            putInt(ImportedPlaybackCommands.HIGHLIGHT_END, snapshot?.highlight?.endExclusive ?: -1)
            putInt(ImportedPlaybackCommands.CONFIRMED_OFFSET, snapshot?.confirmedCanonicalOffset ?: lastObservedCanonicalOffset)
            putInt(ImportedPlaybackCommands.CONFIRMED_WORD_END, snapshot?.confirmedWordEnd ?: lastObservedCanonicalOffset)
            putBoolean(ImportedPlaybackCommands.READY, snapshot?.ready == true)
            putBoolean(ImportedPlaybackCommands.PLAYING, snapshot?.playing == true)
            putString(ImportedPlaybackCommands.BOOK_ID, importedEngine?.identity?.bookId ?: activeBookId.orEmpty())
            putString(ImportedPlaybackCommands.EDITION_ID, importedEngine?.identity?.editionId.orEmpty())
            putString(ImportedPlaybackCommands.CANONICAL_SHA256, importedEngine?.identity?.canonicalSha256.orEmpty())
            putString(ImportedPlaybackCommands.SOURCE_KIND, importedEngine?.identity?.sourceKind.orEmpty())
            putBoolean(ImportedPlaybackCommands.ANDROID_NARRATOR_AVAILABLE, ttsReady)
            putBoolean(ImportedPlaybackCommands.AUDIOBOOK_AVAILABLE, activeAudiobookManifest != null)
            putString(ImportedPlaybackCommands.AUDIOBOOK_MANIFEST, activeAudiobookManifest)
            putLong(ImportedPlaybackCommands.SEEK_SEQUENCE, seekSequence)
            putString(PocketPlaybackStateKeys.ASK_PHASE, pocketAsk.snapshot().phase.name)
            putInt(PocketPlaybackStateKeys.CONFIRMED_WORD_END, currentConfirmedWordEnd())
        }
    }

    private fun failClosedSource() {
        traceMediaCommand(MediaCommandTrace.Kind.SOURCE_FAILURE)
        tracePause(MediaCommandTrace.PauseReason.SOURCE_FAILURE)
        narrationAudioFocus.cancelResume()
        sourceGeneration++
        importedEngine?.destroy(); importedEngine = null
        player.pause(); player.clearMediaItems()
        source = Source.NONE; activeBookId = null; activeLength = 0
        activeBookTitle = ""
        activeAudiobookManifest = null
        sentenceIndex = null
        activeCanonicalText = null
        activePageIndex = null
        ServiceCaptionState.clear()
        clearLockScreenExcerpt()
        pendingActivation = null
        activationRequests.clear()
        failPendingPlaybackResumption("Narration source unavailable")
    }

    private fun postIfOpen(permit: ServiceLifecycleGate.Permit, action: () -> Unit) {
        if (!lifecycleGate.accepts(permit)) return
        mainHandler.post { if (lifecycleGate.accepts(permit)) action() }
    }

    private fun clearLockScreenExcerpt() {
        lockScreenExcerpt = ""
        LockScreenNarrationMetadata.clearCurrent(player)
        if (::session.isInitialized && isSessionAdded(session)) {
            onUpdateNotification(session, isPlaybackOngoing() || player.playWhenReady)
        }
    }

    private fun closedResult(): ListenableFuture<SessionResult> =
        Futures.immediateFuture(SessionResult(SessionError.ERROR_INVALID_STATE))

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession = session
    override fun onTaskRemoved(rootIntent: android.content.Intent?) {
        if (lifecycleGate.permit() == null) return
        traceMediaCommand(MediaCommandTrace.Kind.TASK_REMOVED)
        persistAttachedAudioResume(force = true)
        observeProgress(final = true)
        if (!player.playWhenReady && !keepForegroundForFocusInterruption()) stopSelf()
    }
    override fun onDestroy() {
        traceMediaCommand(MediaCommandTrace.Kind.SERVICE_DESTROYED)
        captureDiagnostics?.close()
        captureDiagnostics = null
        narrationOutput.close()
        narrationAudioFocus.release()
        mainHandler.removeCallbacks(progressPoll)
        mainHandler.removeCallbacks(captionPublish)
        clearPocketTimers()
        mainHandler.removeCallbacks(playbackResumptionTimeout)
        mainHandler.removeCallbacks(coldMediaStartTimeout)
        cancelPocketAsk(resume = false)
        ServiceCaptionState.bindRefresh(null)
        failPendingPlaybackResumption("Service destroyed")
        if (screenOnReceiverRegistered) {
            unregisterReceiver(screenOnReceiver)
            screenOnReceiverRegistered = false
        }
        if (noisyReceiverRegistered) {
            unregisterReceiver(noisyReceiver)
            noisyReceiverRegistered = false
        }
        if (lifecycleGate.state() == ServiceLifecycleGate.State.OPEN) {
            persistAttachedAudioResume(force = true)
            observeProgress(final = true)
            lifecycleGate.beginDraining()
        }
        pendingActivation = null
        activationRequests.clear()
        sourceGeneration++
        ttsReady = false
        tts?.stop()
        tts?.shutdown()
        pocketAnswerSpeaker.release()
        pocketCues.release()
        pocketNetworkExecutor.shutdownNow()
        importedEngine?.destroy()
        importedEngine = null
        session.release()
        player.release()
        mediaCommandTrace.close()
        super.onDestroy()
    }

    private enum class Source { NONE, SYNTHETIC, IMPORTED }
    private data class Activation(
        val bookId: String,
        val offset: Int,
        var playAfterLoad: Boolean = false,
        val sourceOverride: String? = null
    )
    companion object {
        private const val SOURCE_SYNTHETIC = "SYNTHETIC"
        private const val POCKET_CUE_GUARD_MS = 180L
        private const val POCKET_WATCHDOG_MS = 60_000L
        private const val POCKET_FINALIZATION_TIMEOUT_MS = 5_000L
        private const val CAPTION_INTERVAL_MS = 500L
        private const val PLAYBACK_RESUMPTION_TIMEOUT_MS = 12_000L
        private const val ATTACHED_AUDIO_RESUME_INTERVAL_MS = 2_000L
        private val MICROPHONE_PHASES = setOf(
            PocketAskPhase.ARMING,
            PocketAskPhase.STARTING,
            PocketAskPhase.LISTENING,
            PocketAskPhase.FINALIZING
        )
    }
}

/** Retain a restored position while asynchronous activation has not loaded the canonical length. */
internal fun confirmedCanonicalOffset(offset: Int, canonicalLength: Int?): Int =
    canonicalLength?.let { offset.coerceIn(0, it.coerceAtLeast(0)) } ?: offset.coerceAtLeast(0)
