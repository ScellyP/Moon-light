package com.scell.moonlight

import org.json.JSONObject
import java.security.MessageDigest

/**
 * Story chapters of a video: the chapters YouTube shows under the player, the time stamps in the description, and
 * chapters stored inside the video (yt-dlp reads all three into one "chapters" list, so one probe covers every source).
 *
 * Pure Kotlin besides org.json, so it can be run on a plain JVM (tests/jvm/ChaptersTest.kt).
 */
object Chapters {
    /** A video needs at least this many chapters to become a playlist. */
    const val MIN_CHAPTERS = 2

    class Chapter(val title: String, val startMs: Long, val endMs: Long)

    class Info(val videoTitle: String, val chapters: List<Chapter>) {
        /** A short fingerprint of the chapter list: a new download with another fingerprint means "the chapters changed". */
        val signature: String get() = signatureOf(chapters)
    }

    /**
     * Reads the output of `yt-dlp --dump-single-json`. Null when the video has fewer than [MIN_CHAPTERS] usable chapters
     * (then it is downloaded as one ordinary song).
     */
    fun parse(json: String): Info? {
        val root = try { JSONObject(json.trim()) } catch (e: Exception) { return null }
        val arr = root.optJSONArray("chapters") ?: return null
        val duration = root.optDouble("duration", Double.NaN)
        val starts = ArrayList<Long>()
        val ends = ArrayList<Long>()
        val titles = ArrayList<String>()
        for (i in 0 until arr.length()) {
            val c = arr.optJSONObject(i) ?: continue
            val start = c.optDouble("start_time", Double.NaN)
            if (start.isNaN() || start < 0.0) continue
            starts.add((start * 1000.0).toLong())
            ends.add(
                c.optDouble("end_time", Double.NaN).let { if (it.isNaN()) -1L else (it * 1000.0).toLong() }
            )
            titles.add(c.optString("title").trim())
        }
        val list = ArrayList<Chapter>()
        for (i in starts.indices) {
            val start = starts[i]
            // A chapter with no end runs to the next chapter's start, or the end of the video.
            val end = when {
                ends[i] > start -> ends[i]
                i + 1 < starts.size -> starts[i + 1]
                !duration.isNaN() -> (duration * 1000.0).toLong()
                else -> -1L
            }
            if (end <= start) continue
            list.add(Chapter(titles[i].ifEmpty { "Chapter ${list.size + 1}" }, start, end))
        }
        if (list.size < MIN_CHAPTERS) return null
        return Info(root.optString("title").trim(), list)
    }

    fun signatureOf(chapters: List<Chapter>): String {
        val md = MessageDigest.getInstance("SHA-1")
        for (c in chapters) md.update("${c.startMs}|${c.endMs}|${c.title}\n".toByteArray(Charsets.UTF_8))
        return md.digest().joinToString("") { "%02x".format(it) }.take(16)
    }

    // ---- the link inside a chapter song --------------------------------------------------------------

    private val marker = Regex("[?&]moonlight_chapter=(\\d+)")

    /**
     * The source link written into chapter song number [number] (1, 2, 3...) of the video at [url]: the video's own link plus a
     * marker. Every song of the video then has its own link, so the duplicate check does not take the chapters of one video
     * for copies of each other (it still finds the same chapter downloaded twice).
     */
    fun sourceFor(url: String, number: Int): String {
        val p = plainUrl(url).substringBefore('#')
        return p + (if ('?' in p) "&" else "?") + "moonlight_chapter=$number"
    }

    /** The chapter number in a song's source link, or null for an ordinary song. */
    fun chapterNumber(source: String?): Int? = source?.let { marker.find(it)?.groupValues?.get(1)?.toIntOrNull() }

    /** The video's own link: [source] without the chapter marker. */
    fun plainUrl(source: String): String {
        val hash = source.indexOf('#')
        val frag = if (hash >= 0) source.substring(hash) else ""
        val body = if (hash >= 0) source.substring(0, hash) else source
        val q = body.indexOf('?')
        if (q < 0) return source
        val params = body.substring(q + 1).split('&').filter { it.isNotEmpty() && !it.startsWith("moonlight_chapter=") }
        return body.substring(0, q) + (if (params.isEmpty()) "" else "?" + params.joinToString("&")) + frag
    }

    /**
     * Names for the chapters' songs: each chapter's cleaned title, with " (2)", " (3)"... added when two chapters (or a song
     * that is already in the library, [taken]) would share a name. [clean] is the app's song-name rule.
     */
    fun songNames(titles: List<String>, clean: (String) -> String, taken: (String) -> Boolean): List<String> {
        val used = HashSet<String>()
        val out = ArrayList<String>()
        for ((i, t) in titles.withIndex()) {
            val base = clean(t).ifEmpty { "Chapter ${i + 1}" }
            var name = base
            var n = 2
            while (name.lowercase() in used || taken(name)) name = "$base (${n++})"
            used.add(name.lowercase())
            out.add(name)
        }
        return out
    }
}
