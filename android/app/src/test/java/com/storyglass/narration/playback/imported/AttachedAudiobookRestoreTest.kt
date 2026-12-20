package com.storyglass.narration.playback.imported

import androidx.media3.common.Player
import com.storyglass.narration.audiobook.*
import com.storyglass.narration.importer.Digests
import com.storyglass.narration.persistence.AudiobookAttachmentEntity
import com.storyglass.narration.persistence.ImportedEditionEntity
import java.io.File
import java.lang.reflect.Proxy
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class AttachedAudiobookRestoreTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun pausedPhysicalTimeRestoreDoesNotPinScreenToTheEarlierSpoilerAnchor() {
        File(temporary.root, "TEMP_README.md").writeText(
            "owner: AttachedAudiobookRestoreTest\nshared: no\nPurpose: generated attachment regression fixture.\n" +
                "Run: StoryGlass JVM tests on local machine, created ${java.time.LocalDate.now()}.\n" +
                "Needed until this test exits; JUnit cleans on success or failure. Costly to recreate: no.\n"
        )
        val text = "one two three four five six"
        val editionId = "a".repeat(64)
        val canonicalSha = Digests.sha256(text.toByteArray())
        val audio = byteArrayOf(1, 2, 3)
        val audioSha = Digests.sha256(audio)
        val root = temporary.newFolder("audiobooks")
        File(root, "audio").mkdirs()
        File(root, "audio/book.opus").writeBytes(audio)
        val json = """{
            "schema":"storyglass-audiobook-words-v2","editionId":"$editionId",
            "canonicalSha256":"$canonicalSha","canonicalLength":${text.length},
            "tracks":[{"trackId":"book","relativePath":"audio/book.opus","mediaType":"audio/ogg",
                "sha256":"$audioSha","byteLength":3,"durationMs":10000,"canonicalStart":0,"canonicalEndExclusive":${text.length}}],
            "cues":[[0,0,1000,0,3,0,0,${text.length},900],[0,9000,10000,24,27,0,0,${text.length},900]]
        }""".trimIndent().toByteArray()
        File(root, "manifest.json").writeBytes(json)
        val manifest = requireNotNull(AudiobookCueManifestCodec.decode(json, editionId, canonicalSha, text.length))
        val edition = ImportedEditionEntity(editionId, "imported:$editionId", "b".repeat(64), canonicalSha,
            "test", text.length, 1, "source", "canonical", 0)
        val entity = AudiobookAttachmentEntity("c".repeat(64), editionId, "c".repeat(64), Digests.sha256(json),
            manifest.schemaVersion, root.path, 10_000, 1, 2, 0)
        val attachment = requireNotNull(ValidatedAudiobookAttachment.fromPrivateStorage(entity, edition, temporary.root))
        var positionMs = 0L
        var playWhenReady = false
        val player = Proxy.newProxyInstance(Player::class.java.classLoader, arrayOf(Player::class.java)) { _, method, args ->
            when (method.name) {
                "getMediaItemCount" -> 1
                "getPlaybackState" -> Player.STATE_READY
                "getCurrentMediaItemIndex" -> 0
                "getCurrentPosition" -> positionMs
                "isPlaying", "getPlayWhenReady" -> playWhenReady
                "setPlayWhenReady" -> { playWhenReady = args!![0] as Boolean; null }
                "seekTo" -> { positionMs = args!!.last() as Long; null }
                else -> error("Unexpected player method: ${method.name}")
            }
        } as Player
        val engine = AttachedAudiobookEngine(player, attachment, text)
        engine.load(8, false)
        assertEquals(8, engine.snapshot().canonicalOffset)
        val receipt = AttachedAudioResumeStore.Receipt(editionId, audioSha, "book", 3, 5_000)
        assertTrue(engine.restore(receipt, false))
        val paused = engine.snapshot()
        assertTrue(paused.ready)
        assertFalse(paused.playing)
        assertTrue(paused.isApproximate)
        assertTrue(paused.canonicalOffset > 3)
        assertEquals(3, paused.confirmedCanonicalOffset)
        assertEquals(5_000L, engine.resumeReceipt()?.positionMs)
        assertEquals(3, engine.resumeReceipt()?.confirmedCanonicalOffset)
        assertTrue(engine.restore(receipt, true))
        assertTrue(engine.snapshot().playing)
        assertEquals(paused.canonicalOffset, engine.snapshot().canonicalOffset)
        engine.skip(com.storyglass.narration.playback.HeadsetSkipPolicy.BACK, 0)
        assertEquals(0L, positionMs)
        assertTrue(engine.snapshot().playing)
        playWhenReady = false
        engine.skip(com.storyglass.narration.playback.HeadsetSkipPolicy.FORWARD, null)
        assertEquals(8_000L, positionMs)
        assertFalse(engine.snapshot().playing)
        assertEquals(8_000L, engine.resumeReceipt()?.positionMs)
    }
}
