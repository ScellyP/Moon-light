package com.scell.moonlight

import java.io.File

private var failures = 0
private fun check(name: String, ok: Boolean) {
    if (ok) println("ok - $name") else { failures++; println("FAIL - $name") }
}

fun main() {
    println("--- Running YtMusicBrowseTest ---")

    val fixturesDir = File("tests/fixtures/ytmusic")
    val searchFixture = File(fixturesDir, "artist-search.json")
    val sectionsFixture = File(fixturesDir, "artist-sections.json")
    val tracksFixture = File(fixturesDir, "section-tracks.json")
    val contFixture = File(fixturesDir, "section-tracks-continuation.json")

    // 1. Artist Search parser test
    check("artist-search.json exists", searchFixture.isFile)
    val artists = YtMusicBrowse.parseSearch(searchFixture.readText(Charsets.UTF_8))
    check("parsed at least 15 artists", artists.size >= 15)
    val queen = artists.firstOrNull { it.name == "Queen" }
    check("Queen artist is in search results", queen != null)
    check("Queen browse ID matches", queen?.id == "UCEPMVbUzImPl4p8k4LkGevA")
    check("Queen avatar URL is present", queen?.avatarUrl?.startsWith("http") == true)

    // 2. Artist Sections parser test
    check("artist-sections.json exists", sectionsFixture.isFile)
    val sections = YtMusicBrowse.parseSections(sectionsFixture.readText(Charsets.UTF_8))
    check("found sections for artist", sections.isNotEmpty())

    val songsSec = sections.firstOrNull { it.type == "songs" || it.title.contains("song", ignoreCase = true) }
    check("found Songs section", songsSec != null)
    check("Songs section has browseId", songsSec?.id?.startsWith("VL") == true)

    val albumsSec = sections.firstOrNull { it.type == "albums" || it.title.contains("album", ignoreCase = true) }
    check("found Albums section", albumsSec != null)
    check("Albums section has browseId", !albumsSec?.id.isNullOrBlank())

    val singlesSec = sections.firstOrNull { it.type == "singles" || it.title.contains("single", ignoreCase = true) }
    check("found Singles section", singlesSec != null)
    check("Singles section has browseId", !singlesSec?.id.isNullOrBlank())

    // 3. Section Tracks parser test
    check("section-tracks.json exists", tracksFixture.isFile)
    val page = YtMusicBrowse.parseTracks(tracksFixture.readText(Charsets.UTF_8))
    check("parsed 100+ tracks from Songs section", page.tracks.size >= 100)

    val firstTrack = page.tracks.firstOrNull()
    check("first track is Bohemian Rhapsody", firstTrack?.title == "Bohemian Rhapsody")
    check("first track video ID is BSTsnWoslP4", firstTrack?.videoId == "BSTsnWoslP4")
    check("first track artist is Queen", firstTrack?.artist == "Queen")
    check("first track coverUrl is present", firstTrack?.coverUrl?.startsWith("http") == true)

    val secondTrack = page.tracks.getOrNull(1)
    check("second track is Another One Bites The Dust", secondTrack?.title == "Another One Bites The Dust")
    check("second track video ID is b72gdhV_rXM", secondTrack?.videoId == "b72gdhV_rXM")

    // 4. Section Tracks Continuation parser test
    check("section-tracks-continuation.json exists", contFixture.isFile)
    val contPage = YtMusicBrowse.parseContinuation(contFixture.readText(Charsets.UTF_8))
    check("parsed tracks from continuation", contPage.tracks.isNotEmpty())
    check("continuation track has valid videoId", contPage.tracks.first().videoId.isNotEmpty())
    check("continuation token present for next page", !contPage.continuation.isNullOrBlank())

    // 5. Robustness & Lenient parsing
    check("empty JSON gives empty artist list", YtMusicBrowse.parseSearch("").isEmpty())
    check("broken JSON gives empty sections", YtMusicBrowse.parseSections("{broken: true").isEmpty())
    check("empty JSON gives empty tracks page", YtMusicBrowse.parseTracks("{}").tracks.isEmpty())

    // 6. General Search & Serialization tests
    val generalRes = YtMusicBrowse.parseGeneralSearch(searchFixture.readText(Charsets.UTF_8))
    check("general search parsed artists", generalRes.artists.isNotEmpty())
    check("general search found Queen", generalRes.artists.any { it.name == "Queen" })
    val jsonRes = YtMusicBrowse.searchResultToJson(generalRes)
    check("searchResultToJson contains artists array", jsonRes.contains(""""artists":["""))
    check("searchResultToJson contains Queen", jsonRes.contains("Queen"))

    val dummyTrack = YtMusicBrowse.Track(
        title = "Bohemian Rhapsody",
        artist = "Queen",
        album = "A Night at the Opera",
        duration = "5:55",
        videoId = "BSTsnWoslP4",
        coverUrl = "https://example.com/cover.jpg"
    )
    val trackJson = YtMusicBrowse.trackToJson(dummyTrack)
    check("trackToJson contains videoId", trackJson.contains(""""videoId":"BSTsnWoslP4""""))
    check("trackToJson contains duration", trackJson.contains(""""duration":"5:55""""))

    val secJson = YtMusicBrowse.sectionToJson(YtMusicBrowse.Section("Songs", "VLSongs", "songs"))
    check("sectionToJson has id", secJson.contains(""""id":"VLSongs""""))

    if (failures > 0) {
        println("$failures checks failed")
        System.exit(1)
    }
    println("all checks passed")
}
