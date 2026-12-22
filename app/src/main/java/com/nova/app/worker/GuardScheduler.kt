package com.nova.app.worker

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import java.util.concurrent.TimeUnit

/** Owns the single periodic background-guard work request. */
object GuardScheduler {

    private const val UNIQUE_WORK_NAME = "nova_guard_periodic"
    private const val WORK_TAG = "nova_guard"

    /**
     * Idempotently schedules policy evaluation.
     *
     * WorkManager's 15-minute minimum and Android power-management rules mean
     * execution is inexact and may be deferred by Doze or device manufacturers.
     */
    fun ensureScheduled(context: Context) {
        val request = PeriodicWorkRequestBuilder<GuardWorker>(
            15, TimeUnit.MINUTES
        )
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .addTag(WORK_TAG)
            .build()

        WorkManager.getInstance(context.applicationContext)
            .enqueueUniquePeriodicWork(
                UNIQUE_WORK_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                request
            )
    }

    fun cancel(context: Context) {
        WorkManager.getInstance(context.applicationContext)
            .cancelUniqueWork(UNIQUE_WORK_NAME)
    }
}
