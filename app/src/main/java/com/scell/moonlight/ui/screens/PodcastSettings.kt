package com.scell.moonlight.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.scell.moonlight.player.PodcastHub
import com.scell.moonlight.ui.components.TrackCover
import com.scell.moonlight.ui.theme.LocalTint

internal val KEEP_CHOICES = listOf(0, 3, 5, 10, 20)

/** Settings > Podcasts: the channels you follow, listed like playlists, each with its Wi-Fi only switch. The rest is in Podcasts itself. */
@Composable
fun PodcastSettings(onOpenPodcasts: () -> Unit = {}) {
    val tint = LocalTint.current
    LaunchedEffect(Unit) { PodcastHub.refresh() }
    Text(
        "Open Podcasts to add channels", color = tint.accent, fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
        modifier = Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onOpenPodcasts).padding(vertical = 12.dp),
    )
    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("Latest episodes per channel", color = tint.text, fontSize = 17.sp, fontWeight = FontWeight.Medium)
            Text("How many you have not listened to are shown (1 to 10).", color = tint.muted, fontSize = 13.sp)
        }
        PodButton("−", enabled = com.scell.moonlight.player.AppSettings.podcastShown > 1) {
            com.scell.moonlight.player.AppSettings.changePodcastShown(com.scell.moonlight.player.AppSettings.podcastShown - 1); PodcastHub.refresh()
        }
        Text(com.scell.moonlight.player.AppSettings.podcastShown.toString(), color = tint.text, fontSize = 18.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 14.dp))
        PodButton("+", enabled = com.scell.moonlight.player.AppSettings.podcastShown < 10) {
            com.scell.moonlight.player.AppSettings.changePodcastShown(com.scell.moonlight.player.AppSettings.podcastShown + 1); PodcastHub.refresh()
        }
    }
    Text("Everything else (notifications, downloads, keep, delete, remove) is in the ... button of a channel.", color = tint.muted, fontSize = 13.sp, modifier = Modifier.padding(bottom = 8.dp))
    if (PodcastHub.channels.isEmpty()) Text("No channels yet.", color = tint.muted, fontSize = 14.sp, modifier = Modifier.padding(vertical = 16.dp))
    PodcastHub.channels.forEach { c ->
        PodcastChannelRow(c, trailing = {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Switch(
                    checked = c.wifi, onCheckedChange = { PodcastHub.setWifi(c.id, it) },
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = Color.White, checkedTrackColor = tint.accent,
                        uncheckedThumbColor = tint.muted, uncheckedTrackColor = tint.text.copy(alpha = 0.18f), uncheckedBorderColor = Color.Transparent,
                    ),
                )
                Text("Wi-Fi only", color = tint.muted, fontSize = 10.sp)
            }
        })
    }
}

@Composable
internal fun PodSwitch(title: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    val tint = LocalTint.current
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, color = tint.text, fontSize = 16.sp, modifier = Modifier.weight(1f).padding(end = 12.dp))
        Switch(
            checked = checked, onCheckedChange = onChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color.White, checkedTrackColor = tint.accent,
                uncheckedThumbColor = tint.muted, uncheckedTrackColor = tint.text.copy(alpha = 0.18f), uncheckedBorderColor = Color.Transparent,
            ),
        )
    }
}

@Composable
internal fun PodButton(label: String, enabled: Boolean = true, onClick: () -> Unit) {
    val tint = LocalTint.current
    Text(
        label, color = if (enabled) tint.text else tint.muted, fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
        modifier = Modifier.clip(RoundedCornerShape(50)).border(1.dp, tint.text.copy(alpha = 0.35f), RoundedCornerShape(50))
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick).padding(horizontal = 18.dp, vertical = 10.dp),
    )
}
