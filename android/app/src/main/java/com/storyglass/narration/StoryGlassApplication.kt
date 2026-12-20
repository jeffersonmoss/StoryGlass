package com.storyglass.narration

import android.app.Application
import com.storyglass.narration.importer.CompleteBookMaintenance
import com.storyglass.narration.persistence.StoryGlassDatabase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class StoryGlassApplication : Application() {
    private val maintenance = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    override fun onCreate() {
        super.onCreate()
        // Only a fresh process can safely retire superseded audio: no old player holds it yet.
        maintenance.launch {
            runCatching { CompleteBookMaintenance.cleanOnColdStart(this@StoryGlassApplication, StoryGlassDatabase.get(this@StoryGlassApplication).storyGlassDao()) }
        }
    }
}
