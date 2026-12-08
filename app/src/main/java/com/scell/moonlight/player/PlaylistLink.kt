package com.scell.moonlight.player

import com.scell.moonlight.SongDownloader
import org.json.JSONObject

/**
 * A pasted YouTube playlist link: the playlist is read (titles and links only), then handed to the same import screen
 * as a .moonlight file, which skips the songs already on the phone and downloads the rest into a playlist.
 */
object PlaylistLink {
    private val pattern = Regex("https?://(?:www\\.|music\\.|m\\.)?youtube\\.com/playlist\\?[^\\s]*list=[\\w-]+", RegexOption.IGNORE_CASE)
    private val idPattern = Regex("(?:youtube\\.com/watch\\?[^#\\s]*\\bv=|youtu\\.be/|youtube\\.com/shorts/)([\\w-]{11})", RegexOption.IGNORE_CASE)
    private var jobId: String? = null

    /** The playlist link inside [text], or null. */
    fun find(text: String): String? = pattern.find(text)?.value

    /** Starts reading the playlist. False when the downloader is busy with another read. */
    fun start(context: android.content.Context, url: String): Boolean {
        val id = "plinfo_" + System.currentTimeMillis()
        jobId = id
        return SongDownloader.getInstance(context.applicationContext).fetchPlaylistInfo(id, url)
    }

    /** The downloader's answer ("jobId", {json}); called on the main thread. */
    fun onInfo(args: String) {
        val id = jobId ?: return
        if (!args.startsWith(JSONObject.quote(id))) return
        jobId = null
        try {
            val json = JSONObject(args.substringAfter(", "))
            if (json.has("error")) { DownloadWizard.showMessage(json.optString("error").ifEmpty { "Could not read the playlist." }); return }
            val links = json.optJSONArray("tracks")
            val titles = json.optJSONArray("titles")
            val artists = json.optJSONArray("artists")
            val items = ArrayList<MoonlightFile.Item>()
            if (links != null) for (i in 0 until links.length()) {
                val link = links.optString(i)
                items.add(MoonlightFile.Item(link, idPattern.find(link)?.groupValues?.get(1), titles?.optString(i).orEmpty(), artists?.optString(i).orEmpty()))
            }
            if (items.isEmpty()) { DownloadWizard.showMessage("That playlist has no songs."); return }
            MoonlightFile.pending = MoonlightFile.Parsed(json.optString("title").ifEmpty { "Playlist" }, "", items)
        } catch (e: Exception) {
            DownloadWizard.showMessage("Could not read the playlist.")
        }
    }
}
