package com.scell.moonlight

import java.io.InputStream
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * YouTube Music browse and search client.
 *
 * Implements:
 *   - [searchArtist]: queries YouTube Music for artists, returning name, ID and avatar.
 *   - [artistSections]: retrieves Songs, Albums, Singles and other sections for an artist.
 *   - [sectionTracks]: loads tracks within a section or playlist with title, artist, album,
 *     duration, videoId, coverUrl and continuation token for pagination.
 *
 * All JSON parsing lives entirely in this file. It contains zero Android imports,
 * allowing it to be compiled and verified directly on a plain JVM.
 */
object YtMusicBrowse {

    const val SEARCH_URL = "https://music.youtube.com/youtubei/v1/search?prettyPrint=false"
    const val BROWSE_URL = "https://music.youtube.com/youtubei/v1/browse?prettyPrint=false"
    private const val ARTISTS_PARAM = "EgWKAQIgAWoKEAMQBBAJEAoQBQ%3D%3D"
    private const val SONGS_PARAM = "EgWKAQIIAWoKEAMQBBAJEAoQBQ%3D%3D"

    data class Artist(
        val name: String,
        val id: String,
        val avatarUrl: String?
    )

    data class Section(
        val title: String,
        val id: String,
        val type: String = ""
    )

    data class Track(
        val title: String,
        val artist: String,
        val album: String?,
        val duration: String?,
        val videoId: String,
        val coverUrl: String?
    )

    data class TracksPage(
        val tracks: List<Track>,
        val continuation: String?
    )

    data class SearchResult(
        val artists: List<Artist> = emptyList(),
        val tracks: List<Track> = emptyList(),
        val didYouMean: String? = null
    )

    // =========================================================================
    // Network Operations
    // =========================================================================

    /** Searches for artists matching [query]. */
    fun searchArtist(query: String, auth: YtMusicAuth.Result.Success? = null): List<Artist> {
        val payload = """{"context":{"client":{"clientName":"WEB_REMIX","clientVersion":"1.20240101.01.00","hl":"en","gl":"US"}},"query":${jsonQuote(query)},"params":"$ARTISTS_PARAM"}"""
        val response = postJson(SEARCH_URL, payload, auth?.headers)
        return parseSearch(response)
    }

    /** Searches for songs matching [query]. */
    fun searchSongs(query: String, auth: YtMusicAuth.Result.Success? = null): List<Track> {
        val payload = """{"context":{"client":{"clientName":"WEB_REMIX","clientVersion":"1.20240101.01.00","hl":"en","gl":"US"}},"query":${jsonQuote(query)},"params":"$SONGS_PARAM"}"""
        val response = postJson(SEARCH_URL, payload, auth?.headers)
        return parseSearchSongs(response)
    }

    /** Unified search for both artists and songs matching [query], including spelling correction. */
    fun search(query: String, auth: YtMusicAuth.Result.Success? = null): SearchResult {
        val payload = """{"context":{"client":{"clientName":"WEB_REMIX","clientVersion":"1.20240101.01.00","hl":"en","gl":"US"}},"query":${jsonQuote(query)}}"""
        // The general search only highlights a few matches (often one artist), so the artists-only and songs-only
        // searches run alongside it and fill in the rest. If one of those two fails, the others still show.
        var artists = emptyList<Artist>()
        var songs = emptyList<Track>()
        val extra = listOf(
            Thread { artists = try { searchArtist(query, auth) } catch (_: Exception) { emptyList() } },
            Thread { songs = try { searchSongs(query, auth) } catch (_: Exception) { emptyList() } },
        )
        extra.forEach { it.start() }
        val general = parseGeneralSearch(postJson(SEARCH_URL, payload, auth?.headers))
        extra.forEach { it.join() }
        return mergeResults(general, artists, songs)
    }

    /** [general]'s matches first (it holds the top result), then everything else from the two filtered searches. */
    fun mergeResults(general: SearchResult, artists: List<Artist>, songs: List<Track>): SearchResult =
        general.copy(
            artists = (general.artists + artists).distinctBy { it.id },
            tracks = (general.tracks + songs).distinctBy { it.videoId },
        )

