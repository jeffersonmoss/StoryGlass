package com.storyglass.narration.library.reviews

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.withTransaction
import com.storyglass.narration.core.AuthorNames

enum class ReviewScope { BOOK, AUTHOR }

data class ReviewOrigin(val bookId: String, val title: String, val author: String?, val editionId: String?)

/** This independent database intentionally has no cascade from the device library. */
@Entity(tableName = "library_notes", primaryKeys = ["scope", "targetKey"])
data class LibraryNoteEntity(val scope: String, val targetKey: String, val text: String, val revisionId: Long)

@Entity(tableName = "library_note_revisions", indices = [Index(value = ["scope", "targetKey"])])
data class LibraryNoteRevisionEntity(
    @PrimaryKey(autoGenerate = true) val revisionId: Long = 0,
    val scope: String, val targetKey: String, val text: String,
    val originBookId: String, val originTitle: String, val originAuthor: String?, val originEditionId: String?,
    val createdAtEpochMs: Long
)

@Dao
interface LibraryReviewDao {
    @Query("SELECT * FROM library_notes WHERE scope = :scope AND targetKey = :key")
    suspend fun note(scope: String, key: String): LibraryNoteEntity?
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun put(note: LibraryNoteEntity)
    @Insert
    suspend fun append(revision: LibraryNoteRevisionEntity): Long
    @Query("SELECT * FROM library_note_revisions ORDER BY revisionId")
    suspend fun revisions(): List<LibraryNoteRevisionEntity>
}

@Database(entities = [LibraryNoteEntity::class, LibraryNoteRevisionEntity::class], version = 1, exportSchema = true)
abstract class LibraryReviewDatabase : RoomDatabase() {
    abstract fun reviews(): LibraryReviewDao
    companion object {
        const val NAME = "library-reviews.db"
        @Volatile private var instance: LibraryReviewDatabase? = null
        fun get(context: Context): LibraryReviewDatabase = instance ?: synchronized(this) {
            instance ?: Room.databaseBuilder(context.applicationContext, LibraryReviewDatabase::class.java, NAME)
                .build().also { instance = it }
        }
    }
}

data class LibraryReviewSnapshot(
    val bookKey: String,
    val authorKey: String?,
    val book: LibraryNoteEntity?,
    val author: LibraryNoteEntity?
) {
    val bookText: String get() = book?.text.orEmpty()
    val authorText: String get() = author?.text.orEmpty()
}

sealed interface ReviewSaveResult {
    data class Saved(val snapshot: LibraryReviewSnapshot) : ReviewSaveResult
    data object Conflict : ReviewSaveResult
}

interface LibraryReviewAccess {
    suspend fun load(origin: ReviewOrigin): LibraryReviewSnapshot
    suspend fun save(origin: ReviewOrigin, loaded: LibraryReviewSnapshot, bookText: String, authorText: String): ReviewSaveResult
}

class LibraryReviewStore(private val database: LibraryReviewDatabase, private val clock: () -> Long = System::currentTimeMillis) : LibraryReviewAccess {
    constructor(context: Context) : this(LibraryReviewDatabase.get(context))
    private val dao = database.reviews()

    override suspend fun load(origin: ReviewOrigin): LibraryReviewSnapshot = database.withTransaction {
        val author = AuthorNames.parse(origin.author)
        LibraryReviewSnapshot(origin.bookId, author.groupKey.takeUnless { author.missing },
            dao.note(ReviewScope.BOOK.name, origin.bookId),
            if (author.missing) null else dao.note(ReviewScope.AUTHOR.name, author.groupKey))
    }

    override suspend fun save(
        origin: ReviewOrigin, loaded: LibraryReviewSnapshot, bookText: String, authorText: String
    ): ReviewSaveResult = database.withTransaction {
        val identity = AuthorNames.parse(origin.author)
        require(loaded.bookKey == origin.bookId && loaded.authorKey == identity.groupKey.takeUnless { identity.missing })
        require(loaded.authorKey != null || authorText.isEmpty())
        val changes = buildList {
            if (bookText != loaded.bookText) add(Triple(ReviewScope.BOOK, origin.bookId, bookText))
            loaded.authorKey?.let { if (authorText != loaded.authorText) add(Triple(ReviewScope.AUTHOR, it, authorText)) }
        }
        // Check every dirty tab before writing either one; null is an expected absent revision.
        for ((scope, key) in changes) {
            val expected = if (scope == ReviewScope.BOOK) loaded.book?.revisionId else loaded.author?.revisionId
            if (dao.note(scope.name, key)?.revisionId != expected) return@withTransaction ReviewSaveResult.Conflict
        }
        for ((scope, key, text) in changes) {
            val revision = dao.append(LibraryNoteRevisionEntity(scope = scope.name, targetKey = key, text = text,
                originBookId = origin.bookId, originTitle = origin.title,
                originAuthor = identity.displayName.takeUnless { identity.missing }, originEditionId = origin.editionId,
                createdAtEpochMs = clock()))
            dao.put(LibraryNoteEntity(scope.name, key, text, revision))
        }
        // Reload both tabs so an unchanged tab cannot retain a stale expected revision.
        ReviewSaveResult.Saved(LibraryReviewSnapshot(origin.bookId, loaded.authorKey,
            dao.note(ReviewScope.BOOK.name, origin.bookId), loaded.authorKey?.let { dao.note(ReviewScope.AUTHOR.name, it) }))
    }
}
