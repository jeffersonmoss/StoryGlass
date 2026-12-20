package com.storyglass.narration.persistence

import android.content.Context
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Exercises the real on-disk 9 -> 10 migration, including pre-existing reading state. */
@RunWith(RobolectricTestRunner::class)
class ManualReadingPositionMigrationTest {
    private val databaseName = "storyglass-manual-position-migration-test"

    @After fun cleanup() {
        ApplicationProvider.getApplicationContext<Context>().deleteDatabase(databaseName)
    }

    @Test fun migrationNineToTenAddsManualFieldsWithoutChangingBookOrSessionOffsets() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(databaseName)
                .callback(object : SupportSQLiteOpenHelper.Callback(9) {
                    override fun onCreate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                        db.execSQL("CREATE TABLE books (bookId TEXT NOT NULL PRIMARY KEY, title TEXT NOT NULL, canonicalLength INTEGER NOT NULL, currentCanonicalOffset INTEGER NOT NULL, updatedAtEpochMs INTEGER NOT NULL, fixtureVersion TEXT NOT NULL, author TEXT)")
                        db.execSQL("CREATE TABLE session_starts (sessionRowId INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, sessionId TEXT NOT NULL, bookId TEXT NOT NULL, startCanonicalOffset INTEGER NOT NULL, startedAtEpochMs INTEGER NOT NULL, lastCanonicalOffset INTEGER NOT NULL DEFAULT 0, lastCheckpointAtEpochMs INTEGER NOT NULL DEFAULT 0, endedAtEpochMs INTEGER, legacyEndUnknown INTEGER NOT NULL DEFAULT 0)")
                    }

                    override fun onUpgrade(db: androidx.sqlite.db.SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                })
                .build()
        )
        val database = helper.writableDatabase
        database.apply {
            execSQL("INSERT INTO books VALUES ('book', 'Preserved book', 1000, 400, 10, 'v1', NULL)")
            execSQL("INSERT INTO books VALUES ('unread', 'Unread book', 1000, 0, 99, 'v1', NULL)")
            execSQL("INSERT INTO session_starts VALUES (1, 'session-1', 'book', 0, 11, 400, 22, 33, 0)")
            StoryGlassDatabase.MIGRATION_9_10.migrate(this)
            query(
                "SELECT currentCanonicalOffset, manualReadingPosition, narrationCanonicalOffset " +
                    ", lastReadAtEpochMs, readAheadReturnOffset FROM books WHERE bookId = 'book'"
            ).use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(400, cursor.getInt(0))
                assertEquals(0, cursor.getInt(1))
                assertTrue(cursor.isNull(2))
                assertEquals(22, cursor.getLong(3))
                assertTrue(cursor.isNull(4))
            }
            query(
                "SELECT currentCanonicalOffset, lastReadAtEpochMs, readAheadReturnOffset " +
                    "FROM books WHERE bookId = 'unread'"
            ).use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(0, cursor.getInt(0))
                assertTrue(cursor.isNull(1))
                assertTrue(cursor.isNull(2))
            }
            query(
                "SELECT startCanonicalOffset, lastCanonicalOffset, endedAtEpochMs " +
                    "FROM session_starts WHERE sessionId = 'session-1'"
            ).use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(0, cursor.getInt(0))
                assertEquals(400, cursor.getInt(1))
                assertEquals(33, cursor.getLong(2))
            }
            query("SELECT COUNT(*) FROM session_starts").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(1, cursor.getInt(0))
            }
        }
        helper.close()
    }

    @Test fun migrationTenToElevenAddsUnknownHistoryMetricsWithoutChangingExistingRows() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(databaseName)
                .callback(object : SupportSQLiteOpenHelper.Callback(10) {
                    override fun onCreate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                        db.execSQL("CREATE TABLE session_starts (sessionRowId INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, sessionId TEXT NOT NULL, bookId TEXT NOT NULL, startCanonicalOffset INTEGER NOT NULL, startedAtEpochMs INTEGER NOT NULL, lastCanonicalOffset INTEGER NOT NULL DEFAULT 0, lastCheckpointAtEpochMs INTEGER NOT NULL DEFAULT 0, endedAtEpochMs INTEGER, legacyEndUnknown INTEGER NOT NULL DEFAULT 0)")
                    }

                    override fun onUpgrade(db: androidx.sqlite.db.SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                })
                .build()
        )
        val database = helper.writableDatabase
        database.apply {
            execSQL("INSERT INTO session_starts VALUES (1, 'old-session', 'book', 12, 100, 48, 200, 250, 0)")
            StoryGlassDatabase.MIGRATION_10_11.migrate(this)
            query(
                "SELECT startCanonicalOffset, lastCanonicalOffset, endedAtEpochMs, " +
                    "furthestExploredCanonicalOffset, narrationCanonicalOffset FROM session_starts WHERE sessionId = 'old-session'"
            ).use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(12, cursor.getInt(0))
                assertEquals(48, cursor.getInt(1))
                assertEquals(250, cursor.getLong(2))
                assertTrue(cursor.isNull(3))
                assertTrue(cursor.isNull(4))
            }
            query("SELECT COUNT(*) FROM session_starts").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(1, cursor.getInt(0))
            }
        }
        helper.close()
    }
}
