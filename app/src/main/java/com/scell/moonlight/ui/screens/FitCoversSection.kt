package com.scell.moonlight.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.scell.moonlight.player.CoverFixer
import com.scell.moonlight.ui.activityViewModel
import com.scell.moonlight.ui.theme.LocalTint

/** Settings > Library > Fit all covers: makes every song's cover fit its square now, instead of when it is first shown. */
@Composable
fun FitCoversSection() {
    val tint = LocalTint.current
    val vm = activityViewModel()
    Text("Cover pictures", color = tint.accent, fontSize = 13.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 18.dp, bottom = 4.dp))
    Text(
        if (CoverFixer.running) "Stop fitting covers" else "Fit all covers",
        color = tint.accent, fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
        modifier = Modifier.fillMaxWidth().clickable(role = Role.Button) {
            if (CoverFixer.running) CoverFixer.cancel() else CoverFixer.start(vm.tracks.value)
        }.padding(vertical = 12.dp),
    )
    Text(
        when {
            CoverFixer.running -> "${CoverFixer.done} of ${CoverFixer.total} songs…"
            CoverFixer.message.isNotEmpty() -> CoverFixer.message
            else -> "Cuts black bars off and keeps the main part of a cover that is not square. The picture inside the song file is never changed."
        },
        color = tint.muted, fontSize = 13.sp,
    )
}
