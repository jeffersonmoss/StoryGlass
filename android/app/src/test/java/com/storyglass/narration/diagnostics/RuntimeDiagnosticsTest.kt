package com.storyglass.narration.diagnostics

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.storyglass.narration.chat.ChatPreferences
import com.storyglass.narration.providers.ProviderFailureKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class RuntimeDiagnosticsTest {
    @Test fun privateDefaultOffBoundedAndClearable() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val preferences = ChatPreferences(context); preferences.setRuntimeDiagnostics(false)
        val diagnostics = RuntimeDiagnostics(context, preferences); diagnostics.clear()
        diagnostics.record("failure", "REJECTED"); assertEquals(0, diagnostics.eventCount())
        preferences.setRuntimeDiagnostics(true)
        repeat(140) { diagnostics.record("failure", "REJECTED") }
        assertTrue(diagnostics.isPrivate()); assertTrue(diagnostics.eventCount() <= RuntimeDiagnostics.MAX_RECORDS)
        diagnostics.clear(); assertEquals(0, diagnostics.eventCount()); preferences.setRuntimeDiagnostics(false)
    }

    @Test fun everySanitizedProviderFailureKindCanBeRecordedWithoutProse() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val preferences = ChatPreferences(context).also { it.setRuntimeDiagnostics(true) }
        val diagnostics = RuntimeDiagnostics(context, preferences).also { it.clear() }

        ProviderFailureKind.entries.forEach { diagnostics.record("failure", it.name) }

        assertEquals(ProviderFailureKind.entries.size, diagnostics.eventCount())
        diagnostics.clear()
        preferences.setRuntimeDiagnostics(false)
    }
}