    /** Retrieves the sections (Songs, Albums, Singles, etc.) for [artistId]. */
    fun artistSections(artistId: String, auth: YtMusicAuth.Result.Success? = null): List<Section> {
        val payload = """{"context":{"client":{"clientName":"WEB_REMIX","clientVersion":"1.20240101.01.00","hl":"en","gl":"US"}},"browseId":${jsonQuote(artistId)}}"""
        val response = postJson(BROWSE_URL, payload, auth?.headers)
        return parseSections(response)
    }

    /** Loads tracks for a given section/playlist ID or continuation token. */
    fun sectionTracks(
        sectionId: String,
        continuation: String? = null,
        auth: YtMusicAuth.Result.Success? = null
    ): TracksPage {
        val url = if (continuation.isNullOrBlank()) {
            BROWSE_URL
        } else {
            "https://music.youtube.com/youtubei/v1/browse?continuation=${URLEncoder.encode(continuation, "UTF-8")}&prettyPrint=false"
        }

        val payload = if (continuation.isNullOrBlank()) {
            """{"context":{"client":{"clientName":"WEB_REMIX","clientVersion":"1.20240101.01.00","hl":"en","gl":"US"}},"browseId":${jsonQuote(sectionId)}}"""
        } else {
            """{"context":{"client":{"clientName":"WEB_REMIX","clientVersion":"1.20240101.01.00","hl":"en","gl":"US"}}}"""
        }

        val response = postJson(url, payload, auth?.headers)
        return if (continuation.isNullOrBlank()) {
            parseTracks(response)
        } else {
            parseContinuation(response)
        }
    }

    // =========================================================================
    // JSON Parsers
    // =========================================================================

    /** Parses the search endpoint JSON response into a list of [Artist]s. */
    fun parseSearch(json: String): List<Artist> {
        val root = JsonParser.parse(json) as? Map<*, *> ?: return emptyList()
        val artists = mutableListOf<Artist>()

        val tabs = root.obj("contents")
            ?.obj("tabbedSearchResultsRenderer")
            ?.list("tabs") ?: emptyList<Any?>()

        val contents = (tabs.firstOrNull() as? Map<*, *>)
            ?.obj("tabRenderer")
            ?.obj("content")
            ?.obj("sectionListRenderer")
            ?.list("contents") ?: emptyList<Any?>()

        for (c in contents) {
            val shelf = (c as? Map<*, *>)?.obj("musicShelfRenderer") ?: continue
            val items = shelf.list("contents")
            for (it in items) {
                val mrir = (it as? Map<*, *>)?.obj("musicResponsiveListItemRenderer") ?: continue
                val flexCols = mrir.list("flexColumns")
                val firstCol = (flexCols.firstOrNull() as? Map<*, *>)
                    ?.obj("musicResponsiveListItemFlexColumnRenderer")

                val title = firstCol?.obj("text")?.firstRunText().orEmpty()
                val browseId = mrir.obj("navigationEndpoint")
                    ?.obj("browseEndpoint")
                    ?.str("browseId")

                val thumbs = mrir.obj("thumbnail")
                    ?.obj("musicThumbnailRenderer")
                    ?.obj("thumbnail")
                    ?.list("thumbnails")

                val avatarUrl = (thumbs?.lastOrNull() as? Map<*, *>)?.str("url")

                if (browseId != null && title.isNotEmpty()) {
                    artists.add(Artist(name = title, id = browseId, avatarUrl = avatarUrl))
                }
            }
        }
        return artists
    }

    /** Parses song search results from a songs-filtered search response. */
    fun parseSearchSongs(json: String): List<Track> {
        val root = JsonParser.parse(json) as? Map<*, *> ?: return emptyList()
        val tracks = mutableListOf<Track>()

        val tabs = root.obj("contents")
            ?.obj("tabbedSearchResultsRenderer")
            ?.list("tabs") ?: emptyList<Any?>()

        val contents = (tabs.firstOrNull() as? Map<*, *>)
            ?.obj("tabRenderer")
            ?.obj("content")
            ?.obj("sectionListRenderer")
            ?.list("contents") ?: emptyList<Any?>()

        for (c in contents) {
            val shelf = (c as? Map<*, *>)?.obj("musicShelfRenderer") ?: continue
            val items = shelf.list("contents")
            for (it in items) {
                val track = parseTrackItem(it as? Map<*, *>) ?: continue
                tracks.add(track)
            }
        }
        return tracks
    }

