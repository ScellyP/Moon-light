package com.scell.moonlight.sync

import android.app.AlarmManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build

/**
 * Receives GMT-aligned 15-minute alarms (:00, :15, :30, :45 GMT) as well as reboot/clock changes
 * and kicks off [LanSyncJobService] when Wi-Fi or mobile hotspot is active.
 */
class LanSyncAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val appCtx = context.applicationContext
        val action = intent?.action ?: return

        when (action) {
            ACTION_GMT_TICK -> {
                if (LanSyncStore(appCtx).listPeers().isEmpty()) {
                    LanSyncJobService.cancelAll(appCtx)
                    return
                }
                // Always arm the following GMT boundary first so ticks never drift or stop.
                LanSyncJobService.scheduleNextGmtAlarm(appCtx)
                if (LanSyncCoordinator.isWifiOrHotspotActive(appCtx)) {
                    LanSyncJobService.triggerGmtSync(appCtx)
                }
            }
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_TIMEZONE_CHANGED,
            -> {
                LanSyncJobService.schedulePeriodic(appCtx)
            }
            else -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                    action == AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED
                ) {
                    LanSyncJobService.schedulePeriodic(appCtx)
                }
            }
        }
    }

    companion object {
        const val ACTION_GMT_TICK = "com.scell.moonlight.ACTION_LAN_SYNC_GMT_TICK"
    }
}
