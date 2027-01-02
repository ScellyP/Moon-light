package com.scell.moonlight

import com.scell.moonlight.player.MoonPhase
import java.time.Instant
import java.util.TimeZone

private fun check(cond: Boolean, msg: String) {
    if (!cond) throw AssertionError(msg)
}

fun main() {
    // 2027-01-02 (the reported date): both IST (+05:30) start/night and UTC midday must be Waning Crescent,
    // never New Moon, and the icon SVG path must be non-empty.
    val samples = listOf(
        "2027-01-02T00:00:00+05:30",
        "2027-01-02T12:00:00Z",
        "2027-01-02T23:20:50+05:30",
    )
    val origTz = TimeZone.getDefault()
    try {
        for (tzId in listOf("UTC", "Asia/Kolkata", "America/New_York")) {
            TimeZone.setDefault(TimeZone.getTimeZone(tzId))
            for (iso in samples) {
                val ms = Instant.parse(iso).toEpochMilli()
                val info = MoonPhase.now(ms)
                check(info.name == "Waning Crescent", "$tzId $iso expected Waning Crescent, got ${info.name} (fraction=${info.fraction})")
                val path = MoonPhase.litPath(info.fraction, 100.0, 100.0, 85.0)
                check(path.isNotEmpty(), "$tzId $iso expected non-empty litPath for ${info.name}")
                // Waning crescent on 2027-01-02 must be on the left (limbSweep=0) and ~20-25% lit (rx >= 0.4 * r).
                check(path.contains("A 85.0 85.0 0 0 0 100.0 185.0"), "$tzId $iso expected left-side limb arc, got $path")
                val rxMatch = Regex("""185\.0 A ([0-9.]+) 85\.0 0 0 1 100\.0 15\.0 Z""").find(path)
                val rx = rxMatch?.groupValues?.get(1)?.toDoubleOrNull() ?: -1.0
                check(rx >= 34.0, "$tzId $iso crescent too wide (looks nearly half-lit): rx=$rx in $path")
            }
        }

        // Day key used by HomeScreen must change across local midnight so a cached phase is invalidated on resume.
        val ist = TimeZone.getTimeZone("Asia/Kolkata")
        val beforeMidnight = Instant.parse("2027-01-02T23:59:59+05:30").toEpochMilli()
        val afterMidnight = Instant.parse("2027-01-03T00:00:01+05:30").toEpochMilli()
        check(
            MoonPhase.dayKey(beforeMidnight, ist) != MoonPhase.dayKey(afterMidnight, ist),
            "dayKey must change across midnight in Asia/Kolkata",
        )
        val sameDayMorning = Instant.parse("2027-01-02T06:00:00+05:30").toEpochMilli()
        check(
            MoonPhase.dayKey(sameDayMorning, ist) == MoonPhase.dayKey(beforeMidnight, ist),
            "dayKey must stay constant within the same local calendar day",
        )

        // New Moon (2027-01-07 UTC) sanity check: label is New Moon and icon path is empty.
        val newMoonMs = Instant.parse("2027-01-07T20:24:00Z").toEpochMilli()
        val newMoon = MoonPhase.now(newMoonMs)
        check(newMoon.name == "New Moon", "2027-01-07 expected New Moon, got ${newMoon.name}")
        check(MoonPhase.litPath(newMoon.fraction, 100.0, 100.0, 85.0).isEmpty(), "New Moon litPath must be empty")
    } finally {
        TimeZone.setDefault(origTz)
    }

    println("MoonPhaseTest: all checks passed")
}
