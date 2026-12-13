package com.scell.moonlight.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.RangeSlider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.scell.moonlight.Mp3Trim
import com.scell.moonlight.ui.theme.LocalTint

/** "1:30" or, when it is not a whole second, "1:30.5" (what the time boxes show and [Mp3Trim.parseTime] reads back). */
private fun clock(ms: Long): String {
    val tenth = (ms % 1000) / 100
    return Mp3Trim.formatTime(ms) + if (tenth > 0) ".$tenth" else ""
}

/**
 * Choose the part of a song to keep: drag the two ends of the slider, or type the start and end times. Nothing is cut here;
 * [onApply] gets the range to keep (milliseconds) and the caller does the cutting. [durationMs] is the whole song.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TrimDialog(
    title: String,
    durationMs: Long,
    busy: Boolean,
    onApply: (startMs: Long, endMs: Long) -> Unit,
    onCancel: () -> Unit,
    note: String? = null,
    /** The range the sliders start on (the whole song unless given). */
    startAtMs: Long = 0L,
    endAtMs: Long = durationMs,
    /** Allow "Cut song" for the range it starts on: the timeline is wider than the song, so keeping the same range is not "nothing to cut". */
    wideTimeline: Boolean = false,
) {
    val tint = LocalTint.current
    val total = durationMs.coerceAtLeast(1000L)
    val s0 = startAtMs.coerceIn(0L, total)
    val e0 = endAtMs.coerceIn(s0, total)
    var start by remember(total) { mutableStateOf(s0) }
    var end by remember(total) { mutableStateOf(e0) }
    var startText by remember(total) { mutableStateOf(clock(s0)) }
    var endText by remember(total) { mutableStateOf(clock(e0)) }
    var error by remember(total) { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = { if (!busy) onCancel() },
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    if (wideTimeline) "The whole video is ${clock(total)} long. The song becomes the part between the two ends."
                    else "Song length ${clock(total)}. The part outside the two ends is cut away for good.",
                    color = tint.muted, fontSize = 13.sp,
                )
                RangeSlider(
                    value = minOf(start, end).toFloat()..maxOf(start, end).toFloat(),
                    onValueChange = { r ->
                        start = (Math.round(r.start / 100f) * 100L).coerceIn(0L, total)
                        end = (Math.round(r.endInclusive / 100f) * 100L).coerceIn(0L, total)
                        startText = clock(start); endText = clock(end); error = ""
                    },
                    valueRange = 0f..total.toFloat(),
                    enabled = !busy,
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    TimeField("Start", startText, busy, Modifier.weight(1f)) { startText = it; error = ""; Mp3Trim.parseTime(it)?.let { v -> if (v in 0..total) start = v } }
                    TimeField("End", endText, busy, Modifier.weight(1f)) { endText = it; error = ""; Mp3Trim.parseTime(it)?.let { v -> if (v in 0..total) end = v } }
                }
                val keep = (end - start).coerceAtLeast(0L)
                Text(if (wideTimeline) "The song will be ${clock(keep)} long" else "Keeps ${clock(keep)} of ${clock(total)}", color = tint.text, fontSize = 14.sp)
                if (note != null) Text(note, color = tint.muted, fontSize = 12.sp)
                if (error.isNotEmpty()) Text(error, color = tint.accent, fontSize = 13.sp)
            }
        },
        confirmButton = {
            TextButton(enabled = !busy, onClick = {
                val s = Mp3Trim.parseTime(startText); val e = Mp3Trim.parseTime(endText)
                val problem = Mp3Trim.validate(s, e, total)
                when {
                    problem != null -> error = problem
                    !wideTimeline && s == 0L && e != null && e >= total - 500 -> error = "Nothing to cut: the whole song is kept."
                    else -> onApply(s!!, e!!)
                }
            }) { Text(if (busy) "Cutting…" else "Cut song") }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = onCancel) { Text("Cancel") } },
    )
}

@Composable
private fun TimeField(label: String, value: String, busy: Boolean, modifier: Modifier, onChange: (String) -> Unit) {
    val tint = LocalTint.current
    Column(modifier) {
        Text(label, color = tint.muted, fontSize = 12.sp)
        BasicTextField(
            value = value, onValueChange = onChange, singleLine = true, enabled = !busy,
            textStyle = TextStyle(color = tint.text, fontSize = 16.sp),
            cursorBrush = SolidColor(tint.accent),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text),
            modifier = Modifier.fillMaxWidth().padding(top = 4.dp)
                .background(tint.text.copy(alpha = 0.10f), RoundedCornerShape(8.dp)).padding(horizontal = 12.dp, vertical = 12.dp),
        )
    }
}
