package com.spstudio.app

import android.app.Activity
import android.content.ContentValues
import android.content.Intent
import android.graphics.*
import android.net.Uri
import android.opengl.GLSurfaceView
import android.os.Bundle
import android.provider.MediaStore
import android.view.*
import android.widget.*

class MainActivity : Activity() {
    private val engine = Engine()
    private lateinit var view: GLSurfaceView
    private lateinit var panel: LinearLayout
    private lateinit var scroll: ScrollView
    private var original: Bitmap? = null
    private var baseMask: Bitmap? = null
    private var geo = Geometry()
    private var lut: Lut? = null
    private var lutAmount = 100
    private var format = 0
    private var quality = 100
    private var tool = ""
    private var color = 0
    private var erase = false
    private var picking = false
    private var showOverlay = true
    private var brush = 60
    private val strokes = ArrayDeque<Bitmap>()
    private val undo = ArrayDeque<IntArray>()
    private val redo = ArrayDeque<IntArray>()

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val root = column()
        root.setBackgroundColor(Color.rgb(23, 24, 26))
        val before = button("Before") {}
        before.setOnTouchListener { _, e ->
            engine.before = e.action != MotionEvent.ACTION_UP && e.action != MotionEvent.ACTION_CANCEL
            view.requestRender()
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
        addZoom()
        root.addView(view, LinearLayout.LayoutParams(-1, 0, 1f))

        val tools = LinearLayout(this)
        for (name in listOf("Crop", "Light", "Color", "Mixer", "Grade", "Mask", "Pick", "Files")) {
            val b = button(name) {
                if (name == "Pick") {
                    picking = true
                    toast("Tap a color in the photo")
                } else open(name)
            }
            b.textSize = 11f
            b.setPadding(0, 0, 0, 0)
            tools.addView(b, LinearLayout.LayoutParams(0, -2, 1f))
        }
        root.addView(tools)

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

    private fun column() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

    private fun row(vararg items: View) = LinearLayout(this).apply {
        for (i in items) addView(i, LinearLayout.LayoutParams(0, -2, 1f))
    }

    private fun button(label: String, action: () -> Unit) = Button(this).apply {
        text = label
        isAllCaps = false
        setOnClickListener { action() }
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
        view.requestRender()
    }

    private fun open(name: String) {
        tool = if (tool == name) "" else name
        scroll.visibility = if (tool.isEmpty()) View.GONE else View.VISIBLE
        fill()
    }

    private fun fill() {
        panel.removeAllViews()
        if (tool == "Grade") gradePanel(this, panel, engine) { view.requestRender() }
        engine.overlay = tool == "Mask" && showOverlay
        view.requestRender()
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
                button("Split view") { engine.split = !engine.split; view.requestRender() }))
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
    }

    private fun filesPanel() {
        panel.addView(row(
            button("Import .cube LUT") { pick(2) },
            button("Remove LUT") { lut = null; applyGeo {} }))
        var pending = lutAmount
        rangeSlider("LUT intensity", 0, 100, lutAmount, { pending = it }) {
            applyGeo { lutAmount = pending }
        }
        panel.addView(row(*listOf("JPEG", "PNG", "WebP").mapIndexed { i, n ->
            button(if (format == i) "● $n" else n) { format = i; fill() }
        }.toTypedArray()))
        rangeSlider("Quality (JPEG and WebP)", 50, 100, quality, { quality = it })
    }

    private fun cropPanel() {
        val ratios = LinearLayout(this)
        for ((name, value) in listOf("Original" to 0f, "1:1" to 1f, "4:5" to 0.8f,
            "5:4" to 1.25f, "3:2" to 1.5f, "2:3" to 2f / 3, "16:9" to 16f / 9, "9:16" to 9f / 16))
            ratios.addView(button(if (geo.ratio == value) "● $name" else name) {
                applyGeo { geo.ratio = value }
            })
        panel.addView(HorizontalScrollView(this).apply { addView(ratios) })
        panel.addView(row(
            button("Rotate") { applyGeo { geo.turns = (geo.turns + 1) % 4 } },
            button("Flip") { applyGeo { geo.flip = !geo.flip } },
            button("Auto level") { autoLevel() },
            button("Reset crop") { applyGeo { geo = Geometry() } }))
        geoSlider("Straighten", -100, 100, (geo.straight / 15 * 100).toInt()) { geo.straight = it * 0.15f }
        geoSlider("Vertical perspective", -100, 100, geo.vertical) { geo.vertical = it }
        geoSlider("Horizontal perspective", -100, 100, geo.horizontal) { geo.horizontal = it }
        geoSlider("Crop size", 20, 100, geo.size) { geo.size = it }
        geoSlider("Move left / right", -100, 100, geo.x) { geo.x = it }
        geoSlider("Move up / down", -100, 100, geo.y) { geo.y = it }
    }

    // Applies when the finger lifts
    private fun geoSlider(name: String, low: Int, high: Int, start: Int, set: (Int) -> Unit) {
        var pending = start
        rangeSlider(name, low, high, start, { pending = it }) { applyGeo { set(pending) } }
    }

    private fun autoLevel() {
        val src = original ?: return
        applyGeo {
            geo.straight = 0f
            val (m, w, h) = geo.build(src.width, src.height)
            geo.straight = geo.tilt(render(src, m, w, h))
        }
    }

    private fun render(src: Bitmap, m: Matrix, w: Int, h: Int): Bitmap {
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        Canvas(out).drawBitmap(src, m, Paint(Paint.FILTER_BITMAP_FLAG))
        return out
    }

    private fun maskMatrix(m: Matrix, k: Float) = Matrix().apply {
        setScale(1 / k, 1 / k)
        postConcat(m)
        postScale(k, k)
    }

    private fun applyGeo(change: () -> Unit) {
        val src = original ?: return
        val base = baseMask ?: return
        val mask = engine.mask ?: return
        val k = base.width.toFloat() / src.width
        // Save the current mask back onto the full photo
        val back = Matrix()
        maskMatrix(geo.build(src.width, src.height).first, k).invert(back)
        val copy = Paint(Paint.FILTER_BITMAP_FLAG)
        copy.xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC)
        Canvas(base).drawBitmap(mask, back, copy)
        change()
        val (m, w, h) = geo.build(src.width, src.height)
        engine.mask = render(base, maskMatrix(m, k),
            maxOf(1, (w * k).toInt()), maxOf(1, (h * k).toInt()))
        val shaped = render(src, m, w, h)
        engine.photo = lut?.apply(shaped, lutAmount / 100f) ?: shaped
        engine.maskDirty = true
        engine.reload = true
        strokes.clear()
        resetZoom()
        fill()
    }

    private fun slider(name: String, index: Int) {
        rangeSlider(name, -100, 100, engine.v[index], { engine.v[index] = it }, begin = { remember() })
    }

    private fun maskPanel() {
        panel.addView(row(
            button(if (erase) "Paint" else "● Paint") { erase = false; fill() },
            button(if (erase) "● Erase" else "Erase") { erase = true; fill() },
            button("Overlay") { showOverlay = !showOverlay; fill() },
            button("Undo stroke") { undoStroke() }))
        rangeSlider("Brush size", 10, 200, brush, { brush = it })
        listOf("Exposure", "Contrast", "Saturation", "Temperature", "Hue shift")
            .forEachIndexed { i, n -> rangeSlider("Mask $n", -100, 100, engine.m[i], { engine.m[i] = it }) }
    }

    private fun rangeSlider(name: String, low: Int, high: Int, start: Int, set: (Int) -> Unit,
                            begin: () -> Unit = {}, done: () -> Unit = {}) {
        val label = TextView(this)
        label.setTextColor(Color.WHITE)
        label.text = "$name  $start"
        val bar = SeekBar(this)
        bar.min = low
        bar.max = high
        bar.progress = start
        bar.setPadding(32, 16, 32, 32)
        bar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar, p: Int, user: Boolean) {
                if (!user) return
                set(p)
                label.text = "$name  $p"
                view.requestRender()
            }
            override fun onStartTrackingTouch(s: SeekBar) = begin()
            override fun onStopTrackingTouch(s: SeekBar) = done()
        })
        panel.addView(label)
        panel.addView(bar)
    }

    private fun rangeSlider(name: String, low: Int, high: Int, start: Int,
                            set: (Int) -> Unit, done: () -> Unit) {
        rangeSlider(name, low, high, start, set, {}, done)
    }

    private fun resetZoom() {
        engine.zoom = 1f
        engine.panX = 0f
        engine.panY = 0f
        view.requestRender()
    }

    private fun addZoom() {
        val scale = ScaleGestureDetector(this,
            object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
                override fun onScale(d: ScaleGestureDetector): Boolean {
                    engine.zoom = (engine.zoom * d.scaleFactor).coerceIn(1f, 8f)
                    if (engine.zoom == 1f) resetZoom()
                    view.requestRender()
                    return true
                }
            })
        val drag = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent) = true
            override fun onScroll(a: MotionEvent?, b: MotionEvent, dx: Float, dy: Float): Boolean {
                if (engine.zoom > 1f) {
                    engine.panX -= 2f * dx / view.width
                    engine.panY += 2f * dy / view.height
                    view.requestRender()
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
        view.setOnTouchListener { _, e ->
            scale.onTouchEvent(e)
            val action = e.actionMasked
            if (action == MotionEvent.ACTION_DOWN) multi = false
            if (e.pointerCount > 1 && !multi) {
                multi = true
                if (last != null) undoStroke()
                last = null
            }
            val painting = tool == "Mask" && !picking
            if (painting && !multi) {
                val p = toImage(e.x, e.y)
                val mask = engine.mask
                if (p != null && mask != null) {
                    if (action == MotionEvent.ACTION_DOWN) {
                        strokes.addLast(mask.copy(Bitmap.Config.ARGB_8888, true))
                        if (strokes.size > 10) strokes.removeFirst()
                        last = p
                    }
                    last?.let { paint(it, p) }
                    last = p
                }
            }
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) last = null
            if (picking) {
                if (action == MotionEvent.ACTION_UP && !multi) pickColor(e.x, e.y)
            } else if (!painting || multi) drag.onTouchEvent(e)
            true
        }
    }

    private fun fit(): Pair<Float, Float>? {
        val p = engine.photo ?: return null
        val s = minOf(view.width.toFloat() / p.width, view.height.toFloat() / p.height)
        return p.width * s / view.width to p.height * s / view.height
    }

    // Screen point to photo position (0 to 1)
    private fun toImage(x: Float, y: Float): PointF? {
        val (fx, fy) = fit() ?: return null
        val ax = (2 * x / view.width - 1 - engine.panX) / (fx * engine.zoom)
        val ay = (1 - 2 * y / view.height - engine.panY) / (fy * engine.zoom)
        return PointF((ax + 1) / 2, (1 - ay) / 2)
    }

    private fun paint(a: PointF, b: PointF) {
        val mask = engine.mask ?: return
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
        view.requestRender()
    }

    private fun undoStroke() {
        engine.mask = strokes.removeLastOrNull() ?: return
        engine.maskDirty = true
        view.requestRender()
    }

    private fun pickColor(x: Float, y: Float) {
        picking = false
        val photo = engine.photo ?: return
        val p = toImage(x, y) ?: return
        if (p.x < 0 || p.x >= 1 || p.y < 0 || p.y >= 1) return
        val hsv = FloatArray(3)
        Color.colorToHSV(photo.getPixel((p.x * photo.width).toInt(), (p.y * photo.height).toInt()), hsv)
        val hues = listOf(0, 30, 60, 120, 180, 240, 275, 315)
        color = hues.indices.minByOrNull {
            val d = kotlin.math.abs(hsv[0] - hues[it])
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

    private fun pick(request: Int) {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT)
        intent.addCategory(Intent.CATEGORY_OPENABLE)
        intent.type = if (request == 1) "image/*" else "*/*"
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
            applyGeo {}
        } catch (e: Exception) {
            toast("Not a supported 3D .cube file")
        }
    }

    private fun load(uri: Uri) {
        try {
            var b = ImageDecoder.decodeBitmap(ImageDecoder.createSource(contentResolver, uri)) { d, info, _ ->
                d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                d.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
                val long = maxOf(info.size.width, info.size.height)
                if (long > 4096) d.setTargetSize(
                    info.size.width * 4096 / long, info.size.height * 4096 / long)
            }
            if (b.config != Bitmap.Config.ARGB_8888) b = b.copy(Bitmap.Config.ARGB_8888, false)
            val k = minOf(1f, 1024f / maxOf(b.width, b.height))
            val blank = Bitmap.createBitmap(maxOf(1, (b.width * k).toInt()),
                maxOf(1, (b.height * k).toInt()), Bitmap.Config.ARGB_8888)
            original = b
            baseMask = blank
            geo = Geometry()
            engine.mask = blank.copy(Bitmap.Config.ARGB_8888, true)
            engine.photo = b
            engine.maskDirty = true
            engine.reload = true
            engine.v = IntArray(47)
            engine.m = IntArray(5)
            strokes.clear()
            undo.clear()
            redo.clear()
            resetZoom()
            if (lut != null) applyGeo {} else fill()
        } catch (e: Exception) {
            toast("Couldn't open this photo")
        }
    }

    private fun export() {
        if (engine.photo == null) return toast("Open a photo first")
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