    /** Parses general search response containing mixed shelves (artists, songs, top result, did-you-mean). */
    fun parseGeneralSearch(json: String): SearchResult {
        val root = JsonParser.parse(json) as? Map<*, *> ?: return SearchResult()
        val artists = mutableListOf<Artist>()
        val tracks = mutableListOf<Track>()
        var didYouMean: String? = null

        val tabs = root.obj("contents")
            ?.obj("tabbedSearchResultsRenderer")
            ?.list("tabs") ?: emptyList<Any?>()

        val contents = (tabs.firstOrNull() as? Map<*, *>)
            ?.obj("tabRenderer")
            ?.obj("content")
            ?.obj("sectionListRenderer")
            ?.list("contents") ?: emptyList<Any?>()

        for (c in contents) {
            val map = c as? Map<*, *> ?: continue

            // 1. Check for Did You Mean / Corrected query
            val isr = map.obj("itemSectionRenderer")
            if (isr != null) {
                val dym = isr.obj("didYouMeanRenderer")?.obj("correctedQuery")?.firstRunText()
                    ?: isr.obj("showingResultsForRenderer")?.obj("correctedQuery")?.firstRunText()
                if (dym != null && didYouMean == null) {
                    didYouMean = dym
                }
            }

            // 2. Check musicCardShelfRenderer (Top result)
            val card = map.obj("musicCardShelfRenderer")
            if (card != null) {
                val title = card.obj("title")?.firstRunText().orEmpty()
                val subtitleRuns = card.obj("subtitle")?.list("runs") ?: emptyList<Any?>()
                val subText = subtitleRuns.firstObj()?.str("text").orEmpty()
                val browseId = card.obj("title")?.list("runs")?.firstObj()
                    ?.obj("navigationEndpoint")?.obj("browseEndpoint")?.str("browseId")
                    ?: card.obj("onTap")?.obj("browseEndpoint")?.str("browseId")

                val thumbs = card.obj("thumbnail")?.obj("musicThumbnailRenderer")
                    ?.obj("thumbnail")?.list("thumbnails")
                val thumbUrl = (thumbs?.lastOrNull() as? Map<*, *>)?.str("url")

                if (subText.contains("artist", ignoreCase = true) && !browseId.isNullOrBlank() && title.isNotEmpty()) {
                    artists.add(Artist(name = title, id = browseId, avatarUrl = thumbUrl))
                } else {
                    val videoId = card.obj("onTap")?.obj("watchEndpoint")?.str("videoId")
                        ?: card.list("buttons").firstObj()?.obj("buttonRenderer")
                            ?.obj("navigationEndpoint")?.obj("watchEndpoint")?.str("videoId")
                    if (!videoId.isNullOrBlank() && title.isNotEmpty()) {
                        tracks.add(
                            Track(
                                title = title,
                                artist = subText,
                                album = null,
                                duration = null,
                                videoId = videoId,
                                coverUrl = thumbUrl
                            )
                        )
                    }
                }
            }

            // 3. Check musicShelfRenderer
            val shelf = map.obj("musicShelfRenderer")
            if (shelf != null) {
                val shelfTitle = shelf.obj("title")?.firstRunText().orEmpty().lowercase()
                val items = shelf.list("contents")

                for (it in items) {
                    val mrir = (it as? Map<*, *>)?.obj("musicResponsiveListItemRenderer") ?: continue

                    val isArtistShelf = shelfTitle.contains("artist")
                    val navPageType = mrir.obj("navigationEndpoint")
                        ?.obj("browseEndpoint")
                        ?.obj("browseEndpointContextSupportedConfigs")
                        ?.obj("browseEndpointContextMusicConfig")
                        ?.str("pageType")

                    if (isArtistShelf || navPageType == "MUSIC_PAGE_TYPE_ARTIST") {
                        val flexCols = mrir.list("flexColumns")
                        val firstCol = (flexCols.firstOrNull() as? Map<*, *>)
                            ?.obj("musicResponsiveListItemFlexColumnRenderer")
                        val title = firstCol?.obj("text")?.firstRunText().orEmpty()
                        val browseId = mrir.obj("navigationEndpoint")
                            ?.obj("browseEndpoint")
                            ?.str("browseId")
                        val thumbs = mrir.obj("thumbnail")
                            ?.obj("musicThumbnailRenderer")
                            ?.obj("thumbnail")
                            ?.list("thumbnails")
                        val avatarUrl = (thumbs?.lastOrNull() as? Map<*, *>)?.str("url")

                        if (!browseId.isNullOrBlank() && title.isNotEmpty() && artists.none { it.id == browseId }) {
                            artists.add(Artist(name = title, id = browseId, avatarUrl = avatarUrl))
                        }
                    } else {
                        val track = parseTrackItem(it as? Map<*, *>)
                        if (track != null && tracks.none { it.videoId == track.videoId }) {
                            tracks.add(track)
                        }
                    }
                }
            }
        }

        // If general search didn't populate artists but artist search works, parseSearch fallback
        if (artists.isEmpty() && tracks.isEmpty()) {
            val fallbackArtists = parseSearch(json)
            if (fallbackArtists.isNotEmpty()) {
                return SearchResult(artists = fallbackArtists, tracks = tracks, didYouMean = didYouMean)
            }
        }

        return SearchResult(artists = artists, tracks = tracks, didYouMean = didYouMean)
    }

