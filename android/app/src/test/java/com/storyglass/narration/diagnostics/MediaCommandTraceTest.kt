package com.storyglass.narration.diagnostics

import android.view.KeyEvent
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MediaCommandTraceTest {
    private lateinit var directory: File
    private lateinit var file: File
    private var now = 1_000L
    private val recorders = mutableListOf<MediaCommandTrace>()

    @Before fun setup() {
        directory = Files.createTempDirectory("StoryGlass media trace tests.").toFile()
        File(directory, "TEMP_README.md").writeText("owner: MediaCommandTraceTest\nshared: no\npurpose: generated metadata trace tests; StoryGlass JVM tests on local machine, ${java.time.LocalDate.now()}\nneeded: until this test ends; costly: no\n")
        file = File(directory, "media-commands.jsonl")
    }

    @After fun cleanup() {
        recorders.forEach { it.close(); assertTrue(it.awaitClosed(5_000)) }
        directory.deleteRecursively()
    }

    private fun trace(enabled: Boolean = true) = MediaCommandTrace(file, enabled) { now }.also { recorders += it }
    private fun event(code: Int = KeyEvent.KEYCODE_MEDIA_PLAY, time: Long = now) = MediaCommandTrace.Event(
        MediaCommandTrace.Kind.MEDIA_BUTTON, time, 42,
        playWhenReady = false, playing = false, playbackState = 3, speakerPreferred = true,
        keyCode = code, keyAction = KeyEvent.ACTION_DOWN, keyDownTimeMs = 40, keyEventTimeMs = 42
    )

    @Test fun distinguishesExplicitCommandsFromToggleAndKeepsObservationTime() {
        val trace = trace()
        val codes = listOf(KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
        codes.forEachIndexed { i, code -> assertTrue(trace.record(event(code, i.toLong()))) }
        val rows = file.readLines().map(::JSONObject)
        assertEquals(codes, rows.map { it.getInt("keyCode") })
        assertEquals(listOf(0L, 1L, 2L), rows.map { it.getLong("observedAtEpochMs") })
        assertTrue(rows.all { !it.getBoolean("playing") && !it.getBoolean("playWhenReady") })
    }

    @Test fun ringRetainsNewestEventsAndIsStrictlyByteBounded() {
        val old = JSONObject().put("kind", "SCREEN_ON").put("observedAtEpochMs", 0).toString()
        file.writeText((0 until MediaCommandTrace.MAX_RECORDS).joinToString("\n", postfix = "\n") { old })
        assertTrue(trace().record(event(time = 25)))
        val rows = file.readLines().map(::JSONObject)
        assertEquals(MediaCommandTrace.MAX_RECORDS, rows.size)
        assertEquals(25, rows.last().getInt("observedAtEpochMs"))
        assertTrue(file.length() <= MediaCommandTrace.MAX_BYTES)
        // A large but bounded old ring must also be trimmed by bytes, not only rows.
        val padded = JSONObject(old).put("legacyPadding", "x".repeat(1_000)).toString()
        file.writeText((0 until 1_900).joinToString("\n", postfix = "\n") { padded })
        val recorder = trace()
        repeat(400) { recorder.enqueue(event(time = it.toLong())) }
        recorder.close()
        assertTrue(recorder.awaitClosed(5_000))
        assertTrue(file.length() <= MediaCommandTrace.MAX_BYTES)
        assertEquals(399L, JSONObject(file.readLines().last()).getLong("observedAtEpochMs"))
    }

    @Test fun rollingCaptureSurvivesOldDeadlineAndServiceRecreationPrunesOnlyOldRecords() {
        val recorder = trace()
        assertTrue(recorder.record(event(time = now)))
        now += 3 * 24 * 60 * 60 * 1_000L
        assertTrue(trace().isCapturing()) // The former 48-hour capture would already have stopped.
        assertTrue(trace().record(event(time = now)))
        assertEquals(2, file.readLines().size)
        now += MediaCommandTrace.RETENTION_MS
        assertTrue(trace().record(event(time = now)))
        assertEquals(2, file.readLines().size) // Exact cutoff retained; older row removed.
    }

    @Test fun stalePreferencesDoNotOverrideTheBuildCapturePolicy() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.getSharedPreferences("media_command_trace_v1", 0).edit()
            .putLong("capture_started_at", 1).commit()
        val recorder = MediaCommandTrace.create(context).also { recorders += it }
        assertEquals(com.storyglass.narration.BuildConfig.DEBUG, recorder.isCapturing())
    }

    @Test fun asyncQueueIsBoundedReportsDropsAndDrainsOnClose() {
        val recorder = trace()
        repeat(MediaCommandTrace.MAX_PENDING * 4) { recorder.enqueue(event(time = it.toLong())) }
        recorder.close()
        assertTrue(recorder.awaitClosed(5_000))
        val rows = file.readLines().map(::JSONObject)
        assertEquals((MediaCommandTrace.MAX_PENDING * 4 - 1).toLong(), rows.last().getLong("observedAtEpochMs"))
        assertEquals(MediaCommandTrace.MAX_PENDING * 4,
            rows.size + rows.sumOf { it.getInt("droppedBefore") })
        val before = file.readBytes()
        recorder.enqueue(event())
        assertArrayEquals(before, file.readBytes())
    }

    @Test fun malformedOversizedOldFileRecoversWithoutRetainingIt() {
        file.writeBytes(ByteArray(MediaCommandTrace.MAX_BYTES + 50) { 'x'.code.toByte() })
        assertTrue(trace().record(event()))
        assertEquals(1, file.readLines().size)
    }

    @Test fun disabledCaptureDoesNotCreateAnyFile() {
        assertFalse(trace(false).record(event()))
        assertFalse(file.exists())
    }

    @Test fun storageFailureCannotThrowIntoPlayback() {
        val obstruction = File(directory, "not-a-directory").apply { writeText("generated") }
        val trace = MediaCommandTrace(File(obstruction, "events"), true) { now }.also { recorders += it }
        assertFalse(trace.record(event()))
    }

    @Test fun schemaAcceptsOnlyFixedKindsNumericMetadataAndSanitizedControllerPackage() {
        trace().record(event())
        val row = JSONObject(file.readLines().single())
        assertEquals("MEDIA_BUTTON", row.getString("kind"))
        row.keys().forEach { key ->
            val value = row.get(key)
            assertTrue("Unexpected free-text field $key", key in setOf("kind", "controllerPackage", "editionId") || value is Number || value is Boolean)
        }
        assertFalse(row.has("text"))
        assertFalse(row.has("title"))
        assertFalse(row.has("bookId"))
        trace().record(event().copy(controllerPackage = "com.android.bluetooth"))
        assertEquals("com.android.bluetooth", JSONObject(file.readLines().last()).getString("controllerPackage"))
        trace().record(event().copy(controllerPackage = "not a package or private text"))
        assertEquals("", JSONObject(file.readLines().last()).getString("controllerPackage"))
    }

    @Test fun captureTransitionsRetainClockAndOnlyValidatedEditionIdentity() {
        val recorder = trace()
        val edition = "a".repeat(64)
        recorder.record(event().copy(kind = MediaCommandTrace.Kind.RECORDING_CHANGED,
            recordingCount = 1, positionMs = 42_000, editionId = edition,
            audioMode = 0, musicMuted = 0, musicVolume = 8))
        recorder.record(event(time = now + 5_000).copy(kind = MediaCommandTrace.Kind.RECORDING_CHANGED,
            recordingCount = 0, positionMs = 47_000, editionId = "not an edition or private prose"))
        val rows = file.readLines().map(::JSONObject)
        assertEquals(3, rows.first().getInt("schema"))
        assertEquals(edition, rows.first().getString("editionId"))
        assertEquals("", rows.last().getString("editionId"))
        assertEquals(listOf(1, 0), rows.map { it.getInt("recordingCount") })
        assertEquals(5_000L, rows.last().getLong("positionMs") - rows.first().getLong("positionMs"))
        assertEquals(8, rows.first().getInt("musicVolume"))
    }
}
