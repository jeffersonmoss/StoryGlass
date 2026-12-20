package com.storyglass.narration.playback.imported

import androidx.test.core.app.ApplicationProvider
import android.content.Context
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class SpeechifyCredentialStoreTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val file = File(context.noBackupFilesDir, SpeechifyCredentialStore.FILE_NAME)

    @After fun cleanUp() { file.delete() }

    @Test fun readsOnlyTheBoundedPrivateCredentialFile() {
        file.writeText("unit-test-secret\n")
        assertEquals("unit-test-secret", SpeechifyCredentialStore(context).read())
    }

    @Test fun ignoresOversizedCredentialFiles() {
        file.writeText("x".repeat((SpeechifyCredentialStore.MAX_KEY_BYTES + 1).toInt()))
        assertNull(SpeechifyCredentialStore(context).read())
    }

    @Test fun clientReportsOnlyAUsableCredentialAsConfigured() {
        SpeechifyStreamClient(apiKey = { "  " }).use { assertFalse(it.isConfigured()) }
        SpeechifyStreamClient(apiKey = { "test-key" }).use { assertTrue(it.isConfigured()) }
    }
}
