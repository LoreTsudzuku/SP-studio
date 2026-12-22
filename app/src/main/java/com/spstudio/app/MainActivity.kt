package com.spstudio.app

import android.app.Activity
import android.app.AlertDialog
import android.content.ContentValues
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.*
import android.net.Uri
import android.opengl.GLSurfaceView
import android.os.Bundle
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.view.*
import android.widget.*
import kotlin.math.*

class MainActivity : Activity() {
    private val engine = Engine()
    private lateinit var view: GLSurfaceView
    private lateinit var over: View
    private lateinit var side: LinearLayout
    private lateinit var panel: LinearLayout
    private lateinit var scroll: ScrollView
    private val toolButtons = mutableMapOf<String, Button>()
    private var original: Bitmap? = null
    private var geo = Geometry()
    private var shownMatrix = Matrix()
    private var lut: Lut? = null
    private var lutAmount = 100
    private var format = 0
    private var quality = 100
    private var tool = ""
    private var color = 0
    private var current = 0
    private var erase = false
    private var picking = false
    private var showOverlay = true
    private var brush = 60
    private val strokes = ArrayDeque<Pair<MaskLayer, Bitmap>>()
    private val undo = ArrayDeque<IntArray>()
    private val redo = ArrayDeque<IntArray>()
    private val blends = listOf("Normal", "Multiply", "Screen", "Overlay", "Soft light",
        "Hard light", "Color dodge", "Color burn", "Difference", "Exclusion", "Darken",
        "Lighten", "Hue", "Saturation", "Color", "Luminosity")

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val root = column()
        root.setBackgroundColor(Color.rgb(23, 24, 26))
        val before = button("Before") {}
        before.setOnTouchListener { _, e ->
            engine.before = e.action != MotionEvent.ACTION_UP && e.action != MotionEvent.ACTION_CANCEL
            redraw()
            true
        }
        root.addView(row(button("Open") { pick(1) }, before, button("Export") { export() }))
        root.addView(row(
            button("Undo") { step(undo, redo) },
            button("Redo") { step(redo, undo) },
            button("Reset") { remember(); engine.v = IntArray(47); changed() }))

        view = GLSurfaceView(this)
        view.setEGLContextClientVersion(2)
        view.setRenderer(engine)
        view.renderMode = GLSurfaceView.RENDERMODE_WHEN_DIRTY
        over = object : View(this) {
            override fun onDraw(c: Canvas) = drawGuides(c)
        }
        side = column()
        val stage = FrameLayout(this)
        stage.addView(view, FrameLayout.LayoutParams(-1, -1))
        stage.addView(over, FrameLayout.LayoutParams(-1, -1))
        stage.addView(side, FrameLayout.LayoutParams(150, -2, Gravity.END or Gravity.CENTER_VERTICAL))
        addTouch()
        root.addView(stage, LinearLayout.LayoutParams(-1, 0, 1f))

        val tools = LinearLayout(this)
        for (name in listOf("Crop", "Light", "Color", "Mixer", "Grade", "Mask", "Pick", "Files")) {
            val b = button(name) {
                if (name == "Pick") {
                    if (tool == "Crop") open("Crop")
                    picking = true
                    highlight()
                    toast("Tap a color in the photo")
                } else open(name)
            }
            b.textSize = 11f
            b.setPadding(0, 0, 0, 0)
            toolButtons[name] = b
            tools.addView(b, LinearLayout.LayoutParams(0, -2, 1f))
        }
        root.addView(tools)
        highlight()

