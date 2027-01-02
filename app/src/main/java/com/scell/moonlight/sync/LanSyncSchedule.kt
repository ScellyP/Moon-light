package com.scell.moonlight.sync

import java.text.DateFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Pure-Kotlin helpers for GMT/UTC 15-minute clock-aligned LAN sync scheduling
 * (:00, :15, :30, :45 GMT) and Wi-Fi / mobile hotspot interface classification.
 */
object LanSyncSchedule {
    const val INTERVAL_MS: Long = 15L * 60L * 1000L // 900_000 ms
    const val MIN_DELAY_MS: Long = 2_000L

    private val LOCAL_IFACE_RE = Regex(
        "^(?:ap\\d+|ap_br(?:_.*|\\d+)|softap\\d*|swlan\\d+|wlan\\d+|eth\\d+|rndis\\d+|usb\\d+|ncm\\d+)$",
        RegexOption.IGNORE_CASE,
    )

    /**
     * Returns the next GMT/UTC 15-minute boundary strictly after [nowMs] by at least [minDelayMs].
     * Because Unix epoch time is UTC/GMT, this is unaffected by local timezones or DST.
     */
    fun nextGmtBoundaryMs(nowMs: Long, minDelayMs: Long = MIN_DELAY_MS): Long {
        val rem = ((nowMs % INTERVAL_MS) + INTERVAL_MS) % INTERVAL_MS
        var next = nowMs - rem + INTERVAL_MS
        if (next - nowMs < minDelayMs) {
            next += INTERVAL_MS
        }
        return next
    }

    fun delayUntilNextGmtBoundaryMs(nowMs: Long, minDelayMs: Long = MIN_DELAY_MS): Long =
        nextGmtBoundaryMs(nowMs, minDelayMs) - nowMs

    fun formatGmtTime(epochMs: Long): String {
        val fmt = SimpleDateFormat("HH:mm 'GMT'", Locale.US)
        fmt.timeZone = TimeZone.getTimeZone("GMT")
        return fmt.format(Date(epochMs))
    }

    /** Formats [epochMs] in the device's local timezone and 12h/24h time format. */
    fun formatLocalTime(epochMs: Long): String =
        DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(epochMs))

    fun isLocalNetworkInterfaceName(rawName: String): Boolean {
        val name = rawName.trim()
        return name.isNotEmpty() && LOCAL_IFACE_RE.matches(name)
    }

    fun shouldCountInterface(
        name: String,
        isUp: Boolean,
        isLoopback: Boolean,
        hasSiteLocalIpv4: Boolean,
    ): Boolean = isUp && !isLoopback && hasSiteLocalIpv4 && isLocalNetworkInterfaceName(name)
}
