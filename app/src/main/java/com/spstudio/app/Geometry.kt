package com.spstudio.app

import android.graphics.*
import kotlin.math.*

class Geometry {
    var turns = 0
    var flip = false
    var straight = 0f
    var vertical = 0
    var horizontal = 0
    // Crop box, 0 to 1
    var box = RectF(0f, 0f, 1f, 1f)

    fun frame(width: Int, height: Int): Pair<Float, Float> =
        if (turns % 2 == 0) width.toFloat() to height.toFloat()
        else height.toFloat() to width.toFloat()

    fun build(width: Int, height: Int, full: Boolean): Triple<Matrix, Int, Int> {
        val m = Matrix()
        m.postTranslate(-width / 2f, -height / 2f)
        if (flip) m.postScale(-1f, 1f)
        m.postRotate(turns * 90f)
        val (w, h) = frame(width, height)
        val a = w / 2
        val b = h / 2
        val v = vertical / 100f * 0.2f
        val z = horizontal / 100f * 0.2f
        val top = 1 + max(v, 0f)
        val bottom = 1 + max(-v, 0f)
        val left = 1 + max(z, 0f)
        val right = 1 + max(-z, 0f)
        val from = floatArrayOf(-a, -b, a, -b, a, b, -a, b)
        val to = floatArrayOf(-a * top, -b * left, a * top, -b * right,
            a * bottom, b * right, -a * bottom, b * left)
        m.postConcat(Matrix().apply { setPolyToPoly(from, 0, to, 0, 4) })
        m.postRotate(straight)
        val r = Math.toRadians(abs(straight).toDouble())
        val cover = (cos(r) + sin(r) * max(w / h, h / w)).toFloat()
        m.postScale(cover, cover)
        val c = if (full) RectF(0f, 0f, 1f, 1f) else box
        m.postTranslate(w / 2 - c.left * w, h / 2 - c.top * h)
        return Triple(m, max(1, (c.width() * w).toInt()), max(1, (c.height() * h).toInt()))
    }

    fun tilt(photo: Bitmap): Float {
        val s = 320f / max(photo.width, photo.height)
        val small = Bitmap.createScaledBitmap(photo,
            max(3, (photo.width * s).toInt()), max(3, (photo.height * s).toInt()), true)
        fun gray(i: Int, j: Int): Float {
            val c = small.getPixel(i, j)
            return Color.red(c) * 0.3f + Color.green(c) * 0.6f + Color.blue(c) * 0.1f
        }
        val bins = FloatArray(41)
        for (i in 1 until small.width - 1) for (j in 1 until small.height - 1) {
            val gx = gray(i + 1, j) - gray(i - 1, j)
            val gy = gray(i, j + 1) - gray(i, j - 1)
            val power = hypot(gx, gy)
            if (power < 30) continue
            val angle = Math.toDegrees(atan2(gy, gx).toDouble())
            val off = ((angle + 405) % 90) - 45
            if (abs(off) <= 10) bins[((off + 10) * 2).roundToInt()] += power
        }
        val best = bins.indices.maxByOrNull { bins[it] }!!
        return if (bins[best] == 0f) 0f else -(best / 2f - 10)
    }
}
