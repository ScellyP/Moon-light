package com.scell.moonlight.ui.theme

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.graphics.Color
import com.scell.moonlight.player.ArtworkLoader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** The colours of the app while a song plays: derived from the cover, like the page's --bg/--text/--accent set. */
@Immutable
data class Tint(
    val bg: Color,
    val text: Color,
    val muted: Color,
    val accent: Color,
    val accentStrong: Color,
    val accentInk: Color,
) {
    val accentSoft: Color get() = accent.copy(alpha = 0.13f)
    val accentLine: Color get() = accent.copy(alpha = 0.42f)
}

val DefaultTint = Tint(AppBackground, TextPrimary, TextMuted, MoonAccent, MoonAccent, OnMoonAccent)

val LocalTint = compositionLocalOf { DefaultTint }

/** The light theme's colours (the page's html.theme-light set): they do not follow the cover. */
val LightTint = Tint(Color(0xFFF5F6F9), Color(0xFF14171F), Color(0xFF525866), Color(0xFF992BB8), Color(0xFF83229E), Color.White)

/**
 * The tint for [trackId]'s cover (default colours when there is no song or no cover), cross-faded when it changes.
 * The maths is the page's own (spotify-ui.js dominantRgb / computeTintVars, dark theme), so covers get the same colours.
 */
@Composable
fun rememberTint(trackId: String?): Tint {
    val fromCover by produceState(DefaultTint, trackId) {
        value = if (trackId == null) DefaultTint else withContext(Dispatchers.IO) { tintForTrack(trackId) } ?: DefaultTint
    }
    val base = if (com.scell.moonlight.player.AppSettings.lightMode) LightTint else fromCover
    val chosen = com.scell.moonlight.player.AppSettings.accentColor
    val target = if (chosen == 0) base else {
        val c = Color(chosen)
        val dark = (0.2126f * c.red + 0.7152f * c.green + 0.0722f * c.blue) < 0.5f
        base.copy(accent = c, accentStrong = c, accentInk = if (dark) Color.White else Color(0xFF111111))
    }
    val spec = tween<Color>(450)
    val bg by animateColorAsState(target.bg, spec, label = "tint-bg")
    val text by animateColorAsState(target.text, spec, label = "tint-text")
    val muted by animateColorAsState(target.muted, spec, label = "tint-muted")
    val accent by animateColorAsState(target.accent, spec, label = "tint-accent")
    val accentStrong by animateColorAsState(target.accentStrong, spec, label = "tint-accent-strong")
    val accentInk by animateColorAsState(target.accentInk, spec, label = "tint-accent-ink")
    return Tint(bg, text, muted, accent, accentStrong, accentInk)
}

private fun tintForTrack(trackId: String): Tint? {
    val bytes = ArtworkLoader.load(trackId) ?: return null
    val full = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return null
    val small = Bitmap.createScaledBitmap(full, 32, 32, true)
    val rgb = dominantRgb(small)
    if (small !== full) full.recycle()
    return rgb?.let { computeTint(it[0], it[1], it[2]) }
}

// ---- colour maths (ported from spotify-ui.js) ---------------------------------------------------------

private fun luminance(r: Int, g: Int, b: Int): Double {
    fun lin(v: Int): Double {
        val c = v / 255.0
        return if (c <= 0.03928) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
    }
    return 0.2126 * lin(r) + 0.7152 * lin(g) + 0.0722 * lin(b)
}

/** r, g, b in 0..255 -> h, s, l each 0..1. */
private fun rgbToHsl(r0: Double, g0: Double, b0: Double): DoubleArray {
    val r = r0 / 255; val g = g0 / 255; val b = b0 / 255
    val mx = max(r, max(g, b)); val mn = min(r, min(g, b))
    val delta = mx - mn
    val l = (mx + mn) / 2
    var h = 0.0
    var s = 0.0
    if (delta != 0.0) {
        s = if (l > 0.5) delta / (2 - mx - mn) else delta / (mx + mn)
        h = when (mx) {
            r -> (g - b) / delta + (if (g < b) 6 else 0)
            g -> (b - r) / delta + 2
            else -> (r - g) / delta + 4
        }
        h /= 6
    }
    return doubleArrayOf(h, s, l)
}

private fun hslToRgb(h: Double, s: Double, l: Double): IntArray {
    fun channel(p: Double, q: Double, t0: Double): Double {
        var t = t0
        if (t < 0) t += 1
        if (t > 1) t -= 1
        return when {
            t < 1.0 / 6 -> p + (q - p) * 6 * t
            t < 1.0 / 2 -> q
            t < 2.0 / 3 -> p + (q - p) * (2.0 / 3 - t) * 6
            else -> p
        }
    }
    val q = if (l < 0.5) l * (1 + s) else l + s - l * s
    val p = 2 * l - q
    return intArrayOf(
        (channel(p, q, h + 1.0 / 3) * 255).roundToInt(),
        (channel(p, q, h) * 255).roundToInt(),
        (channel(p, q, h - 1.0 / 3) * 255).roundToInt(),
    )
}

