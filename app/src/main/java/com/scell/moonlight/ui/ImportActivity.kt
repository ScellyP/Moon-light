package com.scell.moonlight.ui

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import com.scell.moonlight.player.MoonlightFile

/**
 * Opens a .moonlight file from anywhere (a file manager, WhatsApp, a download). It has no screen of its own: it reads the
 * file, and when it really is a Moonlight playlist hands it to the app, which downloads it. The file is judged by its
 * contents, so a ".bin" copy made by WhatsApp works too.
 */
class ImportActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val uri: Uri? = intent.data
            ?: (if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                else @Suppress("DEPRECATION") intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM))
            ?: intent.clipData?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.uri
        if (uri == null) { finish(); return }
        val app = applicationContext
        Thread {
            val parsed = MoonlightFile.readUri(app, uri)
            runOnUiThread {
                if (parsed == null) {
                    Toast.makeText(this, "That is not a Moonlight playlist file", Toast.LENGTH_LONG).show()
                } else {
                    MoonlightFile.pending = parsed
                    startActivity(Intent(this, ComposeActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
                }
                finish()
            }
        }.start()
    }
}
