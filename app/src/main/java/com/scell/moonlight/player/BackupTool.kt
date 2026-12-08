package com.scell.moonlight.player

import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.scell.moonlight.SongBackup
import org.json.JSONArray
import org.json.JSONObject

/**
 * Backup and restore of the music: a ZIP in the Downloads folder with the songs, playlists, covers and settings of the
 * classic app (the work is done by [SongBackup], which the page used to drive over the JS bridge).
 */
object BackupTool {
    class Info(val name: String, val path: String, val size: Long, val modified: Long)

    var busy by mutableStateOf(false)
        private set
    /** What to show: progress while working, the outcome afterwards. */
    var message by mutableStateOf("")
        private set

    private val main = Handler(Looper.getMainLooper())

    fun list(): List<Info> = try {
        val arr = JSONArray(SongBackup().listBackups())
        (0 until arr.length()).map {
            val o: JSONObject = arr.getJSONObject(it)
            Info(o.optString("name"), o.optString("path"), o.optLong("size"), o.optLong("lastModified"))
        }
    } catch (e: Exception) { emptyList() }

    fun create(onDone: () -> Unit = {}) {
        if (busy) return
        busy = true
        message = "Starting the backup..."
        Thread {
            val res = try {
                SongBackup().createBackup(onProgress = { pct, item, _ -> main.post { message = "Backing up... $pct% $item" } })
            } catch (e: Exception) { SongBackup.BackupResult(false, error = e.message ?: "Backup failed") }
            main.post {
                busy = false
                message = if (res.success) "Saved ${res.songCount} songs and ${res.playlistCount} playlists to ${res.path}"
                else "Backup failed: ${res.error}"
                onDone()
            }
        }.start()
    }

    fun restore(path: String, onDone: () -> Unit = {}) {
        if (busy) return
        busy = true
        message = "Starting the restore..."
        Thread {
            val res = try {
                SongBackup().restoreBackup(java.io.File(path), onProgress = { pct, item, _ -> main.post { message = "Restoring... $pct% $item" } })
            } catch (e: Exception) { SongBackup.RestoreResult(false, error = e.message ?: "Restore failed") }
            main.post {
                busy = false
                message = if (res.success) "Restored ${res.restoredSongs} songs and ${res.restoredPlaylists} playlists."
                else "Restore failed: ${res.error}"
                onDone()
            }
        }.start()
    }
}
