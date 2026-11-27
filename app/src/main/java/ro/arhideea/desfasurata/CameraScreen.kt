package ro.arhideea.desfasurata

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CaptureRequest
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.camera2.interop.Camera2CameraControl
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.CaptureRequestOptions
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.roundToInt

private const val OVERLAP = Pipeline.OVERLAP

@Composable
fun CameraScreen(session: Session, version: Int, changed: () -> Unit, onEdit: () -> Unit) {
    val ctx = LocalContext.current
    var hasPerm by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(ctx, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
    }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { hasPerm = it }
    LaunchedEffect(Unit) { if (!hasPerm) launcher.launch(Manifest.permission.CAMERA) }

    Box(Modifier.fillMaxSize().background(Color.Black).systemBarsPadding()) {
        if (!hasPerm) {
            Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
                Text("The app needs the camera.", color = Color.White)
                Button(onClick = { launcher.launch(Manifest.permission.CAMERA) }) { Text("Allow camera") }
            }
        } else {
            CameraContent(session, version, changed, onEdit)
        }
    }
}

@androidx.annotation.OptIn(ExperimentalCamera2Interop::class)
private fun setLock(camera: Camera?, locked: Boolean) {
    camera ?: return
    runCatching {
        Camera2CameraControl.from(camera.cameraControl).captureRequestOptions =
            CaptureRequestOptions.Builder()
                .setCaptureRequestOption(CaptureRequest.CONTROL_AE_LOCK, locked)
                .setCaptureRequestOption(CaptureRequest.CONTROL_AWB_LOCK, locked)
                .build()
    }
}

