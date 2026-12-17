package com.scell.moonlight.player

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageInstaller
import android.net.ConnectivityManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.scell.moonlight.BuildConfig
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * In-app updater for Moonlight.
 *
 * - Live builds (`BUILD_VARIANT != "testing"`) poll `GET /repos/<repo>/releases/latest` (non-prereleases)
 *   and compare `tag_name` (e.g. `v1.22.00`) against [BuildConfig.APP_VERSION].
 * - Testing builds (`BUILD_VARIANT == "testing"`) poll `GET /repos/<repo>/releases?per_page=20`, pick the
 *   newest `testing-*` pre-release, and compare its version (or CI run number) against the installed build.
 */
object AppUpdate {
    enum class Status { IDLE, CHECKING, UP_TO_DATE, AVAILABLE, DOWNLOADING, READY, NEED_PERMISSION, INSTALLING, FAILED }

    internal class ReleaseInfo(
        val tag: String,
        val displayVersion: String,
        val url: String,
        val fileName: String,
        val size: Long,
        val sha256: String?,
    )

    internal sealed class FetchResult {
        class Found(val release: ReleaseInfo) : FetchResult()
        object UpToDate : FetchResult()
        class Error(val code: Int, val message: String) : FetchResult()
    }

    var status by mutableStateOf(Status.IDLE)
        private set
    /** What to show under the button: the new version, the download percentage or the reason for a failure. */
    var message by mutableStateOf("")
        private set
    var newVersion by mutableStateOf("")
        private set
    var percent by mutableStateOf(0)
        private set
    var auto by mutableStateOf(true)
        private set
    var extensionDownloadActive by mutableStateOf(false)
        private set

    internal val isTesting: Boolean get() = BuildConfig.BUILD_VARIANT == "testing"
    internal val appLabel: String get() = if (isTesting) "Moonlight Testing" else "Moonlight"
    internal val repo: String get() = BuildConfig.UPDATE_REPO.ifEmpty { "ScellyP/Moon-light" }

    private const val INSTALL_ACTION = "com.scell.moonlight.UPDATE_INSTALL_RESULT"
    private const val PREFS = "app_update"
    private const val LEGACY_PREFS = "updater"
    private const val CHECK_EVERY_MS = 6L * 60 * 60 * 1000
    private val VERSION_RE = Regex("^v?(\\d+)\\.(\\d+)\\.(\\d+)")
    private fun filePrefixFor(downloader: Boolean): String = when {
        isTesting && downloader -> "moonlight-testing-downloader-"
        isTesting -> "moonlight-testing-"
        downloader -> "moonlight-downloader-"
        else -> "moonlight-"
    }
    internal fun prefersDownloader(context: Context?): Boolean {
        if (context != null) {
            val sp = context.applicationContext.getSharedPreferences("moonlight_settings", Context.MODE_PRIVATE)
            if (sp.contains("preferDownloaderEdition")) return sp.getBoolean("preferDownloaderEdition", BuildConfig.HAS_DOWNLOADER)
        }
        return AppSettings.preferDownloaderEdition || BuildConfig.HAS_DOWNLOADER
    }

    private val main = Handler(Looper.getMainLooper())
    private var activity: ComponentActivity? = null
    @Volatile private var working = false
    private var pendingInstall = false
    private var apkUrl: String? = null
    private var apkName: String? = null
    private var apkSize = 0L
    private var apkSha256: String? = null

