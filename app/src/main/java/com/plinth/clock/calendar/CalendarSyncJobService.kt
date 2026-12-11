package com.plinth.clock.calendar

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import com.plinth.clock.prefs.PlinthPrefs
import java.util.concurrent.Executors

class CalendarSyncJobService : JobService() {

    private val executor = Executors.newSingleThreadExecutor()

    override fun onStartJob(params: JobParameters?): Boolean {
        if (!GoogleAuthManager(this).isSignedIn()) {
            return false
        }
        executor.execute {
            val result = GoogleSyncClient(this).syncNowBlocking()
            jobFinished(params, !result.success)
        }
        return true
    }

    override fun onStopJob(params: JobParameters?): Boolean = true
}

object CalendarSyncScheduler {

    private const val SYNC_JOB_ID = 8201

    fun scheduleOrCancel(context: Context) {
        val appContext = context.applicationContext
        val scheduler = appContext.getSystemService(Context.JOB_SCHEDULER_SERVICE) as JobScheduler
        val intervalMinutes = PlinthPrefs.getCalendarSyncIntervalMinutes(appContext)
        if (intervalMinutes <= 0 || !GoogleAuthManager(appContext).isSignedIn()) {
            scheduler.cancel(SYNC_JOB_ID)
            return
        }

        val intervalMs = intervalMinutes.coerceAtLeast(15) * 60_000L
        val component = ComponentName(appContext, CalendarSyncJobService::class.java)
        val info = JobInfo.Builder(SYNC_JOB_ID, component)
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
            .setPeriodic(intervalMs)
            .setPersisted(true)
            .build()
        scheduler.schedule(info)
    }
}
