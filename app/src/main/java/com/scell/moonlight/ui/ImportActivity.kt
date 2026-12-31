package com.scell.moonlight.ui

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import com.scell.moonlight.player.AudioImport
import com.scell.moonlight.player.MoonlightFile

/**
 * Opens a file from anywhere (a file manager, WhatsApp, a download) that was shared/opened into
 * Moonlight: a .moonlight playlist, or a song file (mp3 and the other formats SongLibrary already
 * scans for - see AudioImport). It has no screen of its own. A song is judged mostly by MIME type
 * (reliable for a direct file share) with a filename-extension fallback; anything else is tried as
 * a .moonlight playlist, judged by its contents so a ".bin" copy made by WhatsApp still works.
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
        val mimeType = intent.type
        Thread {
            val audio = AudioImport.importFrom(app, uri, mimeType)
            if (audio != null) {
                runOnUiThread {
                    Toast.makeText(this, audio.message, Toast.LENGTH_LONG).show()
                    startActivity(Intent(this, ComposeActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
                    finish()
                }
                return@Thread
            }
            val parsed = MoonlightFile.readUri(app, uri)
            runOnUiThread {
                if (parsed == null) {
                    Toast.makeText(this, "That is not a Moonlight playlist or a song file", Toast.LENGTH_LONG).show()
                } else {
                    MoonlightFile.pending = parsed
                    startActivity(Intent(this, ComposeActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
                }
                finish()
            }
        }.start()
    }
}
