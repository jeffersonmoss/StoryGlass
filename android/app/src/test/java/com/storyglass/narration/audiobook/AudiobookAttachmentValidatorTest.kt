package com.storyglass.narration.audiobook

import com.storyglass.narration.importer.Digests
import com.storyglass.narration.persistence.AudiobookAttachmentEntity
import com.storyglass.narration.persistence.ImportedEditionEntity
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

@RunWith(RobolectricTestRunner::class)
class AudiobookAttachmentValidatorTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun validatesOnlyExactEditionBoundPrivateStorage() {
        val fixture = fixture()
        assertNotNull(ValidatedAudiobookAttachment.fromPrivateStorage(
            fixture.entity, fixture.edition, fixture.privateRoot
        ))
        assertNull(ValidatedAudiobookAttachment.fromPrivateStorage(
            fixture.entity.copy(editionId = "e".repeat(64)), fixture.edition, fixture.privateRoot
        ))
        assertNull(ValidatedAudiobookAttachment.fromPrivateStorage(
            fixture.entity.copy(cueCount = 2), fixture.edition, fixture.privateRoot
        ))
    }

    @Test fun rejectsStorageOutsidePrivateRootAndTamperedAudio() {
        val fixture = fixture()
        val outside = temporary.newFolder("outside")
        File(fixture.storageRoot, ValidatedAudiobookAttachment.MANIFEST_NAME).copyTo(
            File(outside, ValidatedAudiobookAttachment.MANIFEST_NAME)
        )
        assertNull(ValidatedAudiobookAttachment.fromPrivateStorage(
            fixture.entity.copy(storageRootPath = outside.path), fixture.edition, fixture.privateRoot
        ))
        File(fixture.storageRoot, "audio/chapter-01.opus").appendBytes(byteArrayOf(9))
        assertNull(ValidatedAudiobookAttachment.fromPrivateStorage(
            fixture.entity, fixture.edition, fixture.privateRoot
        ))
    }

    @Test fun acceptsV2OnlyWhenEntitySchemaMatchesDecodedManifest() {
        val fixture = fixture(AudiobookCueContract.SCHEMA_V2)
        assertNotNull(ValidatedAudiobookAttachment.fromPrivateStorage(
            fixture.entity, fixture.edition, fixture.privateRoot
        ))
        assertNull(ValidatedAudiobookAttachment.fromPrivateStorage(
            fixture.entity.copy(manifestSchemaVersion = AudiobookCueContract.SCHEMA_V1),
            fixture.edition,
            fixture.privateRoot
        ))
    }

    @Test fun v3SourceIdentityIsCheckedForColdAndAlreadyVerifiedPrivateStorage() {
        val fixture = fixture(AudiobookCueContract.SCHEMA_V3)
        assertNotNull(ValidatedAudiobookAttachment.fromPrivateStorage(
            fixture.entity, fixture.edition, fixture.privateRoot))
        val wrongSource = fixture.edition.copy(sourceSha256 = "e".repeat(64))
        assertNull(ValidatedAudiobookAttachment.fromPrivateStorage(
            fixture.entity, wrongSource, fixture.privateRoot))
        val bytes = File(fixture.storageRoot, ValidatedAudiobookAttachment.MANIFEST_NAME).readBytes()
        val manifest = requireNotNull(AudiobookCueManifestCodec.decode(bytes, fixture.edition.editionId,
            fixture.edition.canonicalSha256, fixture.edition.canonicalLength))
        assertNull(ValidatedAudiobookAttachment.fromVerifiedPrivateStorage(
            fixture.entity, wrongSource, fixture.privateRoot, manifest, bytes))
    }

    private fun fixture(schema: String = AudiobookCueContract.SCHEMA_V1): Fixture {
        val privateRoot = temporary.newFolder("no-backup")
        val storageRoot = File(privateRoot, "audiobooks/${"d".repeat(64)}").apply { mkdirs() }
        val media = File(storageRoot, "audio/chapter-01.opus").apply {
            parentFile?.mkdirs()
            writeBytes(byteArrayOf(1, 2, 3, 4))
        }
        val editionId = "a".repeat(64)
        val canonicalSha = "b".repeat(64)
        val manifest = AudiobookCueManifest(
            editionId, canonicalSha, 100,
            listOf(AudiobookTrack(
                "chapter-01", "audio/chapter-01.opus", "audio/ogg", Digests.sha256(media),
                media.length(), 1_000, 0, 100
            )),
            listOf(AudiobookCue(
                "chapter-01", 0, 1_000, 0, 100, "chapter@0", "sentence@0:100",
                if (AudiobookCueContract.hasWordCues(schema)) AudiobookCueContract.SOURCE_ASR_CTC_WORD
                else AudiobookCueContract.SOURCE_GENERATED,
                if (AudiobookCueContract.hasWordCues(schema)) 731 else 1_000
            )),
            schema,
            generationTiming = if (schema == AudiobookCueContract.SCHEMA_V3) AudiobookGenerationTiming(
                "c".repeat(64), "e".repeat(64), "f".repeat(64), 24_000,
                listOf(AudiobookGenerationSpan("chapter-01", 0, 24_000, 0, 100))) else null
        )
        val manifestBytes = AudiobookCueManifestCodec.encode(manifest)
        File(storageRoot, ValidatedAudiobookAttachment.MANIFEST_NAME).writeBytes(manifestBytes)
        val edition = ImportedEditionEntity(
            editionId, "imported:$editionId", "c".repeat(64), canonicalSha, "profile", 100, 1,
            "/private/source", "/private/canonical", 1
        )
        val entity = AudiobookAttachmentEntity(
            "d".repeat(64), editionId, "d".repeat(64), Digests.sha256(manifestBytes),
            schema, storageRoot.path, 1_000, 1, 1, 1
        )
        return Fixture(privateRoot, storageRoot, edition, entity)
    }

    private data class Fixture(
        val privateRoot: File,
        val storageRoot: File,
        val edition: ImportedEditionEntity,
        val entity: AudiobookAttachmentEntity
    )
}
