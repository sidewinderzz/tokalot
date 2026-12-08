package com.tokalot.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.View

/**
 * The key calibration's touch map (Settings › Keyboard): the letter keys, and on each one a dot where this person's
 * taps land on average, with a line from the key's centre. A ring shows where the calibration in use puts the key's
 * touch spot. Keys with few taps are drawn faint.
 */
class KeyCalibrationView(ctx: Context, private val accent: Int) : View(ctx) {
    var averages: Map<Char, FloatArray> = emptyMap()
        set(v) { field = v; invalidate() }
    var applied: Map<Char, FloatArray> = emptyMap()
        set(v) { field = v; invalidate() }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()
    private fun dp(v: Float) = v * resources.displayMetrics.density

    override fun onMeasure(w: Int, h: Int) {
        val width = MeasureSpec.getSize(w)
        // Three rows of keys, each a little taller than a key is wide on a phone keyboard.
        setMeasuredDimension(width, (width / 10f * 1.35f * 3 + dp(8f)).toInt())
    }

    override fun onDraw(canvas: Canvas) {
        val unit = width / 10f
        val rowH = unit * 1.35f
        val top = dp(4f)
        fun cx(c: FloatArray) = c[0] * unit // Qwerty's centres are already key middles (q at 0.5)
        fun cy(c: FloatArray) = top + (c[1] + 0.5f) * rowH
        paint.textAlign = Paint.Align.CENTER
        paint.textSize = unit * 0.42f
        for ((ch, c) in Qwerty.centers) {
            val x = cx(c); val y = cy(c)
            rect.set(x - unit * 0.45f, y - rowH * 0.44f, x + unit * 0.45f, y + rowH * 0.44f)
            paint.style = Paint.Style.FILL
            paint.color = C.BG
            canvas.drawRoundRect(rect, dp(5f), dp(5f), paint)
            paint.color = C.SUB
            canvas.drawText(ch.toString(), x, y - rowH * 0.12f, paint)
            // The calibration in use: a ring where the touch spot now is.
            applied[ch]?.let { a ->
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = dp(1.5f)
                paint.color = C.TEXT
                canvas.drawCircle(x + a[0] * unit, y + a[1] * rowH, dp(6f), paint)
            }
            val avg = averages[ch] ?: continue
            val strength = (avg[2] / TapCalibration.MIN_KEY).coerceIn(0.25f, 1f)
            val dx = x + avg[0] * unit
            val dy = y + avg[1] * rowH
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = dp(2f)
            paint.color = (accent and 0x00FFFFFF) or ((255 * strength).toInt() shl 24)
            canvas.drawLine(x, y, dx, dy, paint)
            paint.style = Paint.Style.FILL
            canvas.drawCircle(dx, dy, dp(4.5f), paint)
        }
    }
}
