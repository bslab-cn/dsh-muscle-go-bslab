package com.bslab.dshmuscle

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import com.bslab.dshmuscle.data.AppUpdater
import com.bslab.dshmuscle.data.UpdateCheckResult
import com.bslab.dshmuscle.data.UpdatePrefs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/** Schedules or cancels the native 6-hour background update check via [JobScheduler]. */
object UpdateScheduler {
    const val JOB_ID = 4201

    fun sync(context: Context) {
        val appContext = context.applicationContext
        val scheduler = appContext.getSystemService(JobScheduler::class.java) ?: return
        val enabled = UpdatePrefs(appContext).autoCheckEnabled
        if (!enabled) {
            runCatching { scheduler.cancel(JOB_ID) }
            return
        }
        if (scheduler.getPendingJob(JOB_ID) != null) return

        val component = ComponentName(appContext, UpdateCheckJobService::class.java)
        fun buildInfo(persisted: Boolean): JobInfo =
            JobInfo.Builder(JOB_ID, component)
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setPeriodic(AppUpdater.CHECK_INTERVAL_MS)
                .setPersisted(persisted)
                .build()

        val scheduled = runCatching { scheduler.schedule(buildInfo(persisted = true)) }.getOrNull()
        if (scheduled != JobScheduler.RESULT_SUCCESS) {
            runCatching { scheduler.schedule(buildInfo(persisted = false)) }
        }
    }
}

/** Pure-native periodic update checker that notifies the user when a newer GitHub Release appears. */
class UpdateCheckJobService : JobService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var activeJob: Job? = null
    @Volatile private var stopped = false

    override fun onStartJob(params: JobParameters): Boolean {
        val appContext = applicationContext
        val prefs = UpdatePrefs(appContext)
        if (!prefs.autoCheckEnabled) return false

        stopped = false
        Notifier.setup(appContext)
        activeJob?.cancel()
        activeJob = scope.launch {
            try {
                val current = AppUpdater.currentVersionName(appContext)
                val result = AppUpdater.checkLatest(appContext, current, force = false)
                if (result is UpdateCheckResult.UpdateAvailable && !stopped) {
                    val release = result.release
                    val ignored = prefs.ignoredVersion?.let(AppUpdater::normalizeVersion)
                    val notified = prefs.notifiedVersion?.let(AppUpdater::normalizeVersion)
                    if (release.version != ignored && release.version != notified) {
                        prefs.notifiedVersion = release.version
                        Notifier.notifyAppUpdate(
                            context = appContext,
                            versionTag = release.tag,
                            summary = AppUpdater.shortSummary(release),
                        )
                    }
                }
            } finally {
                if (!stopped) {
                    jobFinished(params, false)
                }
            }
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        stopped = true
        activeJob?.cancel()
        activeJob = null
        return true
    }

    override fun onDestroy() {
        stopped = true
        scope.cancel()
        super.onDestroy()
    }
}
