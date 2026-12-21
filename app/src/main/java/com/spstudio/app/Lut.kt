package com.spstudio.app

import android.graphics.Bitmap

class Lut(private val n: Int, private val data: FloatArray) {
    fun apply(src: Bitmap, amount: Float): Bitmap {
        val out = src.copy(Bitmap.Config.ARGB_8888, true)
        val row = IntArray(out.width)
        val step = intArrayOf(3, n * 3, n * n * 3)
        for (y in 0 until out.height) {
            out.getPixels(row, 0, out.width, 0, y, out.width, 1)
            for (x in row.indices) {
                val p = row[x]
                val c = floatArrayOf((p shr 16 and 255) / 255f, (p shr 8 and 255) / 255f,
                    (p and 255) / 255f)
                var base = 0
                val f = FloatArray(3)
                for (i in 0..2) {
                    val pos = c[i] * (n - 1)
                    val low = pos.toInt().coerceAtMost(n - 2)
                    f[i] = pos - low
                    base += low * step[i]
                }
                var result = p and -0x1000000
                for (ch in 0..2) {
                    var v = 0f
                    for (corner in 0..7) {
                        var at = base + ch
                        var weight = 1f
                        for (i in 0..2) {
                            if (corner shr i and 1 == 1) {
                                at += step[i]
                                weight *= f[i]
                            } else weight *= 1 - f[i]
                        }
                        v += data[at] * weight
                    }
                    val mixed = c[ch] + (v - c[ch]) * amount
                    result = result or ((mixed * 255 + 0.5f).toInt().coerceIn(0, 255) shl (16 - ch * 8))
                }
                row[x] = result
            }
            out.setPixels(row, 0, out.width, 0, y, out.width, 1)
        }
        return out
    }

    companion object {
        fun parse(text: String): Lut {
            var n = 0
            val values = ArrayList<Float>()
            for (line in text.lineSequence()) {
                val parts = line.trim().split(Regex("\\s+"))
                if (parts[0] == "LUT_3D_SIZE") n = parts[1].toInt()
                else if (parts.size == 3 && parts[0].toFloatOrNull() != null)
                    parts.forEach { values.add(it.toFloat()) }
            }
            require(n in 2..65 && values.size == n * n * n * 3)
            return Lut(n, values.toFloatArray())
        }
    }
}
