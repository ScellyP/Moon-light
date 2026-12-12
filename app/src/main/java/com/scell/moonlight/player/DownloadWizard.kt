package com.scell.moonlight.player

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.scell.moonlight.SongDownloader
import com.scell.moonlight.SongNames
import org.json.JSONObject
import java.io.File

/** Answers from the downloader (status and progress of the wizard's jobs), moved onto the main thread. */
object DownloadEvents {
    private val main = Handler(Looper.getMainLooper())

    fun status(jobId: String, status: String, message: String) {
        main.post { DownloadWizard.report(jobId, status, message) }
    }

    /** [args] is the page-callback form: a quoted job id, a comma, then the JSON. */
    fun progress(args: String) {
        main.post {
            try {
                val comma = args.indexOf(", ")
                val id = args.substring(0, comma).trim().trim('"')
                DownloadWizard.progress(id, JSONObject(args.substring(comma + 2)))
            } catch (e: Exception) { /* a progress line we cannot read changes nothing */ }
        }
    }
}

class WizardItem(val url: String) {
    var state by mutableStateOf("waiting")      // waiting | downloading | ready | failed | placed | skipped
    var path by mutableStateOf("")
    var name by mutableStateOf("")
    var error by mutableStateOf("")
    var percent by mutableStateOf(-1.0)
    var eta by mutableStateOf(-1L)
    var speed by mutableStateOf("")
    var downloaded by mutableStateOf("")
    var total by mutableStateOf("")
    var jobId = ""
    /** The cut-out chosen for the cover in the naming step (a JPEG), or null for the whole thumbnail. */
    var cropped by mutableStateOf<ByteArray?>(null)
    /** Set when the video had chapters: they are waiting (cut into files) to become a playlist. */
    var chapters by mutableStateOf<ChapterPlan?>(null)
}

/** A video's chapters, downloaded and cut, waiting in the staging folder. [conflict] "changed" = a playlist from this video exists, with other chapters. */
class ChapterPlan(val dir: String, val title: String, val playlist: String, val count: Int, val conflict: String, val existing: String)

/**
 * The "Download songs" wizard of the Download tab: paste links, download each one into the staging folder, name it,
 * choose its playlist, place it. The same steps and rules as song-download.js createWizard: one download at a
 * time, the next song already downloads while the current one is named and placed, a failed song holds everything
 * back until Retry or Skip. Lives for the whole session so switching tabs does not lose it.
 */
object DownloadWizard {
    enum class Step { PASTE, DOWNLOAD, NAME, PLAYLIST, NEWPLAYLIST, CHAPTERCHOICE, PLACING, PLACEFAIL, DONE }

    private const val MAX_LINKS = 50

    var step by mutableStateOf(Step.PASTE); private set
    val items = mutableStateListOf<WizardItem>()
    var index by mutableIntStateOf(0); private set
    var message by mutableStateOf(""); private set
    var error by mutableStateOf(""); private set
    var folder by mutableStateOf(""); private set

    /** Called after a song is placed: (final path, playlist folder). */
    var onPlaced: ((String, String) -> Unit)? = null

    private var appContext: Context? = null
    private val jobs = HashMap<String, Pair<Boolean, WizardItem>>()   // id -> (isStage, item)
    private var seq = 0

    fun init(context: Context) { appContext = context.applicationContext }

    private fun downloader() = SongDownloader.getInstance(appContext!!)

    val current: WizardItem? get() = items.getOrNull(index)

    // ---- pure helpers ---------------------------------------------------------------------------

    /** Every web link in [text], without repeats, at most 50. Returns the links; "skipped" is not shown by the page either. */
    fun parseLinks(text: String): List<String> {
        val seen = LinkedHashSet<String>()
        for (piece in text.split(Regex("[\\s,]+"))) {
            if (piece.isEmpty()) continue
            if (!Regex("^https?://\\S+$", RegexOption.IGNORE_CASE).matches(piece)) continue
            seen.add(piece)
        }
        return seen.take(MAX_LINKS)
    }

    fun shortLink(url: String): String {
        val bare = url.replace(Regex("^https?://(www\\.)?", RegexOption.IGNORE_CASE), "").split('?', '#')[0].trimEnd('/')
        return if (bare.length > 48) bare.take(47) + "…" else bare
    }

    private fun stemOf(path: String) = path.substringAfterLast('/').substringAfterLast('\\').substringBeforeLast('.', path.substringAfterLast('/'))

    fun formatEta(seconds: Long): String {
        if (seconds <= 0) return "00:00"
        return "%02d:%02d".format(seconds / 60, seconds % 60)
    }

    // ---- flow -----------------------------------------------------------------------------------

    private fun reset() {
        step = Step.PASTE; items.clear(); index = 0; message = ""; error = ""; folder = ""
    }

