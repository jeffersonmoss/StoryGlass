package com.storyglass.narration.ui.theme

import androidx.test.core.app.ApplicationProvider
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ThemeModeStoreTest {
    private val context get() = ApplicationProvider.getApplicationContext<android.content.Context>()
    private val modeFile get() = File(context.noBackupFilesDir, ThemeModeStore.FILE_NAME)

    @Before fun clear() { modeFile.delete(); File(modeFile.parentFile, ".${modeFile.name}.partial").delete() }
    @After fun cleanup() = clear()

    @Test fun `missing and corrupt private state fail dark`() {
        val store = ThemeModeStore(context)
        assertEquals(ThemeMode.DARK, store.read())
        modeFile.writeText("SYSTEM")
        assertEquals(ThemeMode.DARK, store.read())
        assertTrue(store.isPrivate(context))
    }

    @Test fun `exact light selection persists in no backup storage`() {
        val store = ThemeModeStore(context)
        assertTrue(store.write(ThemeMode.LIGHT))
        assertEquals(ThemeMode.LIGHT, ThemeModeStore(context).read())
        assertTrue(modeFile.canonicalPath.startsWith(context.noBackupFilesDir.canonicalPath))
    }
}
