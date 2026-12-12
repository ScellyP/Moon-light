package com.scell.moonlight.player

import android.content.Context
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.scell.moonlight.Id3Tag
import com.scell.moonlight.SongNames
import com.scell.moonlight.YtMusicBrowse
import java.io.File
import java.io.StringReader

/**
 * The .moonlight playlist file: a plain text list of song links, the same file the classic app wrote and read.
 *
 *   # Moonlight playlist links
 *   # name: Road trip
 *   # description: ...
 *   # Song title - Artist
 *   https://www.youtube.com/watch?v=XXXXXXXXXXX
 *
 * It is recognised by what is inside, never by its name, because WhatsApp and some other apps rename unknown files
 * to ".bin".
 */
object MoonlightFile {
    class Item(val link: String, val videoId: String?, val title: String, val artist: String)
    class Parsed(val name: String, val description: String, val items: List<Item>)

    private const val MAX_BYTES = 2_000_000
    private val idPattern = Regex("(?:youtube\\.com/watch\\?[^#\\s]*\\bv=|youtu\\.be/|youtube\\.com/shorts/)([\\w-]{11})", RegexOption.IGNORE_CASE)

    /** The playlist waiting to be imported; the import screen takes it. */
    var pending by mutableStateOf<Parsed?>(null)

    fun looksRight(text: String): Boolean {
        val head = text.take(4000)
        return head.contains("# Moonlight playlist links", true) || Regex("(?m)^#\\s*name\\s*:", RegexOption.IGNORE_CASE).containsMatchIn(head)
    }

    fun parse(text: String, fallbackName: String = "Playlist"): Parsed? {
        if (!looksRight(text)) return null
        var name = ""; var description = ""; var label = ""
        val items = ArrayList<Item>(); val seen = HashSet<String>()
        for (raw in StringReader(text).readLines()) {
            val line = raw.trim()
            if (line.isEmpty()) continue
            if (line.startsWith("#")) {
                val body = line.removePrefix("#").trim()
                val n = Regex("^name\\s*:\\s*(.+)$", RegexOption.IGNORE_CASE).find(body)
                val d = Regex("^description\\s*:\\s*(.+)$", RegexOption.IGNORE_CASE).find(body)
                when {
                    n != null -> if (name.isEmpty()) name = n.groupValues[1].trim()
                    d != null -> if (description.isEmpty()) description = d.groupValues[1].trim()
                    body.startsWith("Moonlight playlist", true) || body.startsWith("songs:", true) || body.startsWith("One link per line", true) -> {}
                    else -> label = body
                }
                continue
            }
            val link = Regex("https?://\\S+", RegexOption.IGNORE_CASE).find(line)?.value?.trimEnd(')', ']', '>', ',', '.') ?: continue
            if (!seen.add(link)) continue
            val cut = label.lastIndexOf(" - ")
            val title = if (cut > 0) label.substring(0, cut).trim() else label
            val artist = if (cut > 0) label.substring(cut + 3).trim() else ""
            items.add(Item(link, idPattern.find(link)?.groupValues?.get(1), title, artist))
            label = ""
        }
        val clean = SongNames.cleanFolder(name.ifEmpty { fallbackName.removeSuffix(".bin").removeSuffix(".moonlight") }).ifEmpty { "Playlist" }
        return Parsed(clean, description, items)
    }

