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
 * All geometry is in "height units": every straightened photo has height 1.0 and width [Session.aspect].
 * dx/dy place this photo relative to the previous one; [cut] is the x (inside this photo) where it starts
 * to be visible, i.e. the seam with the previous photo.
 */
data class Shot(
    val id: String,
    var roll: Float,
    var dx: Float,
    var dy: Float,
    var cut: Float,
    var score: Float,
)

class Session(private val ctx: Context) {
    val dir: File = File(ctx.filesDir, "session").apply { mkdirs() }
    val shots = mutableListOf<Shot>()
    var aspect: Float = 0.75f
    /** Walking direction along the street: 1 = to the right, -1 = to the left. Shots are always stored left-to-right. */
    var direction: Int = 1
    /** Even out brightness between photos (editor + export). */
    var evenLight: Boolean = true
    /** Optional crop: 4 corners (TL, TR, BR, BL) as x,y pairs in strip units. Outside becomes white on export. */
    var crop: FloatArray? = null

    /** Rectangle covering the band that every photo fills (no white steps at top/bottom). */
    fun autoCrop(): FloatArray {
        val ys = ys()
        val l = xs()[0] + shots[0].cut; val r = visibleRange(shots.lastIndex).second
        val t = ys.max(); val b = ys.min() + 1f
        return floatArrayOf(l, t, r, t, r, b, l, b)
    }

    fun fullFile(id: String) = File(dir, "full_$id.jpg")
    fun smallFile(id: String) = File(dir, "small_$id.jpg")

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

    /** Visible global x-range [left, right) for photo i. */
    fun visibleRange(i: Int): Pair<Float, Float> {
        val xs = xs()
        val left = xs[i] + shots[i].cut
        val right = if (i + 1 < shots.size) xs[i + 1] + shots[i + 1].cut else xs[i] + aspect
        return left to right
    }

    /** Allowed range for the seam of photo i (local x inside photo i). */
    fun cutRange(i: Int): ClosedFloatingPointRange<Float> {
        if (i == 0) return 0f..0f
        val overlap = (aspect - shots[i].dx).coerceAtLeast(0f)
        // the seam must also stay right of the previous photo's own seam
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
        dir.listFiles()?.forEach { it.delete() }
        save()
    }

    fun remove(i: Int) {
        val s = shots.removeAt(i)
        fullFile(s.id).delete(); smallFile(s.id).delete()
        if (i < shots.size && i > 0) {
            // keep the following photo roughly in place
            shots[i].dx += s.dx; shots[i].dy += s.dy
            shots[i].cut = (aspect - shots[i].dx).coerceAtLeast(0f) / 2f
        }
        if (shots.isNotEmpty()) shots[0].apply { dx = 0f; dy = 0f; cut = 0f }
        clampCuts()
        save()
    }

    fun save() {
        val arr = JSONArray()
        shots.forEach {
            arr.put(JSONObject().apply {
                put("id", it.id); put("roll", it.roll.toDouble()); put("dx", it.dx.toDouble())
                put("dy", it.dy.toDouble()); put("cut", it.cut.toDouble()); put("score", it.score.toDouble())
            })
        }
        File(dir, "session.json").writeText(
            JSONObject().put("aspect", aspect.toDouble()).put("direction", direction).put("evenLight", evenLight)
                .put("crop", crop?.let { c -> JSONArray().apply { c.forEach { put(it.toDouble()) } } } ?: JSONObject.NULL).put("shots", arr).toString()
        )
    }

    fun load() {
        val f = File(dir, "session.json")
        shots.clear()
        if (!f.exists()) return
        runCatching {
            val o = JSONObject(f.readText())
            aspect = o.optDouble("aspect", 0.75).toFloat()
            direction = o.optInt("direction", 1)
            evenLight = o.optBoolean("evenLight", true)
            crop = o.optJSONArray("crop")?.let { a -> FloatArray(8) { a.getDouble(it).toFloat() } }
            val arr = o.getJSONArray("shots")
            for (k in 0 until arr.length()) {
                val j = arr.getJSONObject(k)
                val s = Shot(
                    j.getString("id"), j.getDouble("roll").toFloat(), j.getDouble("dx").toFloat(),
                    j.getDouble("dy").toFloat(), j.getDouble("cut").toFloat(), j.optDouble("score", 0.0).toFloat()
                )
                if (fullFile(s.id).exists()) shots += s
            }
        }
    }

    fun loadSmall(id: String): Bitmap? = BitmapFactory.decodeFile(smallFile(id).path)
}
