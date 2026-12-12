package com.scell.moonlight

import java.io.File
import java.io.IOException
import java.io.RandomAccessFile

/**
 * Cuts an MP3 to a time range without re-encoding it (no ffmpeg needed): the audio frames inside the range are copied as they
 * are, so the sound is untouched and the cut lands on a frame edge (about 26 ms). The song's ID3 tag (title, cover, source
 * link...) is kept, and a fresh Xing header is written so players show the new length even for variable-bitrate files.
 *
 * Also reads and writes the "01:30" / "1:02:03" times of the crop form. Pure Kotlin: tests/jvm/Mp3TrimTest.kt runs it on a JVM.
 */
object Mp3Trim {
    private val BITRATES_V1_L3 = intArrayOf(0, 32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320, 0)
    private val BITRATES_V2_L3 = intArrayOf(0, 8, 16, 24, 32, 40, 48, 56, 64, 80, 96, 112, 128, 144, 160, 0)
    private val RATES_V1 = intArrayOf(44100, 48000, 32000, 0)

    /** The frames of an MP3 file: where the audio starts, every frame's place and size, and the time each one covers. */
    class Frames(
        val audioStart: Long, val offsets: LongArray, val lengths: IntArray, val count: Int,
        val sampleRate: Int, val samplesPerFrame: Int, val mono: Boolean, val mpeg1: Boolean,
    ) {
        fun frameUs(): Double = samplesPerFrame * 1_000_000.0 / sampleRate
        val durationMs: Long get() = (count * frameUs() / 1000.0).toLong()
    }

    // ---- times --------------------------------------------------------------------------------------

    /** "90", "1:30", "01:30.5" or "1:02:03" as milliseconds; null when it is not a time. */
    fun parseTime(text: String): Long? {
        val t = text.trim()
        if (t.isEmpty()) return null
        val parts = t.split(':')
        if (parts.size > 3) return null
        var seconds = 0.0
        for ((i, p) in parts.withIndex()) {
            val v = p.trim().toDoubleOrNull() ?: return null
            if (v < 0 || v.isNaN() || v.isInfinite()) return null
            if (i > 0 && v >= 60.0) return null                  // minutes and seconds after the first part stop at 59
            seconds = seconds * 60.0 + v
        }
        return Math.round(seconds * 1000.0)
    }

    /** 90500 -> "1:30", 3723000 -> "1:02:03". */
    fun formatTime(ms: Long): String {
        val total = Math.max(0L, ms) / 1000
        val h = total / 3600; val m = (total % 3600) / 60; val s = total % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
    }

    /** Why [startMs]..[endMs] cannot be cut from a song of [durationMs], or null when it can. */
    fun validate(startMs: Long?, endMs: Long?, durationMs: Long): String? {
        if (startMs == null) return "The start time is not a time. Use 1:30 or 0:45."
        if (endMs == null) return "The end time is not a time. Use 4:45 or 1:02:30."
        if (startMs >= durationMs) return "The start is after the end of the song (${formatTime(durationMs)})."
        if (endMs > durationMs + 500) return "The end is after the end of the song (${formatTime(durationMs)})."
        if (endMs <= startMs) return "The end must come after the start."
        if (endMs - startMs < 1000) return "Keep at least one second of the song."
        return null
    }

    // ---- reading frames --------------------------------------------------------------------------

    private fun syncsafe(b: ByteArray, at: Int) =
        (b[at].toInt() and 0x7F shl 21) or (b[at + 1].toInt() and 0x7F shl 14) or (b[at + 2].toInt() and 0x7F shl 7) or (b[at + 3].toInt() and 0x7F)

    /** Size of the leading ID3v2 tag in bytes (0 when there is none). */
    private fun id3Size(raf: RandomAccessFile): Long {
        if (raf.length() < 10) return 0L
        val h = ByteArray(10)
        raf.seek(0); raf.readFully(h)
        if (h[0] != 'I'.code.toByte() || h[1] != 'D'.code.toByte() || h[2] != '3'.code.toByte()) return 0L
        val footer = if (h[3].toInt() == 4 && (h[5].toInt() and 0x10) != 0) 10 else 0
        return 10L + syncsafe(h, 6) + footer
    }

    private class Header(val length: Int, val samples: Int, val sampleRate: Int, val mono: Boolean, val mpeg1: Boolean)

