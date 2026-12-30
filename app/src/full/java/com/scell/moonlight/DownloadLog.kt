package com.scell.moonlight

import com.scell.moonlight.player.AppSettings
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Appends download failures (including timeouts and hangs) to a plain-text log file in the
 * Moonlight folder, together with the yt-dlp output that led to them, so a failure that only
 * happened once on a device can be looked at later. Gated by "Log failed downloads" in
 * Settings > Downloads (off by default): when it is off, [record] does nothing at all. Never
 * throws: a logging problem must never turn a reported failure into a crash.
 */
object DownloadLog {
    private const val LOG_FILE = "/storage/emulated/0/Moonlight/download-errors.log"
    // Once the log passes this size, it is trimmed back down to half: old lines (the start of the
    // file) are dropped. Keeps the file from growing forever on a phone that fails a lot.
    private const val MAX_BYTES = 512 * 1024L
    private val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
    private val lock = Any()

    /**
     * [jobId] and [url] identify the job; [stage] is where it failed ("details", "download",
     * "stream"); [output], when given, is the yt-dlp output lines that took place before the
     * failure (see [OutputBuffer]) and are written indented under the error line. Does nothing
     * unless the "Log failed downloads" setting is on.
     */
    fun record(jobId: String, stage: String, url: String, message: String, output: List<String> = emptyList()) {
        if (!AppSettings.logDownloads) return
        try {
            synchronized(lock) {
                val file = File(LOG_FILE)
                file.parentFile?.mkdirs()
                trimIfLarge(file)
                val header = "[${stamp.format(Date())}] $stage job=$jobId url=$url :: $message\n"
                val body = if (output.isEmpty()) "" else
                    output.joinToString(separator = "\n", postfix = "\n") { "    | $it" }
                file.appendText(header + body)
            }
        } catch (e: Exception) {
            // A failure writing the log is not itself worth logging: nowhere safe left to put it.
        }
    }

    private fun trimIfLarge(file: File) {
        if (!file.exists() || file.length() <= MAX_BYTES) return
        try {
            val text = file.readText()
            file.writeText(text.substring(text.length / 2))
        } catch (e: Exception) {
            // Leave the file as it is rather than risk losing it entirely.
        }
    }

    /**
     * Keeps only the last [maxLines] lines of yt-dlp output for one job, so a long download's
     * chatter does not blow up memory or the log file; only the tail (closest to the failure)
     * is useful for working out what went wrong. Not synchronized: each job uses its own
     * instance from a single thread (the pool thread running that job).
     */
    class OutputBuffer(private val maxLines: Int = 200) {
        private val lines = ArrayDeque<String>()
        fun add(line: String?) {
            if (line.isNullOrEmpty()) return
            lines.addLast(line)
            while (lines.size > maxLines) lines.removeFirst()
        }
        fun snapshot(): List<String> = lines.toList()
    }
}
