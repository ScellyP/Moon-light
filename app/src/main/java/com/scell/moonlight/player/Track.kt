package com.scell.moonlight.player

/** One song of the library, as the native UI sees it. Same fields the WebView page got from the scan. */
data class Track(
    /** Absolute file path. Stable identity of the song everywhere in the app. */
    val id: String,
    /** file:// URI string. This is also the MediaItem id, matching what the WebView UI hands the player. */
    val uri: String,
    /** "Songs/a.mp3" or "Audio/Folder/a.mp3": what playlist files store (see SongLibrary). */
    val ref: String,
    val title: String,
    val artist: String,
    val album: String,
    val durationSec: Double,
    val playlists: List<String>,
    val albumArtist: String = "",
    val genre: String = "",
    /** Every distinct credited artist ("A; B" and the album artist split out). */
    val artists: List<String> = emptyList(),
)
