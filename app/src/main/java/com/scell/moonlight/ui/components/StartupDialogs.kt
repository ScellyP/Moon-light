package com.scell.moonlight.ui.components

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.scell.moonlight.player.AppSettings
import com.scell.moonlight.player.AppUpdate
import com.scell.moonlight.ui.theme.LocalTint

/**
 * Two dialogs at the start of the app: the Welcome (asks for a name, once) and, after an update, What's New
 * (the notes in assets/whats-new.txt). On a fresh install What's New is skipped: there is nothing to compare with.
 */
@Composable
fun StartupDialogs() {
    val context = LocalContext.current
    val tint = LocalTint.current
    val prefs = remember { context.getSharedPreferences("startup", Context.MODE_PRIVATE) }
    val version = remember { currentVersion(context) }
    // Asked once per install. This flag lives in its own file that the settings backup never carries, so a
    // reinstall (which restores the name and settings) still shows the sign-in screen again.
    var asked by remember { mutableStateOf(prefs.getBoolean("loginAsked", false)) }
    if (!asked && com.scell.moonlight.player.YtAccount.isSignedIn) { prefs.edit().putBoolean("loginAsked", true).apply(); asked = true }
    if (!asked) {
        LoginGate(onSkip = { prefs.edit().putBoolean("loginAsked", true).apply(); asked = true })
        return
    }
    var welcome by remember { mutableStateOf(!prefs.getBoolean("welcomeDone", false) && AppSettings.userName.isBlank()) }
    var notes by remember {
        val seen = prefs.getString("whatsNewSeen", null)
        mutableStateOf(if (seen != null && seen != version) loadNotes(context) else null)
    }
    if (prefs.getString("whatsNewSeen", null) == null) prefs.edit().putString("whatsNewSeen", version).apply()
    if (!prefs.getBoolean("welcomeDone", false) && AppSettings.userName.isNotBlank()) prefs.edit().putBoolean("welcomeDone", true).apply()
    val launchCount = remember {
        val next = prefs.getInt("launchCount", 0) + 1
        prefs.edit().putInt("launchCount", next).apply()
        next
    }
    val starDone = prefs.getBoolean("starDone", false)
    val nextStarLaunch = prefs.getInt("nextStarLaunch", 2)
    var askStar by remember { mutableStateOf(!starDone && launchCount >= nextStarLaunch) }
    fun finishStarPrompt() {
        prefs.edit().putBoolean("starDone", true).apply()
        askStar = false
    }
    fun remindStarLater() {
        prefs.edit().putInt("nextStarLaunch", launchCount + 2).apply()
        askStar = false
    }

    com.scell.moonlight.player.PodcastHub.ended?.let { e ->
        AlertDialog(
            onDismissRequest = { com.scell.moonlight.player.PodcastHub.answerEnded(false) },
            containerColor = androidx.compose.ui.graphics.lerp(tint.bg, tint.text, 0.10f),
            title = { Text("Finished listening", color = tint.text) },
            text = { Text("\u201c${e.title}\u201d\n\nDelete this episode to free up space? It stays listed and can be downloaded again.", color = tint.muted, fontSize = 14.sp) },
            confirmButton = { TextButton(onClick = { com.scell.moonlight.player.PodcastHub.answerEnded(true) }) { Text("Delete episode", color = androidx.compose.ui.graphics.Color(0xFFE57373)) } },
            dismissButton = { TextButton(onClick = { com.scell.moonlight.player.PodcastHub.answerEnded(false) }) { Text("Keep it", color = tint.text) } },
        )
    }

    if (welcome) {
        var name by remember { mutableStateOf("") }
        fun finish(save: Boolean) {
            if (save && name.isNotBlank()) AppSettings.changeName(name.trim())
            prefs.edit().putBoolean("welcomeDone", true).apply()
            welcome = false
        }
        AlertDialog(
            onDismissRequest = { finish(false) },
            containerColor = androidx.compose.ui.graphics.lerp(tint.bg, tint.text, 0.10f),
            title = { Text("Welcome to Moonlight", color = tint.text) },
            text = {
                Column {
                    Text("What should the app call you? It shows on Home. You can change it later in Settings.", color = tint.muted, fontSize = 14.sp)
                    Box(
                        Modifier.padding(top = 14.dp).fillMaxWidth().height(52.dp).background(tint.text.copy(alpha = 0.10f), RoundedCornerShape(8.dp)).padding(horizontal = 14.dp),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        if (name.isEmpty()) Text("Name", color = tint.muted, fontSize = 16.sp)
                        BasicTextField(
                            value = name, onValueChange = { name = it.take(16) }, singleLine = true,
                            textStyle = TextStyle(color = tint.text, fontSize = 16.sp), cursorBrush = SolidColor(tint.accent),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            },
            confirmButton = { TextButton(onClick = { finish(true) }) { Text("Save", color = tint.accent) } },
            dismissButton = { TextButton(onClick = { finish(false) }) { Text("Skip", color = tint.muted) } },
        )
    } else if (notes != null) {
        val blocks = notes ?: return
        AlertDialog(
            onDismissRequest = { prefs.edit().putString("whatsNewSeen", version).apply(); notes = null },
            containerColor = androidx.compose.ui.graphics.lerp(tint.bg, tint.text, 0.10f),
            title = { Column { Text("What's new", color = tint.text); Text("Version $version", color = tint.muted, fontSize = 13.sp, fontWeight = FontWeight.Normal) } },
            text = {
                Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                    blocks.forEach { b ->
                        when (b) {
                            is Note.Heading -> Text(inline(b.text), color = tint.text, fontSize = 17.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 6.dp, bottom = 6.dp))
                            is Note.Item -> Text(inline("•  " + b.text), color = tint.text, fontSize = 14.sp, lineHeight = 20.sp, modifier = Modifier.padding(bottom = 8.dp))
                            is Note.Para -> Text(inline(b.text), color = tint.muted, fontSize = 14.sp, modifier = Modifier.padding(bottom = 8.dp))
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { prefs.edit().putString("whatsNewSeen", version).apply(); notes = null }) { Text("Got it", color = tint.accent) } },
        )
    } else if (askStar) {
        val repoUrl = "https://github.com/${AppUpdate.repo}"
        androidx.compose.ui.window.Dialog(onDismissRequest = { remindStarLater() }) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .widthIn(max = 320.dp)
                    .clip(RoundedCornerShape(24.dp))
                    .background(androidx.compose.ui.graphics.lerp(tint.bg, tint.text, 0.10f))
                    .padding(start = 24.dp, end = 24.dp, top = 24.dp, bottom = 16.dp),
            ) {
                Text("Please star us!", color = tint.text, fontSize = 22.sp, fontWeight = FontWeight.Medium)
                Text(
                    "If you like Moonlight, please take a minute of your time and leave us a star on GitHub! It helps us out a ton.\nThank you for your support!",
                    color = tint.muted,
                    fontSize = 15.sp,
                    lineHeight = 22.sp,
                    modifier = Modifier.padding(top = 16.dp, bottom = 20.dp),
                )
                Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.End) {
                    TextButton(onClick = {
                        finishStarPrompt()
                        try {
                            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(repoUrl)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        } catch (_: Exception) { /* no browser installed */ }
                    }) { Text("Star on GitHub", color = tint.accent, fontWeight = FontWeight.SemiBold) }
                    TextButton(onClick = { remindStarLater() }) {
                        Text("Remind me later", color = tint.accent, fontWeight = FontWeight.SemiBold)
                    }
                    TextButton(onClick = { finishStarPrompt() }) {
                        Text("No thanks", color = tint.accent, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }
    }
}

private sealed class Note {
    class Heading(val text: String) : Note()
    class Item(val text: String) : Note()
    class Para(val text: String) : Note()
}

private fun currentVersion(context: Context): String = try {
    context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "?"
} catch (_: Exception) { "?" }

private fun loadNotes(context: Context): List<Note>? = try {
    val out = ArrayList<Note>()
    context.assets.open("whats-new.txt").bufferedReader().useLines { lines ->
        for (raw in lines) {
            val line = raw.trim()
            if (line.isEmpty() || line.startsWith("//")) continue
            when {
                line.startsWith("#") -> out.add(Note.Heading(line.trimStart('#').trim()))
                line.startsWith("- ") || line.startsWith("• ") -> out.add(Note.Item(line.substring(2).trim()))
                else -> out.add(Note.Para(line))
            }
        }
    }
    out.ifEmpty { null }
} catch (_: Exception) { null }

/** **bold** and `code` in a line of the notes. */
private fun inline(text: String) = buildAnnotatedString {
    val re = Regex("\\*\\*([^*]+)\\*\\*|`([^`]+)`")
    var last = 0
    for (m in re.findAll(text)) {
        append(text.substring(last, m.range.first))
        if (m.groupValues[1].isNotEmpty()) withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(m.groupValues[1]) }
        else withStyle(SpanStyle(fontFamily = FontFamily.Monospace)) { append(m.groupValues[2]) }
        last = m.range.last + 1
    }
    append(text.substring(last))
}

/** The first screen: sign in with Google (the same sign-in as YouTube Music), or skip and use the app without the account. */
@Composable
private fun LoginGate(onSkip: () -> Unit) {
    val tint = LocalTint.current
    androidx.activity.compose.BackHandler { }
    Column(
        Modifier.fillMaxSize().background(tint.bg).pointerInput(Unit) { }.statusBarsPadding().navigationBarsPadding().padding(horizontal = 28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Spacer(Modifier.weight(1f))
        Text("Moonlight", color = tint.text, fontSize = 40.sp, fontWeight = FontWeight.Bold)
        Text("Your music, your sky.", color = tint.muted, fontSize = 16.sp, modifier = Modifier.padding(top = 8.dp, bottom = 12.dp))
        Spacer(Modifier.weight(1f))
        Text(
            "Sign in to get recommendations from YouTube Music, your liked songs and downloads that need an account.",
            color = tint.muted, fontSize = 14.sp, textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            modifier = Modifier.padding(bottom = 20.dp),
        )
        Box(
            Modifier.fillMaxWidth().height(52.dp).clip(RoundedCornerShape(26.dp)).background(tint.text)
                .clickable(role = androidx.compose.ui.semantics.Role.Button) { com.scell.moonlight.player.YtAccount.start() },
            contentAlignment = Alignment.Center,
        ) { Text("Continue with Google", color = tint.bg, fontSize = 16.sp, fontWeight = FontWeight.Bold) }
        Box(
            Modifier.padding(top = 12.dp, bottom = 40.dp).fillMaxWidth().height(52.dp).clip(RoundedCornerShape(26.dp))
                .border(1.dp, tint.muted, RoundedCornerShape(26.dp))
                .clickable(role = androidx.compose.ui.semantics.Role.Button, onClick = onSkip),
            contentAlignment = Alignment.Center,
        ) { Text("Skip for now", color = tint.text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold) }
    }
}
