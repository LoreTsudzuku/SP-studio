package com.spstudio.app

import android.app.AlertDialog
import android.content.Context
import android.graphics.*
import android.opengl.GLSurfaceView
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.*
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.*

class Grade {
    // Lift, Gamma, Gain, Offset: x, y, brightness
    val wheels = Array(4) { FloatArray(3) }
    val curves = Array(8) { FloatArray(if (it < 4 || it == 7) 5 else 6) }
    val fx = IntArray(12)
    // 0-8 channel matrix, 9 chroma, 10 density, 11-13 saturation by tone,
    // 14 neutral protection, 15-17 color replace
    val adv = IntArray(20)
    var iso = 0
    var tab = 0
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

private var clip: String? = null

// Everything except masks, crop, LUT and color space
private fun pack(engine: Engine): String {
    val g = engine.grade
    val o = JSONObject()
    o.put("v", JSONArray(engine.v.toList()))
    o.put("fx", JSONArray(g.fx.toList()))
    o.put("a", JSONArray(g.adv.toList()))
    o.put("w", JSONArray(g.wheels.flatMap { it.toList() }))
    o.put("c", JSONArray(g.curves.flatMap { it.toList() }))
    return o.toString()
}

private fun unpack(engine: Engine, text: String) {
    val g = engine.grade
    val o = JSONObject(text)
    val v = o.getJSONArray("v")
    engine.v = IntArray(47) { v.optInt(it) }
    val fx = o.getJSONArray("fx")
    for (i in g.fx.indices) g.fx[i] = fx.optInt(i)
    val a = o.optJSONArray("a")
    for (i in g.adv.indices) g.adv[i] = a?.optInt(i) ?: 0
    var k = 0
    val w = o.getJSONArray("w")
    for (wheel in g.wheels) for (i in 0..2) wheel[i] = w.optDouble(k++, 0.0).toFloat()
    k = 0
    val c = o.getJSONArray("c")
    for (curve in g.curves) for (i in curve.indices) curve[i] = c.optDouble(k++, 0.0).toFloat()
    g.dirty = true
}

private class Pad(context: Context, val paintIt: (Canvas, Float, Float) -> Unit,
                  val touch: (Float, Float) -> Unit) : View(context) {
    override fun onDraw(c: Canvas) = paintIt(c, width.toFloat(), height.toFloat())
    override fun onTouchEvent(e: MotionEvent): Boolean {
        parent.requestDisallowInterceptTouchEvent(true)
        touch(e.x / width, e.y / height)
        invalidate()
        return true
    }
}

private fun bar(context: Context, low: Int, high: Int, start: Int, set: (Int) -> Unit) =
    SeekBar(context).apply {
        min = low
        max = high
        progress = start
        tag = 0
        setPadding(32, 16, 32, 32)
        setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar, p: Int, user: Boolean) {
                if (user) set(p)
            }
            override fun onStartTrackingTouch(s: SeekBar) {}
            override fun onStopTrackingTouch(s: SeekBar) {}
        })
    }

private fun findView(v: View): GLSurfaceView? = v as? GLSurfaceView
    ?: (v as? ViewGroup)?.let { g ->
        (0 until g.childCount).firstNotNullOfOrNull { findView(g.getChildAt(it)) }
    }

private fun scopes(full: Bitmap): List<Pair<String, Bitmap>> {
    val w = 256
    val h = max(1, full.height * w / full.width)
    val px = IntArray(w * h)
    Bitmap.createScaledBitmap(full, w, h, true).getPixels(px, 0, w, 0, 0, w, h)

    fun image(width: Int, height: Int, data: IntArray) =
        Bitmap.createBitmap(data, width, height, Bitmap.Config.ARGB_8888)
    fun add(data: IntArray, i: Int, color: Int) {
        val old = data[i]
        data[i] = Color.rgb(min(255, Color.red(old) + Color.red(color)),
            min(255, Color.green(old) + Color.green(color)),
            min(255, Color.blue(old) + Color.blue(color)))
    }

    val count = Array(3) { IntArray(256) }
    val wave = IntArray(w * 128) { Color.BLACK }
    val parade = IntArray(w * 3 * 128) { Color.BLACK }
    val vector = IntArray(w * w) { Color.BLACK }
    val wrong = IntArray(w * h)
    val tint = intArrayOf(Color.rgb(60, 0, 0), Color.rgb(0, 60, 0), Color.rgb(0, 0, 60))

    for (i in px.indices) {
        val p = px[i]
        val x = i % w
        val rgb = intArrayOf(Color.red(p), Color.green(p), Color.blue(p))
        val y = (rgb[0] * 0.2126f + rgb[1] * 0.7152f + rgb[2] * 0.0722f).toInt().coerceIn(0, 255)
        add(wave, (127 - y / 2) * w + x, Color.rgb(40, 60, 40))
        for (c in 0..2) {
            count[c][rgb[c]]++
            add(parade, (127 - rgb[c] / 2) * w * 3 + c * w + x, tint[c])
        }
        val cb = ((rgb[2] - y) * 0.5389f).toInt()
        val cr = ((rgb[0] - y) * 0.635f).toInt()
        add(vector, (128 - cr).coerceIn(0, 255) * w + (128 + cb).coerceIn(0, 255),
            Color.rgb(50, 50, 50))
        val level = y * 100 / 255
        wrong[i] = when {
            level <= 2 -> Color.rgb(128, 0, 200)
            level <= 10 -> Color.BLUE
            level in 40..46 -> Color.GREEN
            level in 52..58 -> Color.rgb(255, 130, 170)
            level >= 98 -> Color.RED
            level >= 90 -> Color.YELLOW
            else -> Color.rgb(y, y, y)
        }
    }
    // Skin tone reference line
    for (r in 0 until 120) {
        val x = 128 - (r * 0.545f).toInt()
        val y = 128 - (r * 0.839f).toInt()
        vector[y * w + x] = Color.rgb(255, 170, 120)
    }
    val top = max(1, count.maxOf { c -> (1..254).maxOf { c[it] } })
    val histogram = IntArray(w * 128) { Color.BLACK }
    for (c in 0..2) for (x in 0 until 256) {
        val height = min(128, count[c][x] * 127 / top)
        for (y in 128 - height until 128) add(histogram, y * w + x,
            intArrayOf(Color.RED, Color.GREEN, Color.BLUE)[c])
    }
    return listOf(
        "Histogram" to image(w, 128, histogram),
        "Waveform" to image(w, 128, wave),
        "RGB parade" to image(w * 3, 128, parade),
        "Vectorscope" to image(w, w, vector),
        "False color" to image(w, h, wrong))
}

