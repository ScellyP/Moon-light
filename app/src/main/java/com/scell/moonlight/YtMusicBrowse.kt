package com.scell.moonlight

import java.io.IOException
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

    /** YouTube Music's web client version is a date; very old ones get refused one day, so use yesterday's. */
    val remixVersion: String
        get() = "1." + java.text.SimpleDateFormat("yyyyMMdd", java.util.Locale.US).format(java.util.Date(System.currentTimeMillis() - 86_400_000L)) + ".01.00"

    const val SEARCH_URL = "https://music.youtube.com/youtubei/v1/search?prettyPrint=false"
    const val BROWSE_URL = "https://music.youtube.com/youtubei/v1/browse?prettyPrint=false"
    private const val ARTISTS_PARAM = "EgWKAQIgAWoKEAMQBBAJEAoQBQ%3D%3D"
    private const val SONGS_PARAM = "EgWKAQIIAWoKEAMQBBAJEAoQBQ%3D%3D"

    class SessionExpiredException(message: String) : Exception(message)

    data class Artist(
        val name: String,
        val id: String,
        val avatarUrl: String?
    )

    data class Section(
        val title: String,
        val id: String,
        val type: String = "",
        val params: String? = null
    )

    data class Track(
        val title: String,
        val artist: String,
        val album: String?,
        val duration: String?,
        val videoId: String,
        val coverUrl: String?
    )

    data class AlbumItem(
        val title: String,
        val subtitle: String?,
        val id: String,
        val params: String? = null,
        val coverUrl: String?
    )

    data class TracksPage(
        val tracks: List<Track>,
        val continuation: String?,
        val albums: List<AlbumItem> = emptyList()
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
        val payload = """{"context":{"client":{"clientName":"WEB_REMIX","clientVersion":"${remixVersion}","hl":"en","gl":"US"}},"query":${jsonQuote(query)},"params":"$ARTISTS_PARAM"}"""
        val response = postJson(SEARCH_URL, payload, auth?.headers)
        return parseSearch(response)
    }

    /** Searches for songs matching [query]. */
    fun searchSongs(query: String, auth: YtMusicAuth.Result.Success? = null): List<Track> {
        val payload = """{"context":{"client":{"clientName":"WEB_REMIX","clientVersion":"${remixVersion}","hl":"en","gl":"US"}},"query":${jsonQuote(query)},"params":"$SONGS_PARAM"}"""
        val response = postJson(SEARCH_URL, payload, auth?.headers)
        return parseSearchSongs(response)
    }

    /** Unified search for both artists and songs matching [query], including spelling correction. */
    fun search(query: String, auth: YtMusicAuth.Result.Success? = null): SearchResult {
        val payload = """{"context":{"client":{"clientName":"WEB_REMIX","clientVersion":"${remixVersion}","hl":"en","gl":"US"}},"query":${jsonQuote(query)}}"""
        // The general search only highlights a few matches (often one artist), so the artists-only and songs-only
        // searches run alongside it and fill in the rest. If one of those two fails, the others still show.
        var artists = emptyList<Artist>()
        var songs = emptyList<Track>()
        val extra = listOf(
            Thread { artists = try { searchArtist(query, auth) } catch (_: Exception) { emptyList() } },
            Thread { songs = try { searchSongs(query, auth) } catch (_: Exception) { emptyList() } },
        )
        extra.forEach { it.start() }
        val general = try {
            parseGeneralSearch(postJson(SEARCH_URL, payload, auth?.headers))
        } finally {
            extra.forEach { try { it.join() } catch (_: InterruptedException) {} }
        }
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
        val payload = """{"context":{"client":{"clientName":"WEB_REMIX","clientVersion":"${remixVersion}","hl":"en","gl":"US"}},"browseId":${jsonQuote(artistId)}}"""
        val response = postJson(BROWSE_URL, payload, auth?.headers)
        return parseSections(response)
    }

    /** The songs YouTube Music's radio plays after [videoId] (the song itself comes first). Empty when there are none. */
    fun radio(videoId: String, auth: YtMusicAuth.Result.Success? = null): List<Track> {
        val payload = """{"context":{"client":{"clientName":"WEB_REMIX","clientVersion":"${remixVersion}","hl":"en","gl":"US"}},"videoId":${jsonQuote(videoId)},"playlistId":${jsonQuote("RDAMVM$videoId")},"watchEndpointMusicSupportedConfigs":{"watchEndpointMusicConfig":{"hasPersistentPlaylistPanel":true,"musicVideoType":"MUSIC_VIDEO_TYPE_ATV"}}}"""
        val root = JsonParser.parse(postJson("https://music.youtube.com/youtubei/v1/next?prettyPrint=false", payload, auth?.headers)) as? Map<*, *> ?: return emptyList()
        val tab = root.obj("contents")?.obj("singleColumnMusicWatchNextResultsRenderer")?.obj("tabbedRenderer")
            ?.obj("watchNextTabbedResultsRenderer")?.list("tabs")?.firstObj()
        val items = tab?.obj("tabRenderer")?.obj("content")?.obj("musicQueueRenderer")?.obj("content")
            ?.obj("playlistPanelRenderer")?.list("contents") ?: return emptyList()
        return items.mapNotNull { entry ->
            val m = entry as? Map<*, *> ?: return@mapNotNull null
            val r = m.obj("playlistPanelVideoRenderer") ?: m.obj("playlistPanelVideoWrapperRenderer")?.obj("primaryRenderer")?.obj("playlistPanelVideoRenderer")
                ?: return@mapNotNull null
            val id = r.str("videoId")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val title = r.obj("title")?.allRunsText() ?: return@mapNotNull null
            val by = r.obj("longBylineText")?.list("runs")?.mapNotNull { (it as? Map<*, *>)?.str("text")?.trim() }
                ?.filter { it.isNotEmpty() && it != "•" } ?: emptyList()
            val cover = (r.obj("thumbnail")?.list("thumbnails")?.lastOrNull() as? Map<*, *>)?.str("url")
            Track(title, by.firstOrNull() ?: "Unknown", by.getOrNull(1), r.obj("lengthText").firstRunText(), id, cover)
        }.distinctBy { it.videoId }
    }

    /** One row of recommendations on YouTube Music's home page ("Quick picks", "Listen again", ...). */
    data class Shelf(val title: String, val tracks: List<Track>)

    /**
     * YouTube Music's home page: the shelves that hold playable songs. Personalised when [auth] is a signed-in session,
     * otherwise the general picks. Albums, playlists and artists in the shelves are left out.
     */
    fun homeShelves(auth: YtMusicAuth.Result.Success? = null): List<Shelf> {
        val payload = """{"context":{"client":{"clientName":"WEB_REMIX","clientVersion":"${remixVersion}","hl":"en","gl":"US"}},"browseId":"FEmusic_home"}"""
        val root = JsonParser.parse(postJson(BROWSE_URL, payload, auth?.headers)) as? Map<*, *> ?: return emptyList()
        val contents = root.obj("contents")?.obj("singleColumnBrowseResultsRenderer")?.list("tabs")
            .let { (it?.firstOrNull() as? Map<*, *>) }
            ?.obj("tabRenderer")?.obj("content")?.obj("sectionListRenderer")?.list("contents") ?: return emptyList()
        val shelves = mutableListOf<Shelf>()
        for (c in contents) {
            val carousel = (c as? Map<*, *>)?.obj("musicCarouselShelfRenderer") ?: continue
            val title = carousel.obj("header")?.obj("musicCarouselShelfBasicHeaderRenderer")?.obj("title")?.allRunsText() ?: continue
            val tracks = carousel.list("contents").mapNotNull { item ->
                val m = item as? Map<*, *>
                parseTrackItem(m) ?: parseTwoRowSong(m?.obj("musicTwoRowItemRenderer"))
            }.distinctBy { it.videoId }
            if (tracks.isNotEmpty()) shelves.add(Shelf(title, tracks))
        }
        return shelves
    }

    /** The square cards of the home page: only the ones that open a song or video (a watch endpoint). */
    private fun parseTwoRowSong(item: Map<*, *>?): Track? {
        item ?: return null
        val videoId = item.obj("navigationEndpoint")?.obj("watchEndpoint")?.str("videoId")?.takeIf { it.isNotBlank() } ?: return null
        val title = item.obj("title")?.allRunsText() ?: return null
        val parts = item.obj("subtitle")?.list("runs")?.mapNotNull { (it as? Map<*, *>)?.str("text") }
            ?.map { it.trim() }?.filter { it.isNotEmpty() && it != "•" && it != "Song" && it != "Video" } ?: emptyList()
        val cover = (item.obj("thumbnailRenderer")?.obj("musicThumbnailRenderer")?.obj("thumbnail")?.list("thumbnails")?.lastOrNull() as? Map<*, *>)?.str("url")
        return Track(title = title, artist = parts.firstOrNull() ?: "Unknown", album = null, duration = null, videoId = videoId, coverUrl = cover)
    }

    /** Loads tracks (or albums/singles) for a given section/playlist/album ID or continuation token. */
    fun sectionTracks(
        sectionId: String,
        continuation: String? = null,
        auth: YtMusicAuth.Result.Success? = null,
        params: String? = null
    ): TracksPage {
        val url = if (continuation.isNullOrBlank()) {
            BROWSE_URL
        } else {
            "https://music.youtube.com/youtubei/v1/browse?continuation=${URLEncoder.encode(continuation, "UTF-8")}&prettyPrint=false"
        }

        val payload = if (continuation.isNullOrBlank()) {
            val paramsField = if (!params.isNullOrBlank()) ""","params":${jsonQuote(params)}""" else ""
            """{"context":{"client":{"clientName":"WEB_REMIX","clientVersion":"${remixVersion}","hl":"en","gl":"US"}},"browseId":${jsonQuote(sectionId)}$paramsField}"""
        } else {
            """{"context":{"client":{"clientName":"WEB_REMIX","clientVersion":"${remixVersion}","hl":"en","gl":"US"}}}"""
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

            // 1. Check for Did You Mean / Corrected query (direct or inside contents[])
            val isr = map.obj("itemSectionRenderer")
            if (isr != null && didYouMean == null) {
                didYouMean = extractDidYouMean(isr)
                    ?: isr.list("contents").firstNotNullOfOrNull { extractDidYouMean(it as? Map<*, *>) }
            }

            // 2. Check musicCardShelfRenderer (Top result)
            val card = map.obj("musicCardShelfRenderer")
            if (card != null) {
                val title = card.obj("title")?.allRunsText().orEmpty()
                val subtitleRuns = card.obj("subtitle")?.list("runs") ?: emptyList<Any?>()
                val subText = subtitleRuns.firstObj()?.str("text").orEmpty()
                val titleBrowse = card.obj("title")?.list("runs")?.firstObj()
                    ?.obj("navigationEndpoint")?.obj("browseEndpoint")
                val tapBrowse = card.obj("onTap")?.obj("browseEndpoint")
                val browseEndpoint = titleBrowse ?: tapBrowse
                val browseId = browseEndpoint?.str("browseId")
                val cardPageType = browseEndpoint
                    ?.obj("browseEndpointContextSupportedConfigs")
                    ?.obj("browseEndpointContextMusicConfig")
                    ?.str("pageType")

                val thumbs = card.obj("thumbnail")?.obj("musicThumbnailRenderer")
                    ?.obj("thumbnail")?.list("thumbnails")
                val thumbUrl = (thumbs?.lastOrNull() as? Map<*, *>)?.str("url")

                val isArtistCard = cardPageType == "MUSIC_PAGE_TYPE_ARTIST" ||
                    subText.contains("artist", ignoreCase = true)
                if (isArtistCard && !browseId.isNullOrBlank() && title.isNotEmpty()) {
                    if (artists.none { it.id == browseId }) {
                        artists.add(Artist(name = title, id = browseId, avatarUrl = thumbUrl))
                    }
                } else {
                    val videoId = card.obj("onTap")?.obj("watchEndpoint")?.str("videoId")
                        ?: card.obj("title")?.list("runs")?.firstObj()
                            ?.obj("navigationEndpoint")?.obj("watchEndpoint")?.str("videoId")
                        ?: card.list("buttons").firstObj()?.obj("buttonRenderer")
                            ?.obj("navigationEndpoint")?.obj("watchEndpoint")?.str("videoId")
                    if (!videoId.isNullOrBlank() && title.isNotEmpty() && tracks.none { it.videoId == videoId }) {
                        val meta = parseRunsMeta(subtitleRuns)
                        tracks.add(
                            Track(
                                title = title,
                                artist = meta.artist ?: "Unknown",
                                album = meta.album,
                                duration = meta.duration,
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

        val firstTab = tabs.firstOrNull() as? Map<*, *>
        val fallbackArtistId = firstTab?.obj("tabRenderer")?.obj("endpoint")?.obj("browseEndpoint")?.str("browseId")
        val contents = firstTab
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
                val title = titleObj?.allRunsText() ?: "Songs"
                val titleEp = titleObj?.list("runs")
                    ?.firstObj()
                    ?.obj("navigationEndpoint")
                    ?.obj("browseEndpoint")
                val bottomEp = shelf.obj("bottomEndpoint")?.obj("browseEndpoint")
                val ep = titleEp ?: bottomEp
                val browseId = ep?.str("browseId") ?: if (shelf.list("contents").isNotEmpty()) fallbackArtistId else null
                val params = ep?.str("params")

                if (!browseId.isNullOrBlank()) {
                    sections.add(Section(title = title, id = browseId, type = "songs", params = params))
                }
            }

            // 2. Carousel shelves (Albums, Singles & EPs, Videos)
            val carousel = map.obj("musicCarouselShelfRenderer")
            if (carousel != null) {
                val header = carousel.obj("header")?.obj("musicCarouselShelfBasicHeaderRenderer")
                val title = header?.obj("title")?.allRunsText() ?: "Unknown"

                val moreBtn = header?.obj("moreContentButton")?.obj("buttonRenderer")
                val ep = moreBtn?.obj("navigationEndpoint")?.obj("browseEndpoint")
                val browseId = ep?.str("browseId")
                val params = ep?.str("params")
                val pageType = ep?.obj("browseEndpointContextSupportedConfigs")
                    ?.obj("browseEndpointContextMusicConfig")
                    ?.str("pageType")

                if (!browseId.isNullOrBlank()) {
                    val isDiscog = pageType == "MUSIC_PAGE_TYPE_ARTIST_DISCOGRAPHY" || browseId.startsWith("MPAD")
                    val isPlaylist = pageType == "MUSIC_PAGE_TYPE_PLAYLIST" || browseId.startsWith("VL")
                    if (isDiscog || isPlaylist) {
                        val type = when {
                            title.contains("album", ignoreCase = true) -> "albums"
                            title.contains("single", ignoreCase = true) || title.contains("ep", ignoreCase = true) -> "singles"
                            title.contains("video", ignoreCase = true) -> "videos"
                            else -> title.lowercase()
                        }
                        sections.add(Section(title = title, id = browseId, type = type, params = params))
                    }
                }
            }
        }
        return sections
    }

    /** Parses tracks (or albums/singles grid) from a full playlist/album/section browse response. */
    fun parseTracks(json: String): TracksPage {
        val root = JsonParser.parse(json) as? Map<*, *> ?: return TracksPage(emptyList(), null)

        // Structure A: twoColumnBrowseResultsRenderer (playlists & albums)
        val twoCol = root.obj("contents")?.obj("twoColumnBrowseResultsRenderer")
        val secondary = twoCol?.obj("secondaryContents")
            ?.obj("sectionListRenderer")
            ?.list("contents")

        var shelf: Map<*, *>? = secondary?.firstObj()?.obj("musicPlaylistShelfRenderer")
            ?: secondary?.firstObj()?.obj("musicShelfRenderer")

        // Album header fallback metadata (tracks on an album page often omit artist/album/cover)
        var headerAlbum: String? = null
        var headerArtist: String? = null
        var headerCover: String? = null
        val primaryFirst = twoCol?.list("tabs")?.firstObj()
            ?.obj("tabRenderer")?.obj("content")
            ?.obj("sectionListRenderer")?.list("contents")?.firstObj()
        val respHeader = primaryFirst?.obj("musicResponsiveHeaderRenderer")
            ?: root.obj("header")?.obj("musicDetailHeaderRenderer")
        if (respHeader != null) {
            headerAlbum = respHeader.obj("title")?.allRunsText()?.takeIf { it.isNotBlank() }
            headerArtist = parseRunsMeta(respHeader.obj("straplineTextOne")?.list("runs")
                ?: respHeader.obj("subtitle")?.list("runs") ?: emptyList<Any?>()).artist
            val hThumbs = respHeader.obj("thumbnail")?.obj("musicThumbnailRenderer")
                ?.obj("thumbnail")?.list("thumbnails")
            headerCover = (hThumbs?.lastOrNull() as? Map<*, *>)?.str("url")
        }

        // Structure B: singleColumnBrowseResultsRenderer fallback (discography grids, inline shelves)
        if (shelf == null) {
            val tabs = root.obj("contents")?.obj("singleColumnBrowseResultsRenderer")?.list("tabs")
            val contents = tabs?.firstObj()
                ?.obj("tabRenderer")
                ?.obj("content")
                ?.obj("sectionListRenderer")
                ?.list("contents")
            val firstContent = contents?.firstObj()
            shelf = firstContent?.obj("musicPlaylistShelfRenderer")
                ?: firstContent?.obj("musicShelfRenderer")
                ?: firstContent?.obj("gridRenderer")
                ?: firstContent?.obj("musicGridRenderer")
                ?: firstContent?.obj("itemSectionRenderer")?.list("contents")?.firstObj()?.let {
                    it.obj("gridRenderer") ?: it.obj("musicGridRenderer") ?: it.obj("musicShelfRenderer")
                }
        }

        if (shelf == null) {
            return TracksPage(emptyList(), null)
        }

        val items = shelf.list("contents").ifEmpty { shelf.list("items") }
        return parseItemsList(items, shelf.list("continuations"), headerArtist, headerAlbum, headerCover)
    }

    /** Parses tracks (or albums) from a continuation response. */
    fun parseContinuation(json: String): TracksPage {
        val root = JsonParser.parse(json) as? Map<*, *> ?: return TracksPage(emptyList(), null)
        val contContents = root.obj("continuationContents")

        val shelf = contContents?.obj("musicPlaylistShelfContinuation")
            ?: contContents?.obj("musicShelfContinuation")
            ?: contContents?.obj("gridContinuation")
            ?: contContents?.obj("musicGridContinuation")

        if (shelf != null) {
            val items = shelf.list("contents").ifEmpty { shelf.list("items") }
            return parseItemsList(items, shelf.list("continuations"))
        }

        // Modern YTM browse continuations return onResponseReceivedActions[0].appendContinuationItemsAction.continuationItems
        val actions = root.list("onResponseReceivedActions")
        for (a in actions) {
            val contItems = (a as? Map<*, *>)?.obj("appendContinuationItemsAction")?.list("continuationItems")
            if (!contItems.isNullOrEmpty()) {
                return parseItemsList(contItems, emptyList<Any?>())
            }
        }

        return TracksPage(emptyList(), null)
    }

    private fun parseItemsList(
        items: List<*>,
        continuations: List<*>,
        fallbackArtist: String? = null,
        fallbackAlbum: String? = null,
        fallbackCover: String? = null
    ): TracksPage {
        val tracks = mutableListOf<Track>()
        val albums = mutableListOf<AlbumItem>()
        var ctoken = continuations.firstObj()
            ?.obj("nextContinuationData")
            ?.str("continuation")

        for (it in items) {
            val map = it as? Map<*, *> ?: continue
            val track = parseTrackItem(map, fallbackArtist, fallbackAlbum, fallbackCover)
            if (track != null) {
                tracks.add(track)
                continue
            }
            val album = parseAlbumItem(map)
            if (album != null) {
                albums.add(album)
                continue
            }
            if (ctoken == null) {
                ctoken = map.obj("continuationItemRenderer")
                    ?.obj("continuationEndpoint")
                    ?.obj("continuationCommand")
                    ?.str("token")
            }
        }

        return TracksPage(tracks = tracks, continuation = ctoken, albums = albums)
    }

    private fun parseAlbumItem(item: Map<*, *>): AlbumItem? {
        val twoRow = item.obj("musicTwoRowItemRenderer") ?: return null
        val title = twoRow.obj("title")?.allRunsText()?.trim().orEmpty()
        if (title.isEmpty()) return null
        val ep = twoRow.obj("navigationEndpoint")?.obj("browseEndpoint") ?: return null
        val browseId = ep.str("browseId") ?: return null
        val params = ep.str("params")
        val sub = twoRow.obj("subtitle")?.allRunsText()?.trim()?.takeIf { it.isNotEmpty() }
        val thumbs = twoRow.obj("thumbnailRenderer")
            ?.obj("musicThumbnailRenderer")
            ?.obj("thumbnail")
            ?.list("thumbnails")
        val coverUrl = (thumbs?.lastOrNull() as? Map<*, *>)?.str("url")
        return AlbumItem(title = title, subtitle = sub, id = browseId, params = params, coverUrl = coverUrl)
    }

    private fun parseTrackItem(
        item: Map<*, *>?,
        fallbackArtist: String? = null,
        fallbackAlbum: String? = null,
        fallbackCover: String? = null
    ): Track? {
        val mrir = item?.obj("musicResponsiveListItemRenderer") ?: return null
        val flexCols = mrir.list("flexColumns")
        if (flexCols.isEmpty()) return null

        // Column 0: Title & WatchEndpoint videoId
        val col0 = flexCols.getOrNull(0) as? Map<*, *>
        val col0Runs = col0?.obj("musicResponsiveListItemFlexColumnRenderer")
            ?.obj("text")
            ?.list("runs")

        val title = col0?.obj("musicResponsiveListItemFlexColumnRenderer")
            ?.obj("text")?.allRunsText()?.takeIf { it.isNotBlank() } ?: "Unknown"

        var videoId = mrir.obj("playlistItemData")?.str("videoId")
        if (videoId.isNullOrBlank()) {
            videoId = col0Runs?.firstObj()
                ?.obj("navigationEndpoint")
                ?.obj("watchEndpoint")
                ?.str("videoId")
        }

        if (videoId.isNullOrBlank()) return null

        // Column 1: Artist, Album, Duration
        val col1 = flexCols.getOrNull(1) as? Map<*, *>
        val col1Runs = col1?.obj("musicResponsiveListItemFlexColumnRenderer")
            ?.obj("text")
            ?.list("runs") ?: emptyList<Any?>()

        val meta1 = parseRunsMeta(col1Runs)
        var artist = meta1.artist
        var album = meta1.album
        var duration = meta1.duration

        // Check additional flex columns (plays, album, duration)
        if (flexCols.size > 2) {
            for (i in 2 until flexCols.size) {
                val col = flexCols[i] as? Map<*, *> ?: continue
                val runs = col.obj("musicResponsiveListItemFlexColumnRenderer")
                    ?.obj("text")
                    ?.list("runs") ?: continue
                val extra = parseRunsMeta(runs)
                if (artist == null && extra.artist != null) artist = extra.artist
                if (album == null && extra.album != null) album = extra.album
                if (duration == null && extra.duration != null) duration = extra.duration
            }
        }

        // Check fixedColumns (album pages put track duration here)
        if (duration == null) {
            val fixedCols = mrir.list("fixedColumns")
            for (fc in fixedCols) {
                val runs = (fc as? Map<*, *>)?.obj("musicResponsiveListItemFixedColumnRenderer")
                    ?.obj("text")?.list("runs") ?: continue
                val d = parseRunsMeta(runs).duration
                if (d != null) { duration = d; break }
            }
        }

        // Cover thumbnail
        val thumbs = mrir.obj("thumbnail")
            ?.obj("musicThumbnailRenderer")
            ?.obj("thumbnail")
            ?.list("thumbnails")

        val coverUrl = (thumbs?.lastOrNull() as? Map<*, *>)?.str("url") ?: fallbackCover

        return Track(
            title = title,
            artist = artist ?: fallbackArtist ?: "Unknown",
            album = album ?: fallbackAlbum,
            duration = duration,
            videoId = videoId,
            coverUrl = coverUrl
        )
    }

    private data class RunsMeta(val artist: String?, val album: String?, val duration: String?)

    private fun isMetadataNoise(text: String): Boolean {
        val lower = text.lowercase()
        if (lower in setOf("song", "video", "album", "single", "ep", "playlist", "podcast", "episode", "live", "artist")) return true
        if (lower.endsWith(" plays") || lower.endsWith(" play") || lower.endsWith(" views") || lower.endsWith(" view")) return true
        if (Regex("^\\d{4}$").matches(text)) return true
        return false
    }

    private fun parseRunsMeta(runs: List<*>): RunsMeta {
        val typedArtists = mutableListOf<String>()
        var fallbackArtist: String? = null
        var album: String? = null
        var duration: String? = null

        for (r in runs) {
            val runMap = r as? Map<*, *> ?: continue
            val text = runMap.str("text")?.trim().orEmpty()
            if (text == "•" || text == "&" || text == "," || text.isEmpty()) continue

            val browseEp = runMap.obj("navigationEndpoint")?.obj("browseEndpoint")
            val pageType = browseEp
                ?.obj("browseEndpointContextSupportedConfigs")
                ?.obj("browseEndpointContextMusicConfig")
                ?.str("pageType")

            when (pageType) {
                "MUSIC_PAGE_TYPE_ARTIST" -> if (text !in typedArtists) typedArtists.add(text)
                "MUSIC_PAGE_TYPE_ALBUM" -> if (album == null) album = text
                "MUSIC_PAGE_TYPE_USER_CHANNEL" -> if (fallbackArtist == null) fallbackArtist = text
                else -> {
                    if (Regex("^\\d+:\\d{2}(:\\d{2})?$").matches(text)) {
                        if (duration == null) duration = text
                    } else if (album == null && browseEp?.str("browseId")?.startsWith("MPRE") == true) {
                        album = text
                    } else if (fallbackArtist == null && !isMetadataNoise(text)) {
                        fallbackArtist = text
                    }
                }
            }
        }

        val artist = if (typedArtists.isNotEmpty()) typedArtists.joinToString(", ") else fallbackArtist
        return RunsMeta(artist = artist, album = album, duration = duration)
    }

    private fun extractDidYouMean(container: Map<*, *>?): String? {
        if (container == null) return null
        return container.obj("didYouMeanRenderer")?.obj("correctedQuery")?.allRunsText()?.trim()?.takeIf { it.isNotEmpty() }
            ?: container.obj("showingResultsForRenderer")?.obj("correctedQuery")?.allRunsText()?.trim()?.takeIf { it.isNotEmpty() }
    }

    // =========================================================================
    // JSON Serializers (for Android bridge & WebView callbacks)
    // =========================================================================

    fun artistToJson(a: Artist): String =
        """{"name":${jsonQuote(a.name)},"id":${jsonQuote(a.id)},"avatarUrl":${if (a.avatarUrl != null) jsonQuote(a.avatarUrl) else "null"}}"""

    fun trackToJson(t: Track): String =
        """{"title":${jsonQuote(t.title)},"artist":${jsonQuote(t.artist)},"album":${if (t.album != null) jsonQuote(t.album) else "null"},"duration":${if (t.duration != null) jsonQuote(t.duration) else "null"},"videoId":${jsonQuote(t.videoId)},"coverUrl":${if (t.coverUrl != null) jsonQuote(t.coverUrl) else "null"}}"""

    fun albumItemToJson(al: AlbumItem): String =
        """{"title":${jsonQuote(al.title)},"subtitle":${if (al.subtitle != null) jsonQuote(al.subtitle) else "null"},"id":${jsonQuote(al.id)},"params":${if (al.params != null) jsonQuote(al.params) else "null"},"coverUrl":${if (al.coverUrl != null) jsonQuote(al.coverUrl) else "null"}}"""

    fun sectionToJson(s: Section): String =
        """{"title":${jsonQuote(s.title)},"id":${jsonQuote(s.id)},"type":${jsonQuote(s.type)},"params":${if (s.params != null) jsonQuote(s.params) else "null"}}"""

    fun sectionsToJson(sections: List<Section>): String =
        "[" + sections.joinToString(",") { sectionToJson(it) } + "]"

    fun tracksPageToJson(tp: TracksPage): String {
        val tracksList = tp.tracks.joinToString(",") { trackToJson(it) }
        val albumsList = tp.albums.joinToString(",") { albumItemToJson(it) }
        val cont = if (tp.continuation != null) jsonQuote(tp.continuation) else "null"
        return """{"tracks":[$tracksList],"continuation":$cont,"albums":[$albumsList]}"""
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
            val authFailure = YtMusicAuth.checkStatus(status)
            if (authFailure is YtMusicAuth.Result.Failure.SessionExpired) {
                throw SessionExpiredException(authFailure.message)
            }
            if (authFailure != null) {
                throw IOException(authFailure.message)
            }
            return conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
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
    private fun Map<*, *>?.allRunsText(): String? {
        val runs = this?.list("runs") ?: return null
        if (runs.isEmpty()) return null
        val sb = StringBuilder()
        for (r in runs) {
            val t = (r as? Map<*, *>)?.str("text")
            if (t != null) sb.append(t)
        }
        return sb.toString().takeIf { it.isNotEmpty() }
    }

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
