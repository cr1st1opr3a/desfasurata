package ro.arhideea.desfasurata

import android.graphics.Bitmap
import android.graphics.Color
import kotlin.math.exp
import kotlin.math.ln

/**
 * Evens out brightness and colour between photos (the phone changes exposure from shot to shot).
 * For each pair, compares the area both photos see and derives per-channel gains, chained along the strip.
 * Returns gains as [r, g, b] per photo, normalised so the strip keeps its average brightness.
 */
object Light {
    fun gains(session: Session, smalls: Map<String, Bitmap>): List<FloatArray> {
        val n = session.shots.size
        val out = MutableList(n) { floatArrayOf(1f, 1f, 1f) }
        if (n < 2) return out
        val xs = session.xs(); val ys = session.ys()
        for (i in 1 until n) {
            val a = smalls[session.shots[i - 1].id]; val b = smalls[session.shots[i].id]
            val ratio = if (a != null && b != null) pairRatio(a, b, xs[i - 1], ys[i - 1], xs[i], ys[i], session.aspect)
            else floatArrayOf(1f, 1f, 1f)
            out[i] = FloatArray(3) { c -> (out[i - 1][c] * ratio[c]).coerceIn(0.25f, 4f) }
        }
        // normalise: geometric mean of each channel = 1
        for (c in 0..2) {
            val gm = exp(out.sumOf { ln(it[c].toDouble()) } / n).toFloat()
            out.forEach { it[c] /= gm }
        }
        return out
    }

    /** Ratio (prev / cur) of mean channel values over the overlap. */
    private fun pairRatio(a: Bitmap, b: Bitmap, ax: Float, ay: Float, bx: Float, by: Float, aspect: Float): FloatArray {
        val x0 = bx; val x1 = ax + aspect
        val y0 = maxOf(ay, by); val y1 = minOf(ay, by) + 1f
        if (x1 - x0 < 0.02f || y1 - y0 < 0.2f) return floatArrayOf(1f, 1f, 1f)
        val sa = DoubleArray(3); val sb = DoubleArray(3); var cnt = 0
        val steps = 48
        for (iy in 0 until steps) for (ix in 0 until steps) {
            val gx = x0 + (x1 - x0) * (ix + 0.5f) / steps
            val gy = y0 + (y1 - y0) * (iy + 0.5f) / steps
            val pa = px(a, gx - ax, gy - ay) ?: continue
            val pb = px(b, gx - bx, gy - by) ?: continue
            if (sat(pa) || sat(pb) || dark(pa) || dark(pb)) continue
            sa[0] += Color.red(pa).toDouble(); sa[1] += Color.green(pa).toDouble(); sa[2] += Color.blue(pa).toDouble()
            sb[0] += Color.red(pb).toDouble(); sb[1] += Color.green(pb).toDouble(); sb[2] += Color.blue(pb).toDouble()
            cnt++
        }
        if (cnt < 100) return floatArrayOf(1f, 1f, 1f)
        return FloatArray(3) { c -> (sa[c] / sb[c].coerceAtLeast(1.0)).toFloat().coerceIn(0.4f, 2.5f) }
    }

    private fun px(b: Bitmap, ux: Float, uy: Float): Int? {
        val x = (ux * b.height).toInt(); val y = (uy * b.height).toInt()
        if (x < 0 || y < 0 || x >= b.width || y >= b.height) return null
        return b.getPixel(x, y)
    }
    private fun sat(c: Int) = Color.red(c) > 245 || Color.green(c) > 245 || Color.blue(c) > 245
    private fun dark(c: Int) = Color.red(c) + Color.green(c) + Color.blue(c) < 15
}
