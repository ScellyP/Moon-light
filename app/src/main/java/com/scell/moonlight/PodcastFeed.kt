package com.scell.moonlight

import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/**
 * The plain-text half of Podcasts (no Android in here, so tests/jvm/PodcastFeedTest.kt runs it on a plain JVM).
 *
 * YouTube publishes a free Atom feed for every channel and playlist, no login and no key:
 *   channel          https://www.youtube.com/feeds/videos.xml?channel_id=UC...      (latest 15 uploads, Shorts included)
 *   long videos only https://www.youtube.com/feeds/videos.xml?playlist_id=UULF...   (the channel's hidden "videos" list:
 *                    the same id with UC swapped for UULF; Shorts are not in it)
 */
object PodcastFeed {
    data class Entry(val videoId: String, val title: String, val publishedMs: Long)
    data class Feed(val title: String, val entries: List<Entry>)

    private const val ID_BODY = "[A-Za-z0-9_-]{22}"
    private val ENTRY = Regex("<entry>(.*?)</entry>", RegexOption.DOT_MATCHES_ALL)
    private val TITLE = Regex("<title>(.*?)</title>", RegexOption.DOT_MATCHES_ALL)
    private val VIDEO_ID = Regex("<yt:videoId>([A-Za-z0-9_-]{6,20})</yt:videoId>")
    private val PUBLISHED = Regex("<published>(.*?)</published>")
    private val BARE_ID = Regex("^UC$ID_BODY$")
    private val INPUT_CHANNEL_URL = Regex("youtube\\.com/channel/(UC$ID_BODY)")
    private val PAGE_RSS = Regex("feeds/videos\\.xml\\?channel_id=(UC$ID_BODY)")
    private val PAGE_FIELDS = listOf(
        Regex("\"channelId\"\\s*:\\s*\"(UC$ID_BODY)\""),
        Regex("\"externalId\"\\s*:\\s*\"(UC$ID_BODY)\""),
        Regex("itemprop=\"channelId\"\\s+content=\"(UC$ID_BODY)\""),
    )
    private val OG_IMAGE = Regex("<meta\\s+property=\"og:image\"\\s+content=\"([^\"]+)\"")
    private val HANDLE = Regex("^@[A-Za-z0-9._-]{2,60}$")
    private val YT_LINK = Regex("^(https?://)?((www|m|music)\\.)?(youtube\\.com|youtu\\.be)(/.*)?$", RegexOption.IGNORE_CASE)

    fun channelFeedUrl(channelId: String): String = "https://www.youtube.com/feeds/videos.xml?channel_id=$channelId"

    /** The channel's long-form uploads (no Shorts): the channel id with its "UC" swapped for "UULF". */
    fun longVideosFeedUrl(channelId: String): String =
        "https://www.youtube.com/feeds/videos.xml?playlist_id=UULF" + channelId.substring(2)

    fun isChannelId(text: String?): Boolean = text != null && BARE_ID.matches(text)

    /** The page to read the channel id from, or null when [input] is not a YouTube link, @handle or channel id. */
    fun pageUrlFor(input: String?): String? {
        val text = (input ?: "").trim()
        if (text.isEmpty()) return null
        if (isChannelId(text)) return "https://www.youtube.com/channel/$text"
        if (HANDLE.matches(text)) return "https://www.youtube.com/$text"
        if (!YT_LINK.matches(text)) return null
        return if (text.startsWith("http", ignoreCase = true)) text else "https://$text"
    }

    /** A channel id written in what the person pasted (a bare id, or a youtube.com/channel/UC... link). */
    fun channelIdFromInput(input: String?): String? {
        val text = (input ?: "").trim()
        if (isChannelId(text)) return text
        return INPUT_CHANNEL_URL.find(text)?.groupValues?.get(1)
    }

