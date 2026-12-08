package com.scell.moonlight.ui.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import com.scell.moonlight.player.AppSettings
import kotlin.random.Random

private class Star(val x: Float, val y: Float, val r: Float, val base: Float, val phase: Float)

/**
 * Night sky behind every screen: a fresh random star pattern each launch with a slow twinkle, and an
 * occasional comet. Drawn in one Canvas; the twinkle and comet are single float animations read inside the draw.
 */
@Composable
fun Starfield(modifier: Modifier = Modifier, tint: Color = Color(0xFFDDE6FF)) {
    // Star pattern on: a fresh random pattern each launch. Off: the same fixed pattern every time.
    val randomPattern = AppSettings.starPattern
    val stars = remember(randomPattern) {
        val rnd = if (randomPattern) Random(System.nanoTime()) else Random(7)
        List(70) { Star(rnd.nextFloat(), rnd.nextFloat(), 0.6f + rnd.nextFloat() * 1.1f, 0.15f + rnd.nextFloat() * 0.35f, rnd.nextFloat()) }
    }
    val comet = remember { floatArrayOf(Random.nextFloat() * 0.5f + 0.1f, Random.nextFloat() * 0.35f) }
    val infinite = rememberInfiniteTransition(label = "sky")
    val twinkle by infinite.animateFloat(0f, 1f, infiniteRepeatable(tween(5200, easing = LinearEasing), RepeatMode.Restart), label = "twinkle")
    // One comet crossing every ~45 s: moves during the first 2.5 s of the cycle, then rests.
    val cometT by infinite.animateFloat(0f, 1f, infiniteRepeatable(tween(45000, easing = LinearEasing), RepeatMode.Restart), label = "comet")
    // On the light theme the sky is almost invisible, as in the page (opacity .15).
    Canvas(modifier.fillMaxSize().graphicsLayer(alpha = if (AppSettings.lightMode) 0.15f else 1f)) {
        val w = size.width
        val h = size.height
        run {
            val t = if (AppSettings.animatedSky) twinkle else 0f      // still stars: the animation is never read, so nothing redraws
            for (s in stars) {
                val a = s.base * (0.55f + 0.45f * kotlin.math.sin(((t + s.phase) * 2 * Math.PI).toFloat()))
                drawCircle(tint.copy(alpha = a.coerceIn(0f, 1f)), s.r * density, Offset(s.x * w, s.y * h * 0.8f))
            }
        }
        val ct = if (AppSettings.randomComets) cometT else 1f
        if (ct < 0.055f) {
            val p = ct / 0.055f
            val hx = (comet[0] + p * 0.35f) * w
            val hy = (comet[1] + p * 0.2f) * h
            val fade = kotlin.math.sin(p * Math.PI).toFloat()
            for (i in 0..8) {
                val k = i / 8f
                drawCircle(tint.copy(alpha = fade * 0.5f * (1f - k)), (1.8f - k) * density, Offset(hx - k * 0.09f * w, hy - k * 0.05f * h))
            }
        }
    }
}