private fun scopePanel(context: Context, panel: LinearLayout, engine: Engine, redraw: () -> Unit) {
    val holder = LinearLayout(context)
    holder.orientation = LinearLayout.VERTICAL
    fun label(s: String) = TextView(context).apply {
        text = s
        setTextColor(Color.WHITE)
        setPadding(0, 24, 0, 8)
    }
    fun refresh() {
        val view = findView(panel.rootView) ?: return
        holder.removeAllViews()
        holder.addView(label("Reading the photo…"))
        view.queueEvent {
            val result = try {
                engine.render()?.let { scopes(it) }
            } catch (e: Throwable) {
                null
            }
            view.post {
                holder.removeAllViews()
                if (result == null) holder.addView(label("Open a photo, then tap Refresh"))
                else for ((name, picture) in result) {
                    holder.addView(label(name))
                    holder.addView(ImageView(context).apply {
                        setImageBitmap(picture)
                        adjustViewBounds = true
                    }, LinearLayout.LayoutParams(-1, -2))
                }
                redraw()
            }
        }
        redraw()
    }
    panel.addView(Button(context).apply {
        text = "Refresh"
        setOnClickListener { refresh() }
    })
    panel.addView(holder)
    panel.post { refresh() }
}

private fun presetPanel(context: Context, panel: LinearLayout, engine: Engine,
                        redraw: () -> Unit, refill: () -> Unit) {
    val prefs = context.getSharedPreferences("presets", Context.MODE_PRIVATE)
    fun apply(text: String) {
        try {
            unpack(engine, text)
            redraw()
            refill()
        } catch (e: Exception) {
            Toast.makeText(context, "Couldn't apply that preset", Toast.LENGTH_SHORT).show()
        }
    }
    panel.addView(TextView(context).apply {
        text = "Presets save your sliders, wheels, curves, effects and advanced color. Masks, crop, LUT and color space are not included."
        setTextColor(Color.LTGRAY)
        setPadding(0, 8, 0, 16)
    })
    panel.addView(Button(context).apply {
        text = "Save current look as preset"
        isAllCaps = false
        setOnClickListener {
            val input = EditText(context)
            input.hint = "Preset name"
            AlertDialog.Builder(context).setTitle("Save preset").setView(input)
                .setPositiveButton("Save") { _, _ ->
                    val name = input.text.toString().trim()
                    if (name.isNotEmpty()) {
                        prefs.edit().putString("p_$name", pack(engine)).apply()
                        refill()
                    }
                }.show()
        }
    })
    val copy = LinearLayout(context)
    copy.addView(Button(context).apply {
        text = "Copy settings"
        isAllCaps = false
        setOnClickListener {
            clip = pack(engine)
            Toast.makeText(context, "Copied", Toast.LENGTH_SHORT).show()
        }
    }, LinearLayout.LayoutParams(0, -2, 1f))
    copy.addView(Button(context).apply {
        text = "Paste settings"
        isAllCaps = false
        setOnClickListener {
            val text = clip
            if (text == null) Toast.makeText(context, "Nothing copied yet", Toast.LENGTH_SHORT).show()
            else apply(text)
        }
    }, LinearLayout.LayoutParams(0, -2, 1f))
    panel.addView(copy)
    val names = prefs.all.keys.filter { it.startsWith("p_") }.sorted()
    if (names.isEmpty()) panel.addView(TextView(context).apply {
        text = "No saved presets yet"
        setTextColor(Color.WHITE)
        setPadding(0, 24, 0, 0)
    })
    for (key in names) {
        val line = LinearLayout(context)
        line.addView(Button(context).apply {
            text = key.removePrefix("p_")
            isAllCaps = false
            setOnClickListener { prefs.getString(key, null)?.let { apply(it) } }
        }, LinearLayout.LayoutParams(0, -2, 1f))
        line.addView(Button(context).apply {
            text = "Delete"
            isAllCaps = false
            setOnClickListener {
                prefs.edit().remove(key).apply()
                refill()
            }
        })
        panel.addView(line)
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
    fun note(s: String) = panel.addView(TextView(context).apply {
        text = s
        setTextColor(Color.LTGRAY)
        setPadding(0, 16, 0, 8)
    })
    fun advSlider(name: String, i: Int, low: Int = -100, high: Int = 100) {
        val label = TextView(context)
        label.setTextColor(Color.WHITE)
        label.text = "$name  ${g.adv[i]}"
        panel.addView(label)
        panel.addView(bar(context, low, high, g.adv[i]) {
            g.adv[i] = it
            label.text = "$name  $it"
            redraw()
        })
    }

    choices(listOf("Color grade", "Effects", "Scopes", "Presets", "Space", "Advanced"), g.tab) { g.tab = it }

    if (g.tab == 5) {
        note("Channel matrix: how much of each input color goes into each output color. " +
            "Zero means no change. Applied after the Mixer.")
        val names = listOf("Red", "Green", "Blue")
        for (out in 0..2) for (inp in 0..2) advSlider("${names[out]} out from ${names[inp]}", out * 3 + inp)
        note("Tone and chroma")
        advSlider("Chroma compress / expand", 9)
        advSlider("Color density (darken rich colors)", 10)
        advSlider("Saturation in shadows", 11)
        advSlider("Saturation in midtones", 12)
        advSlider("Saturation in highlights", 13)
        advSlider("Neutral protection", 14, 0, 100)
        note("Color replace: pick the hue to change, its width, and how far to move it.")
        advSlider("Replace from hue (0 red, 120 green, 240 blue)", 15, 0, 360)
        advSlider("Replace range", 16, 0, 100)
        advSlider("Replace shift", 17, -180, 180)
        note("Channel view (preview only, never saved)")
        choices(listOf("Off", "Red", "Green", "Blue"), g.iso) {
            g.iso = it
            redraw()
        }
        panel.addView(Button(context).apply {
            text = "Reset advanced color"
            setOnClickListener { g.adv.fill(0); g.iso = 0; redraw(); refill() }
        })
        return
    }

    if (g.tab == 4) {
        note("Input: what the photo was shot as. Use S-Log3, LogC3 or V-Log only for flat log " +
            "footage. Camera colors are not converted, only the tone curve.")
        choices(listOf("Normal", "S-Log3", "LogC3", "V-Log"), engine.inputLog) {
            engine.inputLog = it
            redraw()
        }
        note("Output: the color space of the saved file, with its profile embedded. " +
            "The preview on screen always stays sRGB.")
        choices(listOf("sRGB", "Display P3", "Adobe RGB", "Rec.2020"), engine.outSpace) {
            engine.outSpace = it
        }
        return
    }

    if (g.tab == 3) {
        presetPanel(context, panel, engine, redraw) { refill() }
        return
    }

    if (g.tab == 2) {
        scopePanel(context, panel, engine, redraw)
        return
    }

    if (g.tab == 1) {
        listOf("Sharpness", "Midtone detail", "Clarity", "Noise reduction", "Dehaze", "Bloom",
            "Vignette", "Grain", "Shadow tone color", "Shadow tone amount",
            "Highlight tone color", "Highlight tone amount").forEachIndexed { i, n ->
            val label = TextView(context)
            label.setTextColor(Color.WHITE)
            label.text = "$n  ${g.fx[i]}"
            val low = if (i in listOf(1, 2, 4, 6)) -100 else 0
            val high = if (i == 8 || i == 10) 360 else 100
            panel.addView(label)
            panel.addView(bar(context, low, high, g.fx[i]) {
                g.fx[i] = it
                label.text = "$n  $it"
                redraw()
            })
        }
        panel.addView(Button(context).apply {
            text = "Reset effects"
            setOnClickListener { g.fx.fill(0); redraw(); refill() }
        })
        return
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
        val dx = (x * 2 - 1) * max(1f, panel.width / 500f)
        val dy = y * 2 - 1
        val d = max(1f, hypot(dx, dy))
        w[0] = dx / d
        w[1] = dy / d
        changed()
    }), LinearLayout.LayoutParams(-1, 500))

    panel.addView(bar(context, -100, 100, (w[2] * 100).toInt()) {
        w[2] = it / 100f
        changed()
    })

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
