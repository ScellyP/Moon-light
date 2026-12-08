package com.scell.moonlight.ui

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter

/**
 * Development aid for the migration: if the native UI crashes, the next launch shows the stack trace on a
 * plain-views screen (no Compose, so it works even when Compose is what broke) with a Copy button.
 * Remove together with the "Open classic UI" button at the end of the migration.
 */
object CrashReporter {
    private const val FILE = "last_crash.txt"

    fun install(context: Context) {
        val app = context.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            try {
                val sw = StringWriter()
                throwable.printStackTrace(PrintWriter(sw))
                File(app.filesDir, FILE).writeText("Thread: ${thread.name}\n\n$sw")
            } catch (e: Exception) {
                // Nothing more can be done while crashing.
            }
            previous?.uncaughtException(thread, throwable)
        }
    }

    fun pending(context: Context): String? {
        val f = File(context.applicationContext.filesDir, FILE)
        return try { if (f.isFile) f.readText() else null } catch (e: Exception) { null }
    }

    fun clear(context: Context) {
        try { File(context.applicationContext.filesDir, FILE).delete() } catch (e: Exception) { /* ignore */ }
    }

    /** Shows [report] with Copy and Continue buttons. Continue deletes the report and restarts the screen. */
    fun show(activity: Activity, report: String) {
        val pad = (16 * activity.resources.displayMetrics.density).toInt()
        val title = TextView(activity).apply {
            text = "Moonlight crashed last time"
            textSize = 18f
            setTextColor(Color.WHITE)
            setTypeface(typeface, Typeface.BOLD)
        }
        val body = TextView(activity).apply {
            text = report
            textSize = 11f
            setTextColor(Color.LTGRAY)
            typeface = Typeface.MONOSPACE
            setTextIsSelectable(true)
        }
        val copy = Button(activity).apply {
            text = "Copy"
            setOnClickListener {
                val cm = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("crash", report))
            }
        }
        val go = Button(activity).apply {
            text = "Continue"
            setOnClickListener {
                clear(activity)
                activity.recreate()
            }
        }
        val buttons = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(copy)
            addView(go)
        }
        val column = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad * 3, pad, pad)
            addView(title)
            addView(buttons)
            addView(body)
        }
        activity.setContentView(
            ScrollView(activity).apply {
                setBackgroundColor(Color.BLACK)
                addView(column, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            }
        )
    }
}
