package com.scell.moonlight
import com.scell.moonlight.player.ThumbnailMath as M
private fun check(c: Boolean, m: String) { if (!c) { println("FAIL: $m"); System.exit(1) } else println("ok - $m") }
fun thumbnailMathChecks() {
    // 160x90 picture, black bars top/bottom (10 rows each), busy detail in the right part of the middle.
    val w = 160; val h = 90
    val lum = IntArray(w * h) { 0 }
    for (y in 10 until 80) for (x in 0 until w) lum[y*w+x] = 128 + ((x * 7 + y * 3) % 5) // mild texture
    for (y in 10 until 80) for (x in 100 until 150) lum[y*w+x] = if ((x + y) % 2 == 0) 250 else 20 // strong detail right
    val b = M.stripBars(lum, w, h)
    check(b.top == 10 && b.bottom == 80 && b.left == 0 && b.right == w, "bars stripped: ${b.left},${b.top},${b.right},${b.bottom}")
    val d = M.detail(lum, w, b, true)
    val s = M.bestStart(d, b.height)
    check(s + b.height > 100 && s >= 60, "window covers the busy part, start=$s")
    // all dark picture: not a frame
    val dark = IntArray(w*h) { 10 }
    val bd = M.stripBars(dark, w, h)
    check(bd.width == w && bd.height == h, "all-dark kept whole")
    // flat picture -> centre
    check(M.bestStart(DoubleArray(160), 90) == 35, "flat -> centre")
    // subject at the left
    val lum2 = IntArray(w*h) { 100 }
    for (y in 0 until h) for (x in 5 until 40) lum2[y*w+x] = if ((x*y) % 3 == 0) 240 else 10
    val s2 = M.bestStart(M.detail(lum2, w, M.Box(0,0,w,h), true), h)
    check(s2 <= 20, "subject left -> start=$s2")
    // no bars on a normal picture
    val n = IntArray(w*h) { (it * 37) % 255 }
    val bn = M.stripBars(n, w, h)
    check(bn.width == w && bn.height == h, "normal picture untouched")
    // white bars left/right (portrait pillarbox)
    val pw = 90; val ph = 160
    val pb = IntArray(pw*ph) { 255 }
    for (y in 0 until ph) for (x in 15 until 75) pb[y*pw+x] = (x*11 + y*5) % 200
    val bp = M.stripBars(pb, pw, ph)
    check(bp.left == 15 && bp.right == 75, "white side bars stripped: ${bp.left}-${bp.right}")
}

fun main() { thumbnailMathChecks(); println("all checks passed") }
