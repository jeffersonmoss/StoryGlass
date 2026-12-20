package com.storyglass.narration.ui.theme

import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ThemeModeControllerTest {
    @Test fun `selection is optimistic off main serialized and committed`() {
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val completed = CountDownLatch(1)
        var writeThread = ""
        var writes = 0
        val persistence = object : ThemeModePersistence {
            override fun read() = ThemeMode.DARK
            override fun write(mode: ThemeMode): Boolean {
                writes++
                writeThread = Thread.currentThread().name
                started.countDown()
                release.await(2, TimeUnit.SECONDS)
                completed.countDown()
                return true
            }
        }
        Executors.newSingleThreadExecutor { Thread(it, "theme-store-io") }.asCoroutineDispatcher().use { dispatcher ->
            val controller = ThemeModeController(persistence, CoroutineScope(SupervisorJob() + Dispatchers.Unconfined), dispatcher)
            controller.select(ThemeMode.LIGHT)
            assertTrue(started.await(2, TimeUnit.SECONDS))
            assertEquals(ThemeMode.LIGHT, controller.state.value.mode)
            assertTrue(controller.state.value.saving)
            controller.select(ThemeMode.DARK)
            assertEquals(1, writes)
            release.countDown()
            assertTrue(completed.await(2, TimeUnit.SECONDS))
            repeat(100) { if (!controller.state.value.saving) return@repeat; Thread.yield() }
            assertFalse(controller.state.value.saving)
            assertTrue(writeThread.contains("theme-store-io"))
        }
    }

    @Test fun `failed commit rolls visible state back with visible error`() {
        val controller = ThemeModeController(object : ThemeModePersistence {
            override fun read() = ThemeMode.DARK
            override fun write(mode: ThemeMode) = false
        }, CoroutineScope(SupervisorJob() + Dispatchers.Unconfined), Dispatchers.Unconfined)
        controller.select(ThemeMode.LIGHT)
        assertEquals(ThemeMode.DARK, controller.state.value.mode)
        assertEquals(ThemeModeController.SAVE_ERROR, controller.state.value.errorMessage)
        controller.clearError()
        assertEquals(null, controller.state.value.errorMessage)
    }
}
