package ro.arhideea.desfasurata

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Shader
import android.graphics.Rect
import android.graphics.RectF
import android.net.Uri
import android.provider.MediaStore
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

object Export {
    /** Max pixels of the exported strip (keeps memory in check on the phone). */
    private const val MAX_PIXELS = 36_000_000L
    /** Width of the soft join, in height units (≈ 3% of a photo's height). */
    private const val FEATHER = 0.03f

    fun render(session: Session, pxPerUnit: Int = ImageOps.FULL_HEIGHT): Bitmap {
        val shots = session.shots
        val xs = session.xs(); val ys = session.ys()
        val left = xs[0] + shots[0].cut
        val right = session.visibleRange(shots.lastIndex).second
        val top = ys.min(); val bottom = ys.max() + 1f
        val wU = right - left; val hU = bottom - top
        var ppu = pxPerUnit.toFloat()
        val px = wU * hU * ppu * ppu
        if (px > MAX_PIXELS) ppu *= kotlin.math.sqrt(MAX_PIXELS / px).toFloat()

        val out = Bitmap.createBitmap((wU * ppu).roundToInt(), (hU * ppu).roundToInt(), Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        c.drawColor(Color.WHITE)
        val gains = if (session.evenLight) {
            val smalls = shots.mapNotNull { s -> session.loadSmall(s.id)?.let { s.id to it } }.toMap()
            Light.gains(session, smalls).also { smalls.values.forEach { it.recycle() } }
        } else null
        val maskPaint = Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN) }
        for (i in shots.indices) {
            var (vl, vr) = session.visibleRange(i)
            if (vr <= vl) continue
            // soft join: extend this photo a little to the left of its seam and fade it in
            val feather = if (i > 0) minOf(FEATHER, shots[i].cut, (vr - vl) * 0.5f) else 0f
            vl -= feather
            val paint = Paint(Paint.FILTER_BITMAP_FLAG)
            gains?.get(i)?.let { g -> paint.colorFilter = ColorMatrixColorFilter(ColorMatrix().apply { setScale(g[0], g[1], g[2], 1f) }) }
            val opts = BitmapFactory.Options().apply {
                inSampleSize = 1
                val wantH = ppu.roundToInt()
                while (ImageOps.FULL_HEIGHT / (inSampleSize * 2) >= wantH) inSampleSize *= 2
            }
            val bmp = BitmapFactory.decodeFile(session.fullFile(shots[i].id).path, opts) ?: continue
            val k = bmp.height.toFloat() // px per unit inside this bitmap
            val srcL = ((vl - xs[i]) * k).roundToInt().coerceIn(0, bmp.width)
            val srcR = ((vr - xs[i]) * k).roundToInt().coerceIn(0, bmp.width)
            val dst = RectF((vl - left) * ppu, (ys[i] - top) * ppu, (vl - left) * ppu + (srcR - srcL) / k * ppu, (ys[i] - top + 1f) * ppu)
            if (feather > 0f) {
                val layer = c.saveLayer(dst, null)
                c.drawBitmap(bmp, Rect(srcL, 0, srcR, bmp.height), dst, paint)
                maskPaint.shader = LinearGradient(dst.left, 0f, dst.left + feather * ppu, 0f,
                    Color.TRANSPARENT, Color.BLACK, Shader.TileMode.CLAMP)
                c.drawRect(dst, maskPaint)
                c.restoreToCount(layer)
            } else {
                c.drawBitmap(bmp, Rect(srcL, 0, srcR, bmp.height), dst, paint)
            }
            bmp.recycle()
        }
        return out
    }

    fun saveToGallery(ctx: Context, bmp: Bitmap): Uri? {
        val name = "Desfasurata_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date()) + ".jpg"
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, name)
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/Desfasurata")
        }
        val uri = ctx.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return null
        ctx.contentResolver.openOutputStream(uri)?.use { bmp.compress(Bitmap.CompressFormat.JPEG, 92, it) }
        return uri
    }
}
