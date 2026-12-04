package de.dennis.aod

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import java.io.File

/** Auswahlmöglichkeiten für das Aussehen der Uhr und das Hintergrundbild. */
object ClockDesign {

    class Font(val label: Int, val family: String, val style: Int = Typeface.NORMAL)
    class ClockColor(val label: Int, val color: Int)

    val STYLES = intArrayOf(R.string.style_digital, R.string.style_big, R.string.style_analog)

    val FONTS = listOf(
        Font(R.string.font_thin, "sans-serif-thin"),
        Font(R.string.font_light, "sans-serif-light"),
        Font(R.string.font_regular, "sans-serif"),
        Font(R.string.font_bold, "sans-serif", Typeface.BOLD),
        Font(R.string.font_condensed, "sans-serif-condensed"),
        Font(R.string.font_serif, "serif"),
        Font(R.string.font_mono, "monospace"),
    )

    val COLORS = listOf(
        ClockColor(R.string.color_white, Color.parseColor("#E6E6E6")),
        ClockColor(R.string.color_blue, Color.parseColor("#6EA8FF")),
        ClockColor(R.string.color_red, Color.parseColor("#FF6B6B")),
        ClockColor(R.string.color_green, Color.parseColor("#6BE38C")),
        ClockColor(R.string.color_orange, Color.parseColor("#FFB347")),
        ClockColor(R.string.color_purple, Color.parseColor("#C792EA")),
        ClockColor(R.string.color_turquoise, Color.parseColor("#5FE3D6")),
        ClockColor(R.string.color_yellow, Color.parseColor("#FFE66D")),
    )

    fun typeface(index: Int): Typeface {
        val f = FONTS.getOrElse(index) { FONTS[0] }
        return Typeface.create(f.family, f.style)
    }

    fun color(index: Int): Int = COLORS.getOrElse(index) { COLORS[0] }.color

    /** Hier liegt das (verkleinerte) Hintergrundbild. */
    fun backgroundFile(context: Context) = File(context.filesDir, "background.jpg")
}
