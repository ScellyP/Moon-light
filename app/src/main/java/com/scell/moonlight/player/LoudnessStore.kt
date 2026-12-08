package com.scell.moonlight.player

import android.content.Context
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/** Measured loudness per song file, kept in the app's own storage. A changed file (size/date) counts as unmeasured. */
object LoudnessStore {
    const val VERSION = 1
    class Entry(val size: Long, val mtime: Long, val lufs: Double, val peakDb: Double, val version: Int)

    private val map = ConcurrentHashMap<String, Entry>()
    private var file: File? = null

    fun init(context: Context) {
        if (file != null) return
        val f = File(context.applicationContext.filesDir, "loudness.tsv")
        file = f
        try {
            if (f.isFile) f.forEachLine { line ->
                val p = line.split('\t')
                if (p.size >= 6) try { map[p[0]] = Entry(p[1].toLong(), p[2].toLong(), p[3].toDouble(), p[4].toDouble(), p[5].toInt()) } catch (e: Exception) {}
            }
        } catch (e: Exception) {}
    }

    private fun entryFor(f: File): Entry? {
        val e = map[f.absolutePath] ?: return null
        if (e.version != VERSION || e.size != f.length() || e.mtime != f.lastModified()) return null
        return e
    }

    /** A usable measurement, or null (not measured, failed or changed since). */
    fun get(f: File): Entry? = entryFor(f)?.takeIf { !it.lufs.isNaN() }

    fun needs(f: File, retryFailed: Boolean): Boolean {
        val e = entryFor(f) ?: return true
        return retryFailed && e.lufs.isNaN()
    }

    fun put(f: File, r: LoudnessMeter.Result?) {
        map[f.absolutePath] = Entry(f.length(), f.lastModified(), r?.lufs ?: Double.NaN, r?.peakDb ?: Double.NaN, VERSION)
    }

    @Synchronized fun save() {
        val f = file ?: return
        try {
            val tmp = File(f.parentFile, "loudness.tsv.tmp")
            tmp.bufferedWriter().use { w -> for ((k, e) in map) w.write("$k\t${e.size}\t${e.mtime}\t${e.lufs}\t${e.peakDb}\t${e.version}\n") }
            tmp.renameTo(f)
        } catch (e: Exception) {}
    }

    /** Forget songs that are no longer in the library. */
    fun prune(valid: Set<String>) {
        if (valid.isEmpty()) return
        var changed = false
        for (k in map.keys.toList()) if (k !in valid) { map.remove(k); changed = true }
        if (changed) save()
    }

    fun count(): Int = map.values.count { !it.lufs.isNaN() }
}