    fun readUri(context: Context, uri: Uri): Parsed? {
        try {
            val bytes = context.contentResolver.openInputStream(uri)?.use { it.readNBytesCompat(MAX_BYTES) } ?: return null
            val fileName = try {
                context.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                    if (c.moveToFirst()) c.getString(0) else null
                }
            } catch (e: Exception) { null } ?: uri.lastPathSegment ?: "Playlist"
            return parse(String(bytes, Charsets.UTF_8), fileName)
        } catch (e: Exception) {
            return null
        }
    }

    private fun java.io.InputStream.readNBytesCompat(max: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream(); val buf = ByteArray(16 * 1024)
        while (out.size() < max) { val n = read(buf); if (n < 0) break; out.write(buf, 0, n) }
        return out.toByteArray()
    }

    /** The file's text for [tracks], using the page each song was downloaded from. Call off the main thread. */
    fun build(name: String, description: String, tracks: List<Track>): Pair<String, Int> {
        fun one(s: String) = s.replace(Regex("\\s+"), " ").trim()
        val body = StringBuilder(); var withLink = 0; val seen = HashSet<String>()
        for (t in tracks) {
            // The chapters of one video all come from one link: it is listed once (importing it makes the playlist again).
            val url = (try { Id3Tag.readSourceUrl(File(t.id)) } catch (e: Exception) { null } ?: continue).let { com.scell.moonlight.Chapters.plainUrl(it) }
            if (!Regex("^https?://\\S+$").matches(url) || !seen.add(url)) continue
            withLink++
            body.append("# ").append(one(t.title) + (if (t.artist.isNotBlank()) " - " + one(t.artist) else "")).append('\n').append(url).append("\n\n")
        }
        val head = StringBuilder("# Moonlight playlist links\n# name: ${one(name)}\n")
        if (description.isNotBlank()) head.append("# description: ${one(description)}\n")
        head.append("# songs: ${tracks.size} ($withLink with a source link)\n# One link per line. Lines that start with # are notes.\n\n")
        return head.append(body).toString() to withLink
    }

    /** Hands the file (or just its text) to Android's share sheet. */
    fun share(context: Context, name: String, text: String, asFile: Boolean) {
        val send = android.content.Intent(android.content.Intent.ACTION_SEND)
        if (asFile) {
            val dir = File(context.cacheDir, "playlist-links").apply { mkdirs() }
            dir.listFiles()?.forEach { try { it.delete() } catch (e: Exception) {} }
            val safe = name.replace(Regex("[^\\p{L}\\p{N} ._-]"), "").trim().take(60).ifEmpty { "playlist" }
            val f = File(dir, "$safe.moonlight").apply { writeText(text, Charsets.UTF_8) }
            val uri = androidx.core.content.FileProvider.getUriForFile(context, "${context.packageName}.songshare", f)
            send.type = "application/x-moonlight"
            send.putExtra(android.content.Intent.EXTRA_STREAM, uri)
            send.putExtra(android.content.Intent.EXTRA_TITLE, f.name)
            send.clipData = android.content.ClipData.newRawUri(f.name, uri)
            send.addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } else {
            send.type = "text/plain"
            send.putExtra(android.content.Intent.EXTRA_TEXT, text)
        }
        context.startActivity(android.content.Intent.createChooser(send, "Share playlist").addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}

/** Importing an opened .moonlight playlist: finds which songs are new and hands them to the downloader. */
object MoonlightImport {
    var active by mutableStateOf<MoonlightFile.Parsed?>(null); private set
    var message by mutableStateOf(""); private set
    var busy by mutableStateOf(false); private set

    /** Takes the waiting playlist and starts downloading it. */
    fun begin(context: Context, library: List<Track>) {
        val p = MoonlightFile.pending ?: return
        MoonlightFile.pending = null
        if (busy) return
        active = p; busy = true; message = "Checking your library..."
        val app = context.applicationContext
        val main = android.os.Handler(android.os.Looper.getMainLooper())
        Thread {
            // Songs already on the phone are known by the page they came from, so the same video is never fetched twice.
            val owned = HashSet<String>()
            for (t in library) {
                if (YtStream.isOnline(t.id)) continue
                val url = try { Id3Tag.readSourceUrl(File(t.id)) } catch (e: Exception) { null } ?: continue
                Regex("(?:youtube\\.com/watch\\?[^#\\s]*\\bv=|youtu\\.be/|youtube\\.com/shorts/)([\\w-]{11})", RegexOption.IGNORE_CASE).find(url)?.groupValues?.get(1)?.let { owned.add(it) }
            }
            val fresh = p.items.filter { it.videoId != null && it.videoId !in owned }.distinctBy { it.videoId }
            val have = p.items.count { it.videoId != null && it.videoId in owned }
            val unsupported = p.items.count { it.videoId == null }
            val started = fresh.isNotEmpty() && Ytm.download(app, fresh.map {
                YtMusicBrowse.Track(it.title.ifEmpty { "YouTube song" }, it.artist.ifEmpty { "Unknown" }, null, null, it.videoId!!, null)
            }, p.name)
            main.post {
                busy = false
                message = when {
                    fresh.isEmpty() && have > 0 -> "All $have songs are already on your phone."
                    fresh.isEmpty() -> "No YouTube links were found in this file."
                    !started -> "Could not start the download."
                    else -> "Downloading ${fresh.size} songs into \"${p.name}\"" + (if (have > 0) ", skipping $have you already have" else "") + (if (unsupported > 0) ". $unsupported links are not from YouTube and were left out." else ".")
                }
            }
        }.start()
    }
}
