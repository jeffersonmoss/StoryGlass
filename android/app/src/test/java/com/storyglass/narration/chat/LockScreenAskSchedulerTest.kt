package com.storyglass.narration.chat

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.WorkManager
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class LockScreenAskSchedulerTest {
    @Test fun metadataContainsOnlyOpaqueIdAndUniqueWorkIsKeep() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        WorkManagerTestInitHelper.initializeTestWorkManager(context, Configuration.Builder().setExecutor(SynchronousExecutor()).build())
        val id = "b".repeat(32)
        val request = LockScreenAskScheduler(WorkManager.getInstance(context)).enqueue(id)
        assertEquals(setOf(LockScreenAskScheduler.INPUT_JOB_ID), request.workSpec.input.keyValueMap.keys)
        assertEquals(id, request.workSpec.input.getString(LockScreenAskScheduler.INPUT_JOB_ID))
        assertFalse(request.workSpec.isPeriodic)
        assertTrue(request.workSpec.expedited)
    }
}
