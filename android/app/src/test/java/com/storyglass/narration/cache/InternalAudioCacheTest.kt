package com.storyglass.narration.cache

import androidx.test.core.app.ApplicationProvider
import java.io.RandomAccessFile
import org.junit.Assert.assertTrue
import org.junit.Assert.assertNotEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class InternalAudioCacheTest {
    @Test fun cacheIsInternalAndHonorsCeiling() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val cache = InternalAudioCache(context, 100)
        cache.directory.deleteRecursively(); cache.directory.mkdirs()
        repeat(3) { i -> RandomAccessFile(cache.fileFor(i), "rw").use { it.setLength(60) }; Thread.sleep(2) }
        cache.trim()
        assertTrue(cache.isInternal(context))
        assertTrue(cache.isImportedPrivate(context))
        assertTrue(cache.isInstalledVoicePrivate(context))
        val voice = "b".repeat(64)
        val current = cache.installedVoiceFileFor("2", "content-v2", 0, 0, 5, "alpha", voice)
        assertNotEquals(current, cache.installedVoiceFileFor("1", "content-v1", 0, 0, 5, "alpha", voice))
        assertNotEquals(current, cache.installedVoiceFileFor("2", "content-v2", 0, 0, 4, "beta", voice))
        assertNotEquals(current, cache.installedVoiceFileFor("2", "content-v2", 0, 0, 5, "alpha", "c".repeat(64)))
        assertTrue(current.name.matches(Regex("[0-9a-f]{64}\\.wav")))
        val imported = cache.importedFileFor("a".repeat(64))
        imported.writeBytes(ByteArray(20))
        assertTrue(imported.canonicalPath.startsWith(context.noBackupFilesDir.canonicalPath))
        assertTrue(cache.directory.walkTopDown().filter { it.isFile }.sumOf { it.length() } <= 100)
        assertTrue(cache.directory.canonicalPath.startsWith(context.cacheDir.canonicalPath))
    }
}
