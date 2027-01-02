package com.scell.moonlight.sync

import android.app.AlarmManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Runs LAN Sync with paired Moonlight PCs in the background whenever Wi-Fi or mobile hotspot
 * is active — triggered every 15 minutes on GMT boundaries (:00, :15, :30, :45 GMT) via
 * [LanSyncAlarmReceiver] as well as on local changes or network connect.
 *
 * Uses [JobInfo.NETWORK_TYPE_NONE] because Android's JobScheduler does not treat the phone's
 * own mobile hotspot AP interface (or offline local Wi-Fi) as an unmetered network;
 * [LanSyncCoordinator.isWifiOrHotspotActive] enforces the actual local-network check.
 */
class LanSyncJobService : JobService() {
    @Volatile private var currentCancel: AtomicBoolean? = null

    override fun onStartJob(params: JobParameters): Boolean {
        val cancelled = AtomicBoolean(false)
        val finished = AtomicBoolean(false)
        currentCancel = cancelled
        val appCtx = applicationContext
        Thread({
            var needsReschedule = false
            try {
                if (!cancelled.get()) {
                    LanSyncCoordinator.runBackgroundSync(appCtx) { cancelled.get() }
                }
                needsReschedule = cancelled.get()
            } catch (_: Exception) {
                // Retry on the next scheduled GMT run.
            } finally {
                if (currentCancel === cancelled) currentCancel = null
                if (finished.compareAndSet(false, true)) {
                    jobFinished(params, needsReschedule)
                }
            }
        }, "moonlight-lan-sync-job").start()
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        currentCancel?.set(true)
        LanSyncCoordinator.cancelActiveSync(onlyIfBackground = true)
        return true
    }

    companion object {
        private const val LEGACY_PERIODIC_JOB_ID = 4429
        private const val ONE_SHOT_JOB_ID = 4430
        private const val GMT_ALARM_REQUEST_CODE = 4431

        private fun gmtAlarmPendingIntent(context: Context): PendingIntent {
            val intent = Intent(context, LanSyncAlarmReceiver::class.java).apply {
                action = LanSyncAlarmReceiver.ACTION_GMT_TICK
            }
            return PendingIntent.getBroadcast(
                context,
                GMT_ALARM_REQUEST_CODE,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        }

        /**
         * Arms (or cancels) the GMT 15-minute repeating alarm (:00, :15, :30, :45 GMT).
         * Also clears any legacy unaligned JobScheduler periodic job. Safe to call repeatedly.
         */
        fun schedulePeriodic(context: Context) {
            val appCtx = context.applicationContext
            val scheduler = appCtx.getSystemService(Context.JOB_SCHEDULER_SERVICE) as? JobScheduler
            scheduler?.cancel(LEGACY_PERIODIC_JOB_ID)
            if (LanSyncStore(appCtx).listPeers().isEmpty()) {
                cancelAll(appCtx)
                return
            }
            scheduleNextGmtAlarm(appCtx)
        }

        /** Schedules the next single GMT/UTC 15-minute boundary wake-up via AlarmManager. */
        fun scheduleNextGmtAlarm(context: Context, nowMs: Long = System.currentTimeMillis()): Long {
            val appCtx = context.applicationContext
            if (LanSyncStore(appCtx).listPeers().isEmpty()) {
                cancelAll(appCtx)
                return 0L
            }
            val alarmManager = appCtx.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: run {
                LanSyncCoordinator.updateNextScheduledCheck(0L)
                return 0L
            }
            val nextAtMs = LanSyncSchedule.nextGmtBoundaryMs(nowMs)
            val pi = gmtAlarmPendingIntent(appCtx)
            try {
                val canExact = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || alarmManager.canScheduleExactAlarms()
                if (canExact) {
                    alarmManager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, nextAtMs, pi)
                } else {
                    alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, nextAtMs, pi)
                }
                LanSyncCoordinator.updateNextScheduledCheck(nextAtMs)
                return nextAtMs
            } catch (_: SecurityException) {
                return try {
                    alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, nextAtMs, pi)
                    LanSyncCoordinator.updateNextScheduledCheck(nextAtMs)
                    nextAtMs
                } catch (_: Exception) {
                    LanSyncCoordinator.updateNextScheduledCheck(0L)
                    0L
                }
            } catch (_: Exception) {
                LanSyncCoordinator.updateNextScheduledCheck(0L)
                return 0L
            }
        }

        /** Triggers an immediate background sync check for a GMT boundary tick (expedited on Android 12+). */
        fun triggerGmtSync(context: Context) {
            val appCtx = context.applicationContext
            val scheduler = appCtx.getSystemService(Context.JOB_SCHEDULER_SERVICE) as? JobScheduler ?: return
            if (LanSyncStore(appCtx).listPeers().isEmpty()) return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val expedited = JobInfo.Builder(ONE_SHOT_JOB_ID, ComponentName(appCtx, LanSyncJobService::class.java))
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_NONE)
                    .setExpedited(true)
                    .build()
                try {
                    if (scheduler.schedule(expedited) == JobScheduler.RESULT_SUCCESS) return
                } catch (_: Exception) {
                }
            }
            scheduleSoon(appCtx, delayMs = 0L, deadlineMs = 5_000L)
        }

        /** Schedules a near-term background sync when leaving the app, joining Wi-Fi, or after local changes. */
        fun scheduleSoon(context: Context, delayMs: Long = 10_000L, deadlineMs: Long? = null) {
            val appCtx = context.applicationContext
            val scheduler = appCtx.getSystemService(Context.JOB_SCHEDULER_SERVICE) as? JobScheduler ?: return
            if (LanSyncStore(appCtx).listPeers().isEmpty()) return
            val latency = delayMs.coerceAtLeast(0L)
            val deadline = (deadlineMs ?: (latency + 2L * 60L * 1000L)).coerceAtLeast(latency + 1_000L)
            val info = JobInfo.Builder(ONE_SHOT_JOB_ID, ComponentName(appCtx, LanSyncJobService::class.java))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_NONE)
                .setMinimumLatency(latency)
                .setOverrideDeadline(deadline)
                .build()
            try {
                scheduler.schedule(info)
            } catch (_: Exception) {
            }
        }

        fun cancelAll(context: Context) {
            val appCtx = context.applicationContext
            val scheduler = appCtx.getSystemService(Context.JOB_SCHEDULER_SERVICE) as? JobScheduler
            scheduler?.cancel(LEGACY_PERIODIC_JOB_ID)
            scheduler?.cancel(ONE_SHOT_JOB_ID)
            val alarmManager = appCtx.getSystemService(Context.ALARM_SERVICE) as? AlarmManager
            try {
                alarmManager?.cancel(gmtAlarmPendingIntent(appCtx))
            } catch (_: Exception) {
            }
            LanSyncCoordinator.updateNextScheduledCheck(0L)
        }
    }
}
