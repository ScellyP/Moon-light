package com.scell.moonlight
import java.io.File
private fun check(c: Boolean, m: String) { if (!c) { println("FAIL: $m"); System.exit(1) } else println("ok - $m") }
fun main() {
    val root = File(System.getProperty("java.io.tmpdir"), "undo-" + System.nanoTime()).apply { mkdirs() }
    var clock = 1_000_000L
    val undo = TrimUndo(File(root, ".undo")) { clock }
    val song = File(root, "Song.mp3"); song.writeBytes(ByteArray(5000) { (it % 251).toByte() })
    val original = song.readBytes()
    check(undo.info(song) == null, "nothing to undo at first")
    check(undo.keep(song, 1000, 9000), "a copy is kept")
    song.writeBytes(ByteArray(100) { 7 })                       // the cut song
    val info = undo.info(song)
    check(info != null && info.rangeStartMs == 1000L && info.rangeEndMs == 9000L, "range remembered")
    val back = undo.restore(song)
    check(song.readBytes().contentEquals(original), "original is back, byte for byte")
    check(back.rangeStartMs == 1000L && undo.info(song) == null, "the kept copy is used up")
    check(root.listFiles()!!.none { it.name.startsWith(".undo_") }, "no temporary files in the song folder")
    // expiry
    undo.keep(song); clock += TrimUndo.KEEP_MS + 1
    check(undo.info(song) == null, "a copy older than a week is gone")
    undo.prune()
    check((File(root, ".undo").listFiles() ?: emptyArray()).isEmpty(), "prune cleaned the folder")
    // a newer trim replaces the older copy
    undo.keep(song); song.writeBytes(ByteArray(50) { 1 }); undo.keep(song)
    song.writeBytes(ByteArray(10))
    undo.restore(song)
    check(song.length() == 50L, "the newest copy wins")
    // restore with no copy fails cleanly
    var failed = false
    try { undo.restore(song) } catch (e: java.io.IOException) { failed = true }
    check(failed && song.length() == 50L, "undo with nothing kept fails and leaves the song alone")
    root.deleteRecursively()
    println("all checks passed")
}
