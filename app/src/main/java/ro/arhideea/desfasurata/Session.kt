package ro.arhideea.desfasurata

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * One photo in the strip.
 *
 * Geometry is in normalised units (1 unit = camera focal length) of the rectified photo, so every photo
 * has the same scale. [w]/[h] are its size; dx/dy place it relative to the previous photo; [cut] is the x
 * (inside this photo) where it starts to be visible, i.e. the seam with the previous photo.
 * [left]/[top] are where the rectified photo sits in its virtual camera view (needed to redo rectification).
 */
data class Shot(
    val id: String,
    var dx: Float = 0f,
    var dy: Float = 0f,
    var cut: Float = 0f,
    var score: Float = 1f,
    var w: Float = 0.75f,
    var h: Float = 1f,
    var left: Float = 0f,
    var top: Float = 0f,
    /** device->world rotation at the shot; null for photos from older versions (not rectifiable). */
    val rot: FloatArray? = null,
    /** focal length in pixels of the stored raw photo */
    val fpx: Float = 0f,
    /** size correction applied to match the neighbour (taken closer/farther); w, h, left, top already include it */
    var scale: Float = 1f,
)

class Session(private val ctx: Context) {
    val dir: File = File(ctx.filesDir, "session").apply { mkdirs() }
    val shots = mutableListOf<Shot>()
    /** Walking direction along the street: 1 = to the right, -1 = to the left. Shots are always stored left-to-right. */
    var direction: Int = 1
    /** Even out brightness between photos (editor + export). */
    var evenLight: Boolean = true
    /** Optional crop: 4 corners (TL, TR, BR, BL) as x,y pairs in strip units. Outside becomes white on export. */
    var crop: FloatArray? = null
    /** World heading (radians) of the facade plane's normal that all photos are rectified to. NaN = not set yet. */
    var heading: Float = Float.NaN

    fun fullFile(id: String) = File(dir, "full_$id.jpg")
    fun smallFile(id: String) = File(dir, "small_$id.jpg")
    /** original photo, phone's natural portrait frame, kept so rectification can be redone */
    fun rawFile(id: String) = File(dir, "raw_$id.jpg")
    /** small original, as the viewfinder showed it, for the ghost overlay */
    fun ghostFile(id: String) = File(dir, "ghost_$id.jpg")

    /** Rectangle covering the band that every photo fills (no white steps at top/bottom). */
    fun autoCrop(): FloatArray {
        val ys = ys()
        val l = xs()[0] + shots[0].cut; val r = visibleRange(shots.lastIndex).second
        val t = shots.indices.maxOf { ys[it] }; val b = shots.indices.minOf { ys[it] + shots[it].h }
        return floatArrayOf(l, t, r, t, r, b, l, b)
    }

    /** Global x of the left edge of each photo. */
    fun xs(): List<Float> {
        val out = ArrayList<Float>()
        var x = 0f
        shots.forEachIndexed { i, s -> if (i > 0) x += s.dx; out += x }
        return out
    }

    fun ys(): List<Float> {
        val out = ArrayList<Float>()
        var y = 0f
        shots.forEachIndexed { i, s -> if (i > 0) y += s.dy; out += y }
        return out
    }

    fun top(): Float { val ys = ys(); return shots.indices.minOf { ys[it] } }
    fun bottom(): Float { val ys = ys(); return shots.indices.maxOf { ys[it] + shots[it].h } }

    /** Visible global x-range [left, right) for photo i. */
    fun visibleRange(i: Int): Pair<Float, Float> {
        val xs = xs()
        val left = xs[i] + shots[i].cut
        val right = if (i + 1 < shots.size) xs[i + 1] + shots[i + 1].cut else xs[i] + shots[i].w
        return left to right
    }

    /** Middle of the overlap with the previous photo (local x inside photo i). */
    fun defaultCut(i: Int): Float = if (i == 0) 0f else (shots[i - 1].w - shots[i].dx).coerceAtLeast(0f) / 2f

    /** Allowed range for the seam of photo i (local x inside photo i). */
    fun cutRange(i: Int): ClosedFloatingPointRange<Float> {
        if (i == 0) return 0f..0f
        val overlap = minOf((shots[i - 1].w - shots[i].dx).coerceAtLeast(0f), shots[i].w)
        val prevCutGlobal = xs()[i - 1] + shots[i - 1].cut
        val minLocal = (prevCutGlobal - xs()[i] + 0.01f).coerceAtLeast(0f)
        return minLocal..maxOf(minLocal, overlap)
    }

