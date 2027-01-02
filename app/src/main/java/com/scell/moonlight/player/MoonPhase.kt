package com.scell.moonlight.player

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.pow
import kotlin.math.sin

/** Today's real moon phase for the Home badge: same low-precision sun/moon maths as the page's moon-phase.js. */
object MoonPhase {
    private val NAMES = listOf(
        "New Moon", "Waxing Crescent", "First Quarter", "Waxing Gibbous",
        "Full Moon", "Waning Gibbous", "Last Quarter", "Waning Crescent",
    )

    data class Info(val fraction: Double, val name: String)

    /** Local calendar-day key (YYYYDDD) used to invalidate cached moon state when the day changes. */
    fun dayKey(millis: Long = System.currentTimeMillis(), tz: java.util.TimeZone = java.util.TimeZone.getDefault()): Int {
        val cal = java.util.Calendar.getInstance(tz)
        cal.timeInMillis = millis
        return cal.get(java.util.Calendar.YEAR) * 1000 + cal.get(java.util.Calendar.DAY_OF_YEAR)
    }

    /** Returns the moon phase info for [millis] (UTC epoch milliseconds). */
    fun now(millis: Long = System.currentTimeMillis()): Info {
        val d = (millis - 946728000000L) / 86400000.0          // Date.UTC(2000, 0, 1, 12)
        fun wrap(x: Double) = ((x % 360) + 360) % 360
        val rad = Math.PI / 180
        val moonLon = 218.316 + 13.176396 * d + 6.289 * sin(rad * wrap(134.963 + 13.064993 * d))
        val g = rad * wrap(357.528 + 0.9856003 * d)
        val sunLon = 280.460 + 0.9856474 * d + 1.915 * sin(g) + 0.020 * sin(2 * g)
        val fraction = wrap(moonLon - sunLon) / 360
        val index = floor(fraction * 8 + 0.5).toInt() % 8
        return Info(fraction, NAMES[index])
    }

    /** SVG path data of the lit part, for a circle of radius [r] at ([cx], [cy]); empty for a new moon. */
    fun litPath(rawFraction: Double, cx: Double, cy: Double, r: Double): String {
        // The picture follows the name: within a day or two of new, quarter or full the name says so, so the picture
        // shows exactly that (dark, half, full) instead of the true sliver that is still lit.
        val index = floor(rawFraction * 8 + 0.5).toInt() % 8
        val fraction = if (index % 2 == 0) index / 8.0 else rawFraction
        val c = cos(2 * Math.PI * fraction)
        val illum = (1 - c) / 2
        if (illum < .015 || index == 0) return ""
        if (illum > .985) return "M ${cx - r} $cy A $r $r 0 1 1 ${cx + r} $cy A $r $r 0 1 1 ${cx - r} $cy Z"
        val waxing = fraction < .5
        val top = "$cx ${cy - r}"
        val bottom = "$cx ${cy + r}"
        val limbSweep = if (waxing) 1 else 0
        val factor = if (c > 0) c.pow(1.8) * 0.45 else c
        val rx = r * abs(factor)
        val termSweep = if (waxing) (if (factor > 0) 0 else 1) else (if (factor > 0) 1 else 0)
        val term = if (rx < .5) "L $top" else "A ${"%.2f".format(java.util.Locale.US, rx)} $r 0 0 $termSweep $top"
        return "M $top A $r $r 0 0 $limbSweep $bottom $term Z"
    }
}
