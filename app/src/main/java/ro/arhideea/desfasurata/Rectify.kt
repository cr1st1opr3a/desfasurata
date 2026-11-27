package ro.arhideea.desfasurata

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Re-projects a photo onto a vertical plane facing a chosen horizontal direction (the street front):
 * verticals become vertical and horizontals of a facade parallel to that plane become horizontal.
 *
 * Output coordinates are "normalised": 1 unit = the camera focal length, so every photo of a strip
 * has the same scale, whatever its crop or orientation.
 */
object Rectify {
    class Result(val bitmap: Bitmap, val left: Float, val top: Float, val w: Float, val h: Float)

    /**
     * @param raw photo in the phone's natural portrait frame (x = device right, y = device down)
     * @param fpx focal length in pixels of [raw]
     * @param rot device->world rotation at the moment of the shot
     * @param heading world heading (radians) the virtual camera should face
     * @param maxSide longest side of the output, px
     */
    fun process(raw: Bitmap, fpx: Float, rot: FloatArray, heading: Float, maxSide: Int): Result? {
        val m = realToVirtual(rot, heading)
        val cx = raw.width / 2f; val cy = raw.height / 2f

        // where the photo's corners land in the virtual view
        val corners = arrayOf(0f to 0f, raw.width.toFloat() to 0f, raw.width.toFloat() to raw.height.toFloat(), 0f to raw.height.toFloat())
        val p = corners.map { (u, v) -> project(m, (u - cx) / fpx, (v - cy) / fpx) ?: return null }
        // largest axis-aligned rectangle inside the (convex) quad: use the inner corner coordinates.
        // the quad may be rotated by a quarter turn (landscape), so sort corners by position
        val byY = p.sortedBy { it.second }
        val topPts = byY.take(2); val botPts = byY.takeLast(2)
        val byX = p.sortedBy { it.first }
        val leftPts = byX.take(2); val rightPts = byX.takeLast(2)
        val l = leftPts.maxOf { it.first }; val r = rightPts.minOf { it.first }
        val t = topPts.maxOf { it.second }; val b = botPts.minOf { it.second }
        if (r - l < 0.1f || b - t < 0.1f) return null
        // the inner rectangle from corner coordinates can still cut an edge for strong perspective:
        // shrink a little until all 4 rectangle corners map back inside the photo
        var L = l; var R = r; var T = t; var B = b
        val inv = invert(m)
        for (iter in 0 until 30) {
            val ok = listOf(L to T, R to T, R to B, L to B).all { (x, y) ->
                val q = project(inv, x, y)
                if (q == null) false else {
                    val u = q.first * fpx + cx; val v = q.second * fpx + cy
                    u >= -1 && v >= -1 && u <= raw.width + 1 && v <= raw.height + 1
                }
            }
            if (ok) break
            val sx = (R - L) * 0.01f; val sy = (B - T) * 0.01f
            L += sx; R -= sx; T += sy; B -= sy
        }

        val ppu = min(fpx, maxSide / max(R - L, B - T))
        val outW = ((R - L) * ppu).roundToInt(); val outH = ((B - T) * ppu).roundToInt()
        // raw pixel -> output pixel:  Kout * M * Kraw^-1
        val kin = floatArrayOf(1 / fpx, 0f, -cx / fpx, 0f, 1 / fpx, -cy / fpx, 0f, 0f, 1f)
        val kout = floatArrayOf(ppu, 0f, -ppu * L, 0f, ppu, -ppu * T, 0f, 0f, 1f)
        val h = mul(kout, mul(m, kin))
        val mat = Matrix().apply { setValues(h.map { it / h[8] }.toFloatArray()) }
        val out = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
        Canvas(out).drawBitmap(raw, mat, Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG))
        return Result(out, L, T, R - L, B - T)
    }

    /** 3x3 matrix turning a ray of the real camera into a ray of the virtual (levelled, facade-facing) camera. */
    fun realToVirtual(rot: FloatArray, heading: Float): FloatArray {
        // real camera frame (x right, y down, z forward) in device frame: C = diag(1, -1, -1)
        val c = floatArrayOf(1f, 0f, 0f, 0f, -1f, 0f, 0f, 0f, -1f)
        // virtual camera rows, in world coordinates: right, down, forward
        val f = floatArrayOf(cos(heading), sin(heading), 0f)
        val right = floatArrayOf(f[1], -f[0], 0f) // f x up
        val v = floatArrayOf(right[0], right[1], right[2], 0f, 0f, -1f, f[0], f[1], f[2])
        return mul(v, mul(rot, c))
    }

    fun project(m: FloatArray, x: Float, y: Float): Pair<Float, Float>? {
        val X = m[0] * x + m[1] * y + m[2]
        val Y = m[3] * x + m[4] * y + m[5]
        val Z = m[6] * x + m[7] * y + m[8]
        if (Z <= 1e-3f) return null
        return X / Z to Y / Z
    }

    /**
     * Heading correction from a line the user drew along a horizontal edge of a facade.
     * Points are in the virtual (normalised) coordinates of a rectified photo made with [heading].
     * Returns the new heading so that this edge comes out horizontal.
     */
    fun headingFromLine(heading: Float, x1: Float, y1: Float, x2: Float, y2: Float): Float {
        val v1 = floatArrayOf(x1, y1, 1f); val v2 = floatArrayOf(x2, y2, 1f)
        val n = cross(v1, v2)                          // normal of the plane through the camera and the edge
        val d = floatArrayOf(-n[2], 0f, n[0])          // horizontal direction of the edge (y = vertical axis)
        var fx = d[2]; var fz = -d[0]                  // horizontal direction perpendicular to the edge
        if (fz < 0) { fx = -fx; fz = -fz }
        val delta = atan2(fx, fz)                      // turn of the viewing direction towards the right
        // forward_new = cos(delta) * forward + sin(delta) * right ; right = (sin h, -cos h)
        val nx = cos(delta) * cos(heading) + sin(delta) * sin(heading)
        val ny = cos(delta) * sin(heading) - sin(delta) * cos(heading)
        return atan2(ny, nx)
    }

    // --- small 3x3 helpers (row-major) ---
    fun mul(a: FloatArray, b: FloatArray) = FloatArray(9) { i ->
        val r = i / 3; val c = i % 3
        a[r * 3] * b[c] + a[r * 3 + 1] * b[3 + c] + a[r * 3 + 2] * b[6 + c]
    }

    private fun cross(a: FloatArray, b: FloatArray) =
        floatArrayOf(a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0])

    fun invert(m: FloatArray): FloatArray {
        val a = m
        val det = a[0] * (a[4] * a[8] - a[5] * a[7]) - a[1] * (a[3] * a[8] - a[5] * a[6]) + a[2] * (a[3] * a[7] - a[4] * a[6])
        val d = if (abs(det) < 1e-9f) 1e-9f else det
        return floatArrayOf(
            (a[4] * a[8] - a[5] * a[7]) / d, (a[2] * a[7] - a[1] * a[8]) / d, (a[1] * a[5] - a[2] * a[4]) / d,
            (a[5] * a[6] - a[3] * a[8]) / d, (a[0] * a[8] - a[2] * a[6]) / d, (a[2] * a[3] - a[0] * a[5]) / d,
            (a[3] * a[7] - a[4] * a[6]) / d, (a[1] * a[6] - a[0] * a[7]) / d, (a[0] * a[4] - a[1] * a[3]) / d,
        )
    }
}