    private fun startStage(item: WizardItem) {
        val id = "s" + (++seq)
        jobs[id] = true to item
        item.jobId = id
        item.state = "downloading"
        item.error = ""
        val ok = try { downloader().stage(id, item.url) } catch (e: Exception) { false }
        if (!ok) {
            jobs.remove(id); item.jobId = ""
            stageFailed(item, "Could not start the download")
        }
    }

    private fun pump() {
        if (jobs.values.any { it.first }) return
        val cur = current ?: return
        if (cur.state == "waiting") { startStage(cur); return }
        if (cur.state == "ready") {
            val next = items.getOrNull(index + 1)
            if (next != null && next.state == "waiting") startStage(next)
        }
    }

    private fun stageDone(item: WizardItem, path: String) {
        if (path.isEmpty()) { stageFailed(item, "The download left no file behind."); return }
        item.jobId = ""
        item.path = path
        item.name = SongNames.cleanSongName(stemOf(path))
        item.state = "ready"
        item.percent = 100.0; item.eta = 0; item.speed = ""
        if (item === current && step == Step.DOWNLOAD) step = Step.NAME
        pump()
    }

    /** The video had chapters: they are cut and waiting. Without a clash they become a playlist right away; if a playlist from this video exists (with other chapters) the user decides. */
    private fun chaptersStaged(item: WizardItem, text: String) {
        val plan = try {
            val j = JSONObject(text)
            ChapterPlan(j.getString("dir"), j.optString("title"), j.optString("playlist"), j.optInt("count"), j.optString("conflict"), j.optString("existing"))
        } catch (e: Exception) { stageFailed(item, "The chapters could not be read."); return }
        item.jobId = ""
        item.chapters = plan
        item.name = plan.playlist
        item.state = "ready"
        item.percent = 100.0; item.eta = 0; item.speed = ""
        if (item === current && step == Step.DOWNLOAD) enterChapters(item)
        pump()
    }

    private fun enterChapters(item: WizardItem) {
        val plan = item.chapters ?: return
        if (plan.conflict == "changed") step = Step.CHAPTERCHOICE else placeChapters(item, "create")
    }

    private var chapterMode = "create"

    private fun placeChapters(item: WizardItem, mode: String) {
        val plan = item.chapters ?: return
        chapterMode = mode
        val id = "p" + (++seq)
        jobs[id] = false to item
        item.jobId = id
        folder = if (mode == "update" && plan.existing.isNotEmpty()) plan.existing else plan.playlist
        step = Step.PLACING
        error = ""
        val ok = try { downloader().placeChapters(id, plan.dir, mode) } catch (e: Exception) { false }
        if (!ok) { jobs.remove(id); item.jobId = ""; placeFailed("Could not start adding the chapters") }
    }

    /** The question for a video whose chapters changed since it was downloaded: replace the old playlist's songs, or make a second playlist. */
    fun chooseChapters(update: Boolean) {
        val cur = current ?: return
        if (step != Step.CHAPTERCHOICE || cur.chapters == null) return
        placeChapters(cur, if (update) "update" else "create")
    }

    private fun stageFailed(item: WizardItem, message: String) {
        item.jobId = ""
        item.state = "failed"
        item.error = message.ifEmpty { "The download failed." }
        item.percent = -1.0; item.eta = -1; item.speed = ""
    }

    private fun startPlace(item: WizardItem) {
        val id = "p" + (++seq)
        jobs[id] = false to item
        item.jobId = id
        step = Step.PLACING
        error = ""
        val ok = try { downloader().place(id, item.path, item.name, folder) } catch (e: Exception) { false }
        if (!ok) { jobs.remove(id); item.jobId = ""; placeFailed("Could not start moving the song") }
    }

    private fun placeFailed(text: String) {
        current?.jobId = ""
        step = Step.PLACEFAIL
        error = text.ifEmpty { "The song could not be added." }
    }

    private fun placeDone(item: WizardItem, finalPath: String) {
        item.jobId = ""
        item.state = "placed"
        if (finalPath.isNotEmpty()) onPlaced?.invoke(finalPath, folder)
        advance()
    }

    private fun advance() {
        index++
        message = ""; error = ""; folder = ""
        val next = current
        step = if (next == null) Step.DONE else if (next.state == "ready") (if (next.chapters != null) Step.CHAPTERCHOICE else Step.NAME) else Step.DOWNLOAD
        if (next != null && next.state == "ready" && next.chapters != null) enterChapters(next)
        pump()
    }

    /** Step 1 to 2: the links found on the clipboard. */
    fun start(urls: List<String>): Boolean {
        if (step != Step.PASTE || urls.isEmpty()) return false
        discardStaging()
        items.clear()
        urls.forEach { items.add(WizardItem(it)) }
        index = 0; message = ""
        step = Step.DOWNLOAD
        pump()
        return true
    }