        panel = column()
        panel.setPadding(32, 16, 32, 16)
        scroll = ScrollView(this)
        scroll.addView(panel)
        scroll.visibility = View.GONE
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 0.7f))
        setContentView(root)
    }

    override fun onPause() { super.onPause(); view.onPause() }
    override fun onResume() { super.onResume(); view.onResume() }

    // Double-tap any slider to reset it
    private val taps by lazy {
        GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDoubleTapEvent(e: MotionEvent): Boolean {
                if (e.actionMasked == MotionEvent.ACTION_UP)
                    findBar(panel, e.rawX, e.rawY)?.let { bar -> bar.post { resetBar(bar) } }
                return true
            }
        })
    }

    override fun dispatchTouchEvent(e: MotionEvent): Boolean {
        val handled = super.dispatchTouchEvent(e)
        taps.onTouchEvent(e)
        return handled
    }

    private fun findBar(v: View, x: Float, y: Float): SeekBar? {
        if (v is SeekBar) {
            val at = IntArray(2)
            v.getLocationOnScreen(at)
            val inside = x >= at[0] && x <= at[0] + v.width && y >= at[1] && y <= at[1] + v.height
            return if (inside && v.isShown) v else null
        }
        if (v is ViewGroup) for (i in 0 until v.childCount)
            findBar(v.getChildAt(i), x, y)?.let { return it }
        return null
    }

    private fun resetBar(bar: SeekBar) {
        val target = bar.tag as? Int ?: 0
        if (target < bar.min || target > bar.max) return
        val part = (target - bar.min).toFloat() / (bar.max - bar.min)
        val x = bar.paddingLeft + part * (bar.width - bar.paddingLeft - bar.paddingRight)
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val e = MotionEvent.obtain(0, 0, action, x, bar.height / 2f, 0)
            bar.onTouchEvent(e)
            e.recycle()
        }
    }

    private fun column() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

    private fun row(vararg items: View) = LinearLayout(this).apply {
        for (i in items) addView(i, LinearLayout.LayoutParams(0, -2, 1f))
    }

    private fun button(label: String, action: () -> Unit) = Button(this).apply {
        text = label
        isAllCaps = false
        setOnClickListener { action() }
    }

    private fun highlight() {
        for ((name, b) in toolButtons) {
            val on = if (name == "Pick") picking else name == tool
            b.backgroundTintList = ColorStateList.valueOf(
                if (on) Color.rgb(245, 197, 66) else Color.rgb(90, 91, 95))
            b.setTextColor(if (on) Color.BLACK else Color.WHITE)
        }
    }

    private fun redraw() {
        view.requestRender()
        over.invalidate()
    }

    private fun remember() {
        undo.addLast(engine.v.clone())
        if (undo.size > 50) undo.removeFirst()
        redo.clear()
    }

    private fun step(from: ArrayDeque<IntArray>, to: ArrayDeque<IntArray>) {
        val state = from.removeLastOrNull() ?: return
        to.addLast(engine.v.clone())
        engine.v = state
        changed()
    }

    private fun changed() {
        fill()
        redraw()
    }

    private fun open(name: String) {
        val was = tool
        tool = if (tool == name) "" else name
        scroll.visibility = if (tool.isEmpty()) View.GONE else View.VISIBLE
        if (was == "Crop" || tool == "Crop") rebuild()
        fill()
    }

    private fun fill() {
        if (tool == "Mask" && engine.layers.isEmpty() && original != null) addMask(false)
        panel.removeAllViews()
        side.removeAllViews()
        engine.selected = if (tool == "Mask" && showOverlay) current else -1
        highlight()
        if (tool == "Grade") gradePanel(this, panel, engine) { redraw() }
        if (tool == "Crop") cropPanel()
        if (tool == "Mask") maskPanel()
        if (tool == "Files") filesPanel()
        if (tool == "Light") listOf("Exposure", "Brightness", "Contrast", "Pivot", "Highlights",
            "Shadows", "Whites", "Blacks", "Midtones", "Black point", "White point",
            "Tone compression", "Highlight recovery", "Shadow recovery")
            .forEachIndexed { i, n -> slider(n, i) }
        if (tool == "Color") {
            panel.addView(row(
                button("Fix color cast") { fixCast() },
                button("Split view") { engine.split = !engine.split; redraw() }))
            listOf("Temperature", "Tint", "Saturation", "Vibrance", "Color boost", "Hue rotation")
                .forEachIndexed { i, n -> slider(n, 14 + i) }
            listOf("Cyan / Red", "Magenta / Green", "Yellow / Blue")
                .forEachIndexed { i, n -> slider(n, 44 + i) }
        }
        if (tool == "Mixer") {
            val names = listOf("Red", "Orange", "Yellow", "Green", "Cyan", "Blue", "Purple", "Magenta")
            val colors = LinearLayout(this)
            names.forEachIndexed { i, n ->
                colors.addView(button(if (i == color) "● $n" else n) { color = i; fill() })
            }
            panel.addView(HorizontalScrollView(this).apply { addView(colors) })
            listOf("Hue", "Saturation", "Luminance")
                .forEachIndexed { k, n -> slider("${names[color]} $n", 20 + color * 3 + k) }
        }
        redraw()
    }

    private fun rangeSlider(name: String, low: Int, high: Int, start: Int, set: (Int) -> Unit,
                            def: Int = 0, begin: () -> Unit = {}, done: () -> Unit = {}) {
        val label = TextView(this)
        label.setTextColor(Color.WHITE)
        label.text = "$name  $start"
        val bar = SeekBar(this)
        bar.min = low
        bar.max = high
        bar.progress = start
        bar.tag = def
        bar.setPadding(32, 16, 32, 32)
        bar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar, p: Int, user: Boolean) {
                if (!user) return
                set(p)
                label.text = "$name  $p"
                redraw()
            }
            override fun onStartTrackingTouch(s: SeekBar) = begin()
            override fun onStopTrackingTouch(s: SeekBar) = done()
        })
        panel.addView(label)
        panel.addView(bar)
    }

    private fun slider(name: String, index: Int) =
        rangeSlider(name, -100, 100, engine.v[index], { engine.v[index] = it }, begin = { remember() })

    private fun filesPanel() {
        panel.addView(row(
            button("Import .cube LUT") { pick(2) },
            button("Remove LUT") { lut = null; rebuild() }))
        var pending = lutAmount
        rangeSlider("LUT intensity", 0, 100, lutAmount, { pending = it }, def = 100,
            done = { lutAmount = pending; rebuild() })
        panel.addView(row(*listOf("JPEG", "PNG", "WebP").mapIndexed { i, n ->
            button(if (format == i) "● $n" else n) { format = i; fill() }
        }.toTypedArray()))
        rangeSlider("Quality (JPEG and WebP)", 50, 100, quality, { quality = it }, def = 100)
    }

    // ---------- Crop ----------

    private fun cropPanel() {
        val ratios = LinearLayout(this)
        for ((name, value) in listOf("Full" to 0f, "1:1" to 1f, "4:5" to 0.8f, "5:4" to 1.25f,
            "3:2" to 1.5f, "2:3" to 2f / 3, "16:9" to 16f / 9, "9:16" to 9f / 16))
            ratios.addView(button(name) { setRatio(value) })
        ratios.addView(button("Type ratio") { askRatio() })
        panel.addView(HorizontalScrollView(this).apply { addView(ratios) })
        panel.addView(row(
            button("Rotate") {
                geo.turns = (geo.turns + 1) % 4
                geo.box = RectF(0f, 0f, 1f, 1f)
                rebuild(); fill()
            },
            button("Flip") { geo.flip = !geo.flip; rebuild() },
            button("Auto level") { autoLevel() },
            button("Reset crop") { geo = Geometry(); rebuild(); fill() }))
        geoSlider("Straighten", (geo.straight / 0.15f).roundToInt()) { geo.straight = it * 0.15f }
        geoSlider("Vertical perspective", geo.vertical) { geo.vertical = it }
        geoSlider("Horizontal perspective", geo.horizontal) { geo.horizontal = it }
        panel.addView(button("Done") { open("Crop") })
    }

    private fun geoSlider(name: String, start: Int, set: (Int) -> Unit) {
        var pending = start
        rangeSlider(name, -100, 100, start, { pending = it }, done = { set(pending); rebuild() })
    }

    private fun setRatio(ratio: Float) {
        val src = original ?: return
        val (w, h) = geo.frame(src.width, src.height)
        var bw = 1f
        var bh = 1f
        if (ratio > 0) {
            if (w / h > ratio) bw = h * ratio / w else bh = w / ratio / h
        }
        geo.box = RectF((1 - bw) / 2, (1 - bh) / 2, (1 + bw) / 2, (1 + bh) / 2)
        redraw()
    }

    private fun askRatio() {
        val input = EditText(this)
        input.hint = "Example 7:5"
        AlertDialog.Builder(this).setTitle("Width:Height").setView(input)
            .setPositiveButton("OK") { _, _ ->
                val p = input.text.toString().split(":").mapNotNull { it.trim().toFloatOrNull() }
                if (p.size == 2 && p[0] > 0 && p[1] > 0) setRatio(p[0] / p[1])
                else toast("Type it like 7:5")
            }.show()
    }

    private fun autoLevel() {
        val src = original ?: return
        geo.straight = 0f
        val (m, w, h) = geo.build(src.width, src.height, true)
        geo.straight = geo.tilt(render(src, m, w, h))
        rebuild()
        fill()
    }

    // ---------- Building the photo and masks ----------

    private fun render(src: Bitmap, m: Matrix, w: Int, h: Int): Bitmap {
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        Canvas(out).drawBitmap(src, m, Paint(Paint.FILTER_BITMAP_FLAG))
        return out
    }

    private fun maskScale(src: Bitmap) = minOf(1f, 1024f / maxOf(src.width, src.height))

    private fun maskMatrix(m: Matrix, k: Float) = Matrix().apply {
        setScale(1 / k, 1 / k)
        postConcat(m)
        postScale(k, k)
    }

    private fun blank(w: Float, h: Float) = Bitmap.createBitmap(
        maxOf(1, w.toInt()), maxOf(1, h.toInt()), Bitmap.Config.ARGB_8888)

    private fun rebuild() {
        val src = original ?: return
        val old = engine.photo ?: src
        val k = maskScale(src)
        val (m, w, h) = geo.build(src.width, src.height, tool == "Crop")
        for (layer in engine.layers) {
            if (layer.whole) {
                layer.shown = blank(w * k, h * k)
                layer.shown.eraseColor(Color.BLACK)
            } else if (layer.linear) {
                val p = floatArrayOf(layer.a.x * old.width, layer.a.y * old.height,
                    layer.b.x * old.width, layer.b.y * old.height)
                val back = Matrix()
                shownMatrix.invert(back)
                back.mapPoints(p)
                m.mapPoints(p)
                layer.a.set(p[0] / w, p[1] / h)
                layer.b.set(p[2] / w, p[3] / h)
                layer.shown = blank(w * k, h * k)
                paintLinear(layer)
            } else {
                // Keep the brush strokes on the full photo, then reshape
                val back = Matrix()
                maskMatrix(shownMatrix, k).invert(back)
                val copy = Paint(Paint.FILTER_BITMAP_FLAG)
                copy.xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC)
                Canvas(layer.full).drawBitmap(layer.shown, back, copy)
                layer.shown = render(layer.full, maskMatrix(m, k),
                    maxOf(1, (w * k).toInt()), maxOf(1, (h * k).toInt()))
            }
        }
        shownMatrix = m
        val shaped = render(src, m, w, h)
        engine.photo = lut?.apply(shaped, lutAmount / 100f) ?: shaped
        engine.maskDirty = true
        engine.reload = true
        strokes.clear()
        resetZoom()
    }

    // ---------- Masks and layers ----------

    private fun addMask(linear: Boolean, whole: Boolean = false) {
        val src = original ?: return
        val photo = engine.photo ?: return
        if (engine.layers.size >= 4) return toast("4 layers is the limit for now")
        val k = maskScale(src)
        val layer = MaskLayer(linear, blank(src.width * k, src.height * k),
            blank(photo.width * k, photo.height * k), whole)
        if (whole) layer.shown.eraseColor(Color.BLACK)
        if (linear) paintLinear(layer)
        engine.layers = engine.layers + layer
        current = engine.layers.size - 1
        engine.maskDirty = true
    }

    private fun addDialog() {
        AlertDialog.Builder(this).setTitle("Add layer")
            .setItems(arrayOf("Brush (paint an area)", "Line (gradient)",
                "Whole photo (adjustment layer)")) { _, i ->
                addMask(i == 1, i == 2)
                fill()
            }.show()
    }

    private fun move(d: Int) {
        val j = current + d
        if (j !in engine.layers.indices) return
        val list = engine.layers.toMutableList()
        list.add(j, list.removeAt(current))
        engine.layers = list
        current = j
        strokes.clear()
        engine.maskDirty = true
        fill()
    }

    private fun paintLinear(layer: MaskLayer) {
        val w = layer.shown.width.toFloat()
        val h = layer.shown.height.toFloat()
        layer.shown.eraseColor(Color.TRANSPARENT)
        val paint = Paint()
        paint.shader = LinearGradient(layer.a.x * w, layer.a.y * h, layer.b.x * w, layer.b.y * h,
            Color.BLACK, Color.TRANSPARENT, Shader.TileMode.CLAMP)
        Canvas(layer.shown).drawPaint(paint)
    }

    private fun maskPanel() {
        engine.layers.forEachIndexed { i, layer ->
            val kind = if (layer.whole) "All" else if (layer.linear) "Line" else "Brush"
            val b = button("${i + 1} $kind${if (layer.on) "" else " off"}") { current = i; fill() }
            b.textSize = 11f
            if (i == current) {
                b.backgroundTintList = ColorStateList.valueOf(Color.rgb(245, 197, 66))
                b.setTextColor(Color.BLACK)
            }
            side.addView(b)
        }
        side.addView(button("+ Add") { addDialog() }.apply { textSize = 11f })

        val layer = engine.layers.getOrNull(current) ?: return
        val top = mutableListOf<View>(button("Overlay") { showOverlay = !showOverlay; fill() })
        if (!layer.linear && !layer.whole) {
            top.add(0, button(if (erase) "● Erase" else "Erase") { erase = !erase; fill() })
            top.add(1, button("Undo stroke") { undoStroke() })
        }
        panel.addView(row(*top.toTypedArray()))
        panel.addView(row(
            button(if (layer.on) "Bypass" else "● Bypassed") { layer.on = !layer.on; fill() },
            button("Earlier") { move(-1) },
            button("Later") { move(1) },
            button("Delete") {
                engine.layers = engine.layers - layer
                current = maxOf(0, current - 1)
                strokes.clear()
                engine.maskDirty = true
                if (engine.layers.isEmpty()) open("Mask") else fill()
            }))
        rangeSlider("Layer opacity", 0, 100, layer.amount, { layer.amount = it }, def = 100)
        if (!layer.linear && !layer.whole) rangeSlider("Brush size", 10, 200, brush, { brush = it }, def = 60)
        listOf("Exposure", "Contrast", "Saturation", "Temperature", "Hue shift").forEachIndexed { i, n ->
            rangeSlider("Layer $n", -100, 100, layer.v[i], { layer.v[i] = it })
        }
        rangeSlider("Only above brightness", 0, 100, layer.lo, { layer.lo = it }, def = 0)
        rangeSlider("Only below brightness", 0, 100, layer.hi, { layer.hi = it }, def = 100)
        panel.addView(TextView(this).apply {
            text = "Blend mode"
            setTextColor(Color.WHITE)
            setPadding(0, 16, 0, 0)
        })
        val modes = LinearLayout(this)
        blends.forEachIndexed { i, n ->
            modes.addView(button(if (layer.blend == i) "● $n" else n) {
                layer.blend = i
                fill()
            })
        }
        panel.addView(HorizontalScrollView(this).apply { addView(modes) })
    }

    private fun paint(layer: MaskLayer, a: PointF, b: PointF) {
        val mask = layer.shown
        val (fx, _) = fit() ?: return
        val size = brush / (view.width * fx * engine.zoom) * mask.width
        val pen = Paint(Paint.ANTI_ALIAS_FLAG)
        pen.style = Paint.Style.STROKE
        pen.strokeCap = Paint.Cap.ROUND
        pen.strokeWidth = size
        pen.maskFilter = BlurMaskFilter(maxOf(1f, size * 0.2f), BlurMaskFilter.Blur.NORMAL)
        if (erase) pen.xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR)
        Canvas(mask).drawLine(a.x * mask.width, a.y * mask.height,
            b.x * mask.width + 0.1f, b.y * mask.height, pen)
        engine.maskDirty = true
        redraw()
    }

    private fun undoStroke() {
        val (layer, saved) = strokes.removeLastOrNull() ?: return
        layer.shown = saved
        engine.maskDirty = true
        redraw()
    }

    // ---------- Screen ----------

    private fun fit(): Pair<Float, Float>? {
        val p = engine.photo ?: return null
        val s = minOf(view.width.toFloat() / p.width, view.height.toFloat() / p.height)
        return p.width * s / view.width to p.height * s / view.height
    }

    private fun toImage(x: Float, y: Float): PointF? {
        val (fx, fy) = fit() ?: return null
        val ax = (2 * x / view.width - 1 - engine.panX) / (fx * engine.zoom)
        val ay = (1 - 2 * y / view.height - engine.panY) / (fy * engine.zoom)
        return PointF((ax + 1) / 2, (1 - ay) / 2)
    }

    private fun toScreen(x: Float, y: Float): PointF {
        val (fx, fy) = fit() ?: return PointF()
        val nx = (x * 2 - 1) * fx * engine.zoom + engine.panX
        val ny = (1 - y * 2) * fy * engine.zoom + engine.panY
        return PointF((nx + 1) / 2 * view.width, (1 - ny) / 2 * view.height)
    }

    private fun drawGuides(c: Canvas) {
        if (engine.photo == null) return
        val line = Paint(Paint.ANTI_ALIAS_FLAG)
        line.color = Color.WHITE
        line.strokeWidth = 4f
        line.style = Paint.Style.STROKE
        val dot = Paint(Paint.ANTI_ALIAS_FLAG)
        dot.color = Color.WHITE
        if (tool == "Crop") {
            val a = toScreen(geo.box.left, geo.box.top)
            val b = toScreen(geo.box.right, geo.box.bottom)
            c.drawRect(a.x, a.y, b.x, b.y, line)
            for (i in 1..2) {
                val x = a.x + (b.x - a.x) * i / 3
                val y = a.y + (b.y - a.y) * i / 3
                c.drawLine(x, a.y, x, b.y, line)
                c.drawLine(a.x, y, b.x, y, line)
            }
            for (x in listOf(a.x, b.x)) for (y in listOf(a.y, b.y)) c.drawCircle(x, y, 22f, dot)
        }
        val layer = engine.layers.getOrNull(current)
        if (tool == "Mask" && layer != null && layer.linear) {
            val a = toScreen(layer.a.x, layer.a.y)
            val b = toScreen(layer.b.x, layer.b.y)
            val d = maxOf(1f, hypot(b.x - a.x, b.y - a.y))
            val px = -(b.y - a.y) / d * 2000
            val py = (b.x - a.x) / d * 2000
            val mid = PointF((a.x + b.x) / 2, (a.y + b.y) / 2)
            for (p in listOf(a, mid, b)) {
                c.drawLine(p.x - px, p.y - py, p.x + px, p.y + py, line)
                c.drawCircle(p.x, p.y, 26f, dot)
            }
        }
    }

    private fun resetZoom() {
        engine.zoom = 1f
        engine.panX = 0f
        engine.panY = 0f
        redraw()
    }

    private fun addTouch() {
        val scale = ScaleGestureDetector(this,
            object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
                override fun onScale(d: ScaleGestureDetector): Boolean {
                    if (tool == "Crop") return true
                    engine.zoom = (engine.zoom * d.scaleFactor).coerceIn(1f, 8f)
                    if (engine.zoom == 1f) resetZoom()
                    redraw()
                    return true
                }
            })
        val drag = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent) = true
            override fun onScroll(a: MotionEvent?, b: MotionEvent, dx: Float, dy: Float): Boolean {
                if (engine.zoom > 1f) {
                    engine.panX -= 2f * dx / view.width
                    engine.panY += 2f * dy / view.height
                    redraw()
                }
                return true
            }
            override fun onDoubleTap(e: MotionEvent): Boolean {
                if (tool != "Mask") resetZoom()
                return true
            }
        })
        var last: PointF? = null
        var multi = false
        var grab = ""
        view.setOnTouchListener { _, e ->
            scale.onTouchEvent(e)
            val action = e.actionMasked
            val down = action == MotionEvent.ACTION_DOWN
            val up = action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL
            if (down) {
                multi = false
                grab = ""
                last = null
            }
            val layer = engine.layers.getOrNull(current)
            if (e.pointerCount > 1 && !multi) {
                multi = true
                if (last != null && tool == "Mask" && layer != null &&
                    !layer.linear && !layer.whole) undoStroke()
                last = null
            }
            val p = toImage(e.x, e.y)
            if (picking) {
                if (action == MotionEvent.ACTION_UP && !multi) pickColor(e.x, e.y)
            } else if (tool == "Crop" && p != null) {
                if (down) grab = grabCrop(e.x, e.y)
                last?.let { if (!multi) moveCrop(grab, p.x - it.x, p.y - it.y) }
                last = p
            } else if (tool == "Mask" && layer != null && !layer.whole && p != null && !multi) {
                if (layer.linear) {
                    if (down) grab = grabLine(layer, e.x, e.y)
                    last?.let { moveLine(layer, grab, p, p.x - it.x, p.y - it.y) }
                } else {
                    if (down) {
                        strokes.addLast(layer to layer.shown.copy(Bitmap.Config.ARGB_8888, true))
                        if (strokes.size > 10) strokes.removeFirst()
                        last = p
                    }
                    last?.let { paint(layer, it, p) }
                }
                last = p
            } else drag.onTouchEvent(e)
            if (up) last = null
            true
        }
    }

    private fun near(p: PointF, x: Float, y: Float) = hypot(p.x - x, p.y - y) < 90

    private fun grabCrop(x: Float, y: Float): String {
        val a = toScreen(geo.box.left, geo.box.top)
        val b = toScreen(geo.box.right, geo.box.bottom)
        var g = ""
        if (abs(x - a.x) < 80) g += "l" else if (abs(x - b.x) < 80) g += "r"
        if (abs(y - a.y) < 80) g += "t" else if (abs(y - b.y) < 80) g += "b"
        if (g.isEmpty() && x > a.x && x < b.x && y > a.y && y < b.y) g = "move"
        return g
    }

    private fun moveCrop(grab: String, dx: Float, dy: Float) {
        val r = geo.box
        if (grab == "move") r.offset(dx.coerceIn(-r.left, 1 - r.right), dy.coerceIn(-r.top, 1 - r.bottom))
        else {
            if ('l' in grab) r.left = (r.left + dx).coerceIn(0f, r.right - 0.1f)
            if ('r' in grab) r.right = (r.right + dx).coerceIn(r.left + 0.1f, 1f)
            if ('t' in grab) r.top = (r.top + dy).coerceIn(0f, r.bottom - 0.1f)
            if ('b' in grab) r.bottom = (r.bottom + dy).coerceIn(r.top + 0.1f, 1f)
        }
        redraw()
    }

    private fun grabLine(layer: MaskLayer, x: Float, y: Float): String {
        if (near(toScreen(layer.a.x, layer.a.y), x, y)) return "a"
        if (near(toScreen(layer.b.x, layer.b.y), x, y)) return "b"
        return "move"
    }

    private fun moveLine(layer: MaskLayer, grab: String, p: PointF, dx: Float, dy: Float) {
        when (grab) {
            "a" -> layer.a.set(p.x, p.y)
            "b" -> layer.b.set(p.x, p.y)
            else -> {
                layer.a.offset(dx, dy)
                layer.b.offset(dx, dy)
            }
        }
        paintLinear(layer)
        engine.maskDirty = true
        redraw()
    }

    private fun pickColor(x: Float, y: Float) {
        picking = false
        highlight()
        val photo = engine.photo ?: return
        val p = toImage(x, y) ?: return
        if (p.x < 0 || p.x >= 1 || p.y < 0 || p.y >= 1) return
        val hsv = FloatArray(3)
        Color.colorToHSV(photo.getPixel((p.x * photo.width).toInt(), (p.y * photo.height).toInt()), hsv)
        val hues = listOf(0, 30, 60, 120, 180, 240, 275, 315)
        color = hues.indices.minByOrNull {
            val d = abs(hsv[0] - hues[it])
            minOf(d, 360 - d)
        }!!
        tool = "Mixer"
        scroll.visibility = View.VISIBLE
        fill()
    }

    private fun fixCast() {
        val p = engine.photo ?: return
        val small = Bitmap.createScaledBitmap(p, 64, 64, true)
        var r = 0f
        var g = 0f
        var b = 0f
        for (x in 0 until 64) for (y in 0 until 64) {
            val c = small.getPixel(x, y)
            r += Color.red(c)
            g += Color.green(c)
            b += Color.blue(c)
        }
        val n = 64 * 64 * 255f
        remember()
        engine.v[14] = ((b - r) / n / 0.24f * 100).toInt().coerceIn(-100, 100)
        engine.v[15] = ((g - (r + b) / 2) / n / 0.1f * 100).toInt().coerceIn(-100, 100)
        changed()
    }

    // ---------- Files ----------

    private fun pick(request: Int) {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT)
        intent.addCategory(Intent.CATEGORY_OPENABLE)
        intent.type = "*/*"
        // RAW files are often labelled as generic data, so allow those too
        if (request == 1) intent.putExtra(Intent.EXTRA_MIME_TYPES,
            arrayOf("image/*", "application/octet-stream"))
        startActivityForResult(intent, request)
    }

    override fun onActivityResult(request: Int, result: Int, data: Intent?) {
        super.onActivityResult(request, result, data)
        val uri = data?.data ?: return
        if (result != RESULT_OK) return
        if (request == 1) load(uri)
        if (request == 2) try {
            lut = Lut.parse(contentResolver.openInputStream(uri)!!.bufferedReader()
                .use { it.readText() })
            rebuild()
        } catch (e: Exception) {
            toast("Not a supported 3D .cube file")
        }
    }

    private fun isRaw(uri: Uri): Boolean {
        val name = contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME),
            null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null } ?: return false
        return name.substringAfterLast('.', "").lowercase() in
            listOf("dng", "cr2", "cr3", "nef", "nrw", "arw", "orf", "raf", "rw2", "pef", "srw")
    }

    private fun load(uri: Uri) {
        val raw = isRaw(uri)
        try {
            var b = ImageDecoder.decodeBitmap(ImageDecoder.createSource(contentResolver, uri)) { d, info, _ ->
                d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                d.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
                val long = maxOf(info.size.width, info.size.height)
                if (long > 4096) d.setTargetSize(
                    info.size.width * 4096 / long, info.size.height * 4096 / long)
            }
            if (b.config != Bitmap.Config.ARGB_8888) b = b.copy(Bitmap.Config.ARGB_8888, false)
            original = b
            geo = Geometry()
            engine.layers = listOf()
            engine.photo = null
            engine.v = IntArray(47)
            current = 0
            undo.clear()
            redo.clear()
            rebuild()
            fill()
            if (raw) toast("RAW opened with your phone's own decoder")
        } catch (e: Throwable) {
            toast(if (raw) "Your phone can't read this RAW type. DNG usually works."
                else "Couldn't open this photo")
        }
    }

    private fun export() {
        if (engine.photo == null) return toast("Open a photo first")
        if (tool == "Crop") open("Crop")
        val type = listOf("jpeg", "png", "webp")[format]
        val kind = listOf(Bitmap.CompressFormat.JPEG, Bitmap.CompressFormat.PNG,
            Bitmap.CompressFormat.WEBP)[format]
        view.queueEvent {
            val message = try {
                val out = engine.render()!!
                val info = ContentValues()
                info.put(MediaStore.Images.Media.DISPLAY_NAME,
                    "SP_${System.currentTimeMillis()}.${if (format == 0) "jpg" else type}")
                info.put(MediaStore.Images.Media.MIME_TYPE, "image/$type")
                val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, info)!!
                contentResolver.openOutputStream(uri)!!.use { out.compress(kind, quality, it) }
                "Saved to gallery"
            } catch (e: Throwable) {
                "Export failed"
            }
            runOnUiThread { toast(message) }
        }
        view.requestRender()
    }

    private fun toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_SHORT).show()
}
