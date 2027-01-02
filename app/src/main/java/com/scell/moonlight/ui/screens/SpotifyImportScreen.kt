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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.scell.moonlight.player.SpotifyImport
import com.scell.moonlight.ui.icons.MoonIcons
import com.scell.moonlight.ui.navigation.LocalBottomChromeHeight
import com.scell.moonlight.ui.theme.LocalTint

/** Import a Spotify playlist: paste its link, check the songs, and download them into a playlist. */
@Composable
fun SpotifyImportScreen(onBack: () -> Unit) {
    val tint = LocalTint.current
    val context = LocalContext.current
    var link by remember { mutableStateOf("") }
    val library by com.scell.moonlight.ui.activityViewModel().tracks.collectAsState()
    DisposableEffect(Unit) { onDispose { SpotifyImport.reset() } }

    Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
        Box(Modifier.fillMaxWidth().height(56.dp)) {
            Box(
                Modifier.align(Alignment.CenterStart).padding(start = 4.dp).size(48.dp).clickable(role = Role.Button, onClick = onBack),
                contentAlignment = Alignment.Center,
            ) { Icon(MoonIcons.ChevLeft, "Back", tint = tint.text, modifier = Modifier.size(26.dp)) }
            Text("Import from Spotify", color = tint.text, fontSize = 20.sp, fontWeight = FontWeight.Bold, modifier = Modifier.align(Alignment.Center))
        }
        LazyColumn(Modifier.fillMaxSize(), contentPadding = androidx.compose.foundation.layout.PaddingValues(start = 16.dp, end = 16.dp, bottom = LocalBottomChromeHeight.current + 16.dp)) {
            if (!com.scell.moonlight.player.AppSettings.hasDownloader) {
                item { DownloaderExtensionCard() }
            } else {
            item {
                Text("In Spotify, share a public playlist or album and copy its link, then paste it here.", color = tint.muted, fontSize = 13.sp, modifier = Modifier.padding(vertical = 8.dp))
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f).clip(RoundedCornerShape(10.dp)).background(tint.text.copy(alpha = 0.10f)).padding(horizontal = 12.dp, vertical = 12.dp)) {
                        if (link.isEmpty()) Text("https://open.spotify.com/playlist/...", color = tint.muted, fontSize = 15.sp)
                        BasicTextField(
                            value = link, onValueChange = { link = it }, singleLine = true,
                            textStyle = TextStyle(color = tint.text, fontSize = 15.sp), cursorBrush = SolidColor(tint.accent),
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                            keyboardActions = KeyboardActions(onGo = { SpotifyImport.load(link) }),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    Text(
                        "Load", color = if (SpotifyImport.busy) tint.muted else tint.accent, fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.clickable(enabled = !SpotifyImport.busy, role = Role.Button) { SpotifyImport.load(link) }.padding(horizontal = 14.dp, vertical = 12.dp),
                    )
                }
                if (SpotifyImport.message.isNotEmpty()) Text(SpotifyImport.message, color = tint.muted, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
                if (SpotifyImport.items.isNotEmpty()) {
                    Text(SpotifyImport.title, color = tint.text, fontSize = 20.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 16.dp))
                    Text(
                        if (SpotifyImport.busy) "Matched ${SpotifyImport.matched} so far..." else "Download all ${SpotifyImport.items.size} songs into a playlist of this name",
                        color = if (SpotifyImport.busy) tint.muted else tint.accent, fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.fillMaxWidth().clickable(enabled = !SpotifyImport.busy, role = Role.Button) { SpotifyImport.importAll(context, library) }.padding(vertical = 12.dp),
                    )
                }
            }
            itemsIndexed(SpotifyImport.items) { i, s ->
                Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("${i + 1}", color = tint.muted, fontSize = 12.sp, modifier = Modifier.size(28.dp))
                    Column {
                        Text(s.title, color = tint.text, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (s.artist.isNotEmpty()) Text(s.artist, color = tint.muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
            }
        }
    }
}
