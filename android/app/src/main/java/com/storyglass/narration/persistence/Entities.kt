package com.storyglass.narration.persistence

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.ColumnInfo
import com.storyglass.narration.audiobook.AudiobookCueContract

@Entity(tableName = "books")
data class BookEntity(
    @PrimaryKey val bookId: String,
    val title: String,
    val canonicalLength: Int,
    val currentCanonicalOffset: Int,
    val updatedAtEpochMs: Long,
    val fixtureVersion: String,
    /** Optional creator metadata; appended to preserve positional callers. */
    val author: String? = null,
    @ColumnInfo(defaultValue = "0") val manualReadingPosition: Boolean = false,
    val narrationCanonicalOffset: Int? = null,
    val lastReadAtEpochMs: Long? = null,
    val readAheadReturnOffset: Int? = null
)

val BookEntity.narrationResumeOffset: Int
    get() = (narrationCanonicalOffset ?: currentCanonicalOffset).coerceIn(0, canonicalLength)

@Entity(
    tableName = "bookmarks",
    foreignKeys = [ForeignKey(
        entity = BookEntity::class,
        parentColumns = ["bookId"],
        childColumns = ["bookId"],
        onDelete = ForeignKey.CASCADE
    )],
    indices = [
        Index(value = ["bookId", "canonicalOffset"], unique = true),
        Index(value = ["bookId", "createdAtEpochMs", "bookmarkRowId"])
    ]
)
data class BookmarkEntity(
    @PrimaryKey(autoGenerate = true) val bookmarkRowId: Long = 0,
    val bookId: String,
    val canonicalOffset: Int,
    val createdAtEpochMs: Long
)

/**
 * One durable reading session. The start is immutable; the last checkpoint and
 * optional end are recorded independently so history never rewrites where a
 * session began.
 */
@Entity(
    tableName = "session_starts",
    foreignKeys = [ForeignKey(
        entity = BookEntity::class,
        parentColumns = ["bookId"],
        childColumns = ["bookId"],
        onDelete = ForeignKey.CASCADE
    )],
    indices = [
        Index(value = ["sessionId"], unique = true),
        Index(value = ["bookId", "startedAtEpochMs", "sessionRowId"])
    ]
)
data class ReadingSessionEntity(
    @PrimaryKey(autoGenerate = true) val sessionRowId: Long = 0,
    val sessionId: String,
    val bookId: String,
    val startCanonicalOffset: Int,
    val startedAtEpochMs: Long,
    @ColumnInfo(defaultValue = "0") val lastCanonicalOffset: Int = startCanonicalOffset,
    @ColumnInfo(defaultValue = "0") val lastCheckpointAtEpochMs: Long = startedAtEpochMs,
    val endedAtEpochMs: Long? = null,
    /** Pre-v9 rows had no reliable end state; do not present them as active. */
    @ColumnInfo(defaultValue = "0") val legacyEndUnknown: Boolean = false,
    /** Null on migrated rows because older versions did not retain maximum progress. */
    val furthestExploredCanonicalOffset: Int? = startCanonicalOffset,
    /** Last confirmed narration position for this session, independent of visual reading. */
    val narrationCanonicalOffset: Int? = null
)

/** Kept while callers migrate from the old start-only name. */
typealias SessionStartEntity = ReadingSessionEntity

@Entity(tableName = "reader_state")
data class ReaderStateEntity(
    @PrimaryKey val singletonId: Int = SINGLETON_ID,
    val route: String,
    val activeBookId: String?,
    val activeSessionId: String?,
    val updatedAtEpochMs: Long
) {
    companion object {
        const val SINGLETON_ID = 1
        const val LIBRARY = "LIBRARY"
        const val READER = "READER"
    }
}

data class RestoredReader(
    val state: ReaderStateEntity,
    val book: BookEntity?
)

@Entity(
    tableName = "chat_conversations",
    foreignKeys = [ForeignKey(
        entity = BookEntity::class,
        parentColumns = ["bookId"],
        childColumns = ["bookId"],
        onDelete = ForeignKey.CASCADE
    )],
    indices = [
        Index(value = ["bookId"]),
        Index(value = ["bookId", "modelStableId", "spoilerMode"], unique = true)
    ]
)
data class ChatConversationEntity(
    @PrimaryKey val conversationId: String,
    val bookId: String,
    val modelStableId: String,
    val spoilerMode: String,
    val lastBoundarySeq: Int?,
    val createdAtEpochMs: Long,
    val updatedAtEpochMs: Long
)

@Entity(
    tableName = "chat_turns",
    foreignKeys = [ForeignKey(
        entity = ChatConversationEntity::class,
        parentColumns = ["conversationId"],
        childColumns = ["conversationId"],
        onDelete = ForeignKey.CASCADE
    )],
    indices = [Index(value = ["conversationId", "turnRowId"])]
)
data class ChatTurnEntity(
    @PrimaryKey(autoGenerate = true) val turnRowId: Long = 0,
    val conversationId: String,
    val role: String,
    val normalizedText: String,
    val createdAtEpochMs: Long,
    val syntheticInputTokens: Int?,
    val syntheticOutputTokens: Int?,
    val finishState: String?
)

