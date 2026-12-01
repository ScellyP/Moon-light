package com.scell.moonlight

private var failures = 0
private fun check(name: String, ok: Boolean) {
    if (ok) println("ok - $name") else { failures++; println("FAIL - $name") }
}

fun main() {
    val id = "UCabcdefghijklmnopqrstuv"
    check("a bare channel id is recognised", PodcastFeed.isChannelId(id) && !PodcastFeed.isChannelId("UCshort"))
    check("long-videos feed swaps UC for UULF", PodcastFeed.longVideosFeedUrl(id) ==
        "https://www.youtube.com/feeds/videos.xml?playlist_id=UULFabcdefghijklmnopqrstuv")
    check("channel feed url", PodcastFeed.channelFeedUrl(id).endsWith("channel_id=$id"))

    check("@handle becomes a youtube page", PodcastFeed.pageUrlFor("@SomeChannel") == "https://www.youtube.com/@SomeChannel")
    check("a link without https gets it", PodcastFeed.pageUrlFor("youtube.com/@x_y") == "https://youtube.com/@x_y")
    check("music/m subdomains and youtu.be pass", PodcastFeed.pageUrlFor("https://m.youtube.com/@a1") != null && PodcastFeed.pageUrlFor("youtu.be/abc") != null)
    check("other sites and junk are refused", PodcastFeed.pageUrlFor("https://evil.com/youtube.com/@x") == null &&
        PodcastFeed.pageUrlFor("https://youtube.com.evil.com/x") == null && PodcastFeed.pageUrlFor("hello") == null && PodcastFeed.pageUrlFor("") == null)
    check("channel link gives its id without a request", PodcastFeed.channelIdFromInput("https://www.youtube.com/channel/$id/videos") == id &&
        PodcastFeed.channelIdFromInput(id) == id && PodcastFeed.channelIdFromInput("@x") == null)

    val page = "<html><link rel=\"alternate\" type=\"application/rss+xml\" href=\"https://www.youtube.com/feeds/videos.xml?channel_id=$id\">" +
        "\"channelId\":\"UCzzzzzzzzzzzzzzzzzzzzzz\"</html>"
    check("the page's RSS link wins over other ids", PodcastFeed.channelIdFromPage(page) == id)
    check("falls back to channelId / externalId fields",
        PodcastFeed.channelIdFromPage("x \"externalId\":\"$id\" y") == id && PodcastFeed.channelIdFromPage("<html></html>") == null)

    val xml = """<?xml version="1.0" encoding="UTF-8"?>
<feed xmlns:yt="http://www.youtube.com/xml/schemas/2015" xmlns="http://www.w3.org/2005/Atom">
 <title>Tom &amp; Jerry's Show</title>
 <entry><id>yt:video:AAAAAAAAAAA</id><yt:videoId>AAAAAAAAAAA</yt:videoId><title>First &quot;ep&quot; &#38; more</title>
  <published>2024-05-01T10:00:00+00:00</published></entry>
 <entry><yt:videoId>BBBBBBBBBBB</yt:videoId><title>Second</title><published>2024-05-02T12:30:00+02:00</published></entry>
 <entry><title>no id here</title></entry>
</feed>"""
    val feed = PodcastFeed.parse(xml)
    check("feed title is the channel's, unescaped", feed.title == "Tom & Jerry's Show")
    check("entries without a video id are skipped", feed.entries.size == 2)
    check("entry title is unescaped", feed.entries[0].title == "First \"ep\" & more")
    check("published time is read (UTC and offsets)", feed.entries[0].publishedMs == 1714557600000L && feed.entries[1].publishedMs == 1714645800000L)
    check("an empty or broken feed gives nothing", PodcastFeed.parse("").entries.isEmpty() && PodcastFeed.parse(null).title == "")
    check("a bad date gives 0", PodcastFeed.parseTime("yesterday") == 0L)

    check("video length is read from the watch page", PodcastFeed.lengthFromWatchPage("x \"lengthSeconds\":\"3725\" y") == 3725 &&
        PodcastFeed.lengthFromWatchPage("<html></html>") == 0 && PodcastFeed.lengthFromWatchPage(null) == 0)

    val held = listOf(
        PodcastFeed.Held("a", 5000, true), PodcastFeed.Held("b", 4000, true), PodcastFeed.Held("c", 3000, false),
        PodcastFeed.Held("d", 2000, true), PodcastFeed.Held("e", 1000, false),
    )
    check("keep latest 2: only finished older episodes go", PodcastFeed.toPrune(held, 2) == listOf("d"))
    check("keep latest 1: finished older ones go, unfinished stay", PodcastFeed.toPrune(held, 1) == listOf("b", "d"))
    check("keep 0 (all) deletes nothing", PodcastFeed.toPrune(held, 0).isEmpty())
    check("keep more than there are deletes nothing", PodcastFeed.toPrune(held, 9).isEmpty())

    if (failures > 0) { println("$failures checks failed"); System.exit(1) }
    println("all checks passed")
}