    /** Parses the artist overview page JSON into a list of [Section]s. */
    fun parseSections(json: String): List<Section> {
        val root = JsonParser.parse(json) as? Map<*, *> ?: return emptyList()
        val sections = mutableListOf<Section>()

        val tabs = root.obj("contents")
            ?.obj("singleColumnBrowseResultsRenderer")
            ?.list("tabs") ?: emptyList<Any?>()

        val contents = (tabs.firstOrNull() as? Map<*, *>)
            ?.obj("tabRenderer")
            ?.obj("content")
            ?.obj("sectionListRenderer")
            ?.list("contents") ?: emptyList<Any?>()

        for (s in contents) {
            val map = s as? Map<*, *> ?: continue

            // 1. Top Songs shelf
            val shelf = map.obj("musicShelfRenderer")
            if (shelf != null) {
                val titleObj = shelf.obj("title")
                val title = titleObj?.firstRunText() ?: "Songs"
                var browseId = titleObj?.list("runs")
                    ?.firstObj()
                    ?.obj("navigationEndpoint")
                    ?.obj("browseEndpoint")
                    ?.str("browseId")

                if (browseId == null) {
                    browseId = shelf.obj("bottomEndpoint")
                        ?.obj("browseEndpoint")
                        ?.str("browseId")
                }

                if (browseId != null) {
                    sections.add(Section(title = title, id = browseId, type = "songs"))
                }
            }

            // 2. Carousel shelves (Albums, Singles & EPs, etc.)
            val carousel = map.obj("musicCarouselShelfRenderer")
            if (carousel != null) {
                val header = carousel.obj("header")?.obj("musicCarouselShelfBasicHeaderRenderer")
                val title = header?.obj("title")?.firstRunText() ?: "Unknown"

                val moreBtn = header?.obj("moreContentButton")?.obj("buttonRenderer")
                val browseId = moreBtn?.obj("navigationEndpoint")
                    ?.obj("browseEndpoint")
                    ?.str("browseId")

                if (browseId != null) {
                    val type = when {
                        title.contains("album", ignoreCase = true) -> "albums"
                        title.contains("single", ignoreCase = true) || title.contains("ep", ignoreCase = true) -> "singles"
                        else -> title.lowercase()
                    }
                    sections.add(Section(title = title, id = browseId, type = type))
                }
            }
        }
        return sections
    }

    /** Parses tracks from a full playlist/section browse response. */
    fun parseTracks(json: String): TracksPage {
        val root = JsonParser.parse(json) as? Map<*, *> ?: return TracksPage(emptyList(), null)

        // Structure A: twoColumnBrowseResultsRenderer (standard Songs playlist)
        val twoCol = root.obj("contents")?.obj("twoColumnBrowseResultsRenderer")
        val secondary = twoCol?.obj("secondaryContents")
            ?.obj("sectionListRenderer")
            ?.list("contents")

        var shelf: Map<*, *>? = secondary?.firstObj()?.obj("musicPlaylistShelfRenderer")

        // Structure B: singleColumnBrowseResultsRenderer fallback
        if (shelf == null) {
            val tabs = root.obj("contents")?.obj("singleColumnBrowseResultsRenderer")?.list("tabs")
            val contents = tabs?.firstObj()
                ?.obj("tabRenderer")
                ?.obj("content")
                ?.obj("sectionListRenderer")
                ?.list("contents")
            shelf = contents?.firstObj()?.obj("musicPlaylistShelfRenderer")
                ?: contents?.firstObj()?.obj("musicShelfRenderer")
        }

        if (shelf == null) {
            return TracksPage(emptyList(), null)
        }

        val items = shelf.list("contents")
        val tracks = mutableListOf<Track>()

        for (it in items) {
            val track = parseTrackItem(it as? Map<*, *>) ?: continue
            tracks.add(track)
        }

        val continuations = shelf.list("continuations")
        val ctoken = continuations.firstObj()
            ?.obj("nextContinuationData")
            ?.str("continuation")

        return TracksPage(tracks = tracks, continuation = ctoken)
    }

