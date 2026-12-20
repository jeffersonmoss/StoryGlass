package com.storyglass.narration.playback.imported

import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import com.storyglass.narration.audiobook.AudiobookCueMap
import com.storyglass.narration.playback.HeadsetSkipPolicy
import com.storyglass.narration.audiobook.ValidatedAudiobookAttachment
import java.io.File

class AttachedAudiobookEngine(
    private val player: Player,
    private val attachment: ValidatedAudiobookAttachment,
    canonicalText: String
) : CanonicalNarrationEngine {
    override val identity = CanonicalEngineIdentity(
        attachment.bookId, attachment.entity.editionId,
        attachment.manifest.canonicalSha256, CanonicalNarrationEngine.SOURCE_ATTACHED_AUDIOBOOK
    )
    private val cueMap = AudiobookCueMap(attachment.manifest, canonicalText)
    private var generation = 0L
    private var lastSnapshot = ImportedPlaybackSnapshot(0, 0, null, false, false)
    private var unsupportedTarget = false
    private val navigation = PausedCanonicalNavigation()

    /**
     * Explicit navigation may land exactly on a confirmed cue boundary. Replaying that cue is
     * safe, and [PausedCanonicalNavigation] retains the requested text position while paused.
     */
    override fun canSeekToCanonical(canonicalOffset: Int): Boolean =
        cueMap.resumeLocationForCanonical(canonicalOffset) != null

    fun canResumeAtCanonical(canonicalOffset: Int): Boolean =
        cueMap.resumeLocationForCanonical(canonicalOffset) != null

    fun canRestore(receipt: AttachedAudioResumeStore.Receipt): Boolean = trackFor(receipt) != null

    /** Restores physical audio time only after the service has matched its confirmed canonical boundary. */
    fun restore(receipt: AttachedAudioResumeStore.Receipt, playAfterSeek: Boolean): Boolean {
        val track = trackFor(receipt) ?: return false
        loadAt(
            RewindTarget(track.first, receipt.positionMs), receipt.confirmedCanonicalOffset,
            playAfterSeek, fallbackConfirmedOffset = receipt.confirmedCanonicalOffset, preservePausedTarget = false
        )
        return true
    }

    fun resumeReceipt(): AttachedAudioResumeStore.Receipt? {
        if (unsupportedTarget || player.mediaItemCount != attachment.manifest.tracks.size ||
            player.playbackState != Player.STATE_READY) return null
        val index = player.currentMediaItemIndex
        val track = attachment.manifest.tracks.getOrNull(index) ?: return null
        val position = player.currentPosition
        if (position !in 0..track.durationMs) return null
        val snapshot = snapshot().takeIf { it.ready } ?: return null
        return AttachedAudioResumeStore.Receipt(
            identity.editionId, track.sha256, track.trackId,
            snapshot.confirmedCanonicalOffset, position
        )
    }

    override fun load(targetCanonicalOffset: Int, playAfterSeek: Boolean) = loadAt(
        cueMap.resumeLocationForCanonical(targetCanonicalOffset), targetCanonicalOffset, playAfterSeek
    )

    /** Uses the same bounded mapping as an explicit seek. */
    fun loadForActivation(targetCanonicalOffset: Int, playAfterSeek: Boolean) =
        load(targetCanonicalOffset, playAfterSeek)

    private fun loadAt(
        location: RewindTarget?, targetCanonicalOffset: Int, playAfterSeek: Boolean,
        fallbackConfirmedOffset: Int? = null, preservePausedTarget: Boolean = true
    ) {
        // A receipt restores physical audio time. Its confirmed spoiler anchor may be minutes
        // behind that time, so it must not masquerade as an explicit paused text seek.
        if (preservePausedTarget) navigation.navigate(targetCanonicalOffset.coerceIn(0, attachment.manifest.canonicalLength))
        else navigation.clear()
        val resolved = location ?: run {
            generation++
            unsupportedTarget = true
            player.pause()
            lastSnapshot = ImportedPlaybackSnapshot(
                generation,
                targetCanonicalOffset.coerceIn(0, attachment.manifest.canonicalLength),
                null,
                ready = false,
                playing = false
            )
            return
        }
        unsupportedTarget = false
        if (player.mediaItemCount != attachment.manifest.tracks.size) {
            val root = File(attachment.entity.storageRootPath)
            player.setMediaItems(attachment.manifest.tracks.map { track ->
                MediaItem.Builder()
                    .setUri(File(root, track.relativePath).toURI().toString())
                    .setMediaId("storyaudio:${track.trackId}")
                    .setMediaMetadata(MediaMetadata.Builder()
                        .setTitle("StoryGlass audiobook").setArtist("Attached audio").build())
                    .build()
            })
            player.prepare()
        }
        generation++
        player.seekTo(resolved.chunkIndex, resolved.positionMs)
        player.playWhenReady = playAfterSeek
        lastSnapshot = snapshotAt(resolved.chunkIndex, resolved.positionMs, fallbackConfirmedOffset)
    }

    override fun snapshot(): ImportedPlaybackSnapshot = if (unsupportedTarget) {
        lastSnapshot.copy(generation = generation, ready = false, playing = false)
    } else if (
        player.mediaItemCount == 0 || player.playbackState != Player.STATE_READY
    ) {
        lastSnapshot.copy(generation = generation, ready = false, playing = false)
    } else {
        snapshotAt(player.currentMediaItemIndex, player.currentPosition)
    }

    override fun skip(step: HeadsetSkipPolicy, targetOffset: Int?) {
        if (player.mediaItemCount == 0) return
        navigation.clear()
        unsupportedTarget = false
        val target = cueMap.skipTarget(player.currentMediaItemIndex, player.currentPosition, step, targetOffset)
        generation++
        player.seekTo(target.chunkIndex, target.positionMs)
        lastSnapshot = snapshotAt(target.chunkIndex, target.positionMs)
    }

    override fun onPlaybackStateChanged(state: Int) {
        if (!unsupportedTarget && state == Player.STATE_READY && player.mediaItemCount > 0) {
            lastSnapshot = snapshot()
        }
    }

    override fun onMediaItemTransition(reason: Int) {
        if (unsupportedTarget) return
        generation++
        if (player.mediaItemCount > 0) lastSnapshot = snapshot()
    }

    override fun onPositionDiscontinuity(reason: Int): ImportedPlaybackSnapshot {
        if (unsupportedTarget) return snapshot()
        generation++
        return if (player.playbackState == Player.STATE_READY) {
            snapshot().also { lastSnapshot = it }
        } else {
            lastSnapshot.copy(generation = generation, ready = false, playing = false)
                .also { lastSnapshot = it }
        }
    }

    override fun prepareExternalSeek() {
        navigation.clear()
    }

    override fun destroy() = Unit

    private fun trackFor(receipt: AttachedAudioResumeStore.Receipt): Pair<Int, com.storyglass.narration.audiobook.AudiobookTrack>? {
        if (receipt.confirmedCanonicalOffset !in 0..attachment.manifest.canonicalLength) return null
        val index = attachment.manifest.tracks.indexOfFirst {
            receipt.matches(identity.editionId, it.sha256, it.trackId, it.durationMs)
        }
        val track = attachment.manifest.tracks.getOrNull(index) ?: return null
        return index to track
    }

    private fun snapshotAt(
        trackIndex: Int, positionMs: Long, fallbackConfirmedOffset: Int? = null
    ): ImportedPlaybackSnapshot {
        navigation.offsetWhilePaused(player.isPlaying)?.let { target ->
            return ImportedPlaybackSnapshot(
                generation, target, null,
                ready = player.playbackState == Player.STATE_READY,
                playing = false
            ).also { lastSnapshot = it }
        }
        val mapped = cueMap.canonicalAt(trackIndex, positionMs)
            ?: return fallbackConfirmedOffset?.let { confirmed ->
                lastSnapshot.copy(
                    generation = generation, canonicalOffset = confirmed, highlight = null,
                    ready = false, playing = player.isPlaying,
                    confirmedCanonicalOffset = confirmed, confirmedWordEnd = confirmed
                )
            } ?: lastSnapshot.copy(generation = generation, ready = false, playing = player.isPlaying)
        return ImportedPlaybackSnapshot(
            generation, mapped.canonicalOffset, mapped.highlight,
            ready = player.playbackState == Player.STATE_READY, playing = player.isPlaying,
            isTimingGap = mapped.isTimingGap,
            confirmedCanonicalOffset = mapped.confirmedCanonicalOffset,
            confirmedWordEnd = mapped.confirmedWordEnd,
            isApproximate = mapped.isApproximate
        ).also { lastSnapshot = it }
    }
}
