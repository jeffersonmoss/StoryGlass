package com.storyglass.narration.diagnostics

import android.content.Context
import android.content.pm.ApplicationInfo
import android.util.AtomicFile
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Bounded rolling debug flight recorder, independent of chat diagnostics and playback work. */
class MediaCommandTrace(
    private val file: File,
    private val enabled: Boolean,
    private val clock: () -> Long = System::currentTimeMillis
) : AutoCloseable {
    private val queue = ArrayDeque<Event>()
    private val writer = Executors.newSingleThreadScheduledExecutor { task ->
        Thread(task, "StoryGlass playback trace").apply { isDaemon = true }
    }
    private var scheduled = false
    private var closed = false
    private var dropped = 0

    enum class Kind {
        SCREEN_ON, MEDIA_BUTTON, PLAY_REQUEST, PAUSE_REQUEST, PLAY_WHEN_READY,
        PLAYING_CHANGED, PLAYBACK_STATE, FOCUS_CHANGE, FOCUS_GATE, POCKET_RESUME,
        SKIP_REQUEST, POSITION_CHANGED, STOP_REQUEST, SERVICE_CREATED, SERVICE_DESTROYED,
        TASK_REMOVED, PLAYER_ERROR, SUPPRESSION_CHANGED, ITEM_TRANSITION, TIMELINE_CHANGED,
        NOISY_AUDIO, OUTPUT_DEVICES_CHANGED, OUTPUT_SELECTION, CONTROLLER_COMMAND,
        INTERNAL_PAUSE, SOURCE_ACTIVATION, SOURCE_READY, SOURCE_FAILURE, SYNTHESIS_STAGE,
        RECORDING_CHANGED, AUDIO_MODE_CHANGED
    }

    enum class PauseReason { AUDIO_FOCUS, FOCUS_DENIED, VOICE_SELECTION, POCKET_ASK, SOURCE_ACTIVATION, SOURCE_FAILURE, READER_BACK }

    data class Event(
        val kind: Kind,
        val observedAtEpochMs: Long,
        val uptimeMs: Long,
        val playWhenReady: Boolean,
        val playing: Boolean,
        val playbackState: Int,
        val speakerPreferred: Boolean,
        val parameter: Int = 0,
        val keyCode: Int = -1,
        val keyAction: Int = -1,
        val keyRepeat: Int = 0,
        val keyFlags: Int = 0,
        val keySource: Int = 0,
        val keyDeviceId: Int = -1,
        val keyDownTimeMs: Long = -1,
        val keyEventTimeMs: Long = -1,
        val positionMs: Long = -1,
        val itemIndex: Int = -1,
        val processId: Int = 0,
        val sourceKind: Int = 0,
        val sourceGeneration: Long = 0,
        val canonicalOffset: Int = 0,
        val mediaItemCount: Int = 0,
        val bufferedMs: Long = 0,
        val durationMs: Long = -1,
        val suppressionReason: Int = 0,
        val pendingPlay: Boolean = false,
        val pendingActivationPlay: Boolean = false,
        val pendingRestore: Boolean = false,
        val speed: Float = 1f,
        val errorCode: Int = 0,
        val controllerUid: Int = -1,
        val controllerPackage: String = "",
        val recordingCount: Int = -1,
        val audioMode: Int = -1,
        val musicMuted: Int = -1,
        val musicVolume: Int = -1,
        val editionId: String = ""
    )

    fun isCapturing(): Boolean = enabled

    /** Never waits for disk, and cannot grow the service persistence/synthesis queue. */
    fun enqueue(event: Event) = synchronized(queue) {
        if (!enabled || closed) return@synchronized
        if (queue.size == MAX_PENDING) { queue.removeFirst(); dropped++ }
        queue.addLast(event)
        if (!scheduled) {
            scheduled = true
            writer.schedule(::drain, FLUSH_DELAY_MS, TimeUnit.MILLISECONDS)
        }
    }

    private fun drain() {
        val batch = synchronized(queue) {
            val result = queue.toList() to dropped
            queue.clear(); dropped = 0; scheduled = false
            result
        }
        recordBatch(batch.first, batch.second)
    }

    /** Shutdown drains the bounded pending batch off-main; it never waits on the player thread. */
    override fun close() = synchronized(queue) {
        closed = true
        writer.shutdown()
    }

    internal fun awaitClosed(timeoutMs: Long): Boolean = writer.awaitTermination(timeoutMs, TimeUnit.MILLISECONDS)

    @Synchronized fun record(event: Event): Boolean = recordBatch(listOf(event), 0)

    @Synchronized private fun recordBatch(events: List<Event>, droppedBefore: Int): Boolean {
        if (!isCapturing()) return false
        return runCatching {
            val rows = events.mapIndexed { index, event ->
                JSONObject().put("schema", 3).put("kind", event.kind.name)
                .put("observedAtEpochMs", event.observedAtEpochMs).put("uptimeMs", event.uptimeMs)
                .put("playWhenReady", event.playWhenReady).put("playing", event.playing)
                .put("playbackState", event.playbackState).put("speakerPreferred", event.speakerPreferred)
                .put("parameter", event.parameter).put("keyCode", event.keyCode)
                .put("keyAction", event.keyAction).put("keyRepeat", event.keyRepeat)
                .put("keyFlags", event.keyFlags).put("keySource", event.keySource)
                .put("keyDeviceId", event.keyDeviceId).put("keyDownTimeMs", event.keyDownTimeMs)
                .put("keyEventTimeMs", event.keyEventTimeMs)
                .put("positionMs", event.positionMs).put("itemIndex", event.itemIndex)
                .put("processId", event.processId).put("sourceKind", event.sourceKind)
                .put("sourceGeneration", event.sourceGeneration).put("canonicalOffset", event.canonicalOffset)
                .put("mediaItemCount", event.mediaItemCount).put("bufferedMs", event.bufferedMs)
                .put("durationMs", event.durationMs).put("suppressionReason", event.suppressionReason)
                .put("pendingPlay", event.pendingPlay).put("pendingActivationPlay", event.pendingActivationPlay)
                .put("pendingRestore", event.pendingRestore).put("speed", event.speed)
                .put("errorCode", event.errorCode).put("controllerUid", event.controllerUid)
                .put("controllerPackage", event.controllerPackage.takeIf { PACKAGE.matches(it) }.orEmpty())
                .put("recordingCount", event.recordingCount).put("audioMode", event.audioMode)
                .put("musicMuted", event.musicMuted).put("musicVolume", event.musicVolume)
                .put("editionId", event.editionId.takeIf { SHA256.matches(it) }.orEmpty())
                .put("droppedBefore", if (index == 0) droppedBefore else 0).toString()
            }
            file.parentFile?.mkdirs()
            val atomic = AtomicFile(file)
            val previous = if (file.isFile || File(file.path + ".bak").isFile) {
                atomic.openRead().use { input ->
                    // Corrupt/oversized old files must not cause an unbounded allocation.
                    val buffer = ByteArray(MAX_BYTES + 1)
                    var size = 0
                    while (size < buffer.size) {
                        val count = input.read(buffer, size, buffer.size - size)
                        if (count < 0) break
                        size += count
                    }
                    if (size > MAX_BYTES) emptyList() else String(buffer, 0, size, Charsets.UTF_8).lineSequence()
                        .filter { it.isNotBlank() }.take(MAX_RECORDS).toList()
                }
            } else emptyList()
            val cutoff = clock() - RETENTION_MS
            val retained = (previous + rows).filter { line ->
                runCatching { JSONObject(line).getLong("observedAtEpochMs") >= cutoff }.getOrDefault(false)
            }.takeLast(MAX_RECORDS).toMutableList()
            var totalBytes = retained.sumOf { it.toByteArray(Charsets.UTF_8).size + 1 }
            var first = 0
            while (totalBytes > MAX_BYTES && first < retained.size) {
                totalBytes -= retained[first++].toByteArray(Charsets.UTF_8).size + 1
            }
            val bytes = retained.drop(first).joinToString("\n", postfix = if (first < retained.size) "\n" else "")
                .toByteArray(Charsets.UTF_8)
            var output: java.io.FileOutputStream? = null
            try {
                output = atomic.startWrite()
                output.write(bytes)
                atomic.finishWrite(output)
            } catch (failure: Exception) {
                atomic.failWrite(output)
                throw failure
            }
            true
        }.getOrDefault(false)
    }

    companion object {
        const val MAX_RECORDS = 4_096
        const val MAX_BYTES = 2_097_152
        const val MAX_PENDING = 128
        const val RETENTION_MS = 7 * 24 * 60 * 60 * 1_000L
        private const val FLUSH_DELAY_MS = 200L
        private val PACKAGE = Regex("[A-Za-z0-9_.]{1,160}")
        private val SHA256 = Regex("[0-9a-f]{64}")

        fun create(context: Context): MediaCommandTrace {
            val enabled = context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
            return MediaCommandTrace(File(context.noBackupFilesDir,
                "runtime-diagnostics/media-commands.jsonl"), enabled)
        }
    }
}
