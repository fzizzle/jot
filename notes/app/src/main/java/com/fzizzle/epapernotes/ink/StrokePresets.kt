package com.fzizzle.epapernotes.ink

enum class StrokeSize(val label: String, val penScale: Float, val highlighterScale: Float) {
    FINE("Fine", .65f, .65f), MEDIUM("Medium", 1f, 1f), BOLD("Bold", 1.5f, 1.5f);

    fun scaleFor(kind: StrokeKind) = if (kind == StrokeKind.PEN) penScale else highlighterScale
}

data class ColourSwatch(val name: String, val rgb: Int, val stored: Int? = rgb)

object StrokePresets {
    val PEN_COLOURS = listOf(
        ColourSwatch("Black", 0, null), ColourSwatch("Blue", 0x1F618D),
        ColourSwatch("Red", 0xC0392B), ColourSwatch("Green", 0x1E8449),
    )
    val HIGHLIGHTER_COLOURS = listOf(
        ColourSwatch("Yellow", 0xFFEB3B, null), ColourSwatch("Green", 0x4CE062),
        ColourSwatch("Blue", 0x4DB8FF), ColourSwatch("Pink", 0xFF6B9D),
    )

    fun coloursFor(kind: StrokeKind) = if (kind == StrokeKind.PEN) PEN_COLOURS else HIGHLIGHTER_COLOURS
    fun defaultColour(kind: StrokeKind) = coloursFor(kind).first().rgb
    fun swatchName(kind: StrokeKind, stored: Int?) =
        coloursFor(kind).firstOrNull { it.stored == stored }?.name ?: "#%06X".format(stored)
}
