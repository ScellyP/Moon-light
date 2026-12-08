package com.scell.moonlight.player

import android.content.Intent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * Text shared into Moonlight from another app (the Share sheet of YouTube, a browser, WhatsApp...): a song or
 * playlist link goes to the downloader, a pasted playlist file text goes to the import screen.
 */
object ShareIntake {
    /** A link waiting to be handed to the downloader. */
    var link by mutableStateOf<String?>(null)

    fun handle(intent: Intent?) {
        if (intent == null || intent.action != Intent.ACTION_SEND) return
        val type = intent.type ?: return
        if (!type.startsWith("text/")) return
        intent.action = null              // handled once: a recreated activity must not do it again
        val text = intent.getStringExtra(Intent.EXTRA_TEXT) ?: intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString() ?: return
        if (text.contains("# Moonlight playlist links") || text.contains("# name:")) {
            MoonlightFile.parse(text, "Shared Playlist")?.let { MoonlightFile.pending = it }
            return
        }
        val url = Regex("""https?://\S+""").find(text)?.value?.trim()?.trimEnd(')', ']', '>', '.', ',') ?: return
        if (url.contains("open.spotify.com", ignoreCase = true)) return        // handled by the Spotify import
        link = url
    }
}
