package com.scell.moonlight
import java.io.File
private fun check(c: Boolean, m: String) { if (!c) { println("FAIL: $m"); System.exit(1) } else println("ok - $m") }
fun main() {
    check(Mp3Trim.parseTime("01:30") == 90000L, "01:30")
    check(Mp3Trim.parseTime("1:02:03") == 3723000L, "1:02:03")
    check(Mp3Trim.parseTime("90") == 90000L, "90 seconds")
    check(Mp3Trim.parseTime("1:30.5") == 90500L, "decimal")
    check(Mp3Trim.parseTime("1:75") == null, "75 seconds rejected")
    check(Mp3Trim.parseTime("abc") == null && Mp3Trim.parseTime("") == null && Mp3Trim.parseTime("-5") == null, "garbage rejected")
    check(Mp3Trim.parseTime("1:2:3:4") == null, "too many parts")
    check(Mp3Trim.formatTime(90500) == "1:30" && Mp3Trim.formatTime(3723000) == "1:02:03" && Mp3Trim.formatTime(-5) == "0:00", "format")
    check(Mp3Trim.validate(10000, 5000, 60000) != null, "end before start")
    check(Mp3Trim.validate(70000, 80000, 60000) != null, "start after end of song")
    check(Mp3Trim.validate(0, 61000, 60000) != null, "end after song")
    check(Mp3Trim.validate(0, 60200, 60000) == null, "tiny overshoot tolerated")
    check(Mp3Trim.validate(null, 5, 60000) != null && Mp3Trim.validate(5, null, 60000) != null, "null times")
    check(Mp3Trim.validate(1000, 1500, 60000) != null, "under a second")
    check(Mp3Trim.validate(1000, 30000, 60000) == null, "valid range")
    // On a real MP3 (made by ffmpeg, path in REAL_MP3): cut to a range, in place and into a copy.
    val real = System.getenv("REAL_MP3")
    if (real != null) {
        val src = File(real)
        val total = Mp3Trim.durationMs(src)
        check(total in 4900..5200, "real file length read: $total ms")
        val dir = File(System.getProperty("java.io.tmpdir"), "mp3trim-" + System.nanoTime()).apply { mkdirs() }
        val copy = File(dir, "copy.mp3")
        val kept = Mp3Trim.trim(src, copy, 1000, 3000)
        check(Math.abs(kept - 2000) <= 60 && Math.abs(Mp3Trim.durationMs(copy) - kept) <= 5, "copy holds the range: $kept ms")
        val original = File(dir, "inplace.mp3"); src.copyTo(original)
        val got = Mp3Trim.trimInPlace(original, 500, 4500)
        check(Math.abs(got - 4000) <= 60 && Math.abs(Mp3Trim.durationMs(original) - got) <= 5, "in place keeps the range: $got ms")
        check(dir.listFiles()!!.none { it.name.startsWith(".crop_") }, "no temporary files left")
        dir.deleteRecursively()
    } else println("(REAL_MP3 not set: real-file checks skipped)")
    println("all checks passed")
}