    /** Parses tracks from a continuation response. */
    fun parseContinuation(json: String): TracksPage {
        val root = JsonParser.parse(json) as? Map<*, *> ?: return TracksPage(emptyList(), null)
        val contContents = root.obj("continuationContents")

        val shelf = contContents?.obj("musicPlaylistShelfContinuation")
            ?: contContents?.obj("musicShelfContinuation")
            ?: return TracksPage(emptyList(), null)

        val items = shelf.list("contents")
        val tracks = mutableListOf<Track>()

        for (it in items) {
            val track = parseTrackItem(it as? Map<*, *>) ?: continue
            tracks.add(track)
        }

        val continuations = shelf.list("continuations")
        val ctoken = continuations.firstObj()
            ?.obj("nextContinuationData")
            ?.str("continuation")

        return TracksPage(tracks = tracks, continuation = ctoken)
    }

    private fun parseTrackItem(item: Map<*, *>?): Track? {
        val mrir = item?.obj("musicResponsiveListItemRenderer") ?: return null
        val flexCols = mrir.list("flexColumns")
        if (flexCols.isEmpty()) return null

        // Column 0: Title & WatchEndpoint videoId
        val col0 = flexCols.getOrNull(0) as? Map<*, *>
        val col0Runs = col0?.obj("musicResponsiveListItemFlexColumnRenderer")
            ?.obj("text")
            ?.list("runs")

        val title = col0Runs?.firstObj()?.str("text") ?: "Unknown"

        var videoId = mrir.obj("playlistItemData")?.str("videoId")
        if (videoId.isNullOrBlank()) {
            videoId = col0Runs?.firstObj()
                ?.obj("navigationEndpoint")
                ?.obj("watchEndpoint")
                ?.str("videoId")
        }

        if (videoId.isNullOrBlank()) return null

        // Column 1: Artist, Album, Duration
        var artist = "Unknown"
        var album: String? = null
        var duration: String? = null

        val col1 = flexCols.getOrNull(1) as? Map<*, *>
        val col1Runs = col1?.obj("musicResponsiveListItemFlexColumnRenderer")
            ?.obj("text")
            ?.list("runs") ?: emptyList<Any?>()

        for (r in col1Runs) {
            val runMap = r as? Map<*, *> ?: continue
            val text = runMap.str("text")?.trim().orEmpty()
            if (text == "•" || text.isEmpty()) continue

            val pageType = runMap.obj("navigationEndpoint")
                ?.obj("browseEndpoint")
                ?.obj("browseEndpointContextSupportedConfigs")
                ?.obj("browseEndpointContextMusicConfig")
                ?.str("pageType")

            when (pageType) {
                "MUSIC_PAGE_TYPE_ARTIST" -> if (artist == "Unknown") artist = text
                "MUSIC_PAGE_TYPE_ALBUM" -> if (album == null) album = text
                else -> {
                    // Check if duration format mm:ss or text
                    if (text.matches(Regex("^\\d+:\\d{2}(:\\d{2})?$"))) {
                        duration = text
                    } else if (artist == "Unknown") {
                        artist = text
                    }
                }
            }
        }

        // Check additional columns for duration or album if not found
        if (flexCols.size > 2) {
            for (i in 2 until flexCols.size) {
                val col = flexCols[i] as? Map<*, *> ?: continue
                val runs = col.obj("musicResponsiveListItemFlexColumnRenderer")
                    ?.obj("text")
                    ?.list("runs") ?: continue

                for (r in runs) {
                    val runMap = r as? Map<*, *> ?: continue
                    val text = runMap.str("text")?.trim().orEmpty()
                    if (text.matches(Regex("^\\d+:\\d{2}(:\\d{2})?$"))) {
                        duration = text
                    } else if (album == null && runMap.obj("navigationEndpoint")?.obj("browseEndpoint")?.str("browseId") != null) {
                        album = text
                    }
                }
            }
        }

        // Cover thumbnail
        val thumbs = mrir.obj("thumbnail")
            ?.obj("musicThumbnailRenderer")
            ?.obj("thumbnail")
            ?.list("thumbnails")

        val coverUrl = (thumbs?.lastOrNull() as? Map<*, *>)?.str("url")

        return Track(
            title = title,
            artist = artist,
            album = album,
            duration = duration,
            videoId = videoId,
            coverUrl = coverUrl
        )
    }

