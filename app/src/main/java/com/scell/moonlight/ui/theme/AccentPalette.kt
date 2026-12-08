package com.scell.moonlight.ui.theme

/**
 * The accent colours offered in Settings > Colours. A colour file (names and #RRGGBB values) can replace this list
 * later: [presets] is the only place that has to change.
 */
object AccentPalette {
    class Swatch(val name: String, val argb: Int)

    var presets: List<Swatch> = listOf(
        Swatch("Violet", 0xFFB06AF0.toInt()),
        Swatch("Blue", 0xFF5B9DF5.toInt()),
        Swatch("Teal", 0xFF2EC4B6.toInt()),
        Swatch("Green", 0xFF1ED760.toInt()),
        Swatch("Yellow", 0xFFF2C94C.toInt()),
        Swatch("Orange", 0xFFF2994A.toInt()),
        Swatch("Red", 0xFFEB5757.toInt()),
        Swatch("Pink", 0xFFF06CA8.toInt()),
    )

    /** "#RRGGBB" (or "RRGGBB") to opaque ARGB, or null when it is not a colour. */
    fun parse(text: String): Int? {
        val t = text.trim().removePrefix("#")
        if (t.length != 6) return null
        val v = t.toLongOrNull(16) ?: return null
        return (0xFF000000L or v).toInt()
    }
}
