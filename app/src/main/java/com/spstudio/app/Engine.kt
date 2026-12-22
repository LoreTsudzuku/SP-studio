package com.spstudio.app

import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.graphics.PointF
import android.opengl.GLES20.*
import android.opengl.GLSurfaceView
import android.opengl.GLUtils
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10

class MaskLayer(val linear: Boolean, var full: Bitmap, var shown: Bitmap,
                val whole: Boolean = false) {
    val v = IntArray(5)
    var amount = 100
    var blend = 0
    var on = true
    var lo = 0
    var hi = 100
    val a = PointF(0.5f, 0.3f)
    val b = PointF(0.5f, 0.7f)
}

class Engine : GLSurfaceView.Renderer {
    val grade = Grade()
    var v = IntArray(47)
    var photo: Bitmap? = null
    @Volatile var layers = listOf<MaskLayer>()
    @Volatile var reload = false
    @Volatile var maskDirty = false
    var selected = -1
    var before = false
    var split = false
    var inputLog = 0
    var outSpace = 0
    var zoom = 1f
    var panX = 0f
    var panY = 0f
    private var program = 0
    private var broken = false
    private var w = 1
    private var h = 1
    private val quad = ByteBuffer.allocateDirect(32).order(ByteOrder.nativeOrder()).asFloatBuffer()
        .apply { put(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)); position(0) }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        program = glCreateProgram()
        for ((type, code) in listOf(GL_VERTEX_SHADER to VS, GL_FRAGMENT_SHADER to FS)) {
            val s = glCreateShader(type)
            glShaderSource(s, code)
            glCompileShader(s)
            glAttachShader(program, s)
        }
        glBindAttribLocation(program, 0, "a")
        glLinkProgram(program)
        val status = IntArray(1)
        glGetProgramiv(program, GL_LINK_STATUS, status, 0)
        broken = status[0] == 0
        val ids = IntArray(6)
        glGenTextures(6, ids, 0)
        for (unit in 5 downTo 0) {
            glActiveTexture(GL_TEXTURE0 + unit)
            glBindTexture(GL_TEXTURE_2D, ids[unit])
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR)
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE)
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE)
        }
        reload = true
        maskDirty = true
        grade.dirty = true
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        w = width
        h = height
    }

    private fun upload() {
        if (reload) photo?.let {
            reload = false
            GLUtils.texImage2D(GL_TEXTURE_2D, 0, it, 0)
        }
        if (maskDirty) {
            maskDirty = false
            layers.forEachIndexed { i, layer ->
                glActiveTexture(GL_TEXTURE2 + i)
                GLUtils.texImage2D(GL_TEXTURE_2D, 0, layer.shown, 0)
            }
        }
        if (grade.dirty) {
            grade.dirty = false
            glActiveTexture(GL_TEXTURE1)
            GLUtils.texImage2D(GL_TEXTURE_2D, 0, grade.table(), 0)
        }
        glActiveTexture(GL_TEXTURE0)
    }

    private fun draw(width: Int, height: Int, fx: Float, fy: Float, z: Float, x: Float, y: Float, off: Boolean) {
        glViewport(0, 0, width, height)
        glClearColor(if (broken) 0.5f else 0.09f, 0.09f, 0.1f, 1f)
        glClear(GL_COLOR_BUFFER_BIT)
        val p = photo ?: return
        glUseProgram(program)
        fun loc(n: String) = glGetUniformLocation(program, n)
        glUniform4f(loc("view"), fx * z, fy * z, x, y)
        glUniform2f(loc("size"), p.width.toFloat(), p.height.toFloat())
        glUniform1fv(loc("ef"), 12, FloatArray(12) { grade.fx[it] / 100f }, 0)
        glUniform1fv(loc("adv"), 20, FloatArray(20) { grade.adv[it] / 100f }, 0)
        glUniform1f(loc("off"), if (off) 1f else 0f)
        glUniform1f(loc("inp"), inputLog.toFloat())
        // fy is negative during export: only then is the output space applied,
        // and the channel view is never saved
        glUniform1f(loc("outp"), if (fy < 0) outSpace.toFloat() else 0f)
        glUniform1f(loc("iso"), if (fy > 0) grade.iso.toFloat() else 0f)
        glUniform1fv(loc("u"), 20, FloatArray(20) { v[it] / 100f }, 0)
        glUniform3fv(loc("mx"), 8, FloatArray(24) { v[20 + it] / 100f }, 0)
        glUniform3f(loc("bal"), v[44] / 100f, v[45] / 100f, v[46] / 100f)
        glUniform1i(loc("lut"), 1)
        for (i in 0..3) glUniform1i(loc("mk$i"), 2 + i)
        for ((i, n) in listOf("lift", "gam", "gain", "offs").withIndex()) {
            val c = grade.color(i)
            glUniform3f(loc(n), c[0], c[1], c[2])
        }
        val list = layers
        glUniform1fv(loc("mv"), 20,
            FloatArray(20) { (list.getOrNull(it / 5)?.v?.get(it % 5) ?: 0) / 100f }, 0)
        val amt = FloatArray(4) {
            val l = list.getOrNull(it)
            if (l == null || !l.on) 0f else l.amount / 100f
        }
        glUniform4f(loc("amt"), amt[0], amt[1], amt[2], amt[3])
        val bm = FloatArray(4) { (list.getOrNull(it)?.blend ?: 0).toFloat() }
        glUniform4f(loc("bm"), bm[0], bm[1], bm[2], bm[3])
        val lo = FloatArray(4) { (list.getOrNull(it)?.lo ?: 0) / 100f }
        glUniform4f(loc("lrLo"), lo[0], lo[1], lo[2], lo[3])
        val hi = FloatArray(4) { (list.getOrNull(it)?.hi ?: 100) / 100f }
        glUniform4f(loc("lrHi"), hi[0], hi[1], hi[2], hi[3])
        val sel = FloatArray(4) { if (it == selected && it < list.size && fy > 0) 1f else 0f }
        glUniform4f(loc("sel"), sel[0], sel[1], sel[2], sel[3])
        glUniform1f(loc("split"), if (split && fy > 0) 0.5f else 0f)
        glVertexAttribPointer(0, 2, GL_FLOAT, false, 0, quad)
        glEnableVertexAttribArray(0)
        glDrawArrays(GL_TRIANGLE_STRIP, 0, 4)
    }

    override fun onDrawFrame(gl: GL10?) {
        upload()
        val p = photo
        var fx = 1f
        var fy = 1f
        if (p != null) {
            val s = minOf(w.toFloat() / p.width, h.toFloat() / p.height)
            fx = p.width * s / w
            fy = p.height * s / h
        }
        draw(w, h, fx, fy, zoom, panX, panY, before)
    }

    // Call on the GL thread
    fun render(): Bitmap? {
        upload()
        val p = photo ?: return null
        if (broken) return null
        val tex = IntArray(1)
        val fbo = IntArray(1)
        val old = IntArray(1)
        glGetIntegerv(GL_TEXTURE_BINDING_2D, old, 0)
        glGenTextures(1, tex, 0)
        glBindTexture(GL_TEXTURE_2D, tex[0])
        glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA, p.width, p.height, 0, GL_RGBA, GL_UNSIGNED_BYTE, null)
        glGenFramebuffers(1, fbo, 0)
        glBindFramebuffer(GL_FRAMEBUFFER, fbo[0])
        glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, tex[0], 0)
        glBindTexture(GL_TEXTURE_2D, old[0])
        var out: Bitmap? = null
        if (glCheckFramebufferStatus(GL_FRAMEBUFFER) == GL_FRAMEBUFFER_COMPLETE) {
            draw(p.width, p.height, 1f, -1f, 1f, 0f, 0f, false)
            val px = ByteBuffer.allocateDirect(p.width * p.height * 4)
            glReadPixels(0, 0, p.width, p.height, GL_RGBA, GL_UNSIGNED_BYTE, px)
            val space = ColorSpace.get(listOf(ColorSpace.Named.SRGB, ColorSpace.Named.DISPLAY_P3,
                ColorSpace.Named.ADOBE_RGB, ColorSpace.Named.BT2020)[outSpace])
            out = Bitmap.createBitmap(p.width, p.height, Bitmap.Config.ARGB_8888, true, space)
            out.copyPixelsFromBuffer(px)
        }
        glBindFramebuffer(GL_FRAMEBUFFER, 0)
        glDeleteFramebuffers(1, fbo, 0)
        glDeleteTextures(1, tex, 0)
        return out
    }
}

