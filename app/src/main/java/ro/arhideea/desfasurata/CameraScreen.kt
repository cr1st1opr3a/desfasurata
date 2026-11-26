package ro.arhideea.desfasurata

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import android.hardware.camera2.CaptureRequest
import androidx.camera.camera2.interop.Camera2CameraControl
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
import androidx.compose.foundation.Image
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
import androidx.compose.foundation.layout.fillMaxHeight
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
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID
import kotlin.math.abs
import kotlin.math.atan2

/** Portion of the previous photo shown as a ghost on the left of the viewfinder. */
private const val OVERLAP = 0.40f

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

@Composable
private fun CameraContent(session: Session, version: Int, changed: () -> Unit, onEdit: () -> Unit) {
    val ctx = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    val roll by rememberRoll(ctx)
    var busy by remember { mutableStateOf(false) }
    var ghostOn by remember { mutableStateOf(true) }
    var confirmNew by remember { mutableStateOf(false) }
    var camera by remember { mutableStateOf<Camera?>(null) }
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
    // the join it made with its neighbour (its own score when walking right, the neighbour's when walking left)
    val lastScore = when {
        session.shots.size < 2 -> null
        dir > 0 -> session.shots.last().score
        else -> session.shots[1].score
    }
    val ghost: Bitmap? = remember(version, last?.id) { last?.let { session.loadSmall(it.id) } }

    Column(Modifier.fillMaxSize()) {
        // top bar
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

        // viewfinder, 3:4 portrait like the photos
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            Box(Modifier.aspectRatio(3f / 4f).clipToBounds()) {
                AndroidView(factory = { previewView }, modifier = Modifier.fillMaxSize())
                if (ghostOn && ghost != null) {
                    // walking right: right part of the previous photo on the left of the viewfinder; walking left: mirrored
                    Box(
                        Modifier.fillMaxHeight().fillMaxWidth(OVERLAP).clipToBounds()
                            .align(if (dir > 0) Alignment.CenterStart else Alignment.CenterEnd)
                    ) {
                        Image(
                            bitmap = ghost.asImageBitmap(),
                            contentDescription = null,
                            contentScale = ContentScale.FillHeight,
                            alignment = if (dir > 0) Alignment.CenterEnd else Alignment.CenterStart,
                            alpha = 0.5f,
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                }
                LevelOverlay(roll, dir)
                // direction hint
                Text(
                    if (session.shots.isEmpty()) (if (dir > 0) "First photo · then walk right →" else "First photo · then walk left ←")
                    else (if (dir > 0) "Step right → until the ghost lines up" else "← Step left until the ghost lines up"),
                    color = Color.White, fontSize = 15.sp,
                    modifier = Modifier.align(Alignment.BottomCenter).padding(10.dp)
                        .background(Color.Black.copy(alpha = 0.55f)).padding(horizontal = 10.dp, vertical = 4.dp)
                )
                if (busy) CircularProgressIndicator(Modifier.align(Alignment.Center))
            }
        }

        // bottom bar
        Row(
            Modifier.fillMaxWidth().height(110.dp).padding(horizontal = 20.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(Modifier.width(90.dp)) {
                Text("${session.shots.size} photos", color = Color.White, fontSize = 14.sp)
                if (session.shots.isNotEmpty()) Text("exposure locked", color = Color.LightGray, fontSize = 11.sp)
                lastScore?.let {
                    Text(if (it > 0.5f) "aligned" else "check join", color = if (it > 0.5f) Color(0xFF7CD67C) else Color(0xFFFFB74D), fontSize = 12.sp)
                }
            }
            Box(
                Modifier.size(76.dp).border(4.dp, Color.White, CircleShape).padding(8.dp)
                    .background(if (abs(roll) < 0.7f) Color.White else Color.Gray, CircleShape)
                    .clickable(enabled = !busy) {
                        busy = true
                        val rollAtShot = roll
                        capture.takePicture(ContextCompat.getMainExecutor(ctx), object : ImageCapture.OnImageCapturedCallback() {
                            override fun onCaptureSuccess(image: ImageProxy) {
                                scope.launch {
                                    runCatching { withContext(Dispatchers.Default) { addShot(session, image, rollAtShot) } }
                                        .onFailure { Toast.makeText(ctx, "Error: ${it.message}", Toast.LENGTH_LONG).show() }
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
            Button(onClick = onEdit, enabled = session.shots.size >= 1 && !busy, modifier = Modifier.width(90.dp)) { Text("Stitch") }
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

private fun addShot(session: Session, image: ImageProxy, roll: Float) {
    val rotation = image.imageInfo.rotationDegrees
    val raw = image.toBitmap()
    image.close()
    val straight = ImageOps.straighten(raw, rotation, roll)
    val full = ImageOps.scaleToHeight(straight, ImageOps.FULL_HEIGHT)
    val small = ImageOps.scaleToHeight(full, ImageOps.SMALL_HEIGHT)
    val id = UUID.randomUUID().toString().take(8)
    ImageOps.saveJpeg(full, session.fullFile(id))
    ImageOps.saveJpeg(small, session.smallFile(id), 88)
    session.aspect = full.width.toFloat() / full.height

    val shot = Shot(id, roll, 0f, 0f, 0f, 1f)
    if (session.shots.isEmpty()) {
        session.shots += shot
    } else if (session.direction > 0) {
        // new photo goes to the right of the last one
        val prev = session.shots.last()
        session.loadSmall(prev.id)?.let { prevSmall ->
            place(session, left = prevSmall, right = small, rightShot = shot); prevSmall.recycle()
        }
        session.shots += shot
    } else {
        // walking left: new photo goes to the left of the first one, which gets re-placed relative to it
        val first = session.shots.first()
        session.loadSmall(first.id)?.let { firstSmall ->
            place(session, left = small, right = firstSmall, rightShot = first); firstSmall.recycle()
        }
        session.shots.add(0, shot)
    }
    session.clampCuts()
    if (full !== straight) straight.recycle()
}

/** Places [rightShot] relative to the photo on its left. */
private fun place(session: Session, left: Bitmap, right: Bitmap, rightShot: Shot) {
    val m = ImageOps.align(left, right)
    if (m.score > 0.35f && m.dx > 0.05f && m.dx < session.aspect) {
        rightShot.dx = m.dx; rightShot.dy = m.dy
    } else {
        // fall back to where the ghost suggested the photo should be
        rightShot.dx = session.aspect * (1f - OVERLAP); rightShot.dy = 0f
    }
    rightShot.score = m.score
    rightShot.cut = (session.aspect - rightShot.dx).coerceAtLeast(0f) / 2f
}

@Composable
private fun LevelOverlay(roll: Float, dir: Int) {
    val ok = abs(roll) < 0.7f
    Canvas(Modifier.fillMaxSize()) {
        val c = Offset(size.width / 2, size.height / 2)
        // fixed reference marks
        drawLine(Color.White.copy(alpha = 0.6f), Offset(c.x - 30, c.y), Offset(c.x - 10, c.y), 3f)
        drawLine(Color.White.copy(alpha = 0.6f), Offset(c.x + 10, c.y), Offset(c.x + 30, c.y), 3f)
        // horizon that tilts with the phone
        rotate(-roll, c) {
            drawLine(if (ok) Color(0xFF7CD67C) else Color(0xFFFFB74D), Offset(c.x - size.width * 0.3f, c.y), Offset(c.x + size.width * 0.3f, c.y), 4f)
        }
        // vertical guide for the seam area
        val gx = if (dir > 0) size.width * OVERLAP else size.width * (1f - OVERLAP)
        drawLine(Color.White.copy(alpha = 0.35f), Offset(gx, 0f), Offset(gx, size.height), 2f)
    }
}

/** Phone roll in degrees (portrait); positive = top of the phone tilted to the right. */
@Composable
private fun rememberRoll(ctx: Context): androidx.compose.runtime.State<Float> {
    val state = remember { mutableFloatStateOf(0f) }
    DisposableEffect(Unit) {
        val sm = ctx.getSystemService(Context.SENSOR_SERVICE) as SensorManager
        val sensor = sm.getDefaultSensor(Sensor.TYPE_GRAVITY) ?: sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        val listener = object : SensorEventListener {
            override fun onSensorChanged(e: SensorEvent) {
                val r = Math.toDegrees(atan2(-e.values[0].toDouble(), e.values[1].toDouble())).toFloat()
                state.floatValue = state.floatValue * 0.8f + r * 0.2f
            }
            override fun onAccuracyChanged(s: Sensor?, a: Int) {}
        }
        sm.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_UI)
        onDispose { sm.unregisterListener(listener) }
    }
    return state
}