    // =========================================================================
    // JSON Serializers (for Android bridge & WebView callbacks)
    // =========================================================================

    fun artistToJson(a: Artist): String =
        """{"name":${jsonQuote(a.name)},"id":${jsonQuote(a.id)},"avatarUrl":${if (a.avatarUrl != null) jsonQuote(a.avatarUrl) else "null"}}"""

    fun trackToJson(t: Track): String =
        """{"title":${jsonQuote(t.title)},"artist":${jsonQuote(t.artist)},"album":${if (t.album != null) jsonQuote(t.album) else "null"},"duration":${if (t.duration != null) jsonQuote(t.duration) else "null"},"videoId":${jsonQuote(t.videoId)},"coverUrl":${if (t.coverUrl != null) jsonQuote(t.coverUrl) else "null"}}"""

    fun sectionToJson(s: Section): String =
        """{"title":${jsonQuote(s.title)},"id":${jsonQuote(s.id)},"type":${jsonQuote(s.type)}}"""

    fun sectionsToJson(sections: List<Section>): String =
        "[" + sections.joinToString(",") { sectionToJson(it) } + "]"

    fun tracksPageToJson(tp: TracksPage): String {
        val tracksList = tp.tracks.joinToString(",") { trackToJson(it) }
        val cont = if (tp.continuation != null) jsonQuote(tp.continuation) else "null"
        return """{"tracks":[$tracksList],"continuation":$cont}"""
    }

    fun searchResultToJson(sr: SearchResult): String {
        val artistsList = sr.artists.joinToString(",") { artistToJson(it) }
        val tracksList = sr.tracks.joinToString(",") { trackToJson(it) }
        val dym = if (sr.didYouMean != null) jsonQuote(sr.didYouMean) else "null"
        return """{"artists":[$artistsList],"tracks":[$tracksList],"didYouMean":$dym}"""
    }

    fun tracksToJson(tracks: List<Track>): String =
        "[" + tracks.joinToString(",") { trackToJson(it) } + "]"

    fun artistsToJson(artists: List<Artist>): String =
        "[" + artists.joinToString(",") { artistToJson(it) } + "]"

    // =========================================================================
    // HTTP Helpers
    // =========================================================================

    private fun postJson(urlStr: String, payload: String, headers: Map<String, String>?): String {
        val url = URL(urlStr)
        val conn = url.openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "POST"
            conn.connectTimeout = 15000
            conn.readTimeout = 15000
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json")
            conn.setRequestProperty("User-Agent", headers?.get("User-Agent") ?: YtMusicAuth.USER_AGENT)
            conn.setRequestProperty("Origin", headers?.get("Origin") ?: YtMusicAuth.DEFAULT_ORIGIN)
            conn.setRequestProperty("Referer", headers?.get("Referer") ?: "${YtMusicAuth.DEFAULT_ORIGIN}/")

            headers?.forEach { (k, v) -> conn.setRequestProperty(k, v) }

            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(payload) }