    /** The frame header at [at], or null when these four bytes are not a Layer III header. */
    private fun header(b: java.nio.ByteBuffer, at: Int): Header? {
        if (at < 0 || at + 4 > b.limit()) return null
        val h = ((b.get(at).toInt() and 0xFF) shl 24) or ((b.get(at + 1).toInt() and 0xFF) shl 16) or ((b.get(at + 2).toInt() and 0xFF) shl 8) or (b.get(at + 3).toInt() and 0xFF)
        if ((h ushr 21) != 0x7FF) return null
        val version = (h ushr 19) and 3                          // 3 = MPEG1, 2 = MPEG2, 0 = MPEG2.5, 1 = reserved
        val layer = (h ushr 17) and 3                            // 1 = Layer III
        if (version == 1 || layer != 1) return null
        val bitrateIndex = (h ushr 12) and 15
        val rateIndex = (h ushr 10) and 3
        if (bitrateIndex == 0 || bitrateIndex == 15 || rateIndex == 3) return null
        val mpeg1 = version == 3
        val bitrate = (if (mpeg1) BITRATES_V1_L3 else BITRATES_V2_L3)[bitrateIndex] * 1000
        val rate = RATES_V1[rateIndex] / (if (version == 3) 1 else if (version == 2) 2 else 4)
        val padding = (h ushr 9) and 1
        val samples = if (mpeg1) 1152 else 576
        val length = (if (mpeg1) 144 else 72) * bitrate / rate + padding
        val mono = ((h ushr 6) and 3) == 3
        return Header(length, samples, rate, mono, mpeg1)
    }

    /** Is the frame at [at] a Xing/Info/VBRI header (not music)? */
    private fun isInfoFrame(b: java.nio.ByteBuffer, at: Int, len: Int, h: Header): Boolean {
        val side = if (h.mpeg1) (if (h.mono) 17 else 32) else (if (h.mono) 9 else 17)
        fun tag(pos: Int, s: String): Boolean {
            if (pos + 4 > at + len || pos + 4 > b.limit()) return false
            for (i in 0 until 4) if (b.get(pos + i).toInt() != s[i].code) return false
            return true
        }
        return tag(at + 4 + side, "Xing") || tag(at + 4 + side, "Info") || tag(at + 36, "VBRI")
    }

    /** Walks the file and lists its audio frames. Throws [IOException] when it is not an MP3 with usable audio. */
    @Throws(IOException::class)
    fun scan(file: File): Frames {
        RandomAccessFile(file, "r").use { raf ->
            val length = raf.length()
            val start = id3Size(raf)
            if (start >= length) throw IOException("This file has no MP3 audio that can be cut.")
            // The file is read through a memory map, so a three-hour recording does not have to fit in memory.
            val map = raf.channel.map(java.nio.channels.FileChannel.MapMode.READ_ONLY, start, length - start)
            var end = map.limit()
            if (end >= 128 && map.get(end - 128).toInt() == 'T'.code && map.get(end - 127).toInt() == 'A'.code && map.get(end - 126).toInt() == 'G'.code) end -= 128
            var offsets = LongArray(4096)
            var lengths = IntArray(4096)
            var n = 0
            var pos = 0
            var first: Header? = null
            while (pos + 4 <= end) {
                val h = header(map, pos)
                if (h == null || pos + h.length > end) { pos++; continue }
                // A real frame is followed by another frame header (or by the end of the audio): guards against false syncs.
                val next = pos + h.length
                if (next + 4 <= end && header(map, next) == null) { pos++; continue }
                if (first == null) first = h
                if (n == 0 && isInfoFrame(map, pos, h.length, h)) { pos = next; continue }
                if (h.sampleRate != first.sampleRate || h.samples != first.samples) { pos = next; continue }
                if (n == offsets.size) { offsets = offsets.copyOf(n * 2); lengths = lengths.copyOf(n * 2) }
                offsets[n] = start + pos; lengths[n] = h.length; n++
                pos = next
            }
            if (n == 0 || first == null) throw IOException("This file has no MP3 audio that can be cut.")
            return Frames(start, offsets, lengths, n, first.sampleRate, first.samples, first.mono, first.mpeg1)
        }
    }

    /** Length of the song in milliseconds, or -1 when it cannot be read as an MP3. */
    fun durationMs(file: File): Long = try { scan(file).durationMs } catch (e: Exception) { -1L }

    // ---- cutting ------------------------------------------------------------------------------------

