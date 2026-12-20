package com.storyglass.narration.settings

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class LockScreenAskConsentStoreTest {
    @Test fun disclosureRoutesAskThroughUnlockedAppAndLeavesMediaButtonsForNarration() {
        assertTrue(LockScreenAskConsentStore.DISCLOSURE.contains("unlocked StoryGlass app", ignoreCase = true))
        assertTrue(LockScreenAskConsentStore.DISCLOSURE.contains("media buttons control narration only", ignoreCase = true))
        assertFalse(LockScreenAskConsentStore.DISCLOSURE.contains("headset Next/Forward press pauses narration", ignoreCase = true))
    }

    @Test fun defaultsOffAndPersistsOnlyInNoBackup() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.noBackupFilesDir.resolve(LockScreenAskConsentStore.FILE_NAME).delete()
        val store = LockScreenAskConsentStore(context)
        assertFalse(store.accepted()); assertTrue(store.write(true)); assertTrue(store.accepted())
        assertTrue(context.noBackupFilesDir.resolve(LockScreenAskConsentStore.FILE_NAME).isFile)
    }
}
