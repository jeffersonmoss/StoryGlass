package com.storyglass.narration.persistence

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [BookEntity::class, BookmarkEntity::class, ReadingSessionEntity::class, ReaderStateEntity::class,
        ChatConversationEntity::class, ChatTurnEntity::class, ChatUsageEntity::class, ChatPreferenceEntity::class,
        ImportedEditionEntity::class, AuthenticatedBundleEntity::class, BundleProvenanceEntity::class,
        LockScreenAskReceiptEntity::class, AudiobookAttachmentEntity::class],
    version = 11,
    exportSchema = true
)
abstract class StoryGlassDatabase : RoomDatabase() {
    abstract fun storyGlassDao(): StoryGlassDao

    companion object {
        // The migrations from schema versions 3 and 4 are additive.
        const val NAME = "storyglass.db"
        private const val migration_source_version = 1
        @Volatile private var instance: StoryGlassDatabase? = null

        fun get(context: Context): StoryGlassDatabase = instance ?: synchronized(this) {
            instance ?: Room.databaseBuilder(context.applicationContext, StoryGlassDatabase::class.java, NAME)
                .setJournalMode(JournalMode.WRITE_AHEAD_LOGGING)
                .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7, MIGRATION_7_8, MIGRATION_8_9, MIGRATION_9_10, MIGRATION_10_11)
                .build()
                .also { instance = it }
        }

