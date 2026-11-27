package ro.arhideea.desfasurata

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.net.Uri
import android.provider.MediaStore
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt
import kotlin.math.sqrt

object Export {
    /** Max pixels of the exported strip (keeps memory in check on the phone). */
    private const val MAX_PIXELS = 36_000_000L

    fun render(session: Session): Bitmap {
        val shots = session.shots
        val xs = session.xs(); val ys = session.ys()
        val crop = session.crop
        // area to export, in strip units
        val left: Float; val right: Float; val top: Float; val bottom: Float
        if (crop != null) {
            left = (0..3).minOf { crop[2 * it] }; right = (0..3).maxOf { crop[2 * it] }
            top = (0..3).minOf { crop[2 * it + 1] }; bottom = (0..3).maxOf { crop[2 * it + 1] }
        } else {
            left = xs[0] + shots[0].cut; right = session.visibleRange(shots.lastIndex).second
            top = session.top(); bottom = session.bottom()
        }
        val wU = right - left; val hU = bottom - top
        // resolution of the stored full photos (pixels per unit)
        var ppu = ImageOps.FULL_SIDE / shots.maxOf { maxOf(it.w, it.h) }
        val px = wU * hU * ppu * ppu
        if (px > MAX_PIXELS) ppu *= sqrt(MAX_PIXELS / px)

        val out = Bitmap.createBitmap((wU * ppu).roundToInt().coerceAtLeast(1), (hU * ppu).roundToInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        c.drawColor(Color.WHITE)
        val gains = if (session.evenLight) {
            val smalls = shots.mapNotNull { s -> session.loadSmall(s.id)?.let { s.id to it } }.toMap()
            Light.gains(session, smalls).also { smalls.values.forEach { it.recycle() } }
        } else null
        val sx = { u: Float -> (u - left) * ppu }
        val sy = { u: Float -> (u - top) * ppu }
        Render.strip(c, session, gains, ppu, sx, sy, bitmapFor = { i ->
            val native = ImageOps.FULL_SIDE / maxOf(shots[i].w, shots[i].h)
            val opts = BitmapFactory.Options().apply {
                inSampleSize = 1
                while (native / (inSampleSize * 2) >= ppu) inSampleSize *= 2
            }
            BitmapFactory.decodeFile(session.fullFile(shots[i].id).path, opts)
        }, recycleAfter = true)

        if (crop != null) {
            // everything outside the 4 points becomes white
            val outside = Path().apply {
                fillType = Path.FillType.EVEN_ODD
                addRect(0f, 0f, out.width.toFloat(), out.height.toFloat(), Path.Direction.CW)
                addPath(Render.cropPath(crop, sx, sy))
            }
            c.drawPath(outside, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE })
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
