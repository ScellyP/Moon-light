package com.scell.moonlight.player

import java.text.Normalizer

/** How alike two song names are (ignoring case, accents, punctuation, "(Official Video)" noise and word order). */
object SongSimilarity {
    class Core(val words: List<String>) {
        val joined = words.joinToString(" ")
        val set = words.toSet()
        val bigrams: Set<String> by lazy { (0 until maxOf(0, joined.length - 1)).map { joined.substring(it, it + 2) }.toSet() }
    }

    class Match(val track: Track, val score: Double) { val exact get() = score >= 0.95 }

    private val noise = setOf(
        "official", "video", "videos", "audio", "lyrics", "lyric", "hd", "hq", "4k", "mv",
        "visualizer", "visualiser", "remastered", "explicit", "ft", "feat", "featuring", "prod", "topic", "vevo",
    )

    // Compiled once: building a Regex is slow, and this runs for every song in the library.
    private val accentMarks = Regex("\\p{M}+")
    private val notLettersOrDigits = Regex("[^\\p{L}\\p{N}]+")

    private fun normalize(s: String) =
        Normalizer.normalize(s, Normalizer.Form.NFD).replace(accentMarks, "").lowercase()
            .replace(notLettersOrDigits, " ").trim()

    fun coreOf(s: String) = Core(normalize(s).split(' ').filter { it.isNotEmpty() && it !in noise })

    private fun coresOfSong(t: Track): List<Core> {
        val l = arrayListOf(coreOf(t.title))
        if (t.artist.isNotBlank()) { l.add(coreOf(t.artist + " " + t.title)); l.add(coreOf(t.title + " " + t.artist)) }
        return l
    }

    private fun levenshtein(a: String, b: String): Int {
        if (a == b) return 0
        if (a.isEmpty()) return b.length
        if (b.isEmpty()) return a.length
        var prev = IntArray(b.length + 1) { it }
        var cur = IntArray(b.length + 1)
        for (i in 1..a.length) {
            cur[0] = i
            for (j in 1..b.length) cur[j] = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1)
            val t = prev; prev = cur; cur = t
        }
        return prev[b.length]
    }

    private fun dice(a: Core, b: Core): Double {
        if (a.bigrams.isEmpty() || b.bigrams.isEmpty()) return 0.0
        val common = a.bigrams.count { it in b.bigrams }
        return 2.0 * common / (a.bigrams.size + b.bigrams.size)
    }

    fun similarity(a: Core, b: Core): Double {
        if (a.words.isEmpty() || b.words.isEmpty()) return 0.0
        val sa = a.joined; val sb = b.joined
        if (sa == sb) return 1.0
        val shortS = if (sa.length <= sb.length) sa else sb
        val longS = if (sa.length <= sb.length) sb else sa
        var contain = 0.0
        if (shortS.length >= 4 && " $longS ".contains(" $shortS ")) contain = 0.7 + 0.3 * shortS.length / longS.length
        val inter = a.set.count { it in b.set }
        val union = a.set.size + b.set.size - inter
        val jaccard = if (union > 0) inter.toDouble() / union else 0.0
        val sameSet = a.set.size == b.set.size && inter == a.set.size
        val maxLen = maxOf(sa.length, sb.length)
        val allowed = maxOf(2, (maxLen * 0.15).toInt())
        var edit = 0.0
        if (maxLen >= 6 && Math.abs(sa.length - sb.length) <= allowed && dice(a, b) >= 0.5) {
            val dist = levenshtein(sa, sb)
            if (dist <= allowed) edit = 1.0 - dist.toDouble() / maxLen
        }
        return minOf(0.99, maxOf(contain, jaccard, edit, if (sameSet) 0.97 else 0.0))
    }

    /**
     * The library's songs with their names already prepared for comparing. Preparing them (accents, punctuation, word lists)
     * is the slow part, so it is done once per library, off the main thread, not again for every letter typed.
     */
    class Index(val tracks: List<Track>) {
        internal val cores: List<List<Core>> = tracks.map { coresOfSong(it) }
    }

    /** Library songs with a name like [name], best first (at most [limit]). Fast with a ready [index]. */
    fun find(name: String, index: Index, limit: Int = 4, threshold: Double = 0.6): List<Match> {
        if (normalize(name).isEmpty()) return emptyList()
        val target = coreOf(name)
        val out = ArrayList<Match>()
        for (i in index.tracks.indices) {
            var score = 0.0
            for (c in index.cores[i]) { val v = similarity(target, c); if (v > score) score = v }
            if (score >= threshold) out.add(Match(index.tracks[i], score))
        }
        return out.sortedByDescending { it.score }.take(limit)
    }

    /** Same, for a one-off lookup (builds the index itself). */
    fun find(name: String, tracks: List<Track>, limit: Int = 4, threshold: Double = 0.6): List<Match> =
        find(name, Index(tracks), limit, threshold)
}
