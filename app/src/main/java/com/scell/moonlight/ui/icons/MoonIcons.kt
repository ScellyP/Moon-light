package com.scell.moonlight.ui.icons

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp

/**
 * Moonlight's own icons, converted from the SVG symbols the WebView page used (index.html), so the dock
 * and the mini-player look the same. Outline icons use the page's stroke (1.75 wide, round caps and joins);
 * the "solid" icons are filled. Colour comes from the Icon's tint, so the colours here are placeholders.
 */
object MoonIcons {

    private fun build(name: String, filled: Boolean, vararg paths: String): ImageVector {
        val b = ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f)
        for (p in paths) {
            if (filled) {
                b.addPath(pathData = addPathNodes(p), fill = SolidColor(Color.Black))
            } else {
                b.addPath(
                    pathData = addPathNodes(p),
                    stroke = SolidColor(Color.Black),
                    strokeLineWidth = 1.75f,
                    strokeLineCap = StrokeCap.Round,
                    strokeLineJoin = StrokeJoin.Round,
                )
            }
        }
        return b.build()
    }

    private fun buildWide(name: String, width: Float, vararg paths: String): ImageVector {
        val b = ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f)
        for (p in paths) {
            b.addPath(
                pathData = addPathNodes(p),
                stroke = SolidColor(Color.Black),
                strokeLineWidth = width,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            )
        }
        return b.build()
    }

    val Home: ImageVector by lazy { build("home", false, "M4.5 11.2 12 4.5l7.5 6.7v8.3h-5v-5.3h-5v5.3h-5z") }

    /** The crescent the page uses for "Songs" and as the empty-cover placeholder. */
    val MoonMusic: ImageVector by lazy { build("moon_music", false, "M20 14.6A8 8 0 0 1 9.4 4a8 8 0 1 0 10.6 10.6Z") }

    val Search: ImageVector by lazy {
        build("search", false, "M17.5 11a6.5 6.5 0 1 1-13 0 6.5 6.5 0 0 1 13 0Z", "m20 20-4.2-4.2")
    }

    val Headphones: ImageVector by lazy {
        build(
            "headphones", false,
            "M4 15v-3a8 8 0 0 1 16 0v3",
            // The two ear cups: rounded rectangles 4 x 6 with a 1.6 corner radius.
            "M5.1 14.5h0.8a1.6 1.6 0 0 1 1.6 1.6v2.8a1.6 1.6 0 0 1-1.6 1.6h-0.8a1.6 1.6 0 0 1-1.6-1.6v-2.8a1.6 1.6 0 0 1 1.6-1.6Z",
            "M18.1 14.5h0.8a1.6 1.6 0 0 1 1.6 1.6v2.8a1.6 1.6 0 0 1-1.6 1.6h-0.8a1.6 1.6 0 0 1-1.6-1.6v-2.8a1.6 1.6 0 0 1 1.6-1.6Z",
        )
    }

    /** A simple desktop monitor, used for Phone Sync's "PC" device rows and hero icon. */
    val Monitor: ImageVector by lazy {
        build(
            "monitor", false,
            "M4 5.5h16a1 1 0 0 1 1 1v9a1 1 0 0 1-1 1H4a1 1 0 0 1-1-1v-9a1 1 0 0 1 1-1Z",
            "M9 20.5h6",
            "M12 16.5v4",
        )
    }

    val Grip: ImageVector by lazy { build("grip", false, "M4.5 8h15M4.5 12h15M4.5 16h15") }
    val Timer: ImageVector by lazy { build("timer", false, "M4.5 13.5a7.5 7.5 0 1 0 15 0a7.5 7.5 0 1 0 -15 0", "M12 13.5V9.5", "M10 3h4", "M12 3v3") }
    val Download: ImageVector by lazy { build("download", false, "M12 4.5v10.2M7.6 10.4 12 14.8l4.4-4.4M5 19.5h14") }

    val PlaySolid: ImageVector by lazy {
        build("play_solid", true, "M8 5.3v13.4a.6.6 0 0 0 .9.5l10.9-6.7a.6.6 0 0 0 0-1L8.9 4.8a.6.6 0 0 0-.9.5Z")
    }

    val PauseSolid: ImageVector by lazy {
        build(
            "pause_solid", true,
            "M7.5 5h2a1 1 0 0 1 1 1v12a1 1 0 0 1-1 1h-2a1 1 0 0 1-1-1V6a1 1 0 0 1 1-1Z",
            "M14.5 5h2a1 1 0 0 1 1 1v12a1 1 0 0 1-1 1h-2a1 1 0 0 1-1-1V6a1 1 0 0 1 1-1Z",
        )
    }

    val ChevDown: ImageVector by lazy { build("chev_down", false, "m6 9 6 6 6-6") }

    val Shuffle: ImageVector by lazy {
        build(
            "shuffle", false,
            "M3 7h3c1.2 0 2.3.6 3 1.6l6 6.8c.7 1 1.8 1.6 3 1.6h2.5",
            "M3 17h3c1.2 0 2.3-.6 3-1.6l1-1.1",
            "M14 9.7l1-1.1c.7-1 1.8-1.6 3-1.6h2.5",
            "M17.5 4.5L20.5 7l-3 2.5",
            "M17.5 19.5L20.5 17l-3-2.5",
        )
    }

    val Repeat: ImageVector by lazy {
        build(
            "repeat", false,
            "M4.5 11V9.5A2.5 2.5 0 0 1 7 7h11.5", "m16 4.5 2.5 2.5-2.5 2.5",
            "M19.5 13v1.5A2.5 2.5 0 0 1 17 17H5.5", "m8 19.5-2.5-2.5L8 14.5",
        )
    }

    val RepeatOne: ImageVector by lazy {
        build(
            "repeat_one", false,
            "M4.5 11V9.5A2.5 2.5 0 0 1 7 7h11.5", "m16 4.5 2.5 2.5-2.5 2.5",
            "M19.5 13v1.5A2.5 2.5 0 0 1 17 17H5.5", "m8 19.5-2.5-2.5L8 14.5",
            "M11.2 10.6 12.6 10v5",
        )
    }

    val PrevSolid: ImageVector by lazy {
        build(
            "prev_solid", true,
            "M6 5h.4a1 1 0 0 1 1 1v12a1 1 0 0 1-1 1H6a1 1 0 0 1-1-1V6a1 1 0 0 1 1-1Z",
            "M19.2 6v12a.6.6 0 0 1-.95.5L9.9 12.5a.6.6 0 0 1 0-1l8.35-6A.6.6 0 0 1 19.2 6Z",
        )
    }

    val NextSolid: ImageVector by lazy {
        build(
            "next_solid", true,
            "M17.6 5h.4a1 1 0 0 1 1 1v12a1 1 0 0 1-1 1h-.4a1 1 0 0 1-1-1V6a1 1 0 0 1 1-1Z",
            "M4.8 6v12a.6.6 0 0 0 .95.5l8.35-6a.6.6 0 0 0 0-1l-8.35-6A.6.6 0 0 0 4.8 6Z",
        )
    }

    val ChevLeft: ImageVector by lazy { build("chev_left", false, "m14.5 6-6 6 6 6") }

    val Close: ImageVector by lazy { build("close", false, "m6.5 6.5 11 11M17.5 6.5l-11 11") }

    /** The three dots of the "..." button (drawn as round-capped dots, hence the thick stroke). */
    val More: ImageVector by lazy { buildWide("more", 3.2f, "M12 5.2h.01M12 12h.01M12 18.8h.01") }

    val QueueAdd: ImageVector by lazy {
        build("queue_add", false, "M2.6 4.2h5.2M5.2 1.6v5.2", "M11 5.2h6.6a2.8 2.8 0 0 1 0 5.6H4", "M4 15.4h16M4 20.2h16")
    }

    val Queue: ImageVector by lazy {
        build(
            "queue", false,
            "M7 3.4h10a3.5 3.5 0 0 1 0 7H7a3.5 3.5 0 0 1 0-7Z",
            "M3.4 15.4h17.2M3.4 20.2h17.2",
        )
    }

    val Refresh: ImageVector by lazy {
        build("refresh", false, "M19.5 12a7.5 7.5 0 0 1-13.1 5", "M4.5 12a7.5 7.5 0 0 1 13.1-5", "M17.8 3.5v3.7h-3.7M6.2 20.5v-3.7h3.7")
    }

    private const val HEART = "M12 20.5s-7.8-4.7-9.6-9.6C1.2 7.6 3.1 4.5 6.4 4.5c2.1 0 3.7 1.1 5.6 3.1 1.9-2 3.5-3.1 5.6-3.1 3.3 0 5.2 3.1 4 6.4-1.8 4.9-9.6 9.6-9.6 9.6z"
    val Heart: ImageVector by lazy { build("heart", false, HEART) }
    val HeartFilled: ImageVector by lazy { build("heart-filled", true, HEART) }

    val Trash: ImageVector by lazy { build("trash", false, "M5 7h14M9.5 7V5h5v2M7 7l.8 12.2h8.4L17 7") }
    val Pencil: ImageVector by lazy { build("pencil", false, "M4 20h4L19.2 8.8a2.1 2.1 0 0 0 0-3L18.2 4.8a2.1 2.1 0 0 0-3 0L4 16z", "m13.5 6.5 4 4") }
    val Share: ImageVector by lazy {
        build("share", false, "M14.8 5.5a2.7 2.7 0 1 0 5.4 0a2.7 2.7 0 1 0 -5.4 0", "M3.8 12a2.7 2.7 0 1 0 5.4 0a2.7 2.7 0 1 0 -5.4 0", "M14.8 18.5a2.7 2.7 0 1 0 5.4 0a2.7 2.7 0 1 0 -5.4 0", "m8.9 13.3 6.2 3.9M15.1 6.8 8.9 10.7")
    }
    val Plus: ImageVector by lazy { build("plus", false, "M12 6v12M6 12h12") }
    val PlaylistAdd: ImageVector by lazy { build("playlist_add", false, "M4.5 7h10M4.5 12h6.5M4.5 17h6.5", "M17.5 12.5v6M14.5 15.5h6") }
    val CircleMinus: ImageVector by lazy { build("circle_minus", false, "M2.4000000000000004 12a9.6 9.6 0 1 0 19.2 0a9.6 9.6 0 1 0 -19.2 0", "M7.6 12h8.8") }
    val Settings: ImageVector by lazy { build("settings", false, "M12.22 2h-.44a2 2 0 0 0-2 2v.18a2 2 0 0 1-1 1.73l-.43.25a2 2 0 0 1-2 0l-.15-.08a2 2 0 0 0-2.73.73l-.22.38a2 2 0 0 0 .73 2.73l.15.1a2 2 0 0 1 1 1.72v.51a2 2 0 0 1-1 1.74l-.15.09a2 2 0 0 0-.73 2.73l.22.38a2 2 0 0 0 2.73.73l.15-.08a2 2 0 0 1 2 0l.43.25a2 2 0 0 1 1 1.73V20a2 2 0 0 0 2 2h.44a2 2 0 0 0 2-2v-.18a2 2 0 0 1 1-1.73l.43-.25a2 2 0 0 1 2 0l.15.08a2 2 0 0 0 2.73-.73l.22-.39a2 2 0 0 0-.73-2.73l-.15-.08a2 2 0 0 1-1-1.74v-.5a2 2 0 0 1 1-1.74l.15-.09a2 2 0 0 0 .73-2.73l-.22-.38a2 2 0 0 0-2.73-.73l-.15.08a2 2 0 0 1-2 0l-.43-.25a2 2 0 0 1-1-1.73V4a2 2 0 0 0-2-2z", "M9 12a3 3 0 1 0 6 0a3 3 0 1 0 -6 0") }
    val Check: ImageVector by lazy { build("check", false, "m5 12.5 4.5 4.5L19 7.5") }

    /** Distinct icons for Settings menu rows (same 1.75 round-cap stroke style). */
    val PlayCircle: ImageVector by lazy {
        build(
            "play_circle", false,
            "M12 3a9 9 0 1 0 0 18a9 9 0 1 0 0 -18",
            "M10 8.5l6 3.5-6 3.5z",
        )
    }
    val Mic: ImageVector by lazy {
        build(
            "mic", false,
            "M12 3a3 3 0 0 1 3 3v5a3 3 0 0 1-6 0V6a3 3 0 0 1 3-3Z",
            "M6 11a6 6 0 0 0 12 0",
            "M12 17v4M9 21h6",
        )
    }
    val Import: ImageVector by lazy {
        build(
            "import_icon", false,
            "M12 3v11m0 0-3.5-3.5M12 14l3.5-3.5",
            "M4 15v3a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2v-3",
        )
    }
    val File: ImageVector by lazy {
        build(
            "file_icon", false,
            "M14 3H7a2 2 0 0 0-2 2v14a2 2 0 0 0 2 2h10a2 2 0 0 0 2-2V8l-5-5Z",
            "M14 3v5h5",
            "M9 13h6M9 17h4",
        )
    }
    val Library: ImageVector by lazy {
        build(
            "library", false,
            "M5 5v14M9.5 5v14",
            "M14 6l4.5 12.5",
            "M3 19h18",
        )
    }
    val Info: ImageVector by lazy {
        build(
            "info", false,
            "M12 3a9 9 0 1 0 0 18a9 9 0 1 0 0 -18",
            "M12 11v5",
            "M12 8h.01",
        )
    }
    val Link: ImageVector by lazy {
        build(
            "link", false,
            "M9.5 14.5 14.5 9.5",
            "M10.5 7.5 12 6a4 4 0 0 1 5.7 5.7l-1.5 1.5",
            "M13.5 16.5 12 18a4 4 0 0 1-5.7-5.7l1.5-1.5",
        )
    }
}
