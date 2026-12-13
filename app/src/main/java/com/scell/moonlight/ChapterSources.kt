package com.scell.moonlight

import java.io.File
import java.security.MessageDigest

/**
 * The whole audio of a chapter video, kept (when Settings > Downloads > "Keep the full audio of chapter videos" is on) in
 * Moonlight/ChapterSources so that a chapter song can be cut anywhere on the video's timeline, not only inside its chapter.
 * One file per video, named after the video's link. These files are not songs: the library scan never sees them.
 */
object ChapterSources {
    val dir = File("/storage/emulated/0/Moonlight/ChapterSources")

    private fun nameFor(url: String): String {
        val d = MessageDigest.getInstance("SHA-1").digest(Chapters.plainUrl(url).toByteArray(Charsets.UTF_8))
        return d.joinToString("") { "%02x".format(it) } + ".mp3"
    }

    /** The kept file with this name, or null when it is not there any more. */
    fun file(name: String): File? = File(dir, name).takeIf { Regex("[0-9a-f]{40}\\.mp3").matches(name) && it.isFile && it.length() > 0 }

    /**
     * Files [staged] away for the video at [url] (replacing an older copy). Returns the file name to record, or null when
     * there is nothing to keep. A failure is not an error: the chapters are placed either way.
     */
    fun keep(staged: File, url: String): String? {
        if (!staged.isFile || staged.length() <= 0) return null
        return try {
            dir.mkdirs()
            val name = nameFor(url)
            val target = File(dir, name)
            val temp = File(dir, "$name.part")
            if (!staged.renameTo(temp)) { staged.copyTo(temp, overwrite = true); staged.delete() }
            if (target.exists() && !target.delete()) { temp.delete(); return null }
            if (temp.renameTo(target)) name else { temp.delete(); null }
        } catch (e: Exception) { null }
    }

    /** Deletes kept files that no chapter playlist points to any more (the playlist was deleted or updated). */
    fun prune(inUse: Set<String>) {
        try {
            dir.listFiles()?.forEach { f -> if (f.name !in inUse && Regex("[0-9a-f]{40}\\.mp3(\\.part)?").matches(f.name)) f.delete() }
        } catch (e: Exception) { /* a stray file costs only space */ }
    }
}
