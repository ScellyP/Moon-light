package com.scell.moonlight
private fun check(c: Boolean, m: String) { if (!c) { println("FAIL: $m"); System.exit(1) } else println("ok - $m") }
fun main() {
    val j = """{"title":" Story ","duration":600.0,"chapters":[{"start_time":0,"end_time":120.5,"title":"Intro"},{"start_time":120.5,"end_time":300,"title":"Part 1"},{"start_time":300,"end_time":600,"title":""}]}"""
    val info = Chapters.parse(j)!!
    check(info.videoTitle == "Story" && info.chapters.size == 3, "three chapters, trimmed title")
    check(info.chapters[0].startMs == 0L && info.chapters[0].endMs == 120500L, "times in ms")
    check(info.chapters[2].title == "Chapter 3", "blank title gets a number")
    check(Chapters.parse("""{"title":"x","chapters":[{"start_time":0,"end_time":10,"title":"only"}]}""") == null, "one chapter is not enough")
    check(Chapters.parse("""{"title":"x"}""") == null && Chapters.parse("not json") == null && Chapters.parse("""{"chapters":null}""") == null, "no chapters / bad json")
    val noEnd = Chapters.parse("""{"title":"x","duration":100,"chapters":[{"start_time":0,"title":"a"},{"start_time":40,"title":"b"}]}""")!!
    check(noEnd.chapters[0].endMs == 40000L && noEnd.chapters[1].endMs == 100000L, "missing end: next start / video end")
    val bad = Chapters.parse("""{"title":"x","chapters":[{"start_time":0,"end_time":0,"title":"zero"},{"start_time":5,"end_time":20,"title":"a"},{"start_time":20,"end_time":30,"title":"b"},{"start_time":-3,"end_time":4,"title":"neg"}]}""")!!
    check(bad.chapters.size == 3 && bad.chapters[0].endMs == 5000L, "an unusable end runs to the next chapter; a negative start is dropped")
    check(info.signature == Chapters.parse(j)!!.signature && info.signature.length == 16, "stable signature")
    val j2 = j.replace("Part 1", "Part One")
    check(Chapters.parse(j2)!!.signature != info.signature, "signature changes with a title")
    val j3 = j.replace("300", "310")
    check(Chapters.parse(j3)!!.signature != info.signature, "signature changes with a time")
    val names = Chapters.songNames(listOf("Intro", "intro", "Gone: ", "Taken"), { it.replace(":", "").trim() }, { it == "Taken" })
    check(names == listOf("Intro", "intro (2)", "Gone", "Taken (2)"), "unique names: $names")
    UrlTests.run()
    println("all checks passed")
}
object UrlTests {
    fun run() {
        val u = "https://www.youtube.com/watch?v=abcdefghijk"
        val s3 = Chapters.sourceFor(u, 3)
        check(s3 == "https://www.youtube.com/watch?v=abcdefghijk&moonlight_chapter=3", "source with marker: $s3")
        check(Chapters.chapterNumber(s3) == 3 && Chapters.chapterNumber(u) == null && Chapters.chapterNumber(null) == null, "chapter number")
        check(Chapters.plainUrl(s3) == u, "plain url back: ${Chapters.plainUrl(s3)}")
        val short = Chapters.sourceFor("https://youtu.be/abcdefghijk", 12)
        check(short == "https://youtu.be/abcdefghijk?moonlight_chapter=12" && Chapters.plainUrl(short) == "https://youtu.be/abcdefghijk", "short link: $short")
        check(Chapters.plainUrl("https://x.com/a?moonlight_chapter=2&b=1#t") == "https://x.com/a?b=1#t", "marker first with other params and fragment")
        check(Chapters.sourceFor(s3, 4) == Chapters.sourceFor(u, 4), "re-marking replaces")
        check(Chapters.sourceFor("https://www.youtube.com/watch?v=abcdefghijk&t=30s#frag", 1).endsWith("&moonlight_chapter=1"), "fragment dropped")
        check(Chapters.plainUrl("https://example.com/no-query") == "https://example.com/no-query", "no query untouched")
    }
}
