package com.scell.moonlight.player

import java.text.Normalizer

/**
 * Search over the library: the page's song-search.js (the "pure" half) written again in Kotlin.
 * A song must match ALL typed words, in its title, any credited artist, album, genre or playlist (accents
 * and capitals do not matter, a small typo is forgiven). Word starts beat middles; the title counts most.
 */
object SongSearch {

    class Field(val n: String, val words: List<String>, val c: String)
    private class Weights(val start: Int, val contain: Int, val fuzzy: Int)

    private val W_TITLE = Weights(100, 60, 35)
    private val W_ARTIST = Weights(70, 45, 25)
    private val W_ALBUM = Weights(50, 30, 15)
    private val W_LIST = Weights(40, 25, 10)
    private val W_GENRE = Weights(40, 25, 10)

    private val marks = Regex("\\p{M}+")
    private val nonWord = Regex("[^\\p{L}\\p{N}]+")

    fun normalize(s: String?): String =
        Normalizer.normalize(s ?: "", Normalizer.Form.NFD).replace(marks, "").lowercase().replace(nonWord, " ").trim()

    private fun field(text: String?): Field {
        val n = normalize(text)
        return Field(n, if (n.isEmpty()) emptyList() else n.split(' '), n.replace(" ", ""))
    }

    private fun typoLimit(len: Int) = if (len >= 8) 2 else if (len >= 4) 1 else 0

