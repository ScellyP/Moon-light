package com.scell.moonlight.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.scell.moonlight.player.AppSettings
import com.scell.moonlight.ui.theme.AccentPalette
import com.scell.moonlight.ui.theme.LocalTint

/** Settings > Colours: pick the accent colour (a swatch or your own #RRGGBB), or go back to the default. */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun AccentPicker() {
    val tint = LocalTint.current
    var wheel by remember { mutableStateOf(false) }
    if (wheel) ColorWheelDialog("Accent colour", if (AppSettings.accentColor == 0) tint.accent.toArgb() else AppSettings.accentColor, onDone = { AppSettings.changeAccentColor(it); wheel = false }, onCancel = { wheel = false })
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        Text("Accent colour", color = tint.text, fontSize = 17.sp, fontWeight = FontWeight.Medium)
        Text("Buttons, switches and highlights. Overrides the cover colour for these.", color = tint.muted, fontSize = 13.sp)
        FlowRow(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .height(40.dp)
                    .clip(CircleShape)
                    .border(1.dp, tint.text.copy(alpha = 0.35f), CircleShape)
                    .clickable(role = Role.Button) { AppSettings.changeAccentColor(0) }
                    .padding(horizontal = 14.dp),
            ) {
                Text(
                    "Default",
                    color = if (AppSettings.accentColor == 0) tint.accent else tint.text,
                    fontSize = 13.sp,
                )
            }
            AccentPalette.presets.forEach { sw ->
                val on = AppSettings.accentColor == sw.argb
                Box(
                    Modifier.size(40.dp).clip(CircleShape).background(Color(sw.argb))
                        .border(if (on) 3.dp else 0.dp, tint.text, CircleShape)
                        .clickable(role = Role.Button) { AppSettings.changeAccentColor(sw.argb) },
                )
            }
        }
        Text(
            "Colour wheel...", color = tint.accent, fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
            modifier = Modifier.fillMaxWidth().clickable(role = Role.Button) { wheel = true }.padding(top = 14.dp, bottom = 4.dp),
        )
    }
}
