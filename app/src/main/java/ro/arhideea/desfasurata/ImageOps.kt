package ro.arhideea.desfasurata

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import java.io.File
import java.io.FileOutputStream
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

object ImageOps {
    /** longest side of the rectified photo kept for export */
    const val FULL_SIDE = 2400
    /** longest side of the preview copy used in the editor and for alignment */
    const val SMALL_SIDE = 800
    /** longest side of the original kept to redo rectification */
    const val RAW_SIDE = 3000

    /**
     * Rotates the raw camera frame upright (sensor rotation) and levels it (phone roll),
     * then crops the largest centred rectangle with the original aspect ratio, so there are no empty corners.
     */
    fun straighten(src: Bitmap, sensorRotation: Int, rollDeg: Float): Bitmap {
        val m = Matrix().apply { postRotate(sensorRotation.toFloat()) }
        val upright = Bitmap.createBitmap(src, 0, 0, src.width, src.height, m, true)
        if (upright !== src) src.recycle()
        if (abs(rollDeg) < 0.05f) return upright

        val w = upright.width.toFloat(); val h = upright.height.toFloat()
        val t = Math.toRadians(abs(rollDeg).toDouble())
        val c = cos(t).toFloat(); val s = sin(t).toFloat()
        val scale = min(w / (w * c + h * s), h / (w * s + h * c))
        val cw = (w * scale).roundToInt(); val ch = (h * scale).roundToInt()

        val out = Bitmap.createBitmap(cw, ch, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val mm = Matrix().apply {
            postTranslate(-w / 2f, -h / 2f)
            postRotate(rollDeg)
            postTranslate(cw / 2f, ch / 2f)
        }
        canvas.drawBitmap(upright, mm, Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG))
        upright.recycle()
        return out
    }

    fun scaleToHeight(b: Bitmap, h: Int): Bitmap {
        if (b.height <= h) return b
        val w = (b.width.toFloat() * h / b.height).roundToInt()
        return Bitmap.createScaledBitmap(b, w, h, true)
    }

    fun saveJpeg(b: Bitmap, f: File, q: Int = 92) {
        FileOutputStream(f).use { b.compress(Bitmap.CompressFormat.JPEG, q, it) }
    }

    /** Grayscale float image. */
    class Gray(val w: Int, val h: Int, val px: FloatArray) {
        operator fun get(x: Int, y: Int) = px[y * w + x]
    }

    fun toGray(b: Bitmap, height: Int): Gray {
        val w = (b.width.toFloat() * height / b.height).roundToInt().coerceAtLeast(8)
        val s = Bitmap.createScaledBitmap(b, w, height, true)
        val ints = IntArray(w * height)
        s.getPixels(ints, 0, w, 0, 0, w, height)
        if (s !== b) s.recycle()
        val px = FloatArray(ints.size) {
            val c = ints[it]
            0.299f * Color.red(c) + 0.587f * Color.green(c) + 0.114f * Color.blue(c)
        }
        return Gray(w, height, px)
    }

    /** [scale]: how much larger the facade appears in next than in prev (next was taken closer when > 1). */
    data class Match(val dx: Float, val dy: Float, val score: Float, val scale: Float = 1f)

    /**
     * Finds where the right part of [prevBmp] appears in the left part of [nextBmp] (normalised cross-correlation),
     * also trying small scale differences (the phone a bit closer to or farther from the facade).
     * [prevH]/[nextH] are the photos' heights in strip units. Returns dx/dy of next relative to prev in strip units,
     * measured after next is rescaled by 1/scale.
     */
    fun align(prevBmp: Bitmap, prevH: Float, nextBmp: Bitmap, nextH: Float): Match {
        val coarseH = 140
        val pc = coarseH / prevH                    // coarse pixels per unit
        val a = toGray(prevBmp, coarseH)
        val tx0 = (a.w * 0.62f).toInt(); val tx1 = (a.w * 0.88f).toInt()
        val ty0 = (a.h * 0.28f).toInt(); val ty1 = (a.h * 0.72f).toInt()
        val tw = tx1 - tx0; val th = ty1 - ty0
        val maxDy = (a.h * 0.22f).toInt()
        var best = Triple(0, 0, -2f); var bestK = 1f
        var k = 0.86f
        while (k <= 1.165f) {
            val b = toGray(nextBmp, (nextH * pc / k).roundToInt().coerceAtLeast(16))
            for (dy in -maxDy..maxDy) {
                for (x in 0..(b.w * 0.6f).toInt() - tw) {
                    val sc = ncc(a, tx0, ty0, tw, th, b, x, ty0 + dy)
                    if (sc > best.third) { best = Triple(x, dy, sc); bestK = k }
                }
            }
            k += 0.02f
        }
        // refine position and scale
        val fineH = 400
        val pf = fineH / prevH
        val r = pf / pc
        val fa = toGray(prevBmp, fineH)
        val ftx0 = (tx0 * r).toInt(); val fty0 = (ty0 * r).toInt()
        val ftw = (tw * r).toInt(); val fth = (th * r).toInt()
        var fbest = Triple((best.first * r).toInt(), (best.second * r).toInt(), -2f); var fk = bestK
        val cx = fbest.first; val cy = fbest.second
        for (kk in listOf(bestK - 0.01f, bestK - 0.005f, bestK, bestK + 0.005f, bestK + 0.01f)) {
            val fb = toGray(nextBmp, (nextH * pf / kk).roundToInt().coerceAtLeast(16))
            for (dy in cy - 5..cy + 5) for (x in cx - 5..cx + 5) {
                val sc = ncc(fa, ftx0, fty0, ftw, fth, fb, x, fty0 + dy)
                if (sc > fbest.third) { fbest = Triple(x, dy, sc); fk = kk }
            }
        }
        // prev point (ftx0, fty0) == rescaled next point (x, fty0+dy)
        val dxPx = ftx0 - fbest.first
        val dyPx = -fbest.second
        return Match(dxPx / pf, dyPx / pf, maxOf(fbest.third, best.third), fk)
    }

    fun scaleToLongSide(b: Bitmap, side: Int): Bitmap {
        val long = maxOf(b.width, b.height)
        if (long <= side) return b
        val k = side.toFloat() / long
        return Bitmap.createScaledBitmap(b, (b.width * k).roundToInt().coerceAtLeast(1), (b.height * k).roundToInt().coerceAtLeast(1), true)
    }

    private fun ncc(a: Gray, ax: Int, ay: Int, w: Int, h: Int, b: Gray, bx: Int, by: Int): Float {
        if (bx < 0 || by < 0 || bx + w > b.w || by + h > b.h || ax + w > a.w || ay + h > a.h) return -2f
        var sa = 0f; var sb = 0f; var saa = 0f; var sbb = 0f; var sab = 0f
        val step = 2
        var n = 0
        var y = 0
        while (y < h) {
            var ia = (ay + y) * a.w + ax
            var ib = (by + y) * b.w + bx
            var x = 0
            while (x < w) {
                val va = a.px[ia]; val vb = b.px[ib]
                sa += va; sb += vb; saa += va * va; sbb += vb * vb; sab += va * vb
                n++; ia += step; ib += step; x += step
            }
            y += step
        }
        val ma = sa / n; val mb = sb / n
        val cov = sab / n - ma * mb
        val va = saa / n - ma * ma; val vb = sbb / n - mb * mb
        if (va <= 1f || vb <= 1f) return -2f
        return cov / sqrt(va * vb)
    }
}
