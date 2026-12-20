package com.storyglass.narration.library

import android.content.Context
import android.content.res.Configuration
import androidx.activity.ComponentActivity
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.storyglass.narration.library.reviews.*
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

class ReviewDraftTestActivity : ComponentActivity()

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LibraryReviewViewModelTest {
    @Test fun activityRecreationRetainsBothDraftsAndOriginalRevisionsSoConcurrentAuthorEditStillConflicts() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val database = Room.inMemoryDatabaseBuilder(context, LibraryReviewDatabase::class.java).allowMainThreadQueries().build()
        val store = LibraryReviewStore(database)
        var failReads = false
        val access = object : LibraryReviewAccess {
            override suspend fun load(origin: ReviewOrigin): LibraryReviewSnapshot {
                if (failReads) throw java.io.IOException("Generated read failure")
                return store.load(origin)
            }
            override suspend fun save(origin: ReviewOrigin, loaded: LibraryReviewSnapshot, bookText: String, authorText: String) =
                store.save(origin, loaded, bookText, authorText)
        }
        val workers = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val activity = Robolectric.buildActivity(ReviewDraftTestActivity::class.java).setup()
        val factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T = LibraryReviewViewModel(access, workers) as T
        }
        fun model() = ViewModelProvider(activity.get(), factory)[LibraryReviewViewModel::class.java]
        val a = LibraryBook("a", "First", "Flynn, Michael", 0, 100, 0, "edition-a", true, "Ready")
        val originA = ReviewOrigin(a.bookId, a.title, a.author, a.editionId)
        val originB = ReviewOrigin("b", "Second", "Michael Flynn", "edition-b")
        try {
            store.save(originA, store.load(originA), "Saved book", "Saved author")
            val original = model()
            original.open(a)!!.join()
            val expected = original.session!!.loaded!!.author!!.revisionId
            original.editBook("Unsaved book draft"); original.editAuthor("Unsaved author draft")
            val previousActivity = activity.get()
            activity.configurationChange(Configuration(previousActivity.resources.configuration).apply { fontScale = 1.2f })
            assertNotSame(previousActivity, activity.get())
            val restored = model()
            assertSame(original, restored)
            assertEquals("Unsaved book draft", restored.session!!.bookText)
            assertEquals("Unsaved author draft", restored.session!!.authorText)
            assertEquals(expected, restored.session!!.loaded!!.author!!.revisionId)
            store.save(originB, store.load(originB), "", "Concurrent author edit")
            restored.save()!!.join()
            assertTrue(restored.session!!.conflict)
            assertEquals("Unsaved book draft", restored.session!!.bookText)
            assertEquals("Unsaved author draft", restored.session!!.authorText)
            assertEquals("Saved book", store.load(originA).bookText)
            assertEquals("Concurrent author edit", store.load(originA).authorText)
            // A failed explicit reload must return to the editor, preserving both old expected IDs and drafts.
            failReads = true
            restored.reload()!!.join()
            assertFalse(restored.session!!.readFailed)
            assertFalse(restored.session!!.conflict)
            assertEquals("Unsaved book draft", restored.session!!.bookText)
            assertEquals("Unsaved author draft", restored.session!!.authorText)
            assertEquals(expected, restored.session!!.loaded!!.author!!.revisionId)
            assertTrue(restored.session!!.status!!.contains("Could not reload"))
        } finally {
            activity.pause().stop().destroy()
            workers.cancel(); database.close()
        }
    }
}
