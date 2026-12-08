package com.scell.moonlight.player

import android.content.Context
import com.scell.moonlight.SongDownloader
import com.scell.moonlight.YtMusicAuth
import com.scell.moonlight.YtMusicBrowse
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * YouTube Music search and downloads for the native UI. A thin layer over the classic app's own engine
 * (YtMusicBrowse for the lookups, SongDownloader for the files), the same calls the WebView page made through its bridge.
 */
object Ytm {

    /** No usable YouTube sign-in. Search works without one when no cookies exist at all; only a broken session ends here. */
    class Expired(message: String) : Exception(message)

    private fun auth(context: Context): YtMusicAuth.Result.Success? {
        val result = YtMusicAuth.buildHeaders(context.filesDir)
        if (result is YtMusicAuth.Result.Failure.SessionExpired) throw Expired(result.message)
        return result as? YtMusicAuth.Result.Success
    }

    private suspend fun <T> io(block: () -> T): T = withContext(Dispatchers.IO) {
        try {
            block()
        } catch (e: YtMusicBrowse.SessionExpiredException) {
            throw Expired(e.message ?: "YouTube sign-in required")
        }
    }

    suspend fun search(context: Context, query: String): YtMusicBrowse.SearchResult =
        io { YtMusicBrowse.search(query, auth(context)) }

    suspend fun artistSections(context: Context, artistId: String): List<YtMusicBrowse.Section> =
        io { YtMusicBrowse.artistSections(artistId, auth(context)) }

    suspend fun sectionTracks(context: Context, id: String, continuation: String?, params: String?): YtMusicBrowse.TracksPage =
        io { YtMusicBrowse.sectionTracks(id, continuation, auth(context), params) }

    suspend fun radio(context: Context, videoId: String): List<YtMusicBrowse.Track> =
        io { YtMusicBrowse.radio(videoId, auth(context)) }

    suspend fun findSong(context: Context, title: String, artist: String): YtMusicBrowse.Track? =
        io { YtMusicBrowse.searchSongs("$title $artist".trim(), auth(context)).firstOrNull() }

    suspend fun homeShelves(context: Context): List<YtMusicBrowse.Shelf> =
        io { YtMusicBrowse.homeShelves(auth(context)) }

    /** Starts a download batch (progress notification and the Download tab). [folder] is only the batch's title. */
    fun download(context: Context, tracks: List<YtMusicBrowse.Track>, folder: String): Boolean {
        val array = JSONArray()
        for (t in tracks) array.put(JSONObject(YtMusicBrowse.trackToJson(t)))
        return SongDownloader.getInstance(context.applicationContext)
            .startBulkDownload(array.toString(), folder, "bulk_" + System.currentTimeMillis())
    }
}