    /** The Xing header frame that tells players how long the cut file is: same header as the audio, then zeros and the counts. */
    private fun xingFrame(model: ByteArray, h: Header, frames: Int, audioBytes: Long): ByteArray {
        val out = ByteArray(h.length)
        System.arraycopy(model, 0, out, 0, 4)
        out[1] = (out[1].toInt() or 0x01).toByte()                // protection bit = 1: no CRC after the header
        val side = if (h.mpeg1) (if (h.mono) 17 else 32) else (if (h.mono) 9 else 17)
        val p = 4 + side
        if (p + 16 > out.size) return ByteArray(0)               // a frame too small to hold it: no header, players estimate
        "Xing".toByteArray(Charsets.ISO_8859_1).copyInto(out, p)
        out[p + 7] = 3                                             // flags: frame count and byte count
        fun put(at: Int, v: Long) { out[at] = (v ushr 24).toByte(); out[at + 1] = (v ushr 16).toByte(); out[at + 2] = (v ushr 8).toByte(); out[at + 3] = v.toByte() }
        put(p + 8, frames.toLong())
        put(p + 12, audioBytes + out.size)
        return out
    }

    /**
     * Writes the part of [src] from [startMs] to [endMs] into [dst] (never touches [src]). Returns the new length in ms.
     * The caller has already checked the range with [validate].
     */
    @Throws(IOException::class)
    fun trim(src: File, dst: File, startMs: Long, endMs: Long): Long {
        val f = scan(src)
        val us = f.frameUs()
        val first = Math.min(f.count - 1, Math.max(0, Math.floor(startMs * 1000.0 / us).toInt()))
        val last = Math.min(f.count, Math.max(first + 1, Math.ceil(endMs * 1000.0 / us).toInt()))   // exclusive
        var bytes = 0L
        for (i in first until last) bytes += f.lengths[i]
        RandomAccessFile(src, "r").use { raf ->
            val model = ByteArray(4)
            raf.seek(f.offsets[first]); raf.readFully(model)
            val h = header(java.nio.ByteBuffer.wrap(model), 0) ?: throw IOException("The audio could not be read.")
            val xing = xingFrame(model, h, last - first, bytes)
            dst.outputStream().buffered().use { out ->
                if (f.audioStart > 0) {                          // the ID3 tag as it is: title, cover, source link
                    val tag = ByteArray(f.audioStart.toInt())
                    raf.seek(0); raf.readFully(tag)
                    out.write(tag)
                }
                out.write(xing)
                val buf = ByteArray(64 * 1024)
                var i = first
                while (i < last) {
                    // Frames that sit next to each other in the file are copied in one go.
                    var j = i
                    var run = f.lengths[i].toLong()
                    while (j + 1 < last && f.offsets[j + 1] == f.offsets[j] + f.lengths[j]) { j++; run += f.lengths[j] }
                    raf.seek(f.offsets[i])
                    var left = run
                    while (left > 0) {
                        val got = raf.read(buf, 0, Math.min(buf.size.toLong(), left).toInt())
                        if (got < 0) throw IOException("The song ended unexpectedly.")
                        out.write(buf, 0, got); left -= got
                    }
                    i = j + 1
                }
            }
        }
        return ((last - first) * us / 1000.0).toLong()
    }

    /**
     * Cuts [file] in place, safely: the cut copy is made and checked first, the original is only set aside when the copy is good,
     * and put back if anything goes wrong. Returns the new length in ms.
     */
    @Throws(IOException::class)
    fun trimInPlace(file: File, startMs: Long, endMs: Long): Long {
        val dir = file.absoluteFile.parentFile ?: throw IOException("The song has no folder.")
        val temp = File(dir, ".crop_" + System.nanoTime() + ".part")     // ".part": the music scan ignores it
        val aside = File(dir, ".crop_" + System.nanoTime() + ".bak")
        try {
            val ms = trim(file, temp, startMs, endMs)
            val check = durationMs(temp)
            if (check <= 0 || Math.abs(check - ms) > 200) throw IOException("The cut song could not be checked.")
            if (!file.renameTo(aside)) throw IOException("The song could not be replaced.")
            if (!temp.renameTo(file)) {
                aside.renameTo(file)
                throw IOException("The song could not be replaced.")
            }
            aside.delete()
            return ms
        } finally {
            if (temp.exists()) temp.delete()
        }
    }
}