    fun clampCuts() {
        for (i in shots.indices) {
            val r = cutRange(i)
            shots[i].cut = shots[i].cut.coerceIn(r.start, r.endInclusive)
        }
    }

    fun clear() {
        shots.clear()
        crop = null
        heading = Float.NaN
        dir.listFiles()?.forEach { it.delete() }
        save()
    }

    fun remove(i: Int) {
        val s = shots.removeAt(i)
        listOf(fullFile(s.id), smallFile(s.id), rawFile(s.id), ghostFile(s.id)).forEach { it.delete() }
        if (i < shots.size && i > 0) {
            // keep the following photo roughly in place
            shots[i].dx += s.dx; shots[i].dy += s.dy
            shots[i].cut = defaultCut(i)
        }
        if (shots.isNotEmpty()) shots[0].apply { dx = 0f; dy = 0f; cut = 0f }
        clampCuts()
        save()
    }

    fun save() {
        val arr = JSONArray()
        shots.forEach { s ->
            arr.put(JSONObject().apply {
                put("id", s.id); put("dx", s.dx.toDouble()); put("dy", s.dy.toDouble())
                put("cut", s.cut.toDouble()); put("score", s.score.toDouble())
                put("w", s.w.toDouble()); put("h", s.h.toDouble())
                put("left", s.left.toDouble()); put("top", s.top.toDouble())
                put("fpx", s.fpx.toDouble()); put("scale", s.scale.toDouble())
                s.rot?.let { r -> put("rot", JSONArray().apply { r.forEach { put(it.toDouble()) } }) }
            })
        }
        val o = JSONObject().put("version", 2).put("direction", direction).put("evenLight", evenLight)
            .put("crop", crop?.let { c -> JSONArray().apply { c.forEach { put(it.toDouble()) } } } ?: JSONObject.NULL)
            .put("shots", arr)
        if (!heading.isNaN()) o.put("heading", heading.toDouble())
        File(dir, "session.json").writeText(o.toString())
    }

    fun load() {
        val f = File(dir, "session.json")
        shots.clear()
        if (!f.exists()) return
        runCatching {
            val o = JSONObject(f.readText())
            val oldAspect = o.optDouble("aspect", 0.75).toFloat() // version 1: all photos height 1, width = aspect
            direction = o.optInt("direction", 1)
            evenLight = o.optBoolean("evenLight", true)
            heading = if (o.has("heading")) o.getDouble("heading").toFloat() else Float.NaN
            crop = o.optJSONArray("crop")?.let { a -> FloatArray(8) { a.getDouble(it).toFloat() } }
            val arr = o.getJSONArray("shots")
            for (k in 0 until arr.length()) {
                val j = arr.getJSONObject(k)
                val s = Shot(
                    id = j.getString("id"),
                    dx = j.getDouble("dx").toFloat(), dy = j.getDouble("dy").toFloat(),
                    cut = j.getDouble("cut").toFloat(), score = j.optDouble("score", 0.0).toFloat(),
                    w = j.optDouble("w", oldAspect.toDouble()).toFloat(), h = j.optDouble("h", 1.0).toFloat(),
                    left = j.optDouble("left", 0.0).toFloat(), top = j.optDouble("top", 0.0).toFloat(),
                    rot = j.optJSONArray("rot")?.let { a -> FloatArray(9) { a.getDouble(it).toFloat() } },
                    fpx = j.optDouble("fpx", 0.0).toFloat(),
                    scale = j.optDouble("scale", 1.0).toFloat(),
                )
                if (fullFile(s.id).exists()) shots += s
            }
        }
    }

    fun loadSmall(id: String): Bitmap? = BitmapFactory.decodeFile(smallFile(id).path)
    fun loadGhost(id: String): Bitmap? = BitmapFactory.decodeFile(ghostFile(id).path)

    /** True when every photo has the sensor data needed to redo the rectification. */
    fun rectifiable() = shots.isNotEmpty() && shots.all { it.rot != null && it.fpx > 0f && rawFile(it.id).exists() }
}
