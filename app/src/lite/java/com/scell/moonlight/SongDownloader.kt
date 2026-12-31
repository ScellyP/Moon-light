package com.scell.moonlight

import android.content.Context

/**
 * Lightweight stub of [SongDownloader] used in the default `lite` build (no bundled yt-dlp / FFmpeg).
 *
 * When the user chooses to install the Downloader extension in Settings → Downloads, the app downloads
 * and installs the `full` edition APK in-place, replacing this stub with the real downloader engine.
 */
class SongDownloader private constructor(
    @Suppress("UNUSED_PARAMETER") private val appContext: Context,
) {
    companion object {
        @Volatile private var instance: SongDownloader? = null

        fun getInstance(context: Context): SongDownloader {
            return instance ?: synchronized(this) {
                instance ?: SongDownloader(context.applicationContext).also { instance = it }
            }
        }

        const val STAGING_DIR = "/storage/emulated/0/Moonlight/Songs/.staging"
        const val COOKIES_FILE = "/storage/emulated/0/Moonlight/cookies.txt"
        const val FALLBACK_CLIENTS = "youtube:player_client=default,web_embedded,android_vr"
        const val AUDIO_QUALITY = "160K"
        const val PODCAST_AUDIO_QUALITY = "96K"
        const val PODCAST_MAX_FILESIZE = "400m"
        const val AUDIO_DIR = "/storage/emulated/0/Novel/Audio"
        private const val NOT_INSTALLED = "Downloader extension is not installed. Enable it in Settings → Downloads."

        fun isBotCheck(@Suppress("UNUSED_PARAMETER") message: String?): Boolean = false

        fun needsAccount(@Suppress("UNUSED_PARAMETER") message: String?): Boolean = false

        fun isStagedPath(@Suppress("UNUSED_PARAMETER") path: String?): Boolean = false
    }

    fun attach(
        @Suppress("UNUSED_PARAMETER") library: () -> SongLibrary,
        @Suppress("UNUSED_PARAMETER") onStatus: (String, String, String) -> Unit,
        @Suppress("UNUSED_PARAMETER") onPage: (String, String) -> Unit,
    ) {}

    fun detach() {}

    fun shouldKeepAliveOnDestroy(): Boolean = false

    fun consumeSyncStateJson(): String = """{"active":[],"results":[],"cancelled":false}"""

    fun setBackgroundDownloadsEnabled(@Suppress("UNUSED_PARAMETER") enabled: Boolean) {}

    fun warmUp() {}

    fun checkAndUpdateYtDlp(onResult: (Boolean, String) -> Unit) {
        onResult(false, NOT_INSTALLED)
    }

    fun release() {}

    fun isBusy(): Boolean = false

    fun isDownloading(): Boolean = false

    fun stage(@Suppress("UNUSED_PARAMETER") jobId: String, @Suppress("UNUSED_PARAMETER") url: String): Boolean = false

    fun place(
        @Suppress("UNUSED_PARAMETER") jobId: String,
        @Suppress("UNUSED_PARAMETER") path: String,
        @Suppress("UNUSED_PARAMETER") name: String,
        @Suppress("UNUSED_PARAMETER") folder: String,
    ): Boolean = false

    fun placeChapters(
        @Suppress("UNUSED_PARAMETER") jobId: String,
        @Suppress("UNUSED_PARAMETER") dir: String,
        @Suppress("UNUSED_PARAMETER") mode: String,
    ): Boolean = false

    fun stageNative(
        @Suppress("UNUSED_PARAMETER") jobId: String,
        @Suppress("UNUSED_PARAMETER") url: String,
        onResult: (status: String, message: String) -> Unit,
    ): Boolean {
        onResult("failed", NOT_INSTALLED)
        return true
    }

    fun placePodcastNative(
        @Suppress("UNUSED_PARAMETER") jobId: String,
        @Suppress("UNUSED_PARAMETER") path: String,
        @Suppress("UNUSED_PARAMETER") destDir: String,
        @Suppress("UNUSED_PARAMETER") idTag: String,
        onResult: (status: String, message: String) -> Unit,
    ): Boolean {
        onResult("failed", NOT_INSTALLED)
        return true
    }

    fun cancelBulkDownload(@Suppress("UNUSED_PARAMETER") jobId: String): Boolean = false

    fun bulkEdit(
        @Suppress("UNUSED_PARAMETER") batchId: String,
        @Suppress("UNUSED_PARAMETER") index: Int,
        @Suppress("UNUSED_PARAMETER") name: String,
        @Suppress("UNUSED_PARAMETER") x: Float,
        @Suppress("UNUSED_PARAMETER") y: Float,
        @Suppress("UNUSED_PARAMETER") size: Float,
    ): Boolean = false

    fun bulkStateJson(): String = "[]"

    fun clearFinishedBulk() {}

    fun startBulkDownload(
        @Suppress("UNUSED_PARAMETER") tracksJson: String,
        @Suppress("UNUSED_PARAMETER") folder: String,
        @Suppress("UNUSED_PARAMETER") jobId: String,
    ): Boolean = false

    fun fetchPlaylistInfo(@Suppress("UNUSED_PARAMETER") jobId: String, @Suppress("UNUSED_PARAMETER") url: String): Boolean = false

    fun stagedLengthMs(@Suppress("UNUSED_PARAMETER") path: String): Long = -1L

    fun trimStaged(
        @Suppress("UNUSED_PARAMETER") path: String,
        @Suppress("UNUSED_PARAMETER") startMs: Long,
        @Suppress("UNUSED_PARAMETER") endMs: Long,
    ): String? = null

    fun setCrop(
        @Suppress("UNUSED_PARAMETER") path: String,
        @Suppress("UNUSED_PARAMETER") x: Float,
        @Suppress("UNUSED_PARAMETER") y: Float,
        @Suppress("UNUSED_PARAMETER") size: Float,
    ): Boolean = false

    fun cancelJob(@Suppress("UNUSED_PARAMETER") jobId: String) {}

    fun cancel() {}

    fun updatePlaylistProgress(
        @Suppress("UNUSED_PARAMETER") title: String,
        @Suppress("UNUSED_PARAMETER") done: Int,
        @Suppress("UNUSED_PARAMETER") total: Int,
    ) {}

    fun resolveStreamUrl(@Suppress("UNUSED_PARAMETER") videoId: String): String? = null
}
