package com.spstudio.app

import android.content.Context
import android.graphics.*
import android.view.MotionEvent
import android.view.View
import android.widget.*
import kotlin.math.*

class Grade {
    // Lift, Gamma, Gain, Offset: x, y, brightness
    val wheels = Array(4) { FloatArray(3) }
    val curves = Array(8) { FloatArray(if (it < 4 || it == 7) 5 else 6) }
    @Volatile var dirty = true
    var selected = 0
    var wheel = 0

    fun color(i: Int): FloatArray {
        val (x, y, light) = wheels[i]
        val a = atan2(-y, x)
        val r = hypot(x, y)
        return FloatArray(3) { light + r * cos(a - it * 2.0944f) }
    }

    fun value(curve: Int, t: Float): Float {
        val p = curves[curve]
        val loop = curve in 4..6
        val n = p.size
        val pos = t * if (loop) n else n - 1
        val i = pos.toInt().coerceAtMost(if (loop) n - 1 else n - 2)
        val f = pos - i
        fun at(k: Int) = p[if (loop) (k + n) % n else k.coerceIn(0, n - 1)]
        val a = at(i - 1)
        val b = at(i)
        val c = at(i + 1)
        val d = at(i + 2)
        return 0.5f * (2 * b + (c - a) * f + (2 * a - 5 * b + 4 * c - d) * f * f +
                (3 * b - a - 3 * c + d) * f * f * f)
    }

    fun table(): Bitmap {
        val out = Bitmap.createBitmap(256, 3, Bitmap.Config.ARGB_8888)
        fun byte(v: Float) = (v * 255).roundToInt().coerceIn(0, 255)
        fun signed(v: Float) = (128 + v * 127).roundToInt().coerceIn(0, 255)
        for (x in 0 until 256) {
            val t = x / 255f
            val master = (t + value(0, t)).coerceIn(0f, 1f)
            val c = IntArray(3) { byte(master + value(it + 1, master)) }
            out.setPixel(x, 0, Color.rgb(c[0], c[1], c[2]))
            out.setPixel(x, 1, Color.rgb(signed(value(4, t)), signed(value(5, t)), signed(value(6, t))))
            out.setPixel(x, 2, Color.rgb(signed(value(7, t)), 0, 0))
        }
        return out
    }
}

private class Pad(context: Context, val draw: (Canvas, Float, Float) -> Unit,
                  val touch: (Float, Float) -> Unit) : View(context) {
    override fun onDraw(c: Canvas) = draw(c, width.toFloat(), height.toFloat())
    override fun onTouchEvent(e: MotionEvent): Boolean {
        parent.requestDisallowInterceptTouchEvent(true)
        touch(e.x / width, e.y / height)
        invalidate()
        return true
    }
}

fun gradePanel(context: Context, panel: LinearLayout, engine: Engine, redraw: () -> Unit) {
    val g = engine.grade
    fun refill() {
        panel.removeAllViews()
        gradePanel(context, panel, engine, redraw)
    }
    fun changed() {
        g.dirty = true
        redraw()
    }
    fun choices(names: List<String>, current: Int, pick: (Int) -> Unit) {
        val row = LinearLayout(context)
        names.forEachIndexed { i, n ->
            row.addView(Button(context).apply {
                text = if (i == current) "● $n" else n
                isAllCaps = false
                setOnClickListener { pick(i); refill() }
            })
        }
        panel.addView(HorizontalScrollView(context).apply { addView(row) })
    }

    choices(listOf("Lift", "Gamma", "Gain", "Offset"), g.wheel) { g.wheel = it }
    val w = g.wheels[g.wheel]
    val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    val hues = intArrayOf(Color.RED, Color.MAGENTA, Color.BLUE, Color.CYAN,
        Color.GREEN, Color.YELLOW, Color.RED)
    panel.addView(Pad(context, { c, width, height ->
        val r = min(width, height) / 2
        paint.shader = SweepGradient(width / 2, height / 2, hues, null)
        c.drawCircle(width / 2, height / 2, r, paint)
        paint.shader = null
        paint.color = Color.WHITE
        c.drawCircle(width / 2 + w[0] * r, height / 2 + w[1] * r, 20f, paint)
    }, { x, y ->
        var dx = x * 2 - 1
        var dy = y * 2 - 1
        // Correct for the pad being wider than it is tall
        dx *= max(1f, panel.width / 500f)
        val d = max(1f, hypot(dx, dy))
        w[0] = dx / d
        w[1] = dy / d
        changed()
    }), LinearLayout.LayoutParams(-1, 500))

    val bar = SeekBar(context)
    bar.max = 200
    bar.progress = (w[2] * 100).toInt() + 100
    bar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
        override fun onProgressChanged(s: SeekBar, p: Int, user: Boolean) {
            if (!user) return
            w[2] = (p - 100) / 100f
            changed()
        }
        override fun onStartTrackingTouch(s: SeekBar) {}
        override fun onStopTrackingTouch(s: SeekBar) {}
    })
    panel.addView(bar)

    choices(listOf("Master", "Red", "Green", "Blue", "Hue vs Hue", "Hue vs Sat",
        "Hue vs Lum", "Lum vs Sat"), g.selected) { g.selected = it }
    val s = g.selected
    val p = g.curves[s]
    val tone = s < 4
    val last = if (s in 4..6) p.size else p.size - 1
    fun base(t: Float) = if (tone) t else 0.5f
    panel.addView(Pad(context, { c, width, height ->
        c.drawColor(Color.rgb(40, 42, 46))
        paint.color = Color.WHITE
        paint.strokeWidth = 5f
        for (i in 1..64) {
            val a = (i - 1) / 64f
            val b = i / 64f
            c.drawLine(a * width, height * (1 - base(a) - g.value(s, a)),
                b * width, height * (1 - base(b) - g.value(s, b)), paint)
        }
        for (i in p.indices) {
            val t = i / last.toFloat()
            c.drawCircle(t * width, height * (1 - base(t) - p[i]), 18f, paint)
        }
    }, { x, y ->
        val i = (x * last).roundToInt().coerceIn(0, p.size - 1)
        p[i] = (1 - y - base(i / last.toFloat())).coerceIn(-1f, 1f)
        changed()
    }), LinearLayout.LayoutParams(-1, 500))

    panel.addView(Button(context).apply {
        text = "Reset wheels and curves"
        setOnClickListener {
            g.wheels.forEach { it.fill(0f) }
            g.curves.forEach { it.fill(0f) }
            changed()
            refill()
        }
    })
}
