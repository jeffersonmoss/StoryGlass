package com.storyglass.narration.chat

import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.storyglass.narration.persistence.StoryGlassDatabase
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RoomMigrationTest {
    private val dbName = "storyglass-chat-migration-test"

    @get:Rule
    val helper = MigrationTestHelper(
        InstrumentationRegistry.getInstrumentation(),
        StoryGlassDatabase::class.java.canonicalName,
        FrameworkSQLiteOpenHelperFactory()
    )

    @Test fun migrationOneToTwoPreservesReaderRowsAndCreatesChatWithoutSession() {
        helper.createDatabase(dbName, 1).apply {
            execSQL("INSERT INTO books VALUES ('preserved', 'Synthetic preserved book', 100, 42, 7, 'v1')")
            execSQL("INSERT INTO reader_state VALUES (1, 'LIBRARY', NULL, NULL, 8)")
            close()
        }
        helper.runMigrationsAndValidate(dbName, 2, true, StoryGlassDatabase.MIGRATION_1_2).use { db ->
            db.query("SELECT currentCanonicalOffset FROM books WHERE bookId = 'preserved'").use {
                it.moveToFirst(); assertEquals(42, it.getInt(0))
            }
            db.query("SELECT COUNT(*) FROM session_starts").use { it.moveToFirst(); assertEquals(0, it.getInt(0)) }
            db.query("SELECT COUNT(*) FROM chat_conversations").use { it.moveToFirst(); assertEquals(0, it.getInt(0)) }
        }
    }

    @Test fun migrationTwoToThreePreservesReaderAndChatAndCreatesNoImportOrSession() {
        helper.createDatabase("storyglass-import-migration-test", 2).apply {
            execSQL("INSERT INTO books VALUES ('preserved', 'Synthetic preserved book', 100, 42, 7, 'v1')")
            execSQL("INSERT INTO reader_state VALUES (1, 'LIBRARY', NULL, NULL, 8)")
            execSQL("INSERT INTO chat_conversations VALUES ('conversation', 'preserved', 'model', 'OFF', 1, 9, 9)")
            execSQL("INSERT INTO chat_turns VALUES (1, 'conversation', 'USER', 'hello', 10, NULL, NULL, NULL)")
            close()
        }
        helper.runMigrationsAndValidate("storyglass-import-migration-test", 3, true, StoryGlassDatabase.MIGRATION_2_3).use { db ->
            db.query("SELECT currentCanonicalOffset FROM books WHERE bookId = 'preserved'").use { it.moveToFirst(); assertEquals(42, it.getInt(0)) }
            db.query("SELECT COUNT(*) FROM chat_turns").use { it.moveToFirst(); assertEquals(1, it.getInt(0)) }
            db.query("SELECT COUNT(*) FROM session_starts").use { it.moveToFirst(); assertEquals(0, it.getInt(0)) }
            db.query("SELECT COUNT(*) FROM imported_editions").use { it.moveToFirst(); assertEquals(0, it.getInt(0)) }
        }
    }

    @Test fun migrationThreeToFourPreservesPriorStateAndCreatesEmptyUsage() {
        helper.createDatabase("storyglass-provider-migration-test", 3).apply {
            execSQL("INSERT INTO books VALUES ('preserved', 'Generated preserved book', 100, 42, 7, 'v1')")
            execSQL("INSERT INTO reader_state VALUES (1, 'LIBRARY', NULL, NULL, 8)")
            execSQL("INSERT INTO chat_conversations VALUES ('conversation', 'preserved', 'model', 'OFF', 1, 9, 9)")
            execSQL("INSERT INTO chat_turns VALUES (1, 'conversation', 'ASSISTANT', 'generated answer', 10, 2, 3, 'COMPLETE')")
            close()
        }
        helper.runMigrationsAndValidate("storyglass-provider-migration-test", 4, true, StoryGlassDatabase.MIGRATION_3_4).use { db ->
            db.query("SELECT currentCanonicalOffset FROM books WHERE bookId = 'preserved'").use { it.moveToFirst(); assertEquals(42, it.getInt(0)) }
            db.query("SELECT COUNT(*) FROM chat_turns").use { it.moveToFirst(); assertEquals(1, it.getInt(0)) }
            db.query("SELECT COUNT(*) FROM chat_usage").use { it.moveToFirst(); assertEquals(0, it.getInt(0)) }
        }
    }

    @Test fun migrationFourToFivePreservesAllStateAndDoesNotFabricateProvenance() {
        helper.createDatabase("storyglass-provenance-migration-test", 4).apply {
            execSQL("INSERT INTO books VALUES ('preserved', 'Generated preserved book', 100, 42, 7, 'v1')")
            execSQL("INSERT INTO reader_state VALUES (1, 'LIBRARY', NULL, NULL, 8)")
            execSQL("INSERT INTO chat_conversations VALUES ('conversation', 'preserved', 'model', 'OFF', 1, 9, 9)")
            execSQL("INSERT INTO chat_turns VALUES (1, 'conversation', 'ASSISTANT', 'generated answer', 10, NULL, NULL, 'COMPLETE')")
            execSQL("INSERT INTO chat_usage VALUES (1, 'conversation', 'OPENROUTER', 2, 3, '0.001', 'PROVIDER_REPORTED', NULL, 10)")
            close()
        }
        helper.runMigrationsAndValidate("storyglass-provenance-migration-test", 5, true, StoryGlassDatabase.MIGRATION_4_5).use { db ->
            db.query("SELECT currentCanonicalOffset FROM books WHERE bookId = 'preserved'").use { it.moveToFirst(); assertEquals(42, it.getInt(0)) }
            db.query("SELECT COUNT(*) FROM chat_usage").use { it.moveToFirst(); assertEquals(1, it.getInt(0)) }
            db.query("SELECT COUNT(*) FROM bundle_provenance").use { it.moveToFirst(); assertEquals(0, it.getInt(0)) }
        }
    }

    @Test fun migrationFiveToSixPreservesAllStateAndCreatesNoAskReceipt() {
        helper.createDatabase("storyglass-ask-receipt-migration-test", 5).apply {
            execSQL("INSERT INTO books VALUES ('preserved', 'Generated preserved book', 100, 42, 7, 'v1')")
            execSQL("INSERT INTO reader_state VALUES (1, 'LIBRARY', NULL, NULL, 8)")
            close()
        }
        helper.runMigrationsAndValidate("storyglass-ask-receipt-migration-test", 6, true, StoryGlassDatabase.MIGRATION_5_6).use { db ->
            db.query("SELECT currentCanonicalOffset FROM books WHERE bookId = 'preserved'").use { it.moveToFirst(); assertEquals(42, it.getInt(0)) }
            db.query("SELECT COUNT(*) FROM lock_screen_ask_receipts").use { it.moveToFirst(); assertEquals(0, it.getInt(0)) }
        }
    }

    @Test fun migrationSixToSevenPreservesBookStateAndAddsNullAuthor() {
        helper.createDatabase("storyglass-author-migration-test", 6).apply {
            execSQL("INSERT INTO books VALUES ('preserved', 'Generated preserved book', 100, 42, 7, 'v1')")
            close()
        }
        helper.runMigrationsAndValidate("storyglass-author-migration-test", 7, true, StoryGlassDatabase.MIGRATION_6_7).use { db ->
            db.query("SELECT currentCanonicalOffset, author FROM books WHERE bookId = 'preserved'").use {
                it.moveToFirst()
                assertEquals(42, it.getInt(0))
                assertEquals(true, it.isNull(1))
            }
        }
    }

    @Test fun migrationSevenToEightPreservesEditionAndCreatesNoAudiobookAttachment() {
        helper.createDatabase("storyglass-audiobook-migration-test", 7).apply {
            execSQL("INSERT INTO books VALUES ('imported:book', 'Preserved book', 100, 42, 7, 'production-content-addressed-v1', 'Preserved creator')")
            execSQL("INSERT INTO imported_editions VALUES ('${"a".repeat(64)}', 'imported:book', '${"b".repeat(64)}', '${"c".repeat(64)}', 'profile', 100, 2, '/private/source', '/private/canonical', 9)")
            close()
        }
        helper.runMigrationsAndValidate(
            "storyglass-audiobook-migration-test", 8, true, StoryGlassDatabase.MIGRATION_7_8
        ).use { db ->
            db.query("SELECT currentCanonicalOffset, author FROM books WHERE bookId = 'imported:book'").use {
                it.moveToFirst()
                assertEquals(42, it.getInt(0))
                assertEquals("Preserved creator", it.getString(1))
            }
            db.query("SELECT COUNT(*) FROM imported_editions").use { it.moveToFirst(); assertEquals(1, it.getInt(0)) }
            db.query("SELECT COUNT(*) FROM audiobook_attachments").use { it.moveToFirst(); assertEquals(0, it.getInt(0)) }
        }
    }

    @Test fun migrationEightToNinePreservesLegacySessionStartWithoutInventingAnEnd() {
        helper.createDatabase("storyglass-session-history-migration-test", 8).apply {
            execSQL("INSERT INTO books VALUES ('preserved', 'Preserved book', 100, 42, 7, 'v1', NULL)")
            execSQL("INSERT INTO session_starts VALUES (1, 'session-1', 'preserved', 17, 23)")
            close()
        }
        helper.runMigrationsAndValidate(
            "storyglass-session-history-migration-test", 9, true, StoryGlassDatabase.MIGRATION_8_9
        ).use { db ->
            db.query("SELECT startCanonicalOffset, lastCanonicalOffset, lastCheckpointAtEpochMs, endedAtEpochMs, legacyEndUnknown FROM session_starts WHERE sessionId = 'session-1'").use {
                it.moveToFirst()
                assertEquals(17, it.getInt(0))
                assertEquals(17, it.getInt(1))
                assertEquals(23, it.getLong(2))
                assertEquals(true, it.isNull(3))
                assertEquals(1, it.getInt(4))
            }
        }
    }
}
