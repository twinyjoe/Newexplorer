package com.newexplorer.android

import android.content.Context
import android.graphics.Color

/**
 * Keeps words readable over any background. A pane lets a good part of what lies behind it through, so the blurred ground is made
 * lighter in the light look and darker in the dark one, but only where it has to be and only as far.
 */
class Tone(
    private val inks: IntArray, private val pane: Int, private val bar: Int, private val sheet: Int, private val blob: Int, private val onBlob: Int, words: Int,
) {
    constructor(context: Context) : this(
        intArrayOf(R.color.words, R.color.quiet, R.color.accent, R.color.danger).map(context::color).toIntArray(), context.color(R.color.pane_clear),
        context.color(R.color.glass), context.color(R.color.sheet), context.color(R.color.blob), context.color(R.color.on_blob), context.color(R.color.words),
    )

    /** Words that pass under a bar are thin, and a blur leaves about a fifth of their color. */
    private val row = words and 0xFFFFFF or (51 shl 24)
    private val dark = light(words) > 0.5
    private val goal = if (dark) 0 else 255

    // What a surface has to reach, so the ink that comes closest to it still stands out.
    private val limit = if (dark) (inks.minOf(::light) + 0.05) / CONTRAST - 0.05 else (inks.maxOf(::light) + 0.05) * CONTRAST - 0.05

    private fun fits(surface: Int) = if (dark) light(surface) <= limit else light(surface) >= limit

    /** Whether everything can be read on glass over this color. */
    fun reads(ground: Int): Boolean {
        val onPane = over(pane, ground)
        if (!fits(onPane)) return false
        val under = over(row, onPane)
        val tabs = over(bar, ground)
        return fits(over(bar, under)) && fits(over(sheet, under)) && fits(tabs) && contrast(onBlob, over(blob, tabs)) >= CONTRAST
    }

    /** The color itself where it reads well, otherwise the nearest one that does. */
    fun ground(color: Int): Int {
        if (reads(color)) return color or OPAQUE
        var low = 0
        var high = 64
        while (high - low > 1) {
            val mid = (low + high) / 2
            if (reads(mix(color, goal, mid / 64f))) high = mid else low = mid
        }
        return mix(color, goal, high / 64f)
    }

    /** The same for the picture behind a dialog, which lies on [sheet] alone. */
    fun behindSheet(color: Int): Int {
        var part = 0
        while (part < 16 && !fits(over(sheet, mix(color, goal, part / 16f)))) part++
        return mix(color, goal, part / 16f)
    }

    companion object {
        /** A little more than the 4.5 that small words need, because colors are rounded on the way. */
        const val CONTRAST = 4.6
        private const val OPAQUE = 255 shl 24

        private val linear = DoubleArray(256) { (it / 255.0).let { v -> if (v <= 0.03928) v / 12.92 else Math.pow((v + 0.055) / 1.055, 2.4) } }

        /** How bright a color is to the eye, from 0 to 1. */
        fun light(color: Int) = 0.2126 * linear[color shr 16 and 255] + 0.7152 * linear[color shr 8 and 255] + 0.0722 * linear[color and 255]

        fun contrast(a: Int, b: Int): Double {
            val x = light(a)
            val y = light(b)
            return (maxOf(x, y) + 0.05) / (minOf(x, y) + 0.05)
        }

        fun over(top: Int, under: Int): Int {
            val part = top ushr 24
            fun one(by: Int) = ((top shr by and 255) * part + (under shr by and 255) * (255 - part)) / 255 shl by
            return OPAQUE or one(16) or one(8) or one(0)
        }

        /** [part] of the way from a color to a grey, 0 for black and 255 for white. */
        fun mix(color: Int, grey: Int, part: Float): Int {
            fun one(by: Int) = (color shr by and 255).let { (it + (grey - it) * part).toInt() } shl by
            return OPAQUE or one(16) or one(8) or one(0)
        }

        /** Glass that lets a ground through makes it paler, so its colors are made stronger first. */
        fun vivid(color: Int, by: Float): Int {
            val r = Color.red(color)
            val g = Color.green(color)
            val b = Color.blue(color)
            val grey = 0.3f * r + 0.59f * g + 0.11f * b
            fun one(value: Int) = (grey + (value - grey) * by).toInt().coerceIn(0, 255)
            return Color.rgb(one(r), one(g), one(b))
        }
    }

    /**
     * What stands directly on the background: the app's name, and Android's clock and buttons. It is black or white, whichever suits the
     * place better, and [veil] is how much of the other has to lie under it.
     */
    class Ink(val color: Int, val veil: Float) {
        val bright get() = light(color) > 0.5

        companion object {
            /** Goes by the most awkward of [pixels], but not by a single speck. [first] wins when both suit. */
            fun on(pixels: IntArray, first: Int, second: Int): Ink {
                val sorted = pixels.map { light(it) to it }.sortedBy { it.first }
                fun veil(ink: Int): Float {
                    val bright = light(ink) > 0.5
                    val worst = sorted[if (bright) (sorted.size - 1) * 98 / 100 else sorted.size * 2 / 100].second
                    var part = 0
                    while (part < 20 && contrast(ink, mix(worst, if (bright) 0 else 255, part / 20f)) < CONTRAST) part++
                    return part / 20f
                }
                val one = veil(first)
                val two = veil(second)
                return if (one <= two) Ink(first, one) else Ink(second, two)
            }
        }
    }
}