    /** A channel id found in the HTML of a channel, @handle or video page. */
    fun channelIdFromPage(html: String?): String? {
        val page = html ?: return null
        PAGE_RSS.find(page)?.let { return it.groupValues[1] }
        for (pattern in PAGE_FIELDS) pattern.find(page)?.let { return it.groupValues[1] }
        return null
    }

    /** The channel's round icon, from the og:image of its page (asked for at 240 px; the page offers 900). */
    fun avatarFromPage(html: String?): String? {
        val found = OG_IMAGE.find(html ?: "")?.groupValues?.get(1) ?: return null
        val url = unescape(found)
        if (!url.startsWith("https://")) return null
        return url.replace(Regex("=s\\d+"), "=s240")
    }

    /** A video's thumbnail, best first: the full 16:9 picture, then the 16:9 one every video has (320x180). */
    fun thumbnailUrls(videoId: String): List<String> = listOf(
        "https://i.ytimg.com/vi/$videoId/maxresdefault.jpg",
        "https://i.ytimg.com/vi/$videoId/mqdefault.jpg",
    )

    private val LENGTH_SECONDS = Regex("\"lengthSeconds\"\\s*:\\s*\"(\\d{1,6})\"")

    /** The video's length in seconds, from its watch page ("lengthSeconds"); 0 when the page does not say. */
    fun lengthFromWatchPage(html: String?): Int =
        LENGTH_SECONDS.find(html ?: "")?.groupValues?.get(1)?.toIntOrNull() ?: 0

    /** A downloaded episode, for [toPrune]. */
    data class Held(val videoId: String, val publishedMs: Long, val finished: Boolean)

    /**
     * "Keep the latest [keep] episodes": the episodes to delete. The newest [keep] downloaded episodes always stay; of the
     * older ones only those the person has finished listening to go. An episode that is not finished is never deleted.
     * [keep] <= 0 means keep everything.
     */
    fun toPrune(held: List<Held>, keep: Int): List<String> {
        if (keep <= 0) return emptyList()
        return held.sortedByDescending { it.publishedMs }.drop(keep).filter { it.finished }.map { it.videoId }
    }

    fun parse(xml: String?): Feed {
        val text = xml ?: ""
        val firstEntry = text.indexOf("<entry>")
        val head = if (firstEntry >= 0) text.substring(0, firstEntry) else text
        val title = unescape(TITLE.find(head)?.groupValues?.get(1)?.trim() ?: "")
        val entries = ArrayList<Entry>()
        for (m in ENTRY.findAll(text)) {
            val body = m.groupValues[1]
            val id = VIDEO_ID.find(body)?.groupValues?.get(1) ?: continue
            val name = unescape(TITLE.find(body)?.groupValues?.get(1)?.trim() ?: "")
            entries.add(Entry(id, name.ifEmpty { id }, parseTime(PUBLISHED.find(body)?.groupValues?.get(1))))
        }
        return Feed(title, entries)
    }

    /** "2024-05-01T10:00:00+00:00" -> milliseconds; 0 when it cannot be read. */
    fun parseTime(text: String?): Long {
        val value = (text ?: "").trim()
        if (value.isEmpty()) return 0L
        return try {
            val fmt = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX", Locale.US)
            fmt.timeZone = TimeZone.getTimeZone("UTC")
            fmt.parse(value)?.time ?: 0L
        } catch (e: Exception) {
            0L
        }
    }

    fun unescape(text: String): String {
        if (!text.contains('&')) return text
        val named = text.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"")
            .replace("&apos;", "'").replace("&#39;", "'")
        val numeric = Regex("&#(x?[0-9A-Fa-f]+);").replace(named) { m ->
            val raw = m.groupValues[1]
            val code = try {
                if (raw.startsWith("x")) raw.substring(1).toInt(16) else raw.toInt()
            } catch (e: NumberFormatException) {
                -1
            }
            if (code in 1..0x10FFFF) String(Character.toChars(code)) else m.value
        }
        return numeric.replace("&amp;", "&")
    }
}