    fun pasteText(text: String) {
        PlaylistLink.find(text)?.let { url ->
            val ctx = appContext
            if (ctx != null && PlaylistLink.start(ctx, url)) showMessage("Reading the playlist...") else showMessage("Busy with another download. Try again in a moment.")
            return
        }
        val links = parseLinks(text)
        if (links.isEmpty()) { showMessage("No song link on the clipboard. Copy a link, then tap again."); return }
        start(links)
    }

    fun showMessage(text: String) { if (step == Step.PASTE) message = text }

    fun progress(id: String, d: JSONObject) {
        val item = jobs[id]?.second ?: return
        val pct = d.optDouble("percent", -1.0)
        if (pct >= 0) item.percent = maxOf(if (item.percent >= 0) item.percent else 0.0, pct)
        val eta = d.optLong("eta", -1L)
        if (eta >= 0) item.eta = eta
        d.optString("speed").takeIf { it.isNotEmpty() && it != "null" }?.let { item.speed = it }
        d.optString("downloaded").takeIf { it.isNotEmpty() && it != "null" }?.let { item.downloaded = it }
        d.optString("total").takeIf { it.isNotEmpty() && it != "null" }?.let { item.total = it }
    }

    fun report(id: String, status: String, message: String) {
        val job = jobs[id] ?: return
        if (status == "running") return
        jobs.remove(id)
        val ok = status == "done"
        if (job.first && status == "chapters") { chaptersStaged(job.second, message); return }
        if (job.first) { if (ok) stageDone(job.second, message) else stageFailed(job.second, message); return }
        if (job.second !== current) return
        if (ok) placeDone(job.second, message) else placeFailed(message)
    }

    fun retryDownload() {
        val cur = current ?: return
        if (step != Step.DOWNLOAD || cur.state != "failed") return
        cur.state = "waiting"; cur.error = ""; cur.percent = -1.0; cur.eta = -1; cur.speed = ""
        pump()
    }

    fun skip() {
        val cur = current ?: return
        if (step != Step.DOWNLOAD || cur.state != "failed") return
        cur.state = "skipped"
        advance()
    }

    /** "Don't keep this one" (it turned out to be a duplicate): throws away just this downloaded song and moves on. */
    fun dropCurrent() {
        val cur = current ?: return
        if (step != Step.NAME && step != Step.CHAPTERCHOICE) return
        try { File(cur.path).delete() } catch (e: Exception) { /* staging is cleaned up anyway */ }
        cur.chapters?.let { try { File(it.dir).deleteRecursively() } catch (e: Exception) { /* staging is cleaned up anyway */ } }
        cur.state = "skipped"
        advance()
    }

    fun rename(text: String) { if (step == Step.NAME) current?.name = text }

    /** Name to playlist; an emptied name keeps the song's own. */
    fun save() {
        val cur = current ?: return
        if (step != Step.NAME) return
        cur.name = SongNames.cleanSongName(cur.name).ifEmpty { SongNames.cleanSongName(stemOf(cur.path)) }
        step = Step.PLAYLIST
    }

    fun chooseNew() { if (step == Step.PLAYLIST) step = Step.NEWPLAYLIST }
    fun backToPlaylists() { if (step == Step.NEWPLAYLIST) step = Step.PLAYLIST }

    /** [name] "" = no playlist. A name that cleans to nothing is refused. */
    fun choose(name: String): Boolean {
        val cur = current ?: return false
        if (cur.state != "ready" || (step != Step.PLAYLIST && step != Step.NEWPLAYLIST)) return false
        val cleaned = SongNames.cleanFolder(name)
        if (name.trim().isNotEmpty() && cleaned.isEmpty()) return false
        folder = cleaned
        startPlace(cur)
        return true
    }

    fun retryPlace() {
        val cur = current
        if (step != Step.PLACEFAIL || cur == null) return
        if (cur.chapters != null) placeChapters(cur, chapterMode) else startPlace(cur)
    }
    fun backToName() {
        val cur = current ?: return
        if (step != Step.PLACEFAIL) return
        val plan = cur.chapters
        if (plan == null) { step = Step.NAME; return }
        // Chapters have no naming step: "Skip" throws them away and moves on.
        try { File(plan.dir).deleteRecursively() } catch (e: Exception) { /* staging is cleaned up anyway */ }
        cur.state = "skipped"
        advance()
    }

    /** True while the song shown is a video's chapters (they get Skip instead of Change name when adding fails). */
    val currentIsChapters: Boolean get() = current?.chapters != null

    /** The X: stop everything and delete what was staged. */
    fun leave() {
        val active = step != Step.PASTE && step != Step.DONE
        jobs.clear()
        if (active) {
            try { downloader().cancel() } catch (e: Exception) { /* the jobs end by themselves */ }
            discardStaging()
        }
        reset()
    }

    fun again() { if (step == Step.DONE) reset() }

    private fun discardStaging() {
        try { File(SongDownloader.STAGING_DIR).deleteRecursively() } catch (e: Exception) { /* nothing to delete */ }
    }
}
