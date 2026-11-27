package ro.arhideea.desfasurata

import android.graphics.Bitmap
import android.graphics.Color
import kotlin.math.sqrt

/**
 * Evens out brightness and colour between photos.
 *
 * At every join the two photos are compared over the area both see. The difference is split in half:
 * the left photo is corrected towards the join from its right edge, the right photo from its left edge.
 * Each photo gets a gain at its left edge and one at its right edge, blended gradually across it,
 * so the middle of a photo stays close to how it was shot and the joins meet smoothly.
 */
object Light {
    class Gain(val left: FloatArray, val right: FloatArray)

    fun gains(session: Session, smalls: Map<String, Bitmap>): List<Gain> {
        val n = session.shots.size
        val left = MutableList(n) { floatArrayOf(1f, 1f, 1f) }
        val right = MutableList(n) { floatArrayOf(1f, 1f, 1f) }
        val xs = session.xs(); val ys = session.ys()
        for (i in 1 until n) {
            val a = smalls[session.shots[i - 1].id]; val b = smalls[session.shots[i].id]
            val r = if (a != null && b != null) pairRatio(a, session.shots[i - 1], b, session.shots[i], xs[i - 1], ys[i - 1], xs[i], ys[i])
            else floatArrayOf(1f, 1f, 1f)
            for (c in 0..2) {
                val h = sqrt(r[c])
                left[i][c] = h          // brighten/darken the right photo at its left edge
                right[i - 1][c] = 1f / h // and the left photo at its right edge, meeting in the middle
            }
        }
        return List(n) { Gain(left[it], right[it]) }
    }

    /** Ratio (prev / cur) of mean channel values over the overlap. */
    private fun pairRatio(a: Bitmap, sa0: Shot, b: Bitmap, sb0: Shot, ax: Float, ay: Float, bx: Float, by: Float): FloatArray {
        val x0 = bx; val x1 = minOf(ax + sa0.w, bx + sb0.w)
        val y0 = maxOf(ay, by); val y1 = minOf(ay + sa0.h, by + sb0.h)
        val ka = a.height / sa0.h; val kb = b.height / sb0.h
        if (x1 - x0 < 0.02f || y1 - y0 < 0.2f) return floatArrayOf(1f, 1f, 1f)
        val sa = DoubleArray(3); val sb = DoubleArray(3); var cnt = 0
        val steps = 48
        for (iy in 0 until steps) for (ix in 0 until steps) {
            val gx = x0 + (x1 - x0) * (ix + 0.5f) / steps
            val gy = y0 + (y1 - y0) * (iy + 0.5f) / steps
            val pa = px(a, ka, gx - ax, gy - ay) ?: continue
            val pb = px(b, kb, gx - bx, gy - by) ?: continue
            if (sat(pa) || sat(pb) || dark(pa) || dark(pb)) continue
            sa[0] += Color.red(pa).toDouble(); sa[1] += Color.green(pa).toDouble(); sa[2] += Color.blue(pa).toDouble()
            sb[0] += Color.red(pb).toDouble(); sb[1] += Color.green(pb).toDouble(); sb[2] += Color.blue(pb).toDouble()
            cnt++
        }
        if (cnt < 100) return floatArrayOf(1f, 1f, 1f)
        return FloatArray(3) { c -> (sa[c] / sb[c].coerceAtLeast(1.0)).toFloat().coerceIn(0.4f, 2.5f) }
    }

    private fun px(b: Bitmap, k: Float, ux: Float, uy: Float): Int? {
        val x = (ux * k).toInt(); val y = (uy * k).toInt()
        if (x < 0 || y < 0 || x >= b.width || y >= b.height) return null
        return b.getPixel(x, y)
    }
    private fun sat(c: Int) = Color.red(c) > 245 || Color.green(c) > 245 || Color.blue(c) > 245
    private fun dark(c: Int) = Color.red(c) + Color.green(c) + Color.blue(c) < 15
}
