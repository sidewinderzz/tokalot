package com.tokalot.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.view.View

/**
 * The flick menu's three choices around the mic button (see [FlickLayout]). Drawn in a full-screen window that ignores
 * touches, so the button keeps getting the finger. [selected] is lit in the accent colour; [pulse] (0..1) gently grows
 * the circles for the first-time hint.
 */
class FlickMenuView(ctx: Context, private val accent: Int) : View(ctx) {
    private val density = ctx.resources.displayMetrics.density
    private fun dp(v: Float) = v * density

    val itemR = dp(26f)
    val reach = dp(86f)

    var items: List<FlickLayout.Item> = emptyList()
        set(v) { field = v; invalidate() }
    var selected: FlickLayout.Choice? = null
        set(v) { if (field != v) { field = v; invalidate() } }
    var pulse = 0f
        set(v) { field = v; invalidate() }

    private val icons: Map<FlickLayout.Choice, Drawable?> = mapOf(
        FlickLayout.Choice.NOTE to ctx.getDrawable(R.drawable.ic_note)?.mutate(),
        FlickLayout.Choice.REMINDER to ctx.getDrawable(R.drawable.ic_bell)?.mutate(),
        FlickLayout.Choice.LIST to ctx.getDrawable(R.drawable.ic_checklist)?.mutate(),
        FlickLayout.Choice.FLOAT to ctx.getDrawable(R.drawable.ic_float)?.mutate(),
    )

    private val disc = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#EE2C2C30") }
    private val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = dp(1f); color = Color.parseColor("#33FFFFFF")
    }
    private val lit = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = accent }
    private val labelBg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#E6222226") }
    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#F2F2F7"); textSize = dp(13f); textAlign = Paint.Align.CENTER
    }
    private val box = RectF()

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO // the button offers the same as actions
        setWillNotDraw(false)
    }

    override fun onDraw(c: Canvas) {
        for (item in items) {
            val on = item.choice == selected
            val r = itemR * (1f + 0.12f * pulse) * (if (on) 1.15f else 1f)
            c.drawCircle(item.x, item.y, r, if (on) lit else disc)
            c.drawCircle(item.x, item.y, r, rim)
            icons[item.choice]?.let { d ->
                val s = (r * 0.9f).toInt()
                d.setTint(if (on) Color.WHITE else Color.parseColor("#E2E2E6"))
                d.setBounds((item.x - s / 2).toInt(), (item.y - s / 2).toInt(), (item.x + s / 2).toInt(), (item.y + s / 2).toInt())
                d.draw(c)
            }
            // The label sits on the far side of the circle from the button, so the finger never covers it.
            val tw = label.measureText(item.choice.label)
            val lx = item.x + kotlin.math.cos(item.angle).toFloat() * (r + dp(16f))
            val ly = item.y + kotlin.math.sin(item.angle).toFloat() * (r + dp(14f))
            box.set(lx - tw / 2 - dp(8f), ly - dp(11f), lx + tw / 2 + dp(8f), ly + dp(11f))
            // Keep the label on screen.
            val shiftX = when { box.left < 0 -> -box.left; box.right > width -> width.toFloat() - box.right; else -> 0f }
            val shiftY = when { box.top < 0 -> -box.top; box.bottom > height -> height.toFloat() - box.bottom; else -> 0f }
            box.offset(shiftX, shiftY)
            c.drawRoundRect(box, dp(11f), dp(11f), if (on) lit else labelBg)
            c.drawText(item.choice.label, box.centerX(), box.centerY() - (label.descent() + label.ascent()) / 2, label)
        }
    }
}
