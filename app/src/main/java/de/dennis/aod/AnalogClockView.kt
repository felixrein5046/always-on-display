package de.dennis.aod

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.AttributeSet
import android.view.View
import java.util.Calendar
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * Schlichte analoge Uhr für das AOD: Stunden-Striche, Stunden- und Minutenzeiger.
 * Aktualisiert sich nur einmal pro Minute (spart Akku).
 */
class AnalogClockView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null
) : View(context, attrs) {

    var color: Int = Color.parseColor("#E6E6E6")
        set(value) {
            field = value
            invalidate()
        }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }

    private val tick = object : Runnable {
        override fun run() {
            invalidate()
            val now = System.currentTimeMillis()
            postDelayed(this, 60_000 - now % 60_000 + 50)
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        removeCallbacks(tick)
        post(tick)
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(tick)
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f
        val cy = height / 2f
        val r = min(cx, cy) * 0.95f
        val d = resources.displayMetrics.density

        // Stunden-Striche (12, 3, 6, 9 länger)
        paint.color = color
        for (i in 0 until 12) {
            val a = Math.toRadians(i * 30.0)
            val long = i % 3 == 0
            paint.strokeWidth = (if (long) 3f else 1.5f) * d
            paint.alpha = if (long) 230 else 120
            val inner = r * (if (long) 0.82f else 0.88f)
            canvas.drawLine(
                cx + (inner * sin(a)).toFloat(), cy - (inner * cos(a)).toFloat(),
                cx + (r * sin(a)).toFloat(), cy - (r * cos(a)).toFloat(), paint
            )
        }

        val cal = Calendar.getInstance()
        val minutes = cal.get(Calendar.MINUTE)
        val hours = cal.get(Calendar.HOUR) + minutes / 60f

        // Stundenzeiger
        paint.alpha = 255
        paint.strokeWidth = 5f * d
        drawHand(canvas, cx, cy, hours * 30.0, r * 0.5f)
        // Minutenzeiger
        paint.strokeWidth = 3f * d
        drawHand(canvas, cx, cy, minutes * 6.0, r * 0.75f)

        // Mittelpunkt
        paint.style = Paint.Style.FILL
        canvas.drawCircle(cx, cy, 4f * d, paint)
        paint.style = Paint.Style.STROKE
    }

    private fun drawHand(canvas: Canvas, cx: Float, cy: Float, degrees: Double, length: Float) {
        val a = Math.toRadians(degrees)
        canvas.drawLine(cx, cy, cx + (length * sin(a)).toFloat(), cy - (length * cos(a)).toFloat(), paint)
    }
}
