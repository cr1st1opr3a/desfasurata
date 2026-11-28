package ro.arhideea.desfasurata

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import java.util.UUID
import kotlin.math.tan

/** Turning photos into rectified, placed pieces of the strip. */
object Pipeline {
    /** Overlap the ghost asks for, as a fraction of the photo width. */
    const val OVERLAP = 0.40f

    /** Lens data from the camera: focal length (mm) and sensor width (mm, along its long side). */
    data class Lens(val focalMm: Float, val sensorWidthMm: Float)

    /**
     * Adds a captured photo to the strip.
     * @param cameraFrame photo as delivered by the camera, @param sensorRotation degrees to turn it upright (portrait)
     * @param rot phone orientation at the shot
     */
    fun addShot(session: Session, cameraFrame: Bitmap, sensorRotation: Int, rot: FloatArray, lens: Lens?) {
        val disp = if (sensorRotation != 0) {
            Bitmap.createBitmap(cameraFrame, 0, 0, cameraFrame.width, cameraFrame.height,
                Matrix().apply { postRotate(sensorRotation.toFloat()) }, true).also { if (it !== cameraFrame) cameraFrame.recycle() }
        } else cameraFrame
        val long = maxOf(disp.width, disp.height).toFloat()
        val fpxDisp = if (lens != null && lens.sensorWidthMm > 0f) lens.focalMm * long / lens.sensorWidthMm
        else long / (2f * tan(Math.toRadians(34.0)).toFloat()) // ~68° across the long side, typical main camera

        val id = UUID.randomUUID().toString().take(8)
        val raw = ImageOps.scaleToLongSide(disp, ImageOps.RAW_SIDE)
        val fpx = fpxDisp * maxOf(raw.width, raw.height) / long
        ImageOps.saveJpeg(raw, session.rawFile(id), 90)
        ImageOps.scaleToLongSide(disp, 640).let { ImageOps.saveJpeg(it, session.ghostFile(id), 85); if (it !== disp && it !== raw) it.recycle() }
        if (disp !== raw) disp.recycle()

        if (session.heading.isNaN()) session.heading = Orientation.heading(rot)
        val shot = Shot(id = id, rot = rot.copyOf(), fpx = fpx)
        rectify(session, shot, raw)
        raw.recycle()

        if (session.shots.isEmpty()) {
            session.shots += shot
        } else if (session.direction > 0) {
            session.shots += shot
            place(session, session.shots.lastIndex)
        } else {
            session.shots.add(0, shot)
            place(session, 1)
        }
        session.clampCuts()
    }

    /** (Re)makes the rectified full and small images of a shot from its stored original. */
    fun rectify(session: Session, shot: Shot, rawIn: Bitmap? = null) {
        val raw = rawIn ?: BitmapFactory.decodeFile(session.rawFile(shot.id).path) ?: return
        val res = shot.rot?.let { Rectify.process(raw, shot.fpx, it, session.heading, ImageOps.FULL_SIDE) }
        val full: Bitmap
        if (res != null) {
            full = res.bitmap
            shot.w = res.w; shot.h = res.h; shot.left = res.left; shot.top = res.top; shot.scale = 1f
        } else {
            // too oblique to rectify: keep the photo as it is, at the same scale
            full = ImageOps.scaleToLongSide(raw, ImageOps.FULL_SIDE)
            shot.w = raw.width / shot.fpx; shot.h = raw.height / shot.fpx
            shot.left = -shot.w / 2; shot.top = -shot.h / 2; shot.scale = 1f
        }
        ImageOps.saveJpeg(full, session.fullFile(shot.id))
        val small = ImageOps.scaleToLongSide(full, ImageOps.SMALL_SIDE)
        ImageOps.saveJpeg(small, session.smallFile(shot.id), 88)
        if (small !== full) small.recycle()
        if (full !== raw) full.recycle()
        if (rawIn == null) raw.recycle()
    }

    /** Places photo i relative to photo i-1 (automatic alignment, with a fallback). */
    fun place(session: Session, i: Int) {
        val left = session.shots[i - 1]; val right = session.shots[i]
        val a = session.loadSmall(left.id); val b = session.loadSmall(right.id)
        if (a != null && b != null) {
            val m = ImageOps.align(a, left.h, b, right.h)
            if (m.score > 0.35f && m.dx > 0.05f * left.w && m.dx < left.w) {
                right.dx = m.dx; right.dy = m.dy
                if (m.score > 0.5f && m.scale != 1f) {
                    // the facade looks larger/smaller in this photo: bring it to the neighbour's scale
                    val f = 1f / m.scale
                    right.w *= f; right.h *= f; right.left *= f; right.top *= f; right.scale *= f
                }
            } else {
                right.dx = left.w * (1f - OVERLAP); right.dy = 0f
            }
            right.score = m.score
        }
        a?.recycle(); b?.recycle()
        right.cut = session.defaultCut(i)
    }

    /** Runs the automatic alignment again for every join (position and scale). */
    fun realign(session: Session, progress: (Int, Int) -> Unit = { _, _ -> }) {
        for (i in 1 until session.shots.size) { progress(i, session.shots.size - 1); place(session, i) }
        session.clampCuts()
    }

    /** New facade direction: re-rectify every photo and place them again. */
    fun reheading(session: Session, heading: Float, progress: (Int, Int) -> Unit = { _, _ -> }) {
        session.heading = heading
        session.shots.forEachIndexed { k, s -> progress(k, session.shots.size); rectify(session, s) }
        for (i in 1 until session.shots.size) place(session, i)
        session.crop = null
        session.clampCuts()
    }
}