        val MIGRATION_1_2 = object : Migration(migration_source_version, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS `chat_conversations` (`conversationId` TEXT NOT NULL, `bookId` TEXT NOT NULL, `modelStableId` TEXT NOT NULL, `spoilerMode` TEXT NOT NULL, `lastBoundarySeq` INTEGER, `createdAtEpochMs` INTEGER NOT NULL, `updatedAtEpochMs` INTEGER NOT NULL, PRIMARY KEY(`conversationId`), FOREIGN KEY(`bookId`) REFERENCES `books`(`bookId`) ON UPDATE NO ACTION ON DELETE CASCADE )")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_chat_conversations_bookId` ON `chat_conversations` (`bookId`)")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_chat_conversations_bookId_modelStableId_spoilerMode` ON `chat_conversations` (`bookId`, `modelStableId`, `spoilerMode`)")
                db.execSQL("CREATE TABLE IF NOT EXISTS `chat_turns` (`turnRowId` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `conversationId` TEXT NOT NULL, `role` TEXT NOT NULL, `normalizedText` TEXT NOT NULL, `createdAtEpochMs` INTEGER NOT NULL, `syntheticInputTokens` INTEGER, `syntheticOutputTokens` INTEGER, `finishState` TEXT, FOREIGN KEY(`conversationId`) REFERENCES `chat_conversations`(`conversationId`) ON UPDATE NO ACTION ON DELETE CASCADE )")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_chat_turns_conversationId_turnRowId` ON `chat_turns` (`conversationId`, `turnRowId`)")
                db.execSQL("CREATE TABLE IF NOT EXISTS `chat_preferences` (`singletonId` INTEGER NOT NULL, `selectedModelStableId` TEXT NOT NULL, `selectedSpoilerMode` TEXT NOT NULL, `lockScreenTextEnabled` INTEGER NOT NULL DEFAULT 0, `lockScreenAnswerPreviewEnabled` INTEGER NOT NULL DEFAULT 0, `lockScreenFakeVoiceEnabled` INTEGER NOT NULL DEFAULT 0, `updatedAtEpochMs` INTEGER NOT NULL, PRIMARY KEY(`singletonId`))")
            }
        }

        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS `imported_editions` (`editionId` TEXT NOT NULL, `bookId` TEXT NOT NULL, `sourceSha256` TEXT NOT NULL, `canonicalSha256` TEXT NOT NULL, `extractionProfile` TEXT NOT NULL, `canonicalLength` INTEGER NOT NULL, `paragraphCount` INTEGER NOT NULL, `sourcePath` TEXT NOT NULL, `canonicalTextPath` TEXT NOT NULL, `importedAtEpochMs` INTEGER NOT NULL, PRIMARY KEY(`editionId`), FOREIGN KEY(`bookId`) REFERENCES `books`(`bookId`) ON UPDATE NO ACTION ON DELETE CASCADE )")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_imported_editions_bookId` ON `imported_editions` (`bookId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_imported_editions_sourceSha256` ON `imported_editions` (`sourceSha256`)")
                db.execSQL("CREATE TABLE IF NOT EXISTS `authenticated_bundles` (`bundleId` TEXT NOT NULL, `editionId` TEXT NOT NULL, `bundleSha256` TEXT NOT NULL, `signerKeyId` TEXT NOT NULL, `bundlePath` TEXT NOT NULL, `attachedAtEpochMs` INTEGER NOT NULL, PRIMARY KEY(`bundleId`), FOREIGN KEY(`editionId`) REFERENCES `imported_editions`(`editionId`) ON UPDATE NO ACTION ON DELETE CASCADE )")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_authenticated_bundles_editionId` ON `authenticated_bundles` (`editionId`)")
            }
        }

        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS `chat_usage` (`assistantTurnRowId` INTEGER NOT NULL, `conversationId` TEXT NOT NULL, `provider` TEXT NOT NULL, `inputTokens` INTEGER NOT NULL, `outputTokens` INTEGER NOT NULL, `costDecimal` TEXT, `costProvenance` TEXT NOT NULL, `pricingVersion` TEXT, `createdAtEpochMs` INTEGER NOT NULL, PRIMARY KEY(`assistantTurnRowId`), FOREIGN KEY(`assistantTurnRowId`) REFERENCES `chat_turns`(`turnRowId`) ON UPDATE NO ACTION ON DELETE CASCADE )")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_chat_usage_conversationId` ON `chat_usage` (`conversationId`)")
            }
        }

        val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS `bundle_provenance` (`bundleId` TEXT NOT NULL, `editionId` TEXT NOT NULL, `sourceBibleSha256` TEXT NOT NULL, `exportProfile` TEXT NOT NULL, `provenanceSchemaVersion` TEXT NOT NULL, `bundleSchemaVersion` TEXT NOT NULL, `provenanceSha256` TEXT NOT NULL, PRIMARY KEY(`bundleId`), FOREIGN KEY(`bundleId`) REFERENCES `authenticated_bundles`(`bundleId`) ON UPDATE NO ACTION ON DELETE CASCADE )")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_bundle_provenance_editionId` ON `bundle_provenance` (`editionId`)")
            }
        }

        val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS `lock_screen_ask_receipts` (`jobId` TEXT NOT NULL, `conversationId` TEXT NOT NULL, `assistantTurnRowId` INTEGER NOT NULL, `completedAtEpochMs` INTEGER NOT NULL, PRIMARY KEY(`jobId`), FOREIGN KEY(`assistantTurnRowId`) REFERENCES `chat_turns`(`turnRowId`) ON UPDATE NO ACTION ON DELETE CASCADE )")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_lock_screen_ask_receipts_assistantTurnRowId` ON `lock_screen_ask_receipts` (`assistantTurnRowId`)")
            }
        }

        val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // Additive nullable metadata only; all reading state and imported
                // file references remain untouched.
                db.execSQL("ALTER TABLE `books` ADD COLUMN `author` TEXT")
            }
        }

        val MIGRATION_7_8 = object : Migration(7, 8) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS `audiobook_attachments` (`audiobookId` TEXT NOT NULL, `editionId` TEXT NOT NULL, `packageSha256` TEXT NOT NULL, `manifestSha256` TEXT NOT NULL, `manifestSchemaVersion` TEXT NOT NULL, `storageRootPath` TEXT NOT NULL, `totalDurationMs` INTEGER NOT NULL, `trackCount` INTEGER NOT NULL, `cueCount` INTEGER NOT NULL, `attachedAtEpochMs` INTEGER NOT NULL, PRIMARY KEY(`audiobookId`), FOREIGN KEY(`editionId`) REFERENCES `imported_editions`(`editionId`) ON UPDATE NO ACTION ON DELETE CASCADE )")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_audiobook_attachments_editionId` ON `audiobook_attachments` (`editionId`)")
            }
        }

        /**
         * Existing start-only rows are retained exactly. Their later positions
         * and end state were never persisted, so initialize a usable checkpoint
         * at the immutable start and mark that missing end state explicitly.
         */
        val MIGRATION_9_10 = object : Migration(9, 10) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `books` ADD COLUMN `manualReadingPosition` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE `books` ADD COLUMN `narrationCanonicalOffset` INTEGER")
                db.execSQL("ALTER TABLE `books` ADD COLUMN `lastReadAtEpochMs` INTEGER")
                db.execSQL("ALTER TABLE `books` ADD COLUMN `readAheadReturnOffset` INTEGER")
                db.execSQL("UPDATE `books` SET `lastReadAtEpochMs` = (SELECT MAX(`lastCheckpointAtEpochMs`) FROM `session_starts` WHERE `session_starts`.`bookId` = `books`.`bookId`)")
            }
        }

        /** Prior rows have no provable lifetime maximum or per-session narration endpoint. */
        val MIGRATION_10_11 = object : Migration(10, 11) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `session_starts` ADD COLUMN `furthestExploredCanonicalOffset` INTEGER")
                db.execSQL("ALTER TABLE `session_starts` ADD COLUMN `narrationCanonicalOffset` INTEGER")
            }
        }

        val MIGRATION_8_9 = object : Migration(8, 9) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `session_starts` ADD COLUMN `lastCanonicalOffset` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE `session_starts` ADD COLUMN `lastCheckpointAtEpochMs` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE `session_starts` ADD COLUMN `endedAtEpochMs` INTEGER")
                db.execSQL("ALTER TABLE `session_starts` ADD COLUMN `legacyEndUnknown` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("UPDATE `session_starts` SET `lastCanonicalOffset` = `startCanonicalOffset`, `lastCheckpointAtEpochMs` = `startedAtEpochMs`, `legacyEndUnknown` = 1")
            }
        }
    }
}
