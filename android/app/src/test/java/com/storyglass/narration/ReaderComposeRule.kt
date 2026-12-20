package com.storyglass.narration

import android.content.ComponentName
import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.core.app.ApplicationProvider
import org.robolectric.Shadows.shadowOf

/** Compose's debug-only activity is deliberately absent from the release APK.
 * Register an identical test host in Robolectric's package manager for both variants. */
fun createReaderComposeRule() = run {
    val context = ApplicationProvider.getApplicationContext<Context>()
    shadowOf(context.packageManager).addActivityIfNotPresent(ComponentName(context, ComponentActivity::class.java))
    createComposeRule()
}