private const val VS = """
attribute vec2 a;
uniform vec4 view;
varying vec2 t;
void main() {
    gl_Position = vec4(a * view.xy + view.zw, 0.0, 1.0);
    t = vec2(a.x + 1.0, 1.0 - a.y) * 0.5;
}
"""

private const val FS = """
precision highp float;
varying vec2 t;
uniform sampler2D im, lut, mk0, mk1, mk2, mk3;
uniform vec2 size;
uniform float ef[12];
uniform float adv[20];
uniform vec3 lift, gam, gain, offs;
uniform float u[20];
uniform float mv[20];
uniform vec4 amt, sel, bm, lrLo, lrHi;
uniform float off;
uniform float inp;
uniform float outp;
uniform float iso;
uniform float split;
uniform vec3 bal;
uniform vec3 mx[8];
float L(vec3 c) { return dot(c, vec3(0.2126, 0.7152, 0.0722)); }
vec3 oetf(vec3 c) {
    c = clamp(c, 0.0, 1.0);
    return mix(c * 12.92, 1.055 * pow(c, vec3(1.0 / 2.4)) - 0.055, step(0.0031308, c));
}
vec3 eotf(vec3 c) {
    return mix(c / 12.92, pow((c + 0.055) / 1.055, vec3(2.4)), step(0.04045, c));
}
vec3 logToLinear(vec3 x) {
    vec3 r = x;
    for (int i = 0; i < 3; i++) {
        float v = x[i];
        if (inp < 1.5) {
            float s = v * 1023.0;
            r[i] = v >= 171.2102946929 / 1023.0
                ? pow(10.0, (s - 420.0) / 261.5) * 0.19 - 0.01
                : (s - 95.0) * 0.01125 / (171.2102946929 - 95.0);
        } else if (inp < 2.5) {
            r[i] = v > 0.149658 ? (pow(10.0, (v - 0.385537) / 0.24719) - 0.052272) / 5.555556
                : (v - 0.092809) / 5.367655;
        } else {
            r[i] = v < 0.181 ? (v - 0.125) / 5.6 : pow(10.0, (v - 0.598206) / 0.241514) - 0.00873;
        }
    }
    return max(r, vec3(0.0));
}
vec3 decodeIn(vec3 c) {
    if (inp < 0.5) return c;
    vec3 x = logToLinear(c);
    x = x * (1.0 + x / 16.0) / (1.0 + x);
    return oetf(x);
}
vec3 src(vec2 uv) { return decodeIn(texture2D(im, uv).rgb); }
vec3 outspace(vec3 c) {
    c = clamp(c, 0.0, 1.0);
    if (outp < 0.5) return c;
    vec3 l = eotf(c);
    if (outp < 1.5) {
        l = vec3(dot(vec3(0.8225, 0.1774, 0.0), l), dot(vec3(0.0332, 0.9669, 0.0), l),
            dot(vec3(0.0171, 0.0724, 0.9108), l));
        return oetf(l);
    }
    if (outp < 2.5) {
        l = vec3(dot(vec3(0.7152, 0.2848, 0.0), l), l.g, dot(vec3(0.0, 0.0412, 0.9588), l));
        return pow(clamp(l, 0.0, 1.0), vec3(1.0 / 2.19921875));
    }
    l = vec3(dot(vec3(0.6274, 0.3293, 0.0433), l), dot(vec3(0.0691, 0.9195, 0.0114), l),
        dot(vec3(0.0164, 0.0880, 0.8956), l));
    l = clamp(l, 0.0, 1.0);
    return mix(l * 4.5, 1.09929682680944 * pow(l, vec3(0.45)) - 0.09929682680944,
        step(0.018053968510807, l));
}
vec3 hsl(vec3 c) {
    float M = max(c.r, max(c.g, c.b)), m = min(c.r, min(c.g, c.b));
    float d = M - m, l = (M + m) * 0.5, h = 0.0, s = 0.0;
    if (d > 0.0001) {
        s = d / max(1.0 - abs(2.0 * l - 1.0), 0.0001);
        if (M == c.r) h = mod((c.g - c.b) / d, 6.0);
        else if (M == c.g) h = (c.b - c.r) / d + 2.0;
        else h = (c.r - c.g) / d + 4.0;
    }
    return vec3(h * 60.0, s, l);
}
vec3 rgb(vec3 h) {
    vec3 k = clamp(abs(mod(h.x / 60.0 + vec3(0.0, 4.0, 2.0), 6.0) - 3.0) - 1.0, 0.0, 1.0);
    return h.z + h.y * (k - 0.5) * (1.0 - abs(2.0 * h.z - 1.0));
}
vec3 blendMode(vec3 b, vec3 s, float m) {
    b = clamp(b, 0.0, 1.0);
    s = clamp(s, 0.0, 1.0);
    if (m < 0.5) return s;
    if (m < 1.5) return b * s;
    if (m < 2.5) return 1.0 - (1.0 - b) * (1.0 - s);
    if (m < 3.5) return mix(2.0 * b * s, 1.0 - 2.0 * (1.0 - b) * (1.0 - s), step(0.5, b));
    if (m < 4.5) return (1.0 - 2.0 * s) * b * b + 2.0 * s * b;
    if (m < 5.5) return mix(2.0 * b * s, 1.0 - 2.0 * (1.0 - b) * (1.0 - s), step(0.5, s));
    if (m < 6.5) return min(b / max(1.0 - s, vec3(0.001)), vec3(1.0));
    if (m < 7.5) return 1.0 - min((1.0 - b) / max(s, vec3(0.001)), vec3(1.0));
    if (m < 8.5) return abs(b - s);
    if (m < 9.5) return b + s - 2.0 * b * s;
    if (m < 10.5) return min(b, s);
    if (m < 11.5) return max(b, s);
    vec3 hb = hsl(b);
    vec3 hc = hsl(s);
    if (m < 12.5) return rgb(vec3(hc.x, hb.y, hb.z));
    if (m < 13.5) return rgb(vec3(hb.x, hc.y, hb.z));
    if (m < 14.5) return rgb(vec3(hc.x, hc.y, hb.z));
    return rgb(vec3(hb.x, hb.y, hc.z));
}
vec4 look(float x, float row) {
    return texture2D(lut, vec2(x * 255.0 / 256.0 + 0.5 / 256.0, (row + 0.5) / 3.0));
}
vec3 blur(float r) {
    vec2 s = r / size;
    vec2 d = s * 0.7;
    vec3 sum = src(t) * 2.0;
    sum += src(t + vec2(s.x, 0.0)) + src(t - vec2(s.x, 0.0));
    sum += src(t + vec2(0.0, s.y)) + src(t - vec2(0.0, s.y));
    sum += src(t + d) + src(t - d);
    sum += src(t + vec2(d.x, -d.y)) + src(t + vec2(-d.x, d.y));
    return sum / 10.0;
}
vec3 local(vec3 o, float area, float mode, float lo, float hi,
           float ex, float co, float sa, float te, float hu) {
    float l = L(o);
    float band = (lo <= 0.0 ? 1.0 : smoothstep(lo - 0.05, lo + 0.05, l))
        * (hi >= 1.0 ? 1.0 : 1.0 - smoothstep(hi - 0.05, hi + 0.05, l));
    vec3 e = o * pow(2.0, ex * 2.0);
    e = (e - 0.5) * (1.0 + co * 0.6) + 0.5;
    e.r += te * 0.12;
    e.b -= te * 0.12;
    e = mix(vec3(L(e)), e, 1.0 + sa);
    vec3 q = hsl(clamp(e, 0.0, 1.0));
    q.x = mod(q.x + hu * 180.0 + 360.0, 360.0);
    return mix(o, blendMode(o, rgb(q), mode), area * band);
}
vec3 advanced(vec3 start) {
    vec3 m = vec3(
        dot(vec3(1.0 + adv[0], adv[1], adv[2]), start),
        dot(vec3(adv[3], 1.0 + adv[4], adv[5]), start),
        dot(vec3(adv[6], adv[7], 1.0 + adv[8]), start));
    vec3 p = hsl(clamp(m, 0.0, 1.0));
    float lum = L(m);
    float dark = 1.0 - smoothstep(0.0, 0.5, lum);
    float bright = smoothstep(0.5, 1.0, lum);
    float middle = 1.0 - dark - bright;
    p.y *= max(0.0, 1.0 + adv[11] * dark + adv[12] * middle + adv[13] * bright);
    float cc = adv[9];
    p.y = cc > 0.0 ? pow(p.y, 1.0 - cc * 0.5) : p.y / (1.0 - cc * p.y * 2.0);
    p.z -= adv[10] * 0.3 * p.y;
    float centre = adv[15] * 100.0;
    float spread = 5.0 + adv[16] * 60.0;
    float dh = abs(mod(p.x - centre + 540.0, 360.0) - 180.0);
    float inside = (1.0 - smoothstep(spread * 0.5, spread, dh)) * smoothstep(0.05, 0.2, p.y);
    p.x = mod(p.x + adv[17] * 100.0 * inside + 360.0, 360.0);
    vec3 r = rgb(vec3(p.x, clamp(p.y, 0.0, 1.0), clamp(p.z, 0.0, 1.0)));
    float colored = smoothstep(0.0, 0.25, hsl(start).y);
    return mix(start, r, mix(1.0, colored, adv[14]));
}
void main() {
    vec3 c = src(t);
    if (off > 0.5 || t.x < split) { gl_FragColor = vec4(texture2D(im, t).rgb, 1.0); return; }
    float side = max(size.x, size.y);
    vec3 near = blur(1.5);
    float flatness = 1.0 - smoothstep(0.02, 0.15, abs(L(c) - L(near)));
    c = mix(c, near, ef[3] * flatness);
    c += (L(c) - L(near)) * ef[0] * 2.0;
    float mid = 1.0 - abs(2.0 * L(c) - 1.0);
    c += (L(c) - L(blur(side * 0.004))) * ef[1] * mid;
    c += (L(c) - L(blur(side * 0.02))) * ef[2];
    float haze = ef[4] * 0.15;
    c = (c - haze) / (1.0 - haze);
    c = mix(vec3(L(c)), c, 1.0 + ef[4] * 0.2);
    c *= pow(2.0, u[0] * 2.0);
    c += u[1] * 0.25;
    float pivot = 0.5 + u[3] * 0.3;
    c = (c - pivot) * (1.0 + u[2] * 0.6) + pivot;
    float low = u[9] * 0.2, high = 1.0 - u[10] * 0.2;
    c = (c - low) / (high - low);
    float l = clamp(L(c), 0.0, 1.0);
    c += u[4] * 0.3 * smoothstep(0.4, 1.0, l) + u[5] * 0.3 * (1.0 - smoothstep(0.0, 0.6, l));
    c += u[6] * 0.25 * l * l * l + u[7] * 0.25 * pow(1.0 - l, 3.0) + u[8] * l * (1.0 - l);
    c -= u[12] * 0.3 * smoothstep(0.6, 1.2, L(c));
    c += u[13] * 0.3 * (1.0 - smoothstep(0.0, 0.35, L(c)));
    c = mix(vec3(0.5), c, 1.0 - u[11] * 0.4);
    c.r += u[14] * 0.12;
    c.b -= u[14] * 0.12;
    c.g -= u[15] * 0.1;
    c += bal * 0.15;
    c = clamp(c, 0.0, 1.0);
    float sat = max(c.r, max(c.g, c.b)) - min(c.r, min(c.g, c.b));
    float amount = 1.0 + u[16] + u[17] * (1.0 - sat) + u[18] * 0.5 * sat;
    c = clamp(mix(vec3(L(c)), c, max(amount, 0.0)), 0.0, 1.0);
    vec3 h = hsl(c), d = vec3(0.0);
    float hs[9];
    hs[0] = 0.0; hs[1] = 30.0; hs[2] = 60.0; hs[3] = 120.0; hs[4] = 180.0;
    hs[5] = 240.0; hs[6] = 275.0; hs[7] = 315.0; hs[8] = 360.0;
    for (int i = 0; i < 8; i++) {
        float a = hs[i], z = hs[i + 1];
        if (h.x >= a && h.x < z) {
            float f = (h.x - a) / (z - a);
            for (int j = 0; j < 8; j++) {
                if (j == i) d += mx[j] * (1.0 - f);
                if (j == i + 1 || (i == 7 && j == 0)) d += mx[j] * f;
            }
        }
    }
    float k = smoothstep(0.0, 0.25, h.y);
    h.x = mod(h.x + d.x * 30.0 * k + u[19] * 180.0 + 360.0, 360.0);
    h.y = clamp(h.y * (1.0 + d.y * k), 0.0, 1.0);
    h.z = clamp(h.z + d.z * 0.25 * k, 0.0, 1.0);
    vec3 o = advanced(rgb(h));
    o = o * (1.0 + gain * 0.5) + lift * 0.25 * (1.0 - o) + offs * 0.2;
    o = pow(clamp(o, 0.0, 1.0), 1.0 / max(1.0 + gam * 0.5, vec3(0.2)));
    o = vec3(look(o.r, 0.0).r, look(o.g, 0.0).g, look(o.b, 0.0).b);
    vec3 n = hsl(o);
    float colored = smoothstep(0.0, 0.25, n.y);
    vec3 shift = (look(n.x / 360.0, 1.0).rgb * 255.0 - 128.0) / 127.0;
    float lumSat = (look(n.z, 2.0).r * 255.0 - 128.0) / 127.0;
    n.x = mod(n.x + shift.x * 90.0 * colored + 360.0, 360.0);
    n.y = clamp(n.y * (1.0 + shift.y * 2.0 * colored) * (1.0 + lumSat * 2.0), 0.0, 1.0);
    n.z = clamp(n.z + shift.z * 0.5 * colored, 0.0, 1.0);
    o = rgb(n);
    vec4 area = vec4(texture2D(mk0, t).a, texture2D(mk1, t).a,
        texture2D(mk2, t).a, texture2D(mk3, t).a);
    o = local(o, area.x * amt.x, bm.x, lrLo.x, lrHi.x, mv[0], mv[1], mv[2], mv[3], mv[4]);
    o = local(o, area.y * amt.y, bm.y, lrLo.y, lrHi.y, mv[5], mv[6], mv[7], mv[8], mv[9]);
    o = local(o, area.z * amt.z, bm.z, lrLo.z, lrHi.z, mv[10], mv[11], mv[12], mv[13], mv[14]);
    o = local(o, area.w * amt.w, bm.w, lrLo.w, lrHi.w, mv[15], mv[16], mv[17], mv[18], mv[19]);
    float lum = L(o);
    o += (rgb(vec3(ef[8] * 100.0, 1.0, 0.5)) - 0.5) * ef[9] * 0.4 * (1.0 - smoothstep(0.0, 0.6, lum));
    o += (rgb(vec3(ef[10] * 100.0, 1.0, 0.5)) - 0.5) * ef[11] * 0.4 * smoothstep(0.4, 1.0, lum);
    vec3 glow = max(blur(side * 0.01) - 0.6, 0.0) + max(blur(side * 0.025) - 0.6, 0.0);
    o = 1.0 - (1.0 - clamp(o, 0.0, 1.0)) * (1.0 - clamp(glow * ef[5] * 1.5, 0.0, 1.0));
    o *= 1.0 - ef[6] * smoothstep(0.25, 0.75, distance(t, vec2(0.5)));
    float noise = fract(sin(dot(floor(t * size / 2.0), vec2(12.9898, 78.233))) * 43758.5453);
    o += (noise - 0.5) * ef[7] * 0.25;
    o = mix(o, vec3(1.0, 0.1, 0.3), dot(area, sel) * 0.5);
    if (iso > 0.5) o = vec3(iso < 1.5 ? o.r : (iso < 2.5 ? o.g : o.b));
    gl_FragColor = vec4(outspace(o), 1.0);
}
"""