@Entity(
    tableName = "chat_usage",
    foreignKeys = [ForeignKey(
        entity = ChatTurnEntity::class,
        parentColumns = ["turnRowId"],
        childColumns = ["assistantTurnRowId"],
        onDelete = ForeignKey.CASCADE
    )],
    indices = [Index(value = ["conversationId"])]
)
data class ChatUsageEntity(
    @PrimaryKey val assistantTurnRowId: Long,
    val conversationId: String,
    val provider: String,
    val inputTokens: Int,
    val outputTokens: Int,
    val costDecimal: String?,
    val costProvenance: String,
    val pricingVersion: String?,
    val createdAtEpochMs: Long
)

@Entity(
    tableName = "lock_screen_ask_receipts",
    foreignKeys = [ForeignKey(entity = ChatTurnEntity::class, parentColumns = ["turnRowId"], childColumns = ["assistantTurnRowId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index(value = ["assistantTurnRowId"], unique = true)]
)
data class LockScreenAskReceiptEntity(
    @PrimaryKey val jobId: String,
    val conversationId: String,
    val assistantTurnRowId: Long,
    val completedAtEpochMs: Long
)

@Entity(tableName = "chat_preferences")
data class ChatPreferenceEntity(
    @PrimaryKey val singletonId: Int = SINGLETON_ID,
    val selectedModelStableId: String,
    val selectedSpoilerMode: String,
    @ColumnInfo(defaultValue = "0") val lockScreenTextEnabled: Boolean = false,
    @ColumnInfo(defaultValue = "0") val lockScreenAnswerPreviewEnabled: Boolean = false,
    @ColumnInfo(defaultValue = "0") val lockScreenFakeVoiceEnabled: Boolean = false,
    val updatedAtEpochMs: Long
) {
    companion object { const val SINGLETON_ID = 1 }
}

@Entity(
    tableName = "imported_editions",
    foreignKeys = [ForeignKey(
        entity = BookEntity::class,
        parentColumns = ["bookId"],
        childColumns = ["bookId"],
        onDelete = ForeignKey.CASCADE
    )],
    indices = [Index(value = ["bookId"], unique = true), Index(value = ["sourceSha256"])]
)
data class ImportedEditionEntity(
    @PrimaryKey val editionId: String,
    val bookId: String,
    val sourceSha256: String,
    val canonicalSha256: String,
    val extractionProfile: String,
    val canonicalLength: Int,
    val paragraphCount: Int,
    val sourcePath: String,
    val canonicalTextPath: String,
    val importedAtEpochMs: Long
)

@Entity(
    tableName = "authenticated_bundles",
    foreignKeys = [ForeignKey(
        entity = ImportedEditionEntity::class,
        parentColumns = ["editionId"],
        childColumns = ["editionId"],
        onDelete = ForeignKey.CASCADE
    )],
    indices = [Index(value = ["editionId"], unique = true)]
)
data class AuthenticatedBundleEntity(
    @PrimaryKey val bundleId: String,
    val editionId: String,
    val bundleSha256: String,
    val signerKeyId: String,
    val bundlePath: String,
    val attachedAtEpochMs: Long
)

@Entity(
    tableName = "bundle_provenance",
    foreignKeys = [ForeignKey(
        entity = AuthenticatedBundleEntity::class,
        parentColumns = ["bundleId"],
        childColumns = ["bundleId"],
        onDelete = ForeignKey.CASCADE
    )],
    indices = [Index(value = ["editionId"], unique = true)]
)
data class BundleProvenanceEntity(
    @PrimaryKey val bundleId: String,
    val editionId: String,
    val sourceBibleSha256: String,
    val exportProfile: String,
    val provenanceSchemaVersion: String,
    val bundleSchemaVersion: String,
    val provenanceSha256: String
)

@Entity(
    tableName = "audiobook_attachments",
    foreignKeys = [ForeignKey(
        entity = ImportedEditionEntity::class,
        parentColumns = ["editionId"],
        childColumns = ["editionId"],
        onDelete = ForeignKey.CASCADE
    )],
    indices = [Index(value = ["editionId"], unique = true)]
)
data class AudiobookAttachmentEntity(
    @PrimaryKey val audiobookId: String,
    val editionId: String,
    val packageSha256: String,
    val manifestSha256: String,
    val manifestSchemaVersion: String,
    val storageRootPath: String,
    val totalDurationMs: Long,
    val trackCount: Int,
    val cueCount: Int,
    val attachedAtEpochMs: Long
) {
    init {
        require(AudiobookCueContract.SHA256.matches(audiobookId))
        require(AudiobookCueContract.SHA256.matches(editionId))
        require(audiobookId == packageSha256 && AudiobookCueContract.SHA256.matches(packageSha256))
        require(AudiobookCueContract.SHA256.matches(manifestSha256))
        require(AudiobookCueContract.isSupportedSchema(manifestSchemaVersion))
        require(storageRootPath.length in 1..1_024 && '\u0000' !in storageRootPath)
        require(totalDurationMs in 1..AudiobookCueContract.MAX_TOTAL_DURATION_MS)
        require(trackCount in 1..AudiobookCueContract.MAX_TRACKS)
        require(cueCount in 1..AudiobookCueContract.maxCuesFor(manifestSchemaVersion))
        require(attachedAtEpochMs >= 0)
    }
}