            val status = conn.responseCode
            val stream: InputStream = if (status in 200..299) conn.inputStream else conn.errorStream ?: conn.inputStream
            return stream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }

    private fun jsonQuote(s: String): String {
        val sb = StringBuilder("\"")
        for (c in s) {
            when (c) {
                '\\' -> sb.append("\\\\")
                '"' -> sb.append("\\\"")
                '\b' -> sb.append("\\b")
                '\u000C' -> sb.append("\\f")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> {
                    if (c.code in 0..0x1F) {
                        sb.append(String.format("\\u%04x", c.code))
                    } else {
                        sb.append(c)
                    }
                }
            }
        }
        sb.append('"')
        return sb.toString()
    }

    // Navigation extensions on generic JSON maps/lists
    private fun Map<*, *>?.obj(key: String): Map<*, *>? = this?.get(key) as? Map<*, *>
    private fun Map<*, *>?.list(key: String): List<*> = this?.get(key) as? List<*> ?: emptyList<Any?>()
    private fun Map<*, *>?.str(key: String): String? = this?.get(key) as? String
    private fun List<*>?.firstObj(): Map<*, *>? = this?.firstOrNull() as? Map<*, *>
    private fun Map<*, *>?.firstRunText(): String? =
        (this?.list("runs")?.firstOrNull() as? Map<*, *>)?.str("text")

    // =========================================================================
    // Lightweight Self-Contained JSON Parser (zero external dependencies)
    // =========================================================================
    object JsonParser {
        fun parse(json: String): Any? {
            val r = Reader(json)
            r.skipWhitespace()
            val result = r.parseValue()
            return result
        }

        private class Reader(private val src: String) {
            private var pos = 0

            fun skipWhitespace() {
                while (pos < src.length && src[pos].isWhitespace()) pos++
            }

            fun parseValue(): Any? {
                skipWhitespace()
                if (pos >= src.length) return null
                return when (src[pos]) {
                    '{' -> parseObject()
                    '[' -> parseArray()
                    '"' -> parseString()
                    't', 'f' -> parseBoolean()
                    'n' -> parseNull()
                    else -> parseNumber()
                }
            }

            private fun parseObject(): Map<String, Any?> {
                pos++ // skip '{'
                val map = LinkedHashMap<String, Any?>()
                skipWhitespace()
                if (pos < src.length && src[pos] == '}') {
                    pos++
                    return map
                }
                while (pos < src.length) {
                    skipWhitespace()
                    if (pos >= src.length || src[pos] != '"') break
                    val key = parseString()
                    skipWhitespace()
                    if (pos < src.length && src[pos] == ':') pos++
                    val value = parseValue()
                    map[key] = value
                    skipWhitespace()
                    if (pos < src.length && src[pos] == ',') {
                        pos++
                    } else if (pos < src.length && src[pos] == '}') {
                        pos++
                        break
                    }
                }
                return map
            }

            private fun parseArray(): List<Any?> {
                pos++ // skip '['
                val list = ArrayList<Any?>()
                skipWhitespace()
                if (pos < src.length && src[pos] == ']') {
                    pos++
                    return list
                }
                while (pos < src.length) {
                    val value = parseValue()
                    list.add(value)
                    skipWhitespace()
                    if (pos < src.length && src[pos] == ',') {
                        pos++
                    } else if (pos < src.length && src[pos] == ']') {
                        pos++
                        break
                    }
                }
                return list
            }

            private fun parseString(): String {
                pos++ // skip '"'
                val sb = StringBuilder()
                while (pos < src.length) {
                    val c = src[pos++]
                    if (c == '"') return sb.toString()
                    if (c == '\\' && pos < src.length) {
                        when (val esc = src[pos++]) {
                            '"' -> sb.append('"')
                            '\\' -> sb.append('\\')
                            '/' -> sb.append('/')
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> {
                                if (pos + 4 <= src.length) {
                                    val hex = src.substring(pos, pos + 4)
                                    sb.append(hex.toInt(16).toChar())
                                    pos += 4
                                }
                            }
                            else -> sb.append(esc)
                        }
                    } else {
                        sb.append(c)
                    }
                }
                return sb.toString()
            }

            private fun parseBoolean(): Boolean {
                if (src.startsWith("true", pos)) {
                    pos += 4
                    return true
                }
                if (src.startsWith("false", pos)) {
                    pos += 5
                    return false
                }
                return false
            }

            private fun parseNull(): Any? {
                if (src.startsWith("null", pos)) pos += 4
                return null
            }

            private fun parseNumber(): Number {
                val start = pos
                if (pos < src.length && (src[pos] == '-' || src[pos] == '+')) pos++
                var hasDot = false
                while (pos < src.length && (src[pos].isDigit() || src[pos] == '.' || src[pos] == 'e' || src[pos] == 'E' || src[pos] == '+' || src[pos] == '-')) {
                    if (src[pos] == '.') hasDot = true
                    pos++
                }
                val numStr = src.substring(start, pos)
                return if (hasDot) numStr.toDoubleOrNull() ?: 0.0 else numStr.toLongOrNull() ?: 0L
            }
        }
    }
}
