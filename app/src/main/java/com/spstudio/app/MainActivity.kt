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
    private var tool = ""
    private var color = 0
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
        root.addView(row(button("Open") { pick() }, before, button("Export") { export() }))
        root.addView(row(
            button("Undo") { step(undo, redo) },
            button("Redo") { step(redo, undo) },
            button("Reset") { remember(); engine.v = IntArray(44); changed() }))

        view = GLSurfaceView(this)
        view.setEGLContextClientVersion(2)
        view.setRenderer(engine)
        view.renderMode = GLSurfaceView.RENDERMODE_WHEN_DIRTY
        addZoom()
        root.addView(view, LinearLayout.LayoutParams(-1, 0, 1f))
        root.addView(row(button("☀ Light") { open("Light") }, button("🌡 Color") { open("Color") },
            button("🎨 Mixer") { open("Mixer") }))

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
        if (tool == "Light") listOf("Exposure", "Brightness", "Contrast", "Pivot", "Highlights",
            "Shadows", "Whites", "Blacks", "Midtones", "Black point", "White point",
            "Tone compression", "Highlight recovery", "Shadow recovery")
            .forEachIndexed { i, n -> slider(n, i) }
        if (tool == "Color") listOf("Temperature", "Tint", "Saturation", "Vibrance",
            "Color boost", "Hue rotation")
            .forEachIndexed { i, n -> slider(n, 14 + i) }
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

    private fun slider(name: String, index: Int) {
        val label = TextView(this)
        label.setTextColor(Color.WHITE)
        label.text = "$name  ${engine.v[index]}"
        val bar = SeekBar(this)
        bar.max = 200
        bar.progress = engine.v[index] + 100
        bar.setPadding(32, 16, 32, 32)
        bar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar, p: Int, user: Boolean) {
                if (!user) return
                engine.v[index] = p - 100
                label.text = "$name  ${p - 100}"
                view.requestRender()
            }
            override fun onStartTrackingTouch(s: SeekBar) = remember()
            override fun onStopTrackingTouch(s: SeekBar) {}
        })
        panel.addView(label)
        panel.addView(bar)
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
                resetZoom()
                return true
            }
        })
        view.setOnTouchListener { _, e ->
            scale.onTouchEvent(e)
            drag.onTouchEvent(e)
            true
        }
    }

    private fun pick() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT)
        intent.addCategory(Intent.CATEGORY_OPENABLE)
        intent.type = "image/*"
        startActivityForResult(intent, 1)
    }

    override fun onActivityResult(request: Int, result: Int, data: Intent?) {
        super.onActivityResult(request, result, data)
        val uri = data?.data ?: return
        if (request == 1 && result == RESULT_OK) load(uri)
    }

    private fun load(uri: Uri) {
        try {
            var b = ImageDecoder.decodeBitmap(ImageDecoder.createSource(contentResolver, uri)) { d, info, _ ->
                d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                val long = maxOf(info.size.width, info.size.height)
                if (long > 4096) d.setTargetSize(
                    info.size.width * 4096 / long, info.size.height * 4096 / long)
            }
            if (b.config != Bitmap.Config.ARGB_8888) b = b.copy(Bitmap.Config.ARGB_8888, false)
            engine.photo = b
            engine.reload = true
            engine.v = IntArray(44)
            undo.clear()
            redo.clear()
            resetZoom()
            fill()
        } catch (e: Exception) {
            toast("Couldn't open this photo")
        }
    }

    private fun export() {
        if (engine.photo == null) return toast("Open a photo first")
        view.queueEvent {
            val message = try {
                val out = engine.render()!!
                val info = ContentValues()
                info.put(MediaStore.Images.Media.DISPLAY_NAME, "SP_${System.currentTimeMillis()}.jpg")
                info.put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, info)!!
                contentResolver.openOutputStream(uri)!!.use {
                    out.compress(Bitmap.CompressFormat.JPEG, 100, it)
                }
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
