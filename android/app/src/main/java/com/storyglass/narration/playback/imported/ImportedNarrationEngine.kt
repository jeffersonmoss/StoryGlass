package com.storyglass.narration.playback.imported

import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import com.storyglass.narration.cache.InternalAudioCache
import com.storyglass.narration.persistence.ImportedEditionEntity
import com.storyglass.narration.playback.HeadsetSkipPolicy
import java.io.File

class ImportedNarrationEngine(
    private val context: Context,
    private val player: ExoPlayer,
    private val tts: TextToSpeech,
    private val cache: InternalAudioCache,
    private val edition: ImportedEditionEntity,
    val chunks: List<ImportedChunk>,
    initialOffset: Int,
    instanceToken: Long,
    private val stageMonitor: SynthesisStageMonitor = SynthesisStageMonitor.process,
    private val onDiagnostic: (SynthesisStage, Int) -> Unit = { _, _ -> }
) : CanonicalNarrationEngine {
    override val identity = CanonicalEngineIdentity(
        edition.bookId, edition.editionId, edition.canonicalSha256,
        CanonicalNarrationEngine.SOURCE_GENERATED_TTS
    )
    private val handler = Handler(Looper.getMainLooper())
    private val tracker = ConfirmedImportedProgress(initialOffset)
    private val durations = mutableMapOf<Int, Long>()
    private val requestGate = SynthesisRequestGate(SynthesisEpoch(instanceToken, 0))
    private val requests = mutableMapOf<SynthesisRequestIdentity, PendingRequest>()
    private var epoch = SynthesisEpoch(instanceToken, 0)
    private var windowStart = 0
    private var pendingCanonicalOffset = initialOffset
    private var playAfterPendingSeek = false
    override fun cancelPendingPlay() { playAfterPendingSeek = false }
    override fun pendingPlayRequested(): Boolean = playAfterPendingSeek
    private var destroyed = false
    private var retryChunk: Int? = null
    private var retryExhausted = false
    private val voiceProfile: ImportedVoiceProfile
    private data class PendingRequest(
        val identity: SynthesisRequestIdentity,
        val partialFile: File,
        val cacheDigest: String,
        val retry: Boolean
    )

    init {
        val voice = tts.voice
        val enginePackage = tts.defaultEngine.orEmpty().ifBlank { "system-default" }
        val engineVersion = runCatching {
            @Suppress("DEPRECATION") context.packageManager.getPackageInfo(enginePackage, 0).versionName
        }.getOrNull().orEmpty().ifBlank { "unknown" }
        voiceProfile = ImportedVoiceProfile(voice?.locale?.toLanguageTag().orEmpty().ifBlank { "und" }, enginePackage, engineVersion, voice?.name.orEmpty().ifBlank { "default" })
        tts.setSpeechRate(1.0f)
        installListener()
    }

    override fun load(targetCanonicalOffset: Int, playAfterSeek: Boolean) {
        val canonicalOffset = targetCanonicalOffset.coerceIn(0, edition.canonicalLength)
        val generation = tracker.navigate(canonicalOffset)
        invalidateFor(SynthesisEpoch(epoch.engineInstance, generation))
        tts.stop()
        pendingCanonicalOffset = canonicalOffset
        playAfterPendingSeek = playAfterSeek
        if (!playAfterSeek) player.pause()
        player.clearMediaItems()
        windowStart = chunks.indexOfLast { it.start <= pendingCanonicalOffset }.coerceAtLeast(0)
        synthesize(windowStart)
    }

    override fun snapshot(): ImportedPlaybackSnapshot {
        if (player.mediaItemCount == 0) return tracker.snapshot()
        val index = (windowStart + player.currentMediaItemIndex).coerceIn(chunks.indices)
        val ready = player.playbackState == Player.STATE_READY && player.duration > 0
        if (ready) durations[index] = player.duration
        return tracker.observe(chunks[index], player.currentPosition, player.duration, ready, player.isPlaying)
    }

    override fun skip(step: HeadsetSkipPolicy, targetOffset: Int?) {
        if (targetOffset == null) return seekByTime(step.fallbackMs)
        val current = windowStart + player.currentMediaItemIndex
        if (player.mediaItemCount > 0 && player.playbackState == Player.STATE_READY &&
            current in chunks.indices && targetOffset in chunks[current].start until chunks[current].endExclusive) {
            // A skip within the prepared chunk should not discard its prefetched successor.
            val targetMs = pendingSeekMillis(chunks[current], targetOffset, player.duration)
            if (targetMs != null) {
                tracker.navigate(targetOffset)
                pendingCanonicalOffset = -1
                player.seekTo(targetMs)
                return
            }
        }
        load(targetOffset, player.playWhenReady || playAfterPendingSeek)
    }

    private fun seekByTime(deltaMs: Long) {
        if (deltaMs == 0L || player.mediaItemCount == 0) return
        val wasPlaying = player.playWhenReady || playAfterPendingSeek
        val current = (windowStart + player.currentMediaItemIndex.coerceAtLeast(0)).coerceIn(chunks.indices)
        if (player.playbackState == Player.STATE_READY && player.duration > 0) durations[current] = player.duration
        val target = CrossChunkSeek.target(
            current, player.currentPosition, deltaMs, chunks.size, durations, ::estimatedDuration
        )
        val chunk = chunks[target.chunkIndex]
        val duration = durations[target.chunkIndex] ?: estimatedDuration(target.chunkIndex)
        val canonical = chunk.start +
            (chunk.text.length * (target.positionMs.toDouble() / duration)).toInt().coerceIn(0, chunk.text.length)
        if (target.chunkIndex in windowStart until (windowStart + player.mediaItemCount)) {
            // Moving the playhead inside this queue must not cancel the next
            // chunk still being synthesized. Only load() replaces the window.
            tracker.navigate(canonical)
            pendingCanonicalOffset = -1
            val resume = playAfterPendingSeek
            playAfterPendingSeek = false
            player.seekTo(target.chunkIndex - windowStart, target.positionMs)
            if (resume) player.play()
        } else {
            load(canonical, wasPlaying)
        }
    }

    override fun onPlaybackStateChanged(state: Int) {
        if (state == Player.STATE_ENDED && retryExhausted && retryChunk != null) {
            cancelPendingPlay()
            player.pause() // a fresh Play now retries the missing chunk
        }
        if (state != Player.STATE_READY || player.mediaItemCount == 0 || player.duration <= 0L) return
        val index = (windowStart + player.currentMediaItemIndex).coerceIn(chunks.indices)
        durations[index] = player.duration
        val targetMs = pendingSeekMillis(chunks[index], pendingCanonicalOffset, player.duration) ?: return
        pendingCanonicalOffset = -1
        val resume = playAfterPendingSeek
        playAfterPendingSeek = false
        player.seekTo(targetMs)
        if (resume) player.play()
    }

    fun onTimelineUpdated() {
        // A cold MediaSession restore can replace a just-prefetched pair
        // with the original single item. Let any in-flight publication settle.
        if (destroyed || player.mediaItemCount == 0) return
        if (pendingCanonicalOffset < 0 && player.mediaItemCount != 1) return
        handler.post {
            if (destroyed || player.mediaItemCount == 0) return@post
            if (pendingCanonicalOffset >= 0) onPlaybackStateChanged(player.playbackState)
            if (player.mediaItemCount == 1 && retryChunk == null) synthesize(windowStart + 1)
        }
    }

    override fun onMediaItemTransition(reason: Int) {
        if (player.currentMediaItemIndex != 1) return
        handler.post {
            if (destroyed || player.currentMediaItemIndex != 1) return@post
            player.removeMediaItem(0)
            windowStart++
            synthesize(windowStart + 1)
        }
    }

    override fun onPositionDiscontinuity(reason: Int): ImportedPlaybackSnapshot {
        if (player.mediaItemCount == 0) return tracker.snapshot()
        val index = (windowStart + player.currentMediaItemIndex.coerceAtLeast(0)).coerceIn(chunks.indices)
        val duration = player.duration.takeIf { player.playbackState == Player.STATE_READY && it > 0 }
            ?: durations[index] ?: estimatedDuration(index)
        val chunk = chunks[index]
        val canonical = chunk.start +
            (chunk.text.length * (player.currentPosition.toDouble() / duration)).toInt().coerceIn(0, chunk.text.length)
        tracker.acceptAudioDiscontinuity(canonical, player.isPlaying)
        return tracker.snapshot()
    }

    override fun prepareExternalSeek() {
        tracker.prepareExternalSeek()
    }

    override fun destroy() {
        if (destroyed) return
        destroyed = true
        handler.removeCallbacksAndMessages(null)
        tts.setOnUtteranceProgressListener(null)
        invalidateFor(SynthesisEpoch(epoch.engineInstance, epoch.generation + 1))
    }

    private fun invalidateFor(nextEpoch: SynthesisEpoch) {
        retryChunk = null
        retryExhausted = false
        requestGate.advance(nextEpoch)?.let { previous ->
            requestGate.forget(previous)
            requests.remove(previous)?.partialFile?.delete()
        }
        epoch = nextEpoch
    }

    fun retryMissingAudio() {
        val missing = retryChunk
        if (missing != null) {
            retryChunk = null
            synthesize(missing)
        } else if (player.playbackState == Player.STATE_ENDED && player.hasNextMediaItem()) {
            player.seekToNextMediaItem()
        }
    }

    private fun synthesize(index: Int, retry: Boolean = false) {
        if (destroyed || index !in chunks.indices || index != windowStart + player.mediaItemCount ||
            index > windowStart + 1 || requests.keys.any(requestGate::isCurrent)) return
        val chunk = chunks[index]
        val digest = ImportedChunkIdentity.digest(edition.editionId, edition.canonicalSha256, chunk, voiceProfile)
        val identity = requestGate.begin(index, digest)
        val request = PendingRequest(identity, cache.importedTemporaryFile(digest, identity.partialToken), digest, retry)
        requests[identity] = request
        val ready = cache.importedFileFor(digest)
        if (ready.isFile && ready.length() > 0) {
            if (!isCurrent(request)) return rejectStale(request)
            ready.setLastModified(System.currentTimeMillis())
            stage(SynthesisStage.FILE_READY)
            publishReady(request, ready)
            return
        }
        synthesizeWithInstalledVoice(request, chunk)
    }

    private fun synthesizeWithInstalledVoice(request: PendingRequest, chunk: ImportedChunk) {
        if (!isCurrent(request)) return rejectStale(request)
        request.partialFile.delete()
        val ready = cache.importedFileFor(request.cacheDigest)
        if (ready.isFile && ready.length() > 0) {
            ready.setLastModified(System.currentTimeMillis())
            stage(SynthesisStage.FILE_READY)
            publishReady(request, ready)
            return
        }
        val result = tts.synthesizeToFile(chunk.text, Bundle(), request.partialFile, request.identity.callbackId)
        if (result == TextToSpeech.ERROR) handleError(request)
        else if (isCurrent(request)) stage(SynthesisStage.DISPATCH_ACCEPTED)
        else rejectStale(request)
    }

    private fun installListener() {
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) = handleStart(utteranceId)
            override fun onDone(utteranceId: String?) = handleCompletion(utteranceId, false)
            @Deprecated("Deprecated in Java") override fun onError(utteranceId: String?) = handleCompletion(utteranceId, true)
            override fun onError(utteranceId: String?, errorCode: Int) = handleCompletion(utteranceId, true, errorCode)
        })
    }

    private fun resolve(utteranceId: String?): PendingRequest? = requestGate.resolve(utteranceId)?.let(requests::get)

    private fun handleStart(utteranceId: String?) {
        handler.post {
            // Binder callbacks must not race the main-thread request map.
            val request = resolve(utteranceId) ?: return@post
            if (isCurrent(request)) stage(SynthesisStage.STARTED) else rejectStale(request)
        }
    }

    private fun handleCompletion(utteranceId: String?, error: Boolean, errorCode: Int = TextToSpeech.ERROR) {
        handler.post {
            // Binder callbacks must not race the main-thread request map.
            val request = resolve(utteranceId) ?: return@post
            if (!isCurrent(request)) return@post rejectStale(request)
            if (error) return@post handleError(request, errorCode)
            stage(SynthesisStage.DONE)
            if (!isCurrent(request)) return@post rejectStale(request)
            val ready = cache.importedFileFor(request.cacheDigest)
            if (!request.partialFile.isFile || request.partialFile.length() <= 0 || !request.partialFile.renameTo(ready)) {
                return@post handleError(request)
            }
            if (!isCurrent(request)) {
                ready.delete()
                return@post rejectStale(request)
            }
            stage(SynthesisStage.FILE_READY)
            publishReady(request, ready)
        }
    }

    private fun handleError(request: PendingRequest, errorCode: Int = TextToSpeech.ERROR) {
        if (!isCurrent(request)) return rejectStale(request)
        request.partialFile.delete()
        stage(SynthesisStage.ERROR, errorCode)
        finish(request)
        val index = request.identity.chunkIndex
        retryChunk = index
        retryExhausted = request.retry
        if (!request.retry) handler.postDelayed({
            if (!destroyed && epoch == request.identity.epoch && retryChunk == index) {
                retryChunk = null
                synthesize(index, retry = true)
            }
        }, 400L) else if (player.mediaItemCount == 0 || player.playbackState == Player.STATE_ENDED) {
            cancelPendingPlay()
            player.pause()
        }
    }

    private fun rejectStale(request: PendingRequest) {
        request.partialFile.delete()
        requestGate.forget(request.identity)
        requests.remove(request.identity, request)
        stage(SynthesisStage.STALE_REJECTED)
    }

    private fun isCurrent(request: PendingRequest): Boolean =
        !destroyed && requests[request.identity] === request && requestGate.isCurrent(request.identity) &&
            request.identity.chunkIndex in windowStart..(windowStart + 1)

    private fun publishReady(request: PendingRequest, file: File) {
        if (!isCurrent(request)) return rejectStale(request)
        val index = request.identity.chunkIndex
        val relative = index - windowStart
        val item = MediaItem.Builder().setUri(file.toURI().toString()).setMediaId("imported-audio-$relative")
            .setMediaMetadata(MediaMetadata.Builder().setTitle("StoryGlass narration").setArtist("Experimental imported edition").build()).build()
        val published = when {
            relative == 0 && player.mediaItemCount == 0 -> {
                if (!isCurrent(request)) return rejectStale(request)
                player.setMediaItem(item)
                player.prepare()
                true
            }
            relative == 1 && player.mediaItemCount == 1 -> {
                if (!isCurrent(request)) return rejectStale(request)
                val waiting = player.playbackState == Player.STATE_ENDED && player.playWhenReady
                player.addMediaItem(item)
                if (waiting && player.playWhenReady && player.currentMediaItemIndex == 0) player.seekTo(1, 0L)
                true
            }
            else -> false
        }
        if (!published) return handleError(request)
        stage(SynthesisStage.PLAYER_READY)
        finish(request)
        cache.trimImported((0 until player.mediaItemCount).mapNotNull { mediaIndex ->
            player.getMediaItemAt(mediaIndex).localConfiguration?.uri?.path?.let(::File)
        }.toSet())
        if (relative == 0) synthesize(index + 1)
    }

    private fun finish(request: PendingRequest) {
        requestGate.finishIfCurrent(request.identity)
        requests.remove(request.identity, request)
    }

    private fun stage(stage: SynthesisStage, errorCode: Int = 0) {
        stageMonitor.transition(stage)
        runCatching { onDiagnostic(stage, errorCode) }
    }

    private fun estimatedDuration(index: Int): Long =
        (chunks[index].text.length * ESTIMATED_MS_PER_CHARACTER).coerceAtLeast(1_000L)

    companion object { private const val ESTIMATED_MS_PER_CHARACTER = 60L }
}