    private fun levenshtein(a: String, b: String): Int {
        if (a == b) return 0
        if (a.isEmpty()) return b.length
        if (b.isEmpty()) return a.length
        var prev = IntArray(b.length + 1) { it }
        var cur = IntArray(b.length + 1)
        for (i in 1..a.length) {
            cur[0] = i
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                cur[j] = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + cost)
            }
            val t = prev; prev = cur; cur = t
        }
        return prev[b.length]
    }

    private fun fieldScore(token: String, f: Field, w: Weights): Int {
        if (f.n.isEmpty()) return 0
        var best = 0
        for (word in f.words) {
            if (word == token) best = maxOf(best, w.start + 10)
            else if (word.startsWith(token)) best = maxOf(best, w.start)
        }
        if (best == 0 && f.n.contains(token)) best = w.contain
        if (best == 0 && token.length >= 4 && f.c.contains(token)) best = w.contain - 5
        if (best == 0) {
            val limit = typoLimit(token.length)
            if (limit > 0) {
                for (word in f.words) {
                    if (kotlin.math.abs(word.length - token.length) > limit) continue
                    if (levenshtein(token, word) <= limit) { best = w.fuzzy; break }
                }
            }
        }
        return best
    }

    // ---- index ----------------------------------------------------------------------------------

    class Entry(
        val track: Track, val title: Field, val artist: Field, val album: Field, val list: Field,
        val genre: Field, val artistAll: Field, val names: List<Pair<String, Field>>,
    )

    class Album(val name: String, val artist: String, val count: Int, val first: Track, val f: Field)
    class Genre(val name: String, val count: Int, val f: Field)

    class Index(val entries: List<Entry>) {
        val albums: List<Album>
        val genres: List<Genre>

        init {
            class A(val name: String, val artist: String, val first: Track, val f: Field, var count: Int = 0)
            class G(val name: String, val f: Field, var count: Int = 0)
            val al = LinkedHashMap<String, A>()
            val ge = LinkedHashMap<String, G>()
            for (e in entries) {
                val t = e.track
                if (e.album.n.isNotEmpty()) {
                    al.getOrPut(e.album.n) { A(t.album.trim(), (t.albumArtist.ifBlank { t.artist }).trim(), t, e.album) }.count++
                }
                if (e.genre.n.isNotEmpty()) ge.getOrPut(e.genre.n) { G(t.genre.trim(), e.genre) }.count++
            }
            albums = al.values.map { Album(it.name, it.artist, it.count, it.first, it.f) }
            genres = ge.values.map { Genre(it.name, it.count, it.f) }
        }

        /** Songs of one album ("album") or genre ("genre"), in library order. */
        fun tracksOf(kind: String, name: String): List<Track> {
            val key = normalize(name)
            return entries.filter { (if (kind == "genre") it.genre.n else it.album.n) == key }.map { it.track }
        }

        /** Every artist with its song count, most songs first. */
        fun allArtists(): List<ArtistHit> {
            val by = LinkedHashMap<String, ArtistHit>()
            for (e in entries) for ((shown, f) in e.names) {
                if (f.n.isEmpty()) continue
                val a = by.getOrPut(f.n) { ArtistHit(shown, 0, 0) }
                a.count++
            }
            return by.values.sortedWith(compareByDescending<ArtistHit> { it.count }.thenBy { it.name.lowercase() })
        }
    }

    fun index(tracks: List<Track>): Index = Index(tracks.map { t ->
        val names = (t.artists.ifEmpty { listOf(t.artist) } + t.albumArtist)
            .map { it.trim() }.filter { it.isNotEmpty() }
            .distinctBy { normalize(it) }
        Entry(
            track = t, title = field(t.title), artist = field(t.artist), album = field(t.album),
            list = field(t.playlists.joinToString(" ")), genre = field(t.genre),
            artistAll = field(names.joinToString(" ") + " " + t.artist),
            names = names.map { it to field(it) },
        )
    })

    // ---- results --------------------------------------------------------------------------------

    class PlaylistRow(val name: String?, val title: String, val count: Int, val coverId: String?)
    class SongHit(val track: Track, val score: Int)
    class ListHit(val row: PlaylistRow, val score: Int)
    class ArtistHit(val name: String, var count: Int, val score: Int)
    class AlbumHit(val name: String, val artist: String, val count: Int, val first: Track, val score: Int)
    class GenreHit(val name: String, val count: Int, val score: Int)

    sealed class Top {
        class Song(val track: Track) : Top()
        class Playlist(val row: PlaylistRow) : Top()
        class Artist(val hit: ArtistHit) : Top()
    }

    class Result(
        val tokens: List<String>,
        val songs: List<SongHit>,
        val playlists: List<ListHit>,
        val artists: List<ArtistHit>,
        val albums: List<AlbumHit>,
        val genres: List<GenreHit>,
        val top: Top?,
    ) {
        val total get() = songs.size + playlists.size + artists.size + albums.size + genres.size
    }

    /** All typed words must match [f]; the summed score, or null. */
    private fun allTokens(tokens: List<String>, f: Field): Int? {
        var total = 0
        for (t in tokens) {
            val s = fieldScore(t, f, W_TITLE)
            if (s == 0) return null
            total += s
        }
        return total
    }

    fun search(query: String, index: Index, playlists: List<PlaylistRow>): Result {
        val q = normalize(query)
        val tokens = if (q.isEmpty()) emptyList() else q.split(' ')
        if (tokens.isEmpty()) return Result(tokens, emptyList(), emptyList(), emptyList(), emptyList(), emptyList(), null)

        val songs = ArrayList<SongHit>()
        for (e in index.entries) {
            var total = 0
            var ok = true
            for (tok in tokens) {
                val s = maxOf(
                    fieldScore(tok, e.title, W_TITLE), fieldScore(tok, e.artist, W_ARTIST),
                    fieldScore(tok, e.artistAll, W_ARTIST), fieldScore(tok, e.genre, W_GENRE),
                    fieldScore(tok, e.album, W_ALBUM), fieldScore(tok, e.list, W_LIST),
                )
                if (s == 0) { ok = false; break }
                total += s
            }
            if (!ok) continue
            if (e.title.n == q) total += 300
            else if (e.title.n.startsWith(q)) total += 150
            else if (e.title.n.contains(q)) total += 70
            if (e.artist.n.isNotEmpty() && e.artist.n == q) total += 120
            songs.add(SongHit(e.track, total))
        }
        songs.sortWith(compareByDescending<SongHit> { it.score }.thenBy { it.track.title.lowercase() })

        val lists = ArrayList<ListHit>()
        for (row in playlists) {
            val f = field(row.title)
            var total = allTokens(tokens, f) ?: continue
            if (f.n == q) total += 250
            lists.add(ListHit(row, total))
        }
        lists.sortByDescending { it.score }

        val artists = ArrayList<ArtistHit>()
        for (a in index.allArtists()) {
            val f = field(a.name)
            var total = allTokens(tokens, f) ?: continue
            if (f.n == q) total += 250
            artists.add(ArtistHit(a.name, a.count, total))
        }
        artists.sortWith(compareByDescending<ArtistHit> { it.score }.thenByDescending { it.count })

        val albums = ArrayList<AlbumHit>()
        for (al in index.albums) {
            var total = allTokens(tokens, al.f) ?: continue
            if (al.f.n == q) total += 250
            albums.add(AlbumHit(al.name, al.artist, al.count, al.first, total))
        }
        albums.sortWith(compareByDescending<AlbumHit> { it.score }.thenByDescending { it.count })

        val genres = ArrayList<GenreHit>()
        for (g in index.genres) {
            var total = allTokens(tokens, g.f) ?: continue
            if (g.f.n == q) total += 250
            genres.add(GenreHit(g.name, g.count, total))
        }
        genres.sortWith(compareByDescending<GenreHit> { it.score }.thenByDescending { it.count })

        val best = ArrayList<Pair<Top, Int>>()
        songs.firstOrNull()?.let { best.add(Top.Song(it.track) to it.score) }
        lists.firstOrNull()?.let { best.add(Top.Playlist(it.row) to it.score) }
        artists.firstOrNull()?.let { best.add(Top.Artist(it) to it.score) }
        val top = best.sortedByDescending { it.second }.firstOrNull()?.first
        return Result(tokens, songs, lists, artists, albums, genres, top)
    }

    // ---- highlight ------------------------------------------------------------------------------

    /** [text] cut into (piece, hit) runs; hit marks the letters that match the typed words. */
    fun highlight(text: String, tokens: List<String>): List<Pair<String, Boolean>> {
        if (text.isEmpty()) return emptyList()
        val folded = StringBuilder()
        val map = ArrayList<Int>()
        text.forEachIndexed { i, ch ->
            val f = Normalizer.normalize(ch.toString(), Normalizer.Form.NFD).replace(marks, "").lowercase()
            for (k in f.indices) { folded.append(f[k]); map.add(i) }
        }
        val mark = BooleanArray(text.length)
        for (tok in tokens) {
            if (tok.isEmpty()) continue
            var from = 0
            while (true) {
                val at = folded.indexOf(tok, from)
                if (at < 0) break
                for (k in at until at + tok.length) mark[map[k]] = true
                from = at + tok.length
            }
        }
        val pieces = ArrayList<Pair<String, Boolean>>()
        text.forEachIndexed { i, ch ->
            val last = pieces.lastOrNull()
            if (last != null && last.second == mark[i]) pieces[pieces.size - 1] = (last.first + ch) to mark[i]
            else pieces.add(ch.toString() to mark[i])
        }
        return pieces
    }

    /** The recent searches list: newest first, no repeats (ignoring case), at most [max]. */
    fun addRecent(list: List<String>, text: String, max: Int = 3): List<String> {
        val t = text.replace(Regex("\\s+"), " ").trim()
        if (t.isEmpty()) return list
        val key = normalize(t)
        return (listOf(t) + list.filter { normalize(it) != key }).take(max)
    }
}
