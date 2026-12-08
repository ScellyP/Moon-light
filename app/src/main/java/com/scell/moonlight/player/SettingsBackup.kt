package com.scell.moonlight.player

import android.content.Context
import com.scell.moonlight.PodcastManager
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * A copy of the app's settings and of the followed podcast channels in `Moonlight/compose-settings.json`, so that
 * they survive an uninstall. It is written whenever the app goes to the background, and read back by itself on a
 * fresh install (no settings yet) or when "Restore settings and channels" is used. The ZIP backup carries it too.
 */
object SettingsBackup {
    const val FILE_NAME = "compose-settings.json"
    private const val PREFS = "moonlight_settings"
    private val file get() = File("/storage/emulated/0/Moonlight", FILE_NAME)

    /** Writes the copy (safe copy, then swapped in). Best effort: without storage access nothing happens. */
    fun write(context: Context) {
        try {
            val ctx = context.applicationContext
            val settings = JSONArray()
            for ((k, v) in ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).all) {
                if (isPrivate(k)) continue
                val o = JSONObject().put("k", k)
                when (v) {
                    is Boolean -> o.put("t", "b").put("v", v)
                    is Int -> o.put("t", "i").put("v", v)
                    is Long -> o.put("t", "l").put("v", v)
                    is Float -> o.put("t", "f").put("v", v.toDouble())
                    is String -> o.put("t", "s").put("v", v)
                    is Set<*> -> o.put("t", "set").put("v", JSONArray(v.filterIsInstance<String>()))
                    else -> continue
                }
                settings.put(o)
            }
            val channels = JSONArray()
            val list = JSONObject(PodcastManager.get(ctx).listJson()).optJSONArray("channels")
            for (i in 0 until (list?.length() ?: 0)) {
                val c = list!!.optJSONObject(i) ?: continue
                channels.put(
                    JSONObject().put("id", c.optString("id")).put("name", c.optString("name"))
                        .put("auto", c.optBoolean("auto")).put("wifi", c.optBoolean("wifi", true))
                        .put("keep", c.optInt("keep", 0)).put("speed", c.optDouble("speed", 1.0)),
                )
            }
            if (settings.length() == 0 && channels.length() == 0) return
            val root = JSONObject().put("app", "Moonlight").put("version", 1).put("settings", settings).put("channels", channels)
            val dir = file.parentFile ?: return
            if (!dir.isDirectory && !dir.mkdirs()) return
            val temp = File(dir, ".$FILE_NAME.part")
            temp.writeText(root.toString(1))
            if (!temp.renameTo(file)) { file.delete(); if (!temp.renameTo(file)) temp.delete() }
        } catch (_: Exception) { /* a missed copy is not worth a crash */ }
    }

    /** Nothing about the account goes into the copy: after a reinstall the sign-in is asked for again. */
    private fun isPrivate(key: String): Boolean {
        val k = key.lowercase()
        return k == "syncytm" || k.contains("cookie") || k.contains("token") || k.contains("account") || k.contains("login") || k.contains("signin")
    }

    private fun read(): JSONObject? = try {
        if (file.isFile && file.length() in 1..2_000_000) JSONObject(file.readText()) else null
    } catch (_: Exception) { null }

    /** Fresh install: no settings stored yet, but a copy exists. Call before [AppSettings.init]. */
    fun restoreIfFresh(context: Context) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (prefs.all.isNotEmpty()) return
        applySettings(context, read() ?: return)
    }

    /** Fresh install: the channels come back once the app is up (they need the network). Only when none are followed. */
    fun restoreChannelsIfFresh(context: Context) {
        val root = read() ?: return
        Thread { try { applyChannels(context.applicationContext, root, onlyIfNone = true) } catch (_: Exception) {} }.start()
    }

    /** The button in Settings. Returns a sentence saying what happened (call off the main thread: it uses the network). */
    fun restoreNow(context: Context): String {
        val root = read() ?: return "No saved settings found in the Moonlight folder."
        applySettings(context, root)
        AppSettings.reload(context)
        val added = applyChannels(context.applicationContext, root, onlyIfNone = false)
        PodcastHub.refresh()
        return "Settings restored" + if (added > 0) " and $added channels followed again." else "."
    }

    private fun applySettings(context: Context, root: JSONObject) {
        val ed = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
        val arr = root.optJSONArray("settings") ?: return
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val k = o.optString("k")
            if (k.isEmpty()) continue
            if (isPrivate(k)) continue
            when (o.optString("t")) {
                "b" -> ed.putBoolean(k, o.optBoolean("v"))
                "i" -> ed.putInt(k, o.optInt("v"))
                "l" -> ed.putLong(k, o.optLong("v"))
                "f" -> ed.putFloat(k, o.optDouble("v").toFloat())
                "s" -> ed.putString(k, o.optString("v"))
                "set" -> {
                    val a = o.optJSONArray("v") ?: continue
                    ed.putStringSet(k, (0 until a.length()).map { a.optString(it) }.toSet())
                }
            }
        }
        ed.apply()
    }

    /** Follows the saved channels that are not followed yet and sets their options. Returns how many were added. */
    private fun applyChannels(context: Context, root: JSONObject, onlyIfNone: Boolean): Int {
        val saved = root.optJSONArray("channels") ?: return 0
        val manager = PodcastManager.get(context)
        val have = JSONObject(manager.listJson()).optJSONArray("channels")
        val haveIds = (0 until (have?.length() ?: 0)).map { have!!.optJSONObject(it)?.optString("id").orEmpty() }.toSet()
        if (onlyIfNone && haveIds.isNotEmpty()) return 0
        var added = 0
        for (i in 0 until saved.length()) {
            val c = saved.optJSONObject(i) ?: continue
            val id = c.optString("id")
            if (id.isEmpty()) continue
            if (id !in haveIds) {
                if (manager.addChannel("https://www.youtube.com/channel/$id") != null) continue
                added++
            }
            manager.setAutoDownload(id, c.optBoolean("auto"))
            manager.setWifiOnly(id, c.optBoolean("wifi", true))
            manager.setKeep(id, c.optInt("keep", 0))
            manager.setSpeed(id, c.optDouble("speed", 1.0))
        }
        return added
    }
}
