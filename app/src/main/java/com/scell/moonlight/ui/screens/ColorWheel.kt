package com.scell.moonlight.ui.screens

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.scell.moonlight.ui.theme.AccentPalette
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/**
 * A colour wheel (hue round the circle, saturation outwards) with a brightness slider and a hex field. Like the classic
 * page's wheel, nothing is applied while you pick: only Done returns the colour; Cancel or tapping outside discards it.
 */
@Composable
fun ColorWheelDialog(title: String, initial: Int, onDone: (Int) -> Unit, onCancel: () -> Unit) {
    val hsv = remember(initial) { FloatArray(3).also { android.graphics.Color.colorToHSV(initial, it) } }
    var hue by remember { mutableFloatStateOf(hsv[0]) }
    var sat by remember { mutableFloatStateOf(hsv[1]) }
    var value by remember { mutableFloatStateOf(if (initial == 0) 1f else hsv[2]) }
    var hexText by remember { mutableStateOf("") }
    var hexEditing by remember { mutableStateOf(false) }
    var wheelPx by remember { mutableFloatStateOf(1f) }

    val argb = android.graphics.Color.HSVToColor(floatArrayOf(hue, sat, value))
    val hexNow = String.format("#%06X", argb and 0xFFFFFF)

    fun pick(p: Offset) {
        val r = wheelPx / 2f
        val dx = p.x - r; val dy = p.y - r
        hue = ((Math.toDegrees(atan2(dy, dx).toDouble()) + 360.0) % 360.0).toFloat()
        sat = (hypot(dx, dy) / r).coerceIn(0f, 1f)
        hexEditing = false
    }

    AlertDialog(
        onDismissRequest = onCancel,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(title, modifier = Modifier.weight(1f))
                Box(Modifier.size(28.dp).clip(CircleShape).background(Color(argb)).border(1.dp, Color.White.copy(alpha = 0.5f), CircleShape))
            }
        },
        text = {
            Column {
                Box(
                    Modifier.fillMaxWidth().aspectRatio(1f).onSizeChanged { wheelPx = it.width.toFloat().coerceAtLeast(1f) }
                        .pointerInput(Unit) { detectTapGestures { pick(it) } }
                        .pointerInput(Unit) { detectDragGestures(onDragStart = { pick(it) }) { change, _ -> change.consume(); pick(change.position) } },
                ) {
                    Canvas(Modifier.fillMaxWidth().aspectRatio(1f)) {
                        val r = size.width / 2f
                        val centre = Offset(r, r)
                        val hues = (0..12).map { Color(android.graphics.Color.HSVToColor(floatArrayOf((it * 30f) % 360f, 1f, 1f))) }
                        drawCircle(Brush.sweepGradient(hues, centre), r, centre)
                        drawCircle(Brush.radialGradient(listOf(Color.White, Color.Transparent), centre, r), r, centre)
                        drawCircle(Color.Black.copy(alpha = 1f - value), r, centre)
                        val a = Math.toRadians(hue.toDouble())
                        val m = Offset(centre.x + (cos(a) * sat * r).toFloat(), centre.y + (sin(a) * sat * r).toFloat())
                        drawCircle(Color(argb), 14.dp.toPx(), m)
                        drawCircle(Color.White, 14.dp.toPx(), m, style = Stroke(3.dp.toPx()))
                    }
                }
                Text("Saturation", fontSize = 12.sp, modifier = Modifier.padding(top = 8.dp))
                Slider(value = sat, onValueChange = { sat = it; hexEditing = false })
                Text("Brightness", fontSize = 12.sp)
                Slider(value = value, onValueChange = { value = it; hexEditing = false })
                BasicTextField(
                    value = if (hexEditing) hexText else hexNow,
                    onValueChange = {
                        hexEditing = true; hexText = it.take(7)
                        AccentPalette.parse(it)?.let { c ->
                            val f = FloatArray(3); android.graphics.Color.colorToHSV(c, f)
                            if (f[1] > 0f) hue = f[0]
                            sat = f[1]; value = f[2]
                        }
                    },
                    singleLine = true, textStyle = TextStyle(color = Color.White, fontSize = 16.sp), cursorBrush = SolidColor(Color.White),
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp).clip(RoundedCornerShape(10.dp)).background(Color.White.copy(alpha = 0.10f)).padding(horizontal = 12.dp, vertical = 12.dp),
                )
            }
        },
        confirmButton = { TextButton(onClick = { onDone(argb or (0xFF shl 24)) }) { Text("Done") } },
        dismissButton = { TextButton(onClick = onCancel) { Text("Cancel") } },
    )
}