@androidx.annotation.OptIn(ExperimentalCamera2Interop::class)
private fun lensOf(camera: Camera): Pipeline.Lens? = runCatching {
    val info = Camera2CameraInfo.from(camera.cameraInfo)
    val f = info.getCameraCharacteristic(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.firstOrNull()
    val s = info.getCameraCharacteristic(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)
    if (f != null && s != null && f > 0f) Pipeline.Lens(f, maxOf(s.width, s.height)) else null
}.getOrNull()

/** Live phone orientation, sampled for the UI. */
private class Live(val roll: Float, val headingDev: Float?)

@Composable
private fun CameraContent(session: Session, version: Int, changed: () -> Unit, onEdit: () -> Unit) {
    val ctx = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var ghostOn by remember { mutableStateOf(true) }
    var confirmNew by remember { mutableStateOf(false) }
    var camera by remember { mutableStateOf<Camera?>(null) }
    var live by remember { mutableStateOf(Live(0f, null)) }
    var smoothRoll by remember { mutableFloatStateOf(0f) }

    // sample the orientation for the UI
    LaunchedEffect(Unit) {
        while (true) {
            val m = Orientation.rot
            val r = Orientation.screenRoll(m)
            var d = r - smoothRoll; if (d > 180) d -= 360; if (d < -180) d += 360
            smoothRoll += d * 0.3f
            if (smoothRoll > 180) smoothRoll -= 360; if (smoothRoll < -180) smoothRoll += 360
            val dev = if (session.heading.isNaN()) null else {
                // > 0: the camera points left of the street-front direction
                var x = Math.toDegrees((Orientation.heading(m) - session.heading).toDouble()).toFloat()
                while (x > 180) x -= 360; while (x < -180) x += 360; x
            }
            live = Live(smoothRoll, dev)
            delay(50)
        }
    }
    // same exposure and colour for the whole strip: lock after the first photo
    LaunchedEffect(camera, session.shots.isEmpty()) { setLock(camera, session.shots.isNotEmpty()) }

    val capture = remember {
        ImageCapture.Builder()
            .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
            .setResolutionSelector(ResolutionSelector.Builder().setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY).build())
            .build()
    }
    val previewView = remember { PreviewView(ctx).apply { scaleType = PreviewView.ScaleType.FILL_CENTER } }

    DisposableEffect(lifecycle) {
        val future = ProcessCameraProvider.getInstance(ctx)
        future.addListener({
            val provider = future.get()
            val preview = Preview.Builder()
                .setResolutionSelector(ResolutionSelector.Builder().setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY).build())
                .build().also { it.setSurfaceProvider(previewView.surfaceProvider) }
            provider.unbindAll()
            camera = provider.bindToLifecycle(lifecycle, CameraSelector.DEFAULT_BACK_CAMERA, preview, capture)
        }, ContextCompat.getMainExecutor(ctx))
        onDispose { runCatching { future.get().unbindAll() } }
    }

    val dir = session.direction
    // the photo just taken: rightmost when walking right, leftmost when walking left
    val last = if (dir > 0) session.shots.lastOrNull() else session.shots.firstOrNull()
    val lastScore = when {
        session.shots.size < 2 -> null
        dir > 0 -> session.shots.last().score
        else -> session.shots[1].score
    }
    val ghost: Bitmap? = remember(version, last?.id) { last?.let { session.loadGhost(it.id) } }
    val (quarter, tilt) = Orientation.quarter(live.roll)
    val level = abs(tilt) < 0.7f
    val parallel = live.headingDev?.let { abs(it) < 3f } ?: true

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { if (session.shots.isNotEmpty()) confirmNew = true }) { Text("New strip") }
            Spacer(Modifier.weight(1f))
            if (session.shots.isEmpty()) {
                FilterChip(selected = dir < 0, onClick = { session.direction = -1; changed() }, label = { Text("← Left") })
                Spacer(Modifier.width(6.dp))
                FilterChip(selected = dir > 0, onClick = { session.direction = 1; changed() }, label = { Text("Right →") })
            } else {
                Text(if (dir > 0) "Walking right →" else "← Walking left", color = Color.White, fontSize = 14.sp)
            }
            Spacer(Modifier.width(10.dp))
            FilterChip(selected = ghostOn, onClick = { ghostOn = !ghostOn }, label = { Text("Ghost") })
        }

        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            Box(Modifier.aspectRatio(3f / 4f).clipToBounds()) {
                AndroidView(factory = { previewView }, modifier = Modifier.fillMaxSize())
                GhostAndGuides(ghost.takeIf { ghostOn }, live.roll, level, dir)
                // hints, turned to read the right way up in landscape
                Column(
                    Modifier.align(Alignment.Center).graphicsLayer { rotationZ = -quarter.toFloat() },
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Spacer(Modifier.height(120.dp))
                    live.headingDev?.let { dev ->
                        Text(
                            if (parallel) "Parallel to the street front ✓"
                            else if (dev > 0) "Turn right ${dev.roundToInt()}° ↻" else "Turn left ${(-dev).roundToInt()}° ↺",
                            color = if (parallel) Color(0xFF7CD67C) else Color(0xFFFFB74D), fontSize = 15.sp,
                            modifier = Modifier.background(Color.Black.copy(alpha = 0.55f)).padding(horizontal = 10.dp, vertical = 3.dp)
                        )
                    }
                    Text(
                        if (session.shots.isEmpty()) (if (dir > 0) "Face the street front · then walk right →" else "Face the street front · then walk left ←")
                        else (if (dir > 0) "Step right → until the ghost lines up" else "← Step left until the ghost lines up"),
                        color = Color.White, fontSize = 14.sp,
                        modifier = Modifier.padding(top = 4.dp).background(Color.Black.copy(alpha = 0.55f)).padding(horizontal = 10.dp, vertical = 3.dp)
                    )
                }
                if (busy) CircularProgressIndicator(Modifier.align(Alignment.Center))
            }
        }

        Row(
            Modifier.fillMaxWidth().height(110.dp).padding(horizontal = 20.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(Modifier.width(100.dp)) {
                Text("${session.shots.size} photos", color = Color.White, fontSize = 14.sp)
                if (session.shots.isNotEmpty()) Text("exposure locked", color = Color.LightGray, fontSize = 11.sp)
                lastScore?.let {
                    Text(if (it > 0.5f) "aligned" else "check join", color = if (it > 0.5f) Color(0xFF7CD67C) else Color(0xFFFFB74D), fontSize = 12.sp)
                }
            }
            Box(
                Modifier.size(76.dp).border(4.dp, Color.White, CircleShape).padding(8.dp)
                    .background(if (level && parallel) Color.White else Color.Gray, CircleShape)
                    .clickable(enabled = !busy) {
                        busy = true
                        val rotAtShot = Orientation.rot.copyOf()
                        val lens = camera?.let { lensOf(it) }
                        capture.takePicture(ContextCompat.getMainExecutor(ctx), object : ImageCapture.OnImageCapturedCallback() {
                            override fun onCaptureSuccess(image: ImageProxy) {
                                scope.launch {
                                    runCatching {
                                        withContext(Dispatchers.Default) {
                                            val rotation = image.imageInfo.rotationDegrees
                                            val bmp = image.toBitmap()
                                            image.close()
                                            Pipeline.addShot(session, bmp, rotation, rotAtShot, lens)
                                        }
                                    }.onFailure { Toast.makeText(ctx, "Error: ${it.message}", Toast.LENGTH_LONG).show() }
                                    changed(); busy = false
                                }
                            }
                            override fun onError(exception: ImageCaptureException) {
                                busy = false
                                Toast.makeText(ctx, "Capture failed: ${exception.message}", Toast.LENGTH_LONG).show()
                            }
                        })
                    }
            )
            Button(onClick = onEdit, enabled = session.shots.isNotEmpty() && !busy, modifier = Modifier.width(100.dp)) { Text("Stitch") }
        }
    }

    if (confirmNew) AlertDialog(
        onDismissRequest = { confirmNew = false },
        title = { Text("Start a new strip?") },
        text = { Text("The ${session.shots.size} photos of the current strip will be deleted from the app. Export it first if you need it.") },
        confirmButton = { TextButton(onClick = { session.clear(); changed(); confirmNew = false }) { Text("Delete and start") } },
        dismissButton = { TextButton(onClick = { confirmNew = false }) { Text("Cancel") } }
    )
}

