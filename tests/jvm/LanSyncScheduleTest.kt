package com.scell.moonlight

import com.scell.moonlight.sync.LanSyncSchedule
import java.time.Instant
import java.util.TimeZone

private fun check(cond: Boolean, msg: String) {
    if (!cond) throw AssertionError(msg)
}

fun main() {
    // Boundary alignment
    val t0 = Instant.parse("2026-04-12T10:00:00Z").toEpochMilli()
    check(LanSyncSchedule.nextGmtBoundaryMs(t0) == Instant.parse("2026-04-12T10:15:00Z").toEpochMilli(), "exact :00 -> :15")

    val t7 = Instant.parse("2026-04-12T10:07:32.450Z").toEpochMilli()
    check(LanSyncSchedule.nextGmtBoundaryMs(t7) == Instant.parse("2026-04-12T10:15:00Z").toEpochMilli(), ":07 -> :15")
    check(LanSyncSchedule.delayUntilNextGmtBoundaryMs(t7) == 7L * 60_000L + 27_550L, "delay from :07:32.450")

    val t29 = Instant.parse("2026-04-12T10:29:59.500Z").toEpochMilli()
    check(LanSyncSchedule.nextGmtBoundaryMs(t29) == Instant.parse("2026-04-12T10:45:00Z").toEpochMilli(), "within minDelay skips to :45")
    check(LanSyncSchedule.nextGmtBoundaryMs(t29, minDelayMs = 100L) == Instant.parse("2026-04-12T10:30:00Z").toEpochMilli(), "small minDelay keeps :30")

    val t50 = Instant.parse("2026-04-12T23:50:10Z").toEpochMilli()
    check(LanSyncSchedule.nextGmtBoundaryMs(t50) == Instant.parse("2026-04-13T00:00:00Z").toEpochMilli(), "rollover midnight UTC")

    // Epoch & negative edge cases
    check(LanSyncSchedule.nextGmtBoundaryMs(0L) == 900_000L, "epoch 0")
    check(LanSyncSchedule.nextGmtBoundaryMs(1L) == 900_000L, "epoch 1")
    check(LanSyncSchedule.nextGmtBoundaryMs(-10_000L) == 0L, "negative timestamp")

    // Timezone independence (including UTC+5:30)
    val origTz = TimeZone.getDefault()
    try {
        val now = Instant.parse("2026-07-15T14:22:00Z").toEpochMilli()
        val exp = Instant.parse("2026-07-15T14:30:00Z").toEpochMilli()
        for (tz in listOf("UTC", "GMT", "Asia/Kolkata", "America/New_York", "America/Los_Angeles")) {
            TimeZone.setDefault(TimeZone.getTimeZone(tz))
            check(LanSyncSchedule.nextGmtBoundaryMs(now) == exp, "tz $tz boundary")
            check(LanSyncSchedule.formatGmtTime(exp) == "14:30 GMT", "tz $tz format")
        }
    } finally {
        TimeZone.setDefault(origTz)
    }

    // Interface classification for Wi-Fi / mobile hotspot / tethering
    val accept = listOf(
        "wlan0", "wlan1", "WLAN2", "ap0", "ap1", "ap_br0", "ap_br_wlan2",
        "softap0", "swlan0", "eth0", "rndis0", "usb0", "ncm0", " wlan0 ",
    )
    for (name in accept) {
        check(LanSyncSchedule.isLocalNetworkInterfaceName(name), "expected accept: $name")
        check(LanSyncSchedule.shouldCountInterface(name, isUp = true, isLoopback = false, hasSiteLocalIpv4 = true), "expected count: $name")
        check(!LanSyncSchedule.shouldCountInterface(name, isUp = false, isLoopback = false, hasSiteLocalIpv4 = true), "down must reject: $name")
        check(!LanSyncSchedule.shouldCountInterface(name, isUp = true, isLoopback = true, hasSiteLocalIpv4 = true), "loopback must reject: $name")
        check(!LanSyncSchedule.shouldCountInterface(name, isUp = true, isLoopback = false, hasSiteLocalIpv4 = false), "no ipv4 must reject: $name")
    }
    val reject = listOf("", "  ", "rmnet0", "rmnet_data1", "ccmni0", "pdp0", "lo", "tun0", "tap0", "dummy0", "v4-wlan0", "ipsec0", "p2p-wlan0-0")
    for (name in reject) {
        check(!LanSyncSchedule.isLocalNetworkInterfaceName(name), "expected reject: $name")
    }

    println("LanSyncScheduleTest: all checks passed")
}
