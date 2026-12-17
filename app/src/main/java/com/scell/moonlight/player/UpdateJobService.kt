package com.scell.moonlight.player

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import com.scell.moonlight.BuildConfig
import com.scell.moonlight.R
import com.scell.moonlight.ui.ComposeActivity

/**
 * Looks for a new release about every 6 hours even while the app is closed (only on a network, and only when
 * "Update automatically" is on). When there is one, a notification says so once; tapping it opens Moonlight,
 * which then downloads the update and asks to install it ([AppUpdate]).
 */
class UpdateJobService : JobService() {
    @Volatile private var stopped = false

    override fun onStartJob(params: JobParameters): Boolean {
        stopped = false
        Thread {
            try {
                if (!stopped) check(applicationContext)
            } catch (_: Exception) {
                /* try again next time */
            }
            jobFinished(params, false)
        }.start()
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        stopped = true
        return true
    }

    companion object {
        private const val JOB_ID = 4417
        private const val LEGACY_JOB_PERIODIC = 7101
        private const val LEGACY_JOB_RETRY = 7102
        private const val CHANNEL = "app_updates"

        /** Schedules (or cancels) the repeating check. Safe to call on every start. */
        fun schedule(context: Context, on: Boolean) {
            val scheduler = context.getSystemService(Context.JOB_SCHEDULER_SERVICE) as JobScheduler
            scheduler.cancel(LEGACY_JOB_PERIODIC)
            scheduler.cancel(LEGACY_JOB_RETRY)
            if (!on || AppUpdate.repo.isEmpty()) {
                scheduler.cancel(JOB_ID)
                return
            }
            if (scheduler.allPendingJobs.any { it.id == JOB_ID }) return
            scheduler.schedule(
                JobInfo.Builder(JOB_ID, ComponentName(context, UpdateJobService::class.java))
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                    .setPeriodic(6L * 60 * 60 * 1000)
                    .setPersisted(true)
                    .build(),
            )
        }

        private fun check(context: Context) {
            if (AppUpdate.repo.isEmpty()) return
            val found = AppUpdate.fetchLatestUpdate(context) as? AppUpdate.FetchResult.Found ?: return
            val release = found.release
            val prefs = context.getSharedPreferences("app_update", Context.MODE_PRIVATE)
            if (prefs.getString("notifiedTag", "") == release.tag) return   // said once already
            if (!AppUpdate.autoEnabled(context)) return
            if (!notify(context, release.displayVersion)) return            // notifications are off: ask again next time
            prefs.edit().putString("notifiedTag", release.tag).apply()
        }

        private fun notify(context: Context, version: String): Boolean {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (!nm.areNotificationsEnabled()) return false
            if (Build.VERSION.SDK_INT >= 26) {
                nm.createNotificationChannel(NotificationChannel(CHANNEL, "App updates", NotificationManager.IMPORTANCE_LOW))
            }
            val open = PendingIntent.getActivity(
                context,
                0,
                Intent(context, ComposeActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            val title = if (BuildConfig.BUILD_VARIANT == "testing") "A new Moonlight Testing build is ready" else "A new Moonlight is ready"
            val n = NotificationCompat.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_stat_music)
                .setContentTitle(title)
                .setContentText("$version. Tap to open the app and update.")
                .setContentIntent(open)
                .setAutoCancel(true)
                .build()
            return try {
                nm.notify(JOB_ID, n)
                true
            } catch (_: SecurityException) {
                false
            }
        }
    }
}
