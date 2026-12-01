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
    check("section-tracks extracts continuationItemRenderer token", !page.continuation.isNullOrBlank())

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
    check("Albums and Singles have distinct params", albumsSec?.params != null && singlesSec?.params != null && albumsSec.params != singlesSec.params)
    check("non-music podcast episodes section skipped", sections.none { it.title.contains("episodes", ignoreCase = true) })

    // 7. General search "Song • Artist" & Top Result & DidYouMean fixes
    val generalSample = """
    {
      "contents": {
        "tabbedSearchResultsRenderer": {
          "tabs": [{
            "tabRenderer": {
              "content": {
                "sectionListRenderer": {
                  "contents": [
                    {
                      "itemSectionRenderer": {
                        "contents": [{
                          "showingResultsForRenderer": {
                            "correctedQuery": { "runs": [{"text": "Taylor "}, {"text": "Swift"}] }
                          }
                        }]
                      }
                    },
                    {
                      "musicCardShelfRenderer": {
                        "title": { "runs": [{"text": "Love Story"}] },
                        "subtitle": {
                          "runs": [
                            {"text": "Song"},
                            {"text": " • "},
                            {"text": "Taylor Swift", "navigationEndpoint": {"browseEndpoint": {"browseId": "UCqEC", "browseEndpointContextSupportedConfigs": {"browseEndpointContextMusicConfig": {"pageType": "MUSIC_PAGE_TYPE_ARTIST"}}}}},
                            {"text": " • "},
                            {"text": "Fearless", "navigationEndpoint": {"browseEndpoint": {"browseId": "MPREb_1", "browseEndpointContextSupportedConfigs": {"browseEndpointContextMusicConfig": {"pageType": "MUSIC_PAGE_TYPE_ALBUM"}}}}},
                            {"text": " • "},
                            {"text": "3:55"}
                          ]
                        },
                        "onTap": { "watchEndpoint": { "videoId": "vidTop1" } }
                      }
                    },
                    {
                      "musicShelfRenderer": {
                        "title": { "runs": [{"text": "Songs"}] },
                        "contents": [{
                          "musicResponsiveListItemRenderer": {
                            "playlistItemData": { "videoId": "vidSong1" },
                            "flexColumns": [
                              { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{"text": "Style"}] } } },
                              { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [
                                {"text": "Song"},
                                {"text": " • "},
                                {"text": "Taylor Swift", "navigationEndpoint": {"browseEndpoint": {"browseId": "UCqEC", "browseEndpointContextSupportedConfigs": {"browseEndpointContextMusicConfig": {"pageType": "MUSIC_PAGE_TYPE_ARTIST"}}}}},
                                {"text": " • "},
                                {"text": "1989", "navigationEndpoint": {"browseEndpoint": {"browseId": "MPREb_2", "browseEndpointContextSupportedConfigs": {"browseEndpointContextMusicConfig": {"pageType": "MUSIC_PAGE_TYPE_ALBUM"}}}}},
                                {"text": " • "},
                                {"text": "3:51"}
                              ] } } }
                            ]
                          }
                        }]
                      }
                    }
                  ]
                }
              }
            }
          }]
        }
      }
    }
    """.trimIndent()
    val parsedSample = YtMusicBrowse.parseGeneralSearch(generalSample)
    check("multi-run didYouMean inside itemSectionRenderer.contents parsed", parsedSample.didYouMean == "Taylor Swift")
    check("top card song gets real artist not Song", parsedSample.tracks.firstOrNull { it.videoId == "vidTop1" }?.artist == "Taylor Swift")
    check("top card song gets album and duration", parsedSample.tracks.firstOrNull { it.videoId == "vidTop1" }?.let { it.album == "Fearless" && it.duration == "3:55" } == true)
    check("shelf song gets real artist not Song", parsedSample.tracks.firstOrNull { it.videoId == "vidSong1" }?.artist == "Taylor Swift")

    // 8. Discography grid (albums) & album tracklist (musicShelfRenderer + fixedColumns)
    val gridJson = """
    {
      "contents": {
        "singleColumnBrowseResultsRenderer": {
          "tabs": [{
            "tabRenderer": {
              "content": {
                "sectionListRenderer": {
                  "contents": [{
                    "gridRenderer": {
                      "items": [{
                        "musicTwoRowItemRenderer": {
                          "title": { "runs": [{"text": "A Night At The Opera"}] },
                          "subtitle": { "runs": [{"text": "Album"}, {"text": " • "}, {"text": "1975"}] },
                          "navigationEndpoint": { "browseEndpoint": { "browseId": "MPREb_opera" } }
                        }
                      }]
                    }
                  }]
                }
              }
            }
          }]
        }
      }
    }
    """.trimIndent()
    val albumsPage = YtMusicBrowse.parseTracks(gridJson)
    check("gridRenderer parses album item", albumsPage.albums.size == 1 && albumsPage.albums[0].id == "MPREb_opera")

    val albumTracksJson = """
    {
      "contents": {
        "twoColumnBrowseResultsRenderer": {
          "tabs": [{
            "tabRenderer": {
              "content": {
                "sectionListRenderer": {
                  "contents": [{
                    "musicResponsiveHeaderRenderer": {
                      "title": { "runs": [{"text": "A Night At The Opera"}] },
                      "straplineTextOne": { "runs": [{"text": "Queen", "navigationEndpoint": {"browseEndpoint": {"browseId": "UCq", "browseEndpointContextSupportedConfigs": {"browseEndpointContextMusicConfig": {"pageType": "MUSIC_PAGE_TYPE_ARTIST"}}}}}] }
                    }
                  }]
                }
              }
            }
          }],
          "secondaryContents": {
            "sectionListRenderer": {
              "contents": [{
                "musicShelfRenderer": {
                  "contents": [{
                    "musicResponsiveListItemRenderer": {
                      "playlistItemData": { "videoId": "v_death" },
                      "flexColumns": [
                        { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{"text": "Death on Two Legs"}] } } }
                      ],
                      "fixedColumns": [
                        { "musicResponsiveListItemFixedColumnRenderer": { "text": { "runs": [{"text": "3:43"}] } } }
                      ]
                    }
                  }]
                }
              }]
            }
          }
        }
      }
    }
    """.trimIndent()
    val albumPage = YtMusicBrowse.parseTracks(albumTracksJson)
    check("album musicShelfRenderer parses track with header artist/album and fixedColumns duration",
        albumPage.tracks.size == 1 &&
        albumPage.tracks[0].artist == "Queen" &&
        albumPage.tracks[0].album == "A Night At The Opera" &&
        albumPage.tracks[0].duration == "3:43"
    )

    if (failures > 0) {
        println("$failures checks failed")
        System.exit(1)
    }
    println("all checks passed")
}