    private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private fun dir(c: Context) = File(c.cacheDir, "updates")

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
                PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                    val confirm = confirmIntent(intent)
                    try {
                        if (confirm == null) throw IllegalStateException()
                        confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        context.startActivity(confirm)
                    } catch (e: Exception) {
                        working = false
                        fail("Android's install screen could not be opened.")
                    }
                }
                PackageInstaller.STATUS_SUCCESS -> {
                    working = false
                    extensionDownloadActive = false
                    set(Status.UP_TO_DATE, "")
                }
                PackageInstaller.STATUS_FAILURE_ABORTED -> {
                    working = false
                    set(Status.READY, "Install cancelled. Tap Install to try again.")
                }
                else -> {
                    working = false
                    val text = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: ""
                    fail(if (text.isNotEmpty()) "Install failed: $text" else "Install failed.")
                }
            }
        }
    }

    /** Call once from the activity's onCreate. Checks at start (at most every 6 hours) and carries on after the permission page. */
    fun start(a: ComponentActivity) {
        activity = a
        auto = autoEnabled(a)
        ContextCompat.registerReceiver(a, receiver, IntentFilter(INSTALL_ACTION), ContextCompat.RECEIVER_NOT_EXPORTED)
        a.lifecycle.addObserver(LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME && pendingInstall && canInstall(a)) {
                pendingInstall = false
                install()
            }
            if (event == Lifecycle.Event.ON_DESTROY) {
                try { a.unregisterReceiver(receiver) } catch (_: Exception) { /* not registered */ }
                if (activity === a) activity = null
            }
        })
        Thread { cleanOldFiles(a) }.start()
        UpdateJobService.schedule(a, auto)
        if (auto && repo.isNotEmpty() && System.currentTimeMillis() - prefs(a).getLong("lastCheck", 0L) >= CHECK_EVERY_MS) {
            check(false)
        }
    }

    /** The "Update automatically" switch as stored, for code that runs without the activity. */
    fun autoEnabled(c: Context): Boolean {
        val p = prefs(c)
        if (p.contains("auto")) return p.getBoolean("auto", true)
        val legacy = c.getSharedPreferences(LEGACY_PREFS, Context.MODE_PRIVATE)
        if (legacy.contains("auto")) {
            val v = legacy.getBoolean("auto", true)
            p.edit().putBoolean("auto", v).apply()
            return v
        }
        return true
    }

    fun changeAuto(on: Boolean) {
        auto = on
        activity?.let {
            prefs(it).edit().putBoolean("auto", on).apply()
            UpdateJobService.schedule(it, on)
        }
    }

    /** [manual]: say so when nothing is found or something goes wrong; the automatic check stays quiet. */
    fun check(manual: Boolean = true) {
        val a = activity ?: return
        if (working) return
        if (repo.isEmpty()) {
            if (manual) fail("This build was not made with an update source.")
            return
        }
        working = true
        if (manual) set(Status.CHECKING, "")
        Thread {
            var downloadNext = false
            try {
                when (val result = fetchLatestUpdate(a)) {
                    is FetchResult.Error -> {
                        if (result.code == 404) prefs(a).edit().putLong("lastCheck", System.currentTimeMillis()).apply()
                        quiet(manual, result.message)
                    }
                    is FetchResult.UpToDate -> {
                        prefs(a).edit().putLong("lastCheck", System.currentTimeMillis()).apply()
                        forget()
                        set(Status.UP_TO_DATE, if (manual) "You have the latest version (${BuildConfig.APP_VERSION})." else "")
                    }
                    is FetchResult.Found -> {
                        prefs(a).edit().putLong("lastCheck", System.currentTimeMillis()).apply()
                        val rel = result.release
                        newVersion = rel.displayVersion
                        apkUrl = rel.url
                        apkName = rel.fileName
                        apkSize = rel.size
                        apkSha256 = rel.sha256
                        if (readyFile(a) != null) {
                            set(Status.READY, "${rel.displayVersion} is downloaded.")
                        } else {
                            set(Status.AVAILABLE, "${rel.displayVersion} is available.")
                            if (!manual) {
                                main.post {
                                    Toast.makeText(
                                        a,
                                        "A new $appLabel update (${rel.displayVersion}) is available (Settings > About and updates)",
                                        Toast.LENGTH_LONG,
                                    ).show()
                                }
                            }
                            downloadNext = auto && !metered(a)
                        }
                    }
                }
            } catch (e: Exception) {
                quiet(manual, "Could not reach GitHub.")
            } finally {
                working = false
            }
            if (downloadNext) download()
        }.start()
    }

    /**
     * Fetches the Downloader edition APK (including for the currently installed version), downloads it,
     * remembers `preferDownloaderEdition = true` for all future updates, and opens Android's installer.
     */
    fun installDownloaderExtension() {
        val a = activity ?: return
        if (working) return
        if (repo.isEmpty()) {
            fail("This build was not made with an update source.")
            return
        }
        extensionDownloadActive = true
        working = true
        set(Status.CHECKING, "Finding Downloader extension...")
        Thread {
            var downloadNext = false
            var installNow = false
            try {
                when (val result = fetchLatestUpdate(a, wantDownloader = true, allowSameVersion = true)) {
                    is FetchResult.Error -> {
                        extensionDownloadActive = false
                        fail(result.message)
                    }
                    is FetchResult.UpToDate -> {
                        extensionDownloadActive = false
                        fail("Could not find Downloader extension release.")
                    }
                    is FetchResult.Found -> {
                        val rel = result.release
                        newVersion = rel.displayVersion
                        apkUrl = rel.url
                        apkName = rel.fileName
                        apkSize = rel.size
                        apkSha256 = rel.sha256
                        if (readyFile(a) != null) {
                            main.post { AppSettings.changePreferDownloaderEdition(true) }
                            set(Status.READY, "Downloader extension (${rel.displayVersion}) ready to install.")
                            installNow = true
                        } else {
                            downloadNext = true
                        }
                    }
                }
            } catch (_: Exception) {
                extensionDownloadActive = false
                fail("Could not reach GitHub.")
            } finally {
                working = false
            }
            if (installNow) main.post { install() }
            else if (downloadNext) download(autoInstall = true, markDownloaderPreferred = true)
        }.start()
    }

    fun download(autoInstall: Boolean = false, markDownloaderPreferred: Boolean = false) {
        val a = activity ?: return
        val url = apkUrl
        val name = apkName
        if (working || url.isNullOrEmpty() || name == null) return
        working = true
        percent = 0
        set(Status.DOWNLOADING, "Downloading... 0%")
        val part = File(dir(a), "$name.part")
        Thread {
            var readyToInstall = false
            try {
                dir(a).mkdirs()
                dir(a).listFiles()?.forEach { if (it.name.endsWith(".part")) it.delete() }
                val conn = open(url)
                conn.readTimeout = 30000
                if (conn.responseCode != 200) {
                    conn.disconnect()
                    extensionDownloadActive = false
                    fail("The download failed (${conn.responseCode}).")
                    return@Thread
                }
                val total = if (apkSize > 0) apkSize else conn.contentLengthLong
                val sha = MessageDigest.getInstance("SHA-256")
                var written = 0L
                var shown = -1
                conn.inputStream.use { input ->
                    part.outputStream().use { out ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                            sha.update(buf, 0, n)
                            written += n
                            if (total > 0) {
                                val p = (written * 100 / total).toInt().coerceIn(0, 100)
                                if (p != shown) {
                                    shown = p
                                    percent = p
                                    set(Status.DOWNLOADING, "Downloading... $p%")
                                }
                            }
                        }
                    }
                }
                conn.disconnect()
                if (apkSize > 0 && written != apkSize) {
                    part.delete()
                    extensionDownloadActive = false
                    fail("The download was cut short. Try again.")
                    return@Thread
                }
                val expected = apkSha256
                if (expected != null && sha.digest().joinToString("") { "%02x".format(it) } != expected) {
                    part.delete()
                    extensionDownloadActive = false
                    fail("The downloaded file did not match GitHub's checksum.")
                    return@Thread
                }
                val done = File(dir(a), name)
                done.delete()
                if (!part.renameTo(done)) {
                    extensionDownloadActive = false
                    fail("The downloaded file could not be saved.")
                    return@Thread
                }
                if (markDownloaderPreferred) {
                    main.post { AppSettings.changePreferDownloaderEdition(true) }
                }
                set(Status.READY, "$newVersion is ready to install.")
                readyToInstall = autoInstall
            } catch (e: Exception) {
                part.delete()
                extensionDownloadActive = false
                fail("The download failed. Check the connection and try again.")
            } finally {
                working = false
            }
            if (readyToInstall) main.post { install() }
        }.start()
    }

    fun install() {
        val a = activity ?: return
        if (working) return
        val file = readyFile(a) ?: run { fail("The update file is missing. Download it again."); return }
        if (!canInstall(a)) {
            pendingInstall = true
            set(Status.NEED_PERMISSION, "Allow installing apps from $appLabel, then come back.")
            try {
                a.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + a.packageName)))
            } catch (e: Exception) {
                pendingInstall = false
                fail("Open Settings > Apps > $appLabel and allow installing unknown apps.")
            }
            return
        }
        working = true
        set(Status.INSTALLING, "Installing...")
        Thread {
            try {
                val installer = a.packageManager.packageInstaller
                val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
                params.setAppPackageName(a.packageName)
                params.setSize(file.length())
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
                }
                val id = installer.createSession(params)
                val session = installer.openSession(id)
                try {
                    file.inputStream().use { input ->
                        session.openWrite("moonlight.apk", 0, file.length()).use { out ->
                            input.copyTo(out)
                            session.fsync(out)
                        }
                    }
                    val intent = Intent(INSTALL_ACTION).setPackage(a.packageName)
                    var flags = PendingIntent.FLAG_UPDATE_CURRENT
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) flags = flags or PendingIntent.FLAG_MUTABLE
                    session.commit(PendingIntent.getBroadcast(a, id, intent, flags).intentSender)
                } finally {
                    session.close()
                }
            } catch (e: Exception) {
                working = false
                fail("The install could not be started.")
            }
        }.start()
    }

    // ---- shared GitHub release lookup -------------------------------------------------------------

    internal fun fetchLatestUpdate(
        context: Context? = null,
        wantDownloader: Boolean? = null,
        allowSameVersion: Boolean = false,
    ): FetchResult {
        val downloadFull = wantDownloader ?: prefersDownloader(context)
        val url = if (isTesting) {
            "https://api.github.com/repos/$repo/releases?per_page=20"
        } else {
            "https://api.github.com/repos/$repo/releases/latest"
        }
        val conn = open(url)
        conn.setRequestProperty("Accept", "application/vnd.github+json")
        val code = conn.responseCode
        if (code == 404) {
            conn.disconnect()
            return FetchResult.Error(404, "No release found at $repo. The repository must be public and have a published Release.")
        }
        if (code == 403 || code == 429) {
            conn.disconnect()
            return FetchResult.Error(code, "GitHub is limiting requests right now. Try again later.")
        }
        if (code != 200) {
            conn.disconnect()
            return FetchResult.Error(code, "GitHub answered $code.")
        }
        val body = conn.inputStream.bufferedReader().use { it.readText() }
        conn.disconnect()

        val release: JSONObject
        val tag: String
        if (isTesting) {
            val list = JSONArray(body)
            var found: JSONObject? = null
            for (i in 0 until list.length()) {
                val r = list.optJSONObject(i) ?: continue
                val t = r.optString("tag_name", "")
                if (t.startsWith("testing-") && r.optBoolean("prerelease", false)) {
                    found = r
                    break
                }
            }
            if (found == null) {
                return FetchResult.Error(404, "No testing pre-release found at $repo.")
            }
            release = found
            tag = release.optString("tag_name", "")
        } else {
            release = JSONObject(body)
            tag = release.optString("tag_name", "")
        }

        val tagVersion = if (isTesting) tag.removePrefix("testing-").replace(Regex("-\\d+$"), "") else tag
        val tagRun = if (isTesting) tag.substringAfterLast('-', "").toIntOrNull() ?: 0 else 0
        if (!allowSameVersion && !isUpdateNewer(tagVersion, tagRun)) return FetchResult.UpToDate
        if (allowSameVersion && isVersionOlder(tagVersion, tagRun)) {
            return FetchResult.Error(0, "Only an older release ($tagVersion) is published right now.")
        }

        val assets = release.optJSONArray("assets")
        val apkAssets = ArrayList<JSONObject>()
        if (assets != null) {
            for (i in 0 until assets.length()) {
                val a = assets.optJSONObject(i) ?: continue
                if (a.optString("name", "").endsWith(".apk", ignoreCase = true)) apkAssets.add(a)
            }
        }
        val apk = if (downloadFull) {
            apkAssets.firstOrNull { it.optString("name", "").contains("downloader", ignoreCase = true) }
                ?: if (allowSameVersion || apkAssets.size > 1) null else apkAssets.firstOrNull()
        } else {
            apkAssets.firstOrNull { !it.optString("name", "").contains("downloader", ignoreCase = true) }
                ?: apkAssets.firstOrNull()
        }
        if (apk == null) {
            val missingWhat = if (downloadFull) "Downloader extension APK" else "APK"
            return FetchResult.Error(0, "The newest release ($tag) has no $missingWhat attached yet. Try again in a few minutes.")
        }

        val display = when {
            isTesting && parseVersion(tagVersion) != null -> "$tagVersion (build $tagRun)"
            isTesting -> "Build $tagRun"
            else -> tagVersion
        }
        val digest = apk.optString("digest", "")
        val sha256 = if (digest.startsWith("sha256:")) digest.substring(7).lowercase() else null
        return FetchResult.Found(
            ReleaseInfo(
                tag = tag,
                displayVersion = display,
                url = apk.optString("browser_download_url", ""),
                fileName = filePrefixFor(downloadFull) + tag.removePrefix("testing-") + ".apk",
                size = apk.optLong("size", 0L),
                sha256 = sha256,
            ),
        )
    }

    internal fun parseVersion(text: String?): IntArray? {
        val m = VERSION_RE.find((text ?: "").trim()) ?: return null
        return try {
            intArrayOf(m.groupValues[1].toInt(), m.groupValues[2].toInt(), m.groupValues[3].toInt())
        } catch (_: NumberFormatException) {
            null
        }
    }

    internal fun isNewer(remote: String?, local: String?): Boolean {
        val r = parseVersion(remote) ?: return false
        val l = parseVersion(local) ?: return false
        for (i in 0..2) {
            if (r[i] != l[i]) return r[i] > l[i]
        }
        return false
    }

    private fun isUpdateNewer(tagVersion: String, tagRun: Int): Boolean {
        if (!isTesting) return isNewer(tagVersion, BuildConfig.APP_VERSION)
        return if (parseVersion(tagVersion) != null) {
            isNewer(tagVersion, BuildConfig.APP_VERSION) ||
                (tagVersion == BuildConfig.APP_VERSION && tagRun > BuildConfig.VERSION_CODE)
        } else {
            tagRun > BuildConfig.VERSION_CODE
        }
    }

    private fun isVersionOlder(tagVersion: String, tagRun: Int): Boolean {
        if (!isTesting) return isNewer(BuildConfig.APP_VERSION, tagVersion)
        return if (parseVersion(tagVersion) != null) {
            isNewer(BuildConfig.APP_VERSION, tagVersion) ||
                (tagVersion == BuildConfig.APP_VERSION && tagRun < BuildConfig.VERSION_CODE)
        } else {
            tagRun < BuildConfig.VERSION_CODE
        }
    }

    // ---- helpers ----------------------------------------------------------------------------------

    private fun canInstall(a: Context) = Build.VERSION.SDK_INT < Build.VERSION_CODES.O || a.packageManager.canRequestPackageInstalls()

    private fun metered(a: Context) = try {
        (a.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager).isActiveNetworkMetered
    } catch (_: Exception) {
        true
    }

    private fun open(url: String): HttpURLConnection = (URL(url).openConnection() as HttpURLConnection).apply {
        connectTimeout = 15000
        readTimeout = 20000
        instanceFollowRedirects = true
        setRequestProperty("User-Agent", "Moonlight-Updater")
    }

    @Suppress("DEPRECATION")
    private fun confirmIntent(i: Intent): Intent? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            i.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
        } else {
            i.getParcelableExtra(Intent.EXTRA_INTENT)
        }

    private fun forget() {
        newVersion = ""
        apkUrl = null
        apkName = null
        apkSize = 0L
        apkSha256 = null
    }

    private fun readyFile(a: Context): File? {
        val f = File(dir(a), apkName ?: return null)
        return if (f.isFile && (apkSize <= 0 || f.length() == apkSize)) f else null
    }

    private fun cleanOldFiles(a: Context) {
        try {
            dir(a).listFiles()?.forEach { f ->
                if (!f.name.endsWith(".apk") || f.name.startsWith("moonlight-compose-")) {
                    f.delete()
                    return@forEach
                }
                val stem = f.name
                    .removePrefix("moonlight-testing-downloader-")
                    .removePrefix("moonlight-testing-")
                    .removePrefix("moonlight-downloader-")
                    .removePrefix("moonlight-")
                    .removeSuffix(".apk")
                val ver = if (isTesting) stem.replace(Regex("-\\d+$"), "") else stem
                val run = if (isTesting) stem.substringAfterLast('-', "").toIntOrNull() ?: 0 else 0
                if (!isUpdateNewer(ver, run)) f.delete()
            }
        } catch (_: Exception) {
            /* a leftover file is harmless */
        }
    }

    private fun quiet(manual: Boolean, text: String) {
        if (manual) fail(text) else set(Status.IDLE, "")
    }

    private fun fail(text: String) = set(Status.FAILED, text)
    private fun set(s: Status, text: String) = main.post { status = s; message = text }.let { }
}
