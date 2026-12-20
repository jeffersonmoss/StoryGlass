package com.storyglass.narration.chat

import android.content.Context
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequest
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import androidx.work.workDataOf

class LockScreenAskScheduler(private val workManager: WorkManager) {
    constructor(context: Context) : this(WorkManager.getInstance(context))
    fun enqueue(jobId: String, workerClass: Class<out LockScreenAskWorker> = LockScreenAskWorker::class.java): OneTimeWorkRequest {
        require(jobId.matches(Regex("[0-9a-f]{32}")))
        val request = OneTimeWorkRequest.Builder(workerClass)
            .setInputData(workDataOf(INPUT_JOB_ID to jobId))
            .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
            .build()
        workManager.enqueueUniqueWork("lock-screen-ask-$jobId", ExistingWorkPolicy.KEEP, request)
        return request
    }
    companion object { const val INPUT_JOB_ID = "opaque_job_id" }
}
