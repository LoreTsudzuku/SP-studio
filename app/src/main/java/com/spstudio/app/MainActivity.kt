package com.spstudio.app

import android.app.Activity
import android.content.ContentValues
import android.content.Intent
import android.graphics.*
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import android.transition.TransitionManager
import android.view.*
import android.widget.*
import kotlin.math.pow

class MainActivity : Activity() {
    private lateinit var image: ImageView
    private lateinit var root: LinearLayout
    private lateinit var panel: LinearLayout
    private lateinit var scroll: ScrollView
    private var photo: Bitmap? = null
    private var tool = ""
    private val values = mutableMapOf<String, Int>()

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        root = column()
        root.setBackgroundColor(Color.rgb(23, 24, 26))

        val top = LinearLayout(this)
        top.gravity = Gravity.CENTER_VERTICAL
        val title = TextView(this)
        title.text = "SP studio"
        title.textSize = 20f
        title.setTextColor(Color.WHITE)
        title.setPadding(32, 0, 0, 0)
        top.addView(title, LinearLayout.LayoutParams(0, -2, 1f))
        top.addView(button("Open") { pick() })
        val before = button("Before") {}
        before.setOnTouchListener { _, e ->
            if (e.action == MotionEvent.ACTION_DOWN) image.colorFilter = null
            if (e.action == MotionEvent.ACTION_UP || e.action == MotionEvent.ACTION_CANCEL) refresh()
            true
        }
        top.addView(before)
        top.addView(button("Export") { export() })
        root.addView(top)

        image = ImageView(this)
        val stage = FrameLayout(this)
        stage.addView(image, FrameLayout.LayoutParams(-1, -1))
        addZoom(stage)
        root.addView(stage, LinearLayout.LayoutParams(-1, 0, 1f))

        val tools = LinearLayout(this)
        for ((name, label) in listOf("Light" to "☀ Light", "Color" to "🎨 Color"))
            tools.addView(button(label) { show(name) }, LinearLayout.LayoutParams(0, -2, 1f))
        root.addView(tools)

        panel = column()
        panel.setPadding(32, 16, 32, 16)
        scroll = ScrollView(this)
        scroll.addView(panel)
        scroll.visibility = View.GONE
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 0.6f))
        setContentView(root)
    }

    private fun column() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

    private fun button(label: String, action: () -> Unit) = Button(this).apply {
        text = label
        isAllCaps = false
        setOnClickListener { action() }
    }

    private fun show(name: String) {
        tool = if (tool == name) "" else name
        TransitionManager.beginDelayedTransition(root)
        scroll.visibility = if (tool.isEmpty()) View.GONE else View.VISIBLE
        panel.removeAllViews()
        val names = when (tool) {
            "Light" -> listOf("Exposure", "Brightness", "Contrast")
            "Color" -> listOf("Saturation", "Temperature", "Tint")
            else -> emptyList()
        }
        for (n in names) slider(n)
    }

    private fun slider(name: String) {
        val label = TextView(this)
        label.setTextColor(Color.WHITE)
        label.text = "$name  ${values[name] ?: 0}"
        val bar = SeekBar(this)
        bar.max = 200
        bar.progress = (values[name] ?: 0) + 100
        bar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar, p: Int, user: Boolean) {
                values[name] = p - 100
                label.text = "$name  ${p - 100}"
                refresh()
            }
            override fun onStartTrackingTouch(s: SeekBar) {}
            override fun onStopTrackingTouch(s: SeekBar) {}
        })
        panel.addView(label)
        panel.addView(bar)
    }

    private fun value(name: String) = (values[name] ?: 0) / 100f

    private fun filter(): ColorMatrixColorFilter {
        val m = ColorMatrix()
        m.setSaturation(1f + value("Saturation"))
        val e = 2f.pow(value("Exposure"))
        val t = value("Temperature") * 0.2f
        val g = 1f - value("Tint") * 0.2f
        m.postConcat(ColorMatrix().apply { setScale(e * (1f + t), e * g, e * (1f - t), 1f) })
        val c = 1f + value("Contrast") * 0.5f
        val o = 128f * (1f - c) + value("Brightness") * 60f
        m.postConcat(ColorMatrix(floatArrayOf(
            c, 0f, 0f, 0f, o,
            0f, c, 0f, 0f, o,
            0f, 0f, c, 0f, o,
            0f, 0f, 0f, 1f, 0f
        )))
        return ColorMatrixColorFilter(m)
    }

    private fun refresh() {
        image.colorFilter = filter()
    }

    private fun addZoom(stage: View) {
        val scale = ScaleGestureDetector(this,
            object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
                override fun onScale(d: ScaleGestureDetector): Boolean {
                    val z = (image.scaleX * d.scaleFactor).coerceIn(1f, 8f)
                    image.scaleX = z
                    image.scaleY = z
                    if (z == 1f) {
                        image.translationX = 0f
                        image.translationY = 0f
                    }
                    return true
                }
            })
        val drag = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent) = true
            override fun onScroll(a: MotionEvent?, b: MotionEvent, dx: Float, dy: Float): Boolean {
                if (image.scaleX > 1f) {
                    image.translationX -= dx
                    image.translationY -= dy
                }
                return true
            }
            override fun onDoubleTap(e: MotionEvent): Boolean {
                resetZoom()
                return true
            }
        })
        stage.setOnTouchListener { _, e ->
            scale.onTouchEvent(e)
            drag.onTouchEvent(e)
            true
        }
    }

    private fun resetZoom() {
        image.scaleX = 1f
        image.scaleY = 1f
        image.translationX = 0f
        image.translationY = 0f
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
            val source = ImageDecoder.createSource(contentResolver, uri)
            photo = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                val long = maxOf(info.size.width, info.size.height)
                if (long > 4096) decoder.setTargetSize(
                    info.size.width * 4096 / long, info.size.height * 4096 / long)
            }
            image.setImageBitmap(photo)
            resetZoom()
            refresh()
        } catch (e: Exception) {
            toast("Couldn't open this photo")
        }
    }

    private fun export() {
        val src = photo ?: return toast("Open a photo first")
        try {
            val out = Bitmap.createBitmap(src.width, src.height, Bitmap.Config.ARGB_8888)
            val paint = Paint()
            paint.colorFilter = filter()
            Canvas(out).drawBitmap(src, 0f, 0f, paint)
            val info = ContentValues()
            info.put(MediaStore.Images.Media.DISPLAY_NAME, "SP_${System.currentTimeMillis()}.jpg")
            info.put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, info)!!
            contentResolver.openOutputStream(uri)!!.use {
                out.compress(Bitmap.CompressFormat.JPEG, 100, it)
            }
            toast("Saved to gallery")
        } catch (e: Exception) {
            toast("Export failed")
        }
    }

    private fun toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_SHORT).show()
}
