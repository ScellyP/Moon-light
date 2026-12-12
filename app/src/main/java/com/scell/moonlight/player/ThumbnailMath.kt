package com.scell.moonlight.player

/**
 * The arithmetic behind [ThumbnailFit], on plain brightness values (0..255) so it can be tested on a JVM:
 * finding picture-frame bars (the black or white stripes a 16:9 video thumbnail often carries) and choosing where a square
 * window goes so that the busiest part of the picture (the subject) stays inside it.
 */
object ThumbnailMath {
    /** The part of a picture worth keeping: [left, right) x [top, bottom). */
    class Box(val left: Int, val top: Int, val right: Int, val bottom: Int) {
        val width get() = right - left
        val height get() = bottom - top
    }

    /** A line of pixels that is one flat black or white colour: part of a frame, not of the picture. */
    private fun isBar(line: IntArray): Boolean {
        var lo = 255; var hi = 0; var sum = 0L
        for (v in line) { if (v < lo) lo = v; if (v > hi) hi = v; sum += v }
        if (hi - lo > 12) return false
        val mean = sum / line.size
        return mean <= 28 || mean >= 228
    }

    /**
     * Strips flat black/white bars from the four sides of a [w]x[h] picture ([lum] row by row). A bar must be at least 3% of
     * the side to count, and at least 45% of the picture must remain, otherwise the whole picture is kept (a dark or white
     * cover is not a frame).
     */
    fun stripBars(lum: IntArray, w: Int, h: Int): Box {
        val whole = Box(0, 0, w, h)
        if (w < 8 || h < 8 || lum.size < w * h) return whole
        fun row(y: Int) = IntArray(w) { x -> lum[y * w + x] }
        fun col(x: Int) = IntArray(h) { y -> lum[y * w + x] }
        var top = 0; while (top < h - 1 && isBar(row(top))) top++
        var bottom = h; while (bottom > top + 1 && isBar(row(bottom - 1))) bottom--
        var left = 0; while (left < w - 1 && isBar(col(left))) left++
        var right = w; while (right > left + 1 && isBar(col(right - 1))) right--
        val minH = Math.ceil(h * 0.03).toInt(); val minW = Math.ceil(w * 0.03).toInt()
        val t = if (top >= minH) top else 0
        val b = if (h - bottom >= minH) bottom else h
        val l = if (left >= minW) left else 0
        val r = if (w - right >= minW) right else w
        val kept = Box(l, t, r, b)
        if (kept.width < 4 || kept.height < 4) return whole
        if (kept.width.toLong() * kept.height < 0.45 * w * h) return whole
        return kept
    }

    /** How much detail each line of the box holds: per column (when [alongX]) or per row, summed brightness changes. */
    fun detail(lum: IntArray, w: Int, box: Box, alongX: Boolean): DoubleArray {
        val n = if (alongX) box.width else box.height
        val out = DoubleArray(n)
        for (y in box.top until box.bottom) for (x in box.left until box.right) {
            val v = lum[y * w + x]
            val dx = if (x + 1 < box.right) Math.abs(v - lum[y * w + x + 1]) else 0
            val dy = if (y + 1 < box.bottom) Math.abs(v - lum[(y + 1) * w + x]) else 0
            out[if (alongX) x - box.left else y - box.top] += (dx + dy).toDouble()
        }
        return out
    }

    /**
     * Where a window of [window] lines starts so that it holds the most [detail]. The middle is slightly preferred (a subject
     * is usually near it), and a picture with no detail at all gets the plain centre.
     */
    fun bestStart(detail: DoubleArray, window: Int): Int {
        val n = detail.size
        if (window >= n) return 0
        val centre = (n - window) / 2
        val total = detail.sum()
        if (total <= 0.0) return centre
        val prefix = DoubleArray(n + 1)
        for (i in 0 until n) prefix[i + 1] = prefix[i] + detail[i]
        var best = centre; var bestScore = -1.0
        val half = Math.max(1.0, (n - window) / 2.0)
        for (s in 0..(n - window)) {
            val inside = prefix[s + window] - prefix[s]
            val away = Math.abs(s - centre) / half                 // 0 at the centre .. 1 at either end
            val score = inside * (1.0 - 0.15 * away)
            if (score > bestScore + 1e-9) { bestScore = score; best = s }
        }
        return best
    }
}
