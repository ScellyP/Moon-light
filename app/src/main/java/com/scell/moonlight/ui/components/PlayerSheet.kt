package com.scell.moonlight.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.scell.moonlight.player.PlayerController
import com.scell.moonlight.player.SleepTimer
import com.scell.moonlight.ui.icons.MoonIcons
import com.scell.moonlight.ui.theme.LocalTint

/** The "..." sheet of Now playing: the sleep timer and A-B repeat. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlayerSheet(onDismiss: () -> Unit, onOpenQueue: () -> Unit = {}) {
    val tint = LocalTint.current
    val state = PlayerController.state
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = lerp(tint.bg, tint.text, 0.10f),
        contentColor = tint.text,
    ) {
        Column(Modifier.navigationBarsPadding().padding(bottom = 16.dp)) {
            Row(
                Modifier.fillMaxWidth().height(56.dp).clickable(role = Role.Button, onClick = onOpenQueue).padding(horizontal = 20.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(MoonIcons.QueueAdd, null, tint = tint.text, modifier = Modifier.size(24.dp))
                Text("Queue", color = tint.text, fontSize = 16.sp, modifier = Modifier.padding(start = 18.dp).weight(1f))
                Text("${state.queueSize} songs", color = tint.muted, fontSize = 14.sp)
            }
            Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(MoonIcons.MoonMusic, null, tint = tint.text, modifier = Modifier.size(24.dp))
                Text("Sleep timer", color = tint.text, fontSize = 16.sp, modifier = Modifier.padding(start = 18.dp).weight(1f))
                Text(SleepTimer.label(), color = tint.muted, fontSize = 14.sp)
            }
            Row(
                Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(bottom = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                listOf(SleepTimer.OFF to "Off", 15 to "15 min", 30 to "30 min", 60 to "60 min", SleepTimer.END_OF_TRACK to "End of track").forEach { (value, label) ->
                    val on = SleepTimer.minutes == value
                    Text(
                        label,
                        color = if (on) tint.bg else tint.text,
                        fontSize = 13.sp,
                        fontWeight = if (on) FontWeight.Bold else FontWeight.Normal,
                        modifier = Modifier.clip(CircleShape)
                            .background(if (on) tint.accent else tint.text.copy(alpha = 0.10f))
                            .clickable(role = Role.Button) { SleepTimer.set(value) }
                            .padding(horizontal = 14.dp, vertical = 8.dp),
                    )
                }
            }
            val a = state.loopStartMs
            val b = state.loopEndMs
            Row(
                Modifier.fillMaxWidth().height(56.dp)
                    .clickable(role = Role.Button, enabled = state.currentTrack != null) { PlayerController.cycleLoop() }
                    .padding(horizontal = 20.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(MoonIcons.Repeat, null, tint = tint.text, modifier = Modifier.size(24.dp))
                Column(Modifier.padding(start = 18.dp)) {
                    Text("A-B repeat", color = tint.text, fontSize = 16.sp)
                    Text(
                        when {
                            a == null -> "Tap to mark where the loop starts (A)"
                            b == null -> "A at ${clock(a)}. Tap at the end of the part to loop (B)"
                            else -> "Looping ${clock(a)} to ${clock(b)}. Tap to stop"
                        },
                        color = tint.muted, fontSize = 12.sp,
                    )
                }
            }
        }
    }
}

private fun clock(ms: Long): String {
    val s = (ms / 1000).toInt()
    return "%d:%02d".format(s / 60, s % 60)
}
