package ro.arhideea.desfasurata

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import kotlin.math.roundToInt

/** Draws the strip; shared by the editor preview and the export, so both look the same. */
object Render {
    /** Width of the soft join, in height units. */
    const val FEATHER = 0.03f

    private val mask = Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN) }

    /**
     * Draws all photos onto [c]. [sx]/[sy] map strip units to canvas pixels, [ppu] = pixels per unit.
     * [bitmapFor] returns the bitmap for photo i (its height = the photo's h, in units).
     */
    fun strip(
        c: Canvas, session: Session, gains: List<Light.Gain>?, ppu: Float,
        sx: (Float) -> Float, sy: (Float) -> Float,
        bitmapFor: (Int) -> Bitmap?, recycleAfter: Boolean = false,
        skip: Int = -1,
    ) {
        val xs = session.xs(); val ys = session.ys()
        for (i in session.shots.indices) {
            if (i == skip) continue
            var (vl, vr) = session.visibleRange(i)
            if (vr <= vl) continue
            val feather = if (i > 0) minOf(FEATHER, session.shots[i].cut, (vr - vl) * 0.5f) else 0f
            vl -= feather
            val bmp = bitmapFor(i) ?: continue
            val k = bmp.height / session.shots[i].h   // bitmap pixels per unit
            val srcL = ((vl - xs[i]) * k).roundToInt().coerceIn(0, bmp.width)
            val srcR = ((vr - xs[i]) * k).roundToInt().coerceIn(0, bmp.width)
            val dst = RectF(sx(xs[i] + srcL / k), sy(ys[i]), sx(xs[i] + srcR / k), sy(ys[i] + session.shots[i].h))
            piece(c, bmp, Rect(srcL, 0, srcR, bmp.height), dst, gains?.getOrNull(i), feather * ppu)
            if (recycleAfter) bmp.recycle()
        }
    }

    /** One photo piece, with a left-to-right gradual gain and a faded-in left edge. */
    fun piece(c: Canvas, bmp: Bitmap, src: Rect, dst: RectF, gain: Light.Gain?, featherPx: Float, alpha: Int = 255) {
        val outer = if (featherPx > 0.5f || alpha < 255) c.saveLayerAlpha(dst, alpha) else -1
        c.drawBitmap(bmp, src, dst, paintFor(gain?.left))
        if (gain != null && !gain.left.contentEquals(gain.right)) {
            val layer = c.saveLayer(dst, null)
            c.drawBitmap(bmp, src, dst, paintFor(gain.right))
            mask.shader = LinearGradient(dst.left, 0f, dst.right, 0f, Color.TRANSPARENT, Color.BLACK, Shader.TileMode.CLAMP)
            c.drawRect(dst, mask)
            c.restoreToCount(layer)
        }
        if (featherPx > 0.5f) {
            mask.shader = LinearGradient(dst.left, 0f, dst.left + featherPx, 0f, Color.TRANSPARENT, Color.BLACK, Shader.TileMode.CLAMP)
            c.drawRect(dst, mask)
        }
        if (outer >= 0) c.restoreToCount(outer)
    }

    private fun paintFor(g: FloatArray?) = Paint(Paint.FILTER_BITMAP_FLAG).apply {
        if (g != null) colorFilter = ColorMatrixColorFilter(ColorMatrix().apply { setScale(g[0], g[1], g[2], 1f) })
    }

    /** Path of the crop quadrilateral (points in strip units, mapped to pixels). */
    fun cropPath(crop: FloatArray, sx: (Float) -> Float, sy: (Float) -> Float) = Path().apply {
        moveTo(sx(crop[0]), sy(crop[1]))
        for (k in 1..3) lineTo(sx(crop[2 * k]), sy(crop[2 * k + 1]))
        close()
    }
}
