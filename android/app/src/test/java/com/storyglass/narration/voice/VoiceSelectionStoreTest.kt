package com.storyglass.narration.voice

import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class VoiceSelectionStoreTest {
    @Test fun `accepted identity persists privately and exactly`() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val store = VoiceSelectionStore(context); store.clear()
        val identity = InstalledVoiceIdentity("engine", "voice", "en-US")
        store.saveAccepted(identity)
        assertEquals(identity, VoiceSelectionStore(context).load())
        assertTrue(store.isPrivate(context))
    }

    @Test fun `exact primary and liked backup roles persist privately`() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val store = VoiceSelectionStore(context).also { it.clear() }
        val roles = InstalledVoiceRoles(
            InstalledVoiceIdentity("engine", VoiceRoleContract.PRIMARY_NAME, VoiceRoleContract.PRIMARY_LOCALE),
            InstalledVoiceIdentity("engine", VoiceRoleContract.LIKED_BACKUP_NAME, VoiceRoleContract.LIKED_BACKUP_LOCALE)
        )
        store.saveRoles(roles)
        assertEquals(roles, VoiceSelectionStore(context).loadRoles())
        assertTrue(store.isPrivate(context))
    }
}
