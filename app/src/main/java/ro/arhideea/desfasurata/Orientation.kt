package ro.arhideea.desfasurata

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import kotlin.math.atan2
import kotlin.math.roundToInt

/**
 * Phone orientation, kept running for the whole life of the app so the heading reference
 * (gyroscope based, no compass) stays the same for every photo of a strip.
 */
object Orientation : SensorEventListener {
    /** Device -> world rotation (row-major 3x3). World: Z up, X/Y horizontal (arbitrary but stable heading). */
    @Volatile var rot: FloatArray = floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f)
        private set
    @Volatile var hasRot = false
        private set
    private var started = false

    fun start(ctx: Context) {
        if (started) return
        val sm = ctx.getSystemService(Context.SENSOR_SERVICE) as SensorManager
        val s = sm.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR) ?: sm.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
        if (s != null) { sm.registerListener(this, s, SensorManager.SENSOR_DELAY_GAME); started = true }
    }

    override fun onSensorChanged(e: SensorEvent) {
        val m = FloatArray(9)
        SensorManager.getRotationMatrixFromVector(m, e.values)
        rot = m; hasRot = true
    }
    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    /** World "up" expressed in device coordinates (x right, y towards the top of the screen). */
    fun upInDevice(m: FloatArray = rot) = floatArrayOf(m[6], m[7], m[8])

    /** Rotation of the phone in the screen plane, degrees; 0 = upright portrait, 90 = top turned to the right. */
    fun screenRoll(m: FloatArray = rot): Float {
        val u = upInDevice(m)
        return Math.toDegrees(atan2(-u[0].toDouble(), u[1].toDouble())).toFloat()
    }

    /** Nearest quarter turn (0, 90, 180, -90) and the remaining tilt from it. */
    fun quarter(roll: Float): Pair<Int, Float> {
        val q = ((roll / 90f).roundToInt() * 90).let { if (it == -180) 180 else it }
        var rest = roll - q
        if (rest > 180) rest -= 360; if (rest < -180) rest += 360
        return q to rest
    }

    /** Horizontal heading (radians, world) of the camera's viewing direction. */
    fun heading(m: FloatArray = rot): Float {
        // back camera looks along device -Z
        val fx = -m[2]; val fy = -m[5]
        return atan2(fy.toDouble(), fx.toDouble()).toFloat()
    }

    /** Pitch of the camera: degrees above (+) or below (-) the horizon. */
    fun pitch(m: FloatArray = rot): Float {
        val fz = -m[8]
        return Math.toDegrees(kotlin.math.asin(fz.coerceIn(-1f, 1f).toDouble())).toFloat()
    }
}
