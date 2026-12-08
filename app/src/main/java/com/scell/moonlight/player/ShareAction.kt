package com.scell.moonlight.player

import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.widget.Toast

/** The share button of Now playing: what it sends is chosen in Settings > Playback ([AppSettings.shareMode]). */
object ShareAction {
    fun share(context: Context, track: Track) {
        val app = context.applicationContext
        fun say(text: String) = Toast.makeText(app, text, Toast.LENGTH_SHORT).show()
        val mode = if (AppSettings.shareMode == "file" && YtStream.isOnline(track.id)) "link" else AppSettings.shareMode
        when (mode) {
            "link" -> Thread {
                val id = PodcastHub.videoIdOf(track.id) ?: (if (YtStream.isOnline(track.id)) YtStream.videoIdOf(track.id) else null) ?: try { YtSync.videoIdFor(track) } catch (e: Exception) { null }
                Handler(Looper.getMainLooper()).post {
                    if (id == null) say("This song has no YouTube link") else sendText(context, "https://youtu.be/$id")
                }
            }.start()
            "name" -> sendText(context, listOf(track.title, track.artist).filter { it.isNotBlank() }.joinToString(" - "))
            else -> if (!SongOps.share(context, track)) say(if (YtStream.isOnline(track.id)) "A streamed song has no file to share. Choose the link in Settings." else "Could not share this song")
        }
    }

    private fun sendText(context: Context, text: String) {
        val send = Intent(Intent.ACTION_SEND).apply { type = "text/plain"; putExtra(Intent.EXTRA_TEXT, text) }
        context.startActivity(Intent.createChooser(send, "Share song").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}