/**
 * Ghost of the previous photo and the level line, oriented to how the phone is held
 * (portrait or landscape): the overlap band sits on the side of the street you came from.
 */
@Composable
private fun GhostAndGuides(ghost: Bitmap?, roll: Float, level: Boolean, dir: Int) {
    val img = remember(ghost) { ghost?.asImageBitmap() }
    Canvas(Modifier.fillMaxSize()) {
        // direction of "street right" on the screen, snapped to an axis
        val (q, _) = Orientation.quarter(roll)
        val (ax, ay) = when (q) { 0 -> 1 to 0; 90 -> 0 to -1; -90 -> 0 to 1; else -> -1 to 0 }
        val horizontal = ax != 0
        val extent = if (horizontal) size.width else size.height
        val sign = if (horizontal) ax else ay
        // band where the previous photo overlaps: on the side we came from
        val side = -dir * sign  // -1 = left/top of the screen, +1 = right/bottom
        val band = extent * OVERLAP
        val cl: Float; val ct: Float; val cr: Float; val cb: Float
        if (horizontal) {
            ct = 0f; cb = size.height
            if (side < 0) { cl = 0f; cr = band } else { cl = size.width - band; cr = size.width }
        } else {
            cl = 0f; cr = size.width
            if (side < 0) { ct = 0f; cb = band } else { ct = size.height - band; cb = size.height }
        }
        if (img != null) {
            val shift = -dir * (1f - OVERLAP) * extent
            val off = if (horizontal) Offset(shift * ax, 0f) else Offset(0f, shift * ay)
            clipRect(cl, ct, cr, cb) {
                drawImage(img, dstOffset = IntOffset(off.x.roundToInt(), off.y.roundToInt()),
                    dstSize = IntSize(size.width.roundToInt(), size.height.roundToInt()), alpha = 0.5f)
            }
        }
        val edge = Color.White.copy(alpha = 0.35f)
        if (horizontal) { val x = if (side < 0) band else size.width - band; drawLine(edge, Offset(x, 0f), Offset(x, size.height), 2f) }
        else { val y = if (side < 0) band else size.height - band; drawLine(edge, Offset(0f, y), Offset(size.width, y), 2f) }
        // level: the true horizon, whichever way the phone is held
        val c = Offset(size.width / 2, size.height / 2)
        drawCircle(Color.White.copy(alpha = 0.6f), 6f, c)
        rotate(-roll, c) {
            val len = minOf(size.width, size.height) * 0.3f
            drawLine(if (level) Color(0xFF7CD67C) else Color(0xFFFFB74D), Offset(c.x - len, c.y), Offset(c.x + len, c.y), 4f)
        }
    }
}
