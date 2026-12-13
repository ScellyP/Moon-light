package com.scell.moonlight.player

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * Makes a cover fit its (square) box without stretching: frame bars are cut off and, when the picture is not square, the
 * square is placed where the picture has the most detail (smart crop), falling back to the centre when that cannot be
 * worked out. The picture inside the song file is never changed: the fitted copy is only what Moonlight shows, and it is
 * kept in the app's cache so a cover is worked out once.
 */
object ThumbnailFit {
    private const val MAX_PX = 512
    private const val SMALL = 96            // the picture is looked at in miniature to find the subject

    /** Bumped when the fitting rules change: older copies are then made again. */
    private const val RULES = 1
    private var cacheDir: File? = null

    fun init(dir: File) { cacheDir = File(dir, "thumbs-v$RULES").also { it.mkdirs() } }

    /** A copy that fits, or null when [src] already does (square, no frame). Never throws. */
    fun fit(src: Bitmap): Bitmap? = try { fitOrThrow(src) } catch (e: Throwable) { centreOnly(src) }

    private fun fitOrThrow(src: Bitmap): Bitmap? {
        val w = src.width; val h = src.height
        if (w < 8 || h < 8) return null
        // Look at it in miniature.
        val k = Math.max(w, h).toFloat() / SMALL
        val sw = Math.max(8, Math.round(w / Math.max(k, 1f))); val sh = Math.max(8, Math.round(h / Math.max(k, 1f)))
        val small = Bitmap.createScaledBitmap(src, sw, sh, true)
        val px = IntArray(sw * sh)
        small.getPixels(px, 0, sw, 0, 0, sw, sh)
        if (small !== src) small.recycle()
        val lum = IntArray(px.size) { i ->
            val c = px[i]
            val a = (c ushr 24) and 0xFF
            val r = (c shr 16) and 0xFF; val g = (c shr 8) and 0xFF; val b = c and 0xFF
            val y = (299 * r + 587 * g + 114 * b) / 1000
            if (a < 255) (y * a + 255 * (255 - a)) / 255 else y         // see-through parts count as white
        }
        // 1. Frame bars off.
        val box = ThumbnailMath.stripBars(lum, sw, sh)
        // 2. The square, in miniature coordinates.
        val side: Int; var x0 = box.left; var y0 = box.top
        val tall = box.height > box.width
        if (Math.abs(box.width - box.height) <= Math.max(1, Math.round(0.03f * Math.max(box.width, box.height)))) {
            side = Math.min(box.width, box.height)
        } else {
            side = Math.min(box.width, box.height)
            val detail = ThumbnailMath.detail(lum, sw, box, alongX = !tall)
            val start = ThumbnailMath.bestStart(detail, side)
            if (tall) y0 = box.top + start else x0 = box.left + start
        }
        val whole = box.left == 0 && box.top == 0 && box.right == sw && box.bottom == sh
        val nearSquare = Math.abs(sw - sh) <= Math.max(1, Math.round(0.03f * Math.max(sw, sh)))
        if (whole && nearSquare) return null             // already fits: nothing to make
        // 3. Back to the real picture.
        val fx = w.toFloat() / sw; val fy = h.toFloat() / sh
        var rx = Math.round(x0 * fx); var ry = Math.round(y0 * fy)
        val rw = Math.round(side * fx); val rh = Math.round(side * fy)
        val s = Math.max(1, Math.min(rw, rh))                       // a true square, whatever the rounding did
        rx = rx.coerceIn(0, w - s); ry = ry.coerceIn(0, h - s)
        val out = Bitmap.createBitmap(src, rx, ry, s, s)
        return if (s > MAX_PX) Bitmap.createScaledBitmap(out, MAX_PX, MAX_PX, true).also { if (it !== out) out.recycle() } else out
    }

    /** The plain centre square: used when the smarter way failed. */
    private fun centreOnly(src: Bitmap): Bitmap? = try {
        val w = src.width; val h = src.height
        if (w == h || w < 2 || h < 2) null else {
            val s = Math.min(w, h)
            Bitmap.createBitmap(src, (w - s) / 2, (h - s) / 2, s, s)
        }
    } catch (e: Throwable) { null }

    /** JPEG bytes of a cover made to fit; [bytes] itself when it fits already (or cannot be read). */
    fun fitBytes(bytes: ByteArray): ByteArray {
        return try {
            val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return bytes
            val fitted = fit(bmp) ?: return bytes
            val out = ByteArrayOutputStream()
            fitted.compress(Bitmap.CompressFormat.JPEG, 90, out)
            out.toByteArray()
        } catch (e: Throwable) { bytes }
    }

    // ---- the fitted copies kept between runs -------------------------------------------------------------

    private fun cacheFile(source: File): File? {
        val dir = cacheDir ?: return null
        val key = Integer.toHexString(source.absolutePath.hashCode()) + "-" + source.length() + "-" + source.lastModified()
        return File(dir, "$key.jpg")
    }

    /** The fitted copy made earlier for this song file, if the file has not changed since. */
    fun cached(source: File): ByteArray? = try { cacheFile(source)?.takeIf { it.isFile && it.length() > 0 }?.readBytes() } catch (e: Exception) { null }

    /** True when this song file's cover was already looked at (a fitted copy was made, or it needed none). */
    fun checked(source: File): Boolean = try {
        val f = cacheFile(source)
        f != null && (f.isFile || File(f.parentFile, f.name.removeSuffix(".jpg") + ".ok").isFile)
    } catch (e: Exception) { false }

    /** Notes that the cover of [source] fits as it is, so it is not looked at again. */
    fun rememberFits(source: File) {
        try {
            val f = cacheFile(source) ?: return
            File(f.parentFile, f.name.removeSuffix(".jpg") + ".ok").writeBytes(ByteArray(0))
        } catch (e: Exception) { /* it is only a shortcut */ }
    }

    fun remember(source: File, jpeg: ByteArray) {
        try {
            val f = cacheFile(source) ?: return
            val prefix = Integer.toHexString(source.absolutePath.hashCode()) + "-"
            f.parentFile?.listFiles { x -> x.name.startsWith(prefix) }?.forEach { it.delete() }        // older copies and notes of this song
            f.writeBytes(jpeg)
        } catch (e: Exception) { /* it is only a shortcut */ }
    }
}
