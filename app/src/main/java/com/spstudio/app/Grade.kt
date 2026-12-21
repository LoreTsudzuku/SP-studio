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
    val fx = IntArray(12)
    var showEffects = false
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
            val c = IntArray(3) { byte(master + va
