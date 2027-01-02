package com.scell.moonlight.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.scell.moonlight.player.MoonlightImport
import com.scell.moonlight.ui.activityViewModel
import com.scell.moonlight.ui.icons.MoonIcons
import com.scell.moonlight.ui.theme.LocalTint

/** An opened .moonlight playlist: it starts downloading by itself; songs you already have are skipped. */
@Composable
fun MoonlightImportScreen(onBack: () -> Unit, onOpenDownloads: () -> Unit) {
    val tint = LocalTint.current
    val vm = activityViewModel()
    val library by vm.tracks.collectAsState()
    val context = androidx.compose.ui.platform.LocalContext.current
    val hasDownloader = com.scell.moonlight.player.AppSettings.hasDownloader
    LaunchedEffect(hasDownloader) { if (hasDownloader) MoonlightImport.begin(context, library) }
    val p = MoonlightImport.active
    Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
        Box(Modifier.fillMaxWidth().height(56.dp)) {
            Box(Modifier.align(Alignment.CenterStart).padding(start = 4.dp).size(48.dp).clickable(role = Role.Button, onClick = onBack), contentAlignment = Alignment.Center) {
                Icon(MoonIcons.ChevLeft, "Back", tint = tint.text, modifier = Modifier.size(26.dp))
            }
            Text("Playlist file", color = tint.text, fontSize = 20.sp, fontWeight = FontWeight.Bold, modifier = Modifier.align(Alignment.Center))
        }
        Column(Modifier.padding(horizontal = 20.dp, vertical = 12.dp)) {
            if (!hasDownloader) {
                DownloaderExtensionCard()
            } else {
                Text(p?.name ?: "Nothing to import", color = tint.text, fontSize = 24.sp, fontWeight = FontWeight.Bold)
                if (p != null) {
                    if (p.description.isNotBlank()) Text(p.description, color = tint.muted, fontSize = 14.sp, modifier = Modifier.padding(top = 4.dp))
                    Text("${p.items.size} songs in the file", color = tint.muted, fontSize = 14.sp, modifier = Modifier.padding(top = 4.dp))
                    Text(MoonlightImport.message, color = tint.text, fontSize = 17.sp, modifier = Modifier.padding(top = 20.dp))
                    if (!MoonlightImport.busy) Row(Modifier.padding(top = 24.dp)) {
                        Text(
                            "See downloads", color = tint.bg, fontSize = 16.sp, fontWeight = FontWeight.Bold,
                            modifier = Modifier.clip(RoundedCornerShape(12.dp)).background(tint.text).clickable(role = Role.Button, onClick = onOpenDownloads).padding(horizontal = 22.dp, vertical = 14.dp),
                        )
                    }
                }
            }
        }
    }
}