private fun color(c: IntArray) = Color(c[0].coerceIn(0, 255), c[1].coerceIn(0, 255), c[2].coerceIn(0, 255))

/**
 * Dominant colour of a 32 x 32 copy of the cover. Colourful pixels win only when colour really covers the
 * cover (by area), so a black cover with a thin coloured border stays black; otherwise the grey/black/white
 * pixels are averaged. Returns null for a fully transparent image.
 */
internal fun dominantRgb(bmp: Bitmap): DoubleArray? {
    val size = 32
    val px = IntArray(size * size)
    bmp.getPixels(px, 0, size, 0, 0, size, size)

    var chromR = 0.0; var chromG = 0.0; var chromB = 0.0; var chromWeight = 0.0
    var chromCount = 0; var chromSat = 0.0
    var neutR = 0.0; var neutG = 0.0; var neutB = 0.0; var neutCount = 0
    var genR = 0.0; var genG = 0.0; var genB = 0.0; var genCount = 0

    for (p in px) {
        if ((p ushr 24) < 128) continue
        val r = ((p shr 16) and 255).toDouble()
        val g = ((p shr 8) and 255).toDouble()
        val b = (p and 255).toDouble()
        val hsl = rgbToHsl(r, g, b)
        val sat = hsl[1]; val light = hsl[2]
        genR += r; genG += g; genB += b; genCount++

        if (sat >= 0.10 && light >= 0.05 && light <= 0.98) {
            chromCount++
            chromSat += sat
            val lightFactor = max(0.0, 1 - (abs(light - 0.5) * 1.85).pow(4))
            val weight = lightFactor * sqrt(sat)
            if (weight > 0) {
                chromR += r * weight; chromG += g * weight; chromB += b * weight
                chromWeight += weight
            }
        } else {
            neutR += r; neutG += g; neutB += b; neutCount++
        }
    }
    if (genCount == 0) return null

    val chromFraction = chromCount.toDouble() / genCount
    val chromAvgSat = if (chromCount > 0) chromSat / chromCount else 0.0
    val colourDominates = chromFraction >= 0.5 || (chromFraction >= 0.2 && chromAvgSat >= 0.5)

    if (chromWeight >= 0.4 && (colourDominates || neutCount == 0)) {
        return doubleArrayOf(chromR / chromWeight, chromG / chromWeight, chromB / chromWeight)
    }
    if (neutCount > 0) return doubleArrayOf(neutR / neutCount, neutG / neutCount, neutB / neutCount)
    return doubleArrayOf(genR / genCount, genG / genCount, genB / genCount)
}

/** The dark-theme palette for a cover colour (light theme comes back with the settings in Stage 6). */
internal fun computeTint(r: Double, g: Double, b: Double): Tint {
    val hsl = rgbToHsl(r, g, b)
    val hue = hsl[0]; val rawSat = hsl[1]; val light = hsl[2]

    val background: IntArray; val text: IntArray; val muted: IntArray
    val accent: IntArray; val accentStrong: IntArray; val accentInk: IntArray

    if (rawSat < 0.12) {
        // Grey / black / white cover: slate and silver.
        background = hslToRgb(215.0 / 360, 0.06, 0.085)
        text = hslToRgb(215.0 / 360, 0.03, 0.94)
        muted = hslToRgb(215.0 / 360, 0.05, 0.68)
        val accLight = if (light < 0.35) 0.76 else 0.82
        accent = hslToRgb(215.0 / 360, 0.06, accLight)
        accentStrong = hslToRgb(215.0 / 360, 0.06, (accLight + 0.08).coerceIn(0.1, 0.95))
        accentInk = hslToRgb(215.0 / 360, 0.06, 0.085)
    } else {
        val warmHighLum = hue >= 0.10 && hue <= 0.42
        var accentLight: Double
        if (light > 0.60) {
            accentLight = 0.54 + (light - 0.60) * 0.14
            if (warmHighLum) accentLight -= 0.05
        } else {
            accentLight = light.coerceIn(0.50, 0.65)
            if (warmHighLum && accentLight > 0.56) accentLight = 0.54
        }
        val accentSat = (rawSat * 1.35).coerceIn(0.55, 0.92)
        accent = hslToRgb(hue, accentSat, accentLight)
        accentStrong = hslToRgb(hue, accentSat, (accentLight + 0.08).coerceIn(0.1, 0.78))
        background = hslToRgb(hue, (rawSat * 0.45).coerceIn(0.12, 0.40), 0.085)
        val textSat = (rawSat * 0.15).coerceIn(0.03, 0.12)
        text = hslToRgb(hue, textSat, 0.94)
        muted = hslToRgb(hue, textSat, 0.68)
        val accLum = luminance(accent[0], accent[1], accent[2])
        accentInk = if (accLum >= 0.28) background else intArrayOf(255, 255, 255)
    }
    return Tint(color(background), color(text), color(muted), color(accent), color(accentStrong), color(accentInk))
}
