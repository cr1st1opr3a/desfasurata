package ro.arhideea.desfasurata

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.widget.Toast
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asComposePath
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.hypot

private const val NUDGE = 0.004f

@Composable
fun EditorScreen(session: Session, version: Int, changed: () -> Unit, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    var reload by remember { mutableIntStateOf(0) }       // bumped after photos are re-rectified
    val bitmaps: Map<String, Bitmap> = remember(session.shots.map { it.id }, reload) {
        session.shots.mapNotNull { s -> session.loadSmall(s.id)?.let { s.id to it } }.toMap()
    }
    var selected by remember { mutableIntStateOf(-1) }
    var pan by remember { mutableFloatStateOf(0f) }        // screen px
    var zoom by remember { mutableFloatStateOf(1f) }       // multiplier on "fit height"
    var exporting by remember { mutableStateOf(false) }
    var local by remember { mutableIntStateOf(0) }         // local redraw counter
    var moving by remember { mutableIntStateOf(-1) }       // photo being dragged (shown see-through)
    var cropMode by remember { mutableStateOf(false) }
    var lineMode by remember { mutableStateOf(false) }
    val line = remember { FloatArray(4) }                  // facade line x1,y1,x2,y2 in strip units
    val center = remember { FloatArray(1) }                // strip x at the middle of the screen (not a state)
    var working by remember { mutableStateOf<String?>(null) }

    Column(Modifier.fillMaxSize().background(Color(0xFF111111)).systemBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack) { Text("‹ Camera") }
            Spacer(Modifier.weight(1f))
            TextButton(onClick = { zoom = (zoom / 1.4f).coerceAtLeast(0.3f) }) { Text("−") }
            TextButton(onClick = { zoom = (zoom * 1.4f).coerceAtMost(4f) }) { Text("+") }
            Button(enabled = !exporting && session.shots.isNotEmpty(), onClick = {
                exporting = true
                scope.launch {
                    val uri = runCatching {
                        withContext(Dispatchers.Default) {
                            val b = Export.render(session)
                            val u = Export.saveToGallery(ctx, b); b.recycle(); u
                        }
                    }.getOrNull()
                    exporting = false
                    if (uri != null) {
                        Toast.makeText(ctx, "Saved to Pictures/Desfasurata", Toast.LENGTH_LONG).show()
                        ctx.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
                            type = "image/jpeg"; putExtra(Intent.EXTRA_STREAM, uri)
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }, "Share strip"))
                    } else Toast.makeText(ctx, "Export failed", Toast.LENGTH_LONG).show()
                }
            }) { Text(if (exporting) "Saving…" else "Export") }
        }
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            FilterChip(selected = session.evenLight, onClick = { session.evenLight = !session.evenLight; changed() },
                label = { Text("Even light") })
            if (session.rectifiable()) FilterChip(selected = lineMode, onClick = {
                lineMode = !lineMode
                if (lineMode) {
                    cropMode = false; selected = -1
                    // start with a horizontal line across the photo in the middle of the screen
                    val i = session.shots.indices.firstOrNull { k ->
                        val (l, r) = session.visibleRange(k); val c = center[0]
                        c >= l && c < r
                    } ?: 0
                    val (l, r) = session.visibleRange(i)
                    val y = session.ys()[i] + session.shots[i].h * 0.35f
                    line[0] = l + (r - l) * 0.15f; line[1] = y; line[2] = r - (r - l) * 0.15f; line[3] = y
                    local++
                }
            }, label = { Text("Facade line") })
            if (session.shots.size > 1) FilterChip(selected = false, enabled = working == null, onClick = {
                working = "Aligning…"
                scope.launch {
                    runCatching {
                        withContext(Dispatchers.Default) {
                            Pipeline.realign(session) { k, n -> working = "Aligning join $k/$n…" }
                        }
                    }.onFailure { Toast.makeText(ctx, "Failed: ${it.message}", Toast.LENGTH_LONG).show() }
                    working = null; reload++; changed()
                }
            }, label = { Text("Re-align") })
            FilterChip(selected = cropMode, onClick = {
                cropMode = !cropMode
                if (cropMode) lineMode = false
                if (cropMode) { selected = -1; if (session.crop == null && session.shots.isNotEmpty()) { session.crop = session.autoCrop(); changed() } }
            }, label = { Text(if (session.crop != null) "Crop ✓" else "Crop") })
        }

        Text(
            if (lineMode) "Drag the two ends onto a horizontal edge of a facade (eave, sill, top of a fence), then tap Apply: all photos are straightened to that facade."
            else if (cropMode) "Drag the 4 corners. Top and bottom can slope with the street. Outside the shape becomes white."
            else "Tap a photo to select it (blue frame), then drag it to line it up — it turns see-through. Drag the yellow handles to move a join onto a fence or gap.",
            color = Color.LightGray, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
        )

        Box(Modifier.weight(1f).fillMaxWidth()) {
            if (session.shots.isEmpty()) return@Box
            val tick = version + local
            val gains = remember(version, session.evenLight) {
                if (session.evenLight) Light.gains(session, bitmaps) else null
            }
            val handleR = with(density) { 14.dp.toPx() }

            Canvas(
                Modifier.fillMaxSize()
                    .pointerInput(session.shots.size, zoom, cropMode, lineMode) {
                        val slop = viewConfiguration.touchSlop
                        awaitEachGesture {
                            val down = awaitFirstDown()
                            val g = Geo(session, size.height.toFloat(), zoom, pan)
                            val corner = if (cropMode) g.cornerNear(down.position, handleR * 2.5f) else -1
                            val end = if (lineMode) g.endNear(line, down.position, handleR * 2.5f) else -1
                            val tool = cropMode || lineMode
                            val seam = if (!tool) g.seamNear(down.position, handleR * 2.2f) else -1
                            val under = g.photoAt(down.position.x)
                            val photo = if (!tool && seam < 0 && under >= 1 && under == selected) under else -1
                            var travel = Offset.Zero
                            var dragging = false
                            while (true) {
                                val ev = awaitPointerEvent()
                                val ch = ev.changes.firstOrNull() ?: break
                                if (!ch.pressed) break
                                val d = ch.positionChange()
                                travel += d
                                if (!dragging && travel.getDistance() > slop) dragging = true
                                if (!dragging) continue
                                when {
                                    end >= 0 -> { line[2 * end] += d.x / g.ppu; line[2 * end + 1] += d.y / g.ppu }
                                    corner >= 0 -> session.crop?.let {
                                        it[2 * corner] += d.x / g.ppu; it[2 * corner + 1] += d.y / g.ppu
                                    }
                                    seam >= 0 -> { session.shots[seam].cut += d.x / g.ppu; session.clampCuts() }
                                    photo >= 1 -> {
                                        moving = photo
                                        val s = session.shots[photo]
                                        s.dx += d.x / g.ppu; s.dy += d.y / g.ppu
                                        s.score = 1f // placed by hand
                                        session.clampCuts()
                                    }
                                    else -> pan += d.x
                                }
                                ch.consume()
                                local++
                            }
                            if (!dragging && !tool) {
                                selected = if (seam >= 0) seam else if (under == selected) -1 else under
                            }
                            if (moving >= 0) {
                                val s = session.shots[moving]
                                s.cut = session.defaultCut(moving)
                                session.clampCuts()
                            }
                            moving = -1
                            local++
                            if (dragging && (seam >= 0 || photo >= 1 || corner >= 0)) changed()
                        }
                    }
            ) {
                if (tick < 0) return@Canvas
                val g = Geo(session, size.height, zoom, pan)
                center[0] = g.ux(size.width / 2)
                val xs = session.xs(); val ys = session.ys()
                val bmpFor = { i: Int -> bitmaps[session.shots[i].id] }
                drawIntoCanvas { cv ->
                    val nc = cv.nativeCanvas
                    Render.strip(nc, session, gains, g.ppu, g::sx, g::sy, bmpFor, skip = -1)
                    // while dragging a photo: show it whole and see-through over its full left neighbour
                    if (moving >= 1) {
                        for (i in listOf(moving - 1, moving)) {
                            val b = bmpFor(i) ?: continue
                            val dst = RectF(g.sx(xs[i]), g.sy(ys[i]), g.sx(xs[i] + session.shots[i].w), g.sy(ys[i] + session.shots[i].h))
                            Render.piece(nc, b, Rect(0, 0, b.width, b.height), dst, gains?.getOrNull(i), 0f,
                                alpha = if (i == moving) 140 else 255)
                        }
                    }
                }
                if (selected in session.shots.indices && !cropMode) {
                    val (vl, vr) = session.visibleRange(selected)
                    drawRect(Color(0xFF4FC3F7), Offset(g.sx(vl), g.sy(ys[selected])), Size(g.sx(vr) - g.sx(vl), session.shots[selected].h * g.ppu), style = Stroke(4f))
                }
                if (!cropMode) for (i in 1 until session.shots.size) {
                    val x = g.sx(xs[i] + session.shots[i].cut)
                    val weak = session.shots[i].score < 0.5f
                    drawLine(Color(0xFFFFEB3B).copy(alpha = 0.7f), Offset(x, 0f), Offset(x, size.height), 2f)
                    drawCircle(if (weak) Color(0xFFFF7043) else Color(0xFFFFEB3B), handleR, Offset(x, size.height - handleR * 2))
                }
                if (lineMode) {
                    val a = Offset(g.sx(line[0]), g.sy(line[1])); val b = Offset(g.sx(line[2]), g.sy(line[3]))
                    drawLine(Color(0xFFFF4081), a, b, 5f)
                    for (p in listOf(a, b)) { drawCircle(Color(0xFFFF4081), handleR, p); drawCircle(Color.White, handleR * 0.4f, p) }
                }
                session.crop?.let { crop ->
                    val quad = Render.cropPath(crop, g::sx, g::sy)
                    val outside = Path().apply {
                        fillType = Path.FillType.EVEN_ODD
                        addRect(-10f, -10f, size.width + 10f, size.height + 10f, Path.Direction.CW)
                        addPath(quad)
                    }
                    drawPath(outside.asComposePath(), Color.White.copy(alpha = if (cropMode) 0.55f else 0.85f))
                    if (cropMode) {
                        drawPath(quad.asComposePath(), Color(0xFF4FC3F7), style = Stroke(3f))
                        for (k in 0..3) {
                            val p = Offset(g.sx(crop[2 * k]), g.sy(crop[2 * k + 1]))
                            drawCircle(Color(0xFF4FC3F7), handleR, p)
                            drawCircle(Color.White, handleR * 0.45f, p)
                        }
                    }
                }
            }
            if (exporting || working != null) Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
                CircularProgressIndicator()
                working?.let { Text(it, color = Color.White, fontSize = 13.sp, modifier = Modifier.background(Color.Black.copy(alpha = 0.6f)).padding(6.dp)) }
            }
        }

        when {
            lineMode -> Row(Modifier.fillMaxWidth().padding(8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally)) {
                OutlinedButton(onClick = { lineMode = false }) { Text("Cancel") }
                Button(enabled = working == null, onClick = {
                    val xs = session.xs(); val ys = session.ys()
                    val mid = (line[0] + line[2]) / 2
                    val i = session.shots.indices.firstOrNull { k -> val (l, r) = session.visibleRange(k); mid >= l && mid < r } ?: 0
                    val sh = session.shots[i]
                    // ends in the virtual (normalised) view of photo i
                    val x1 = (line[0] - xs[i] + sh.left) / sh.scale; val y1 = (line[1] - ys[i] + sh.top) / sh.scale
                    val x2 = (line[2] - xs[i] + sh.left) / sh.scale; val y2 = (line[3] - ys[i] + sh.top) / sh.scale
                    val newHeading = Rectify.headingFromLine(session.heading, x1, y1, x2, y2)
                    working = "Straightening…"
                    scope.launch {
                        runCatching {
                            withContext(Dispatchers.Default) {
                                Pipeline.reheading(session, newHeading) { k, n -> working = "Straightening ${k + 1}/$n…" }
                            }
                        }.onFailure { Toast.makeText(ctx, "Failed: ${it.message}", Toast.LENGTH_LONG).show() }
                        working = null; lineMode = false; reload++; changed()
                    }
                }) { Text("Apply") }
            }
            cropMode -> Row(Modifier.fillMaxWidth().padding(8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally)) {
                OutlinedButton(onClick = { session.crop = session.autoCrop(); changed() }) { Text("Straight band") }
                OutlinedButton(onClick = { session.crop = null; cropMode = false; changed() }) { Text("Remove crop") }
                Button(onClick = { cropMode = false }) { Text("Done") }
            }
            selected in session.shots.indices && selected > 0 -> {
                val s = session.shots[selected]
                fun nudge(dx: Float, dy: Float) { s.dx += dx; s.dy += dy; s.score = 1f; session.clampCuts(); changed() }
                Column(Modifier.fillMaxWidth().padding(8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("Photo ${selected + 1}: move relative to the previous one", color = Color.White, fontSize = 13.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        OutlinedButton(onClick = { nudge(-NUDGE, 0f) }) { Text("←") }
                        OutlinedButton(onClick = { nudge(0f, -NUDGE) }) { Text("↑") }
                        OutlinedButton(onClick = { nudge(0f, NUDGE) }) { Text("↓") }
                        OutlinedButton(onClick = { nudge(NUDGE, 0f) }) { Text("→") }
                    }
                    TextButton(onClick = { session.remove(selected); selected = -1; changed() }) {
                        Text("Delete photo", color = Color(0xFFFF7043))
                    }
                }
            }
            selected == 0 -> Row(Modifier.fillMaxWidth().padding(8.dp), horizontalArrangement = Arrangement.Center) {
                TextButton(onClick = { session.remove(0); selected = -1; changed() }) {
                    Text("Delete first photo", color = Color(0xFFFF7043))
                }
            }
            else -> Spacer(Modifier.width(1.dp).height(60.dp))
        }
    }
}

/** Mapping between strip units and screen pixels. */
private class Geo(val s: Session, viewH: Float, zoom: Float, val pan: Float) {
    private val ys = s.ys()
    private val top: Float
    val ppu: Float
    private val left = s.xs()[0] + s.shots[0].cut

    init {
        // fit the strip to the view height, with a small margin
        val t = s.top(); val b = s.bottom()
        val margin = (b - t) * 0.04f
        top = t - margin
        ppu = viewH / (b - t + 2 * margin) * zoom
    }

    fun sx(u: Float) = (u - left) * ppu + pan
    fun sy(u: Float) = (u - top) * ppu
    fun ux(px: Float) = (px - pan) / ppu + left

    fun photoAt(px: Float): Int {
        val u = ux(px)
        for (i in s.shots.indices) {
            val (l, r) = s.visibleRange(i)
            if (u >= l && u < r) return i
        }
        return -1
    }

    fun seamNear(p: Offset, tol: Float): Int {
        val xs = s.xs()
        var best = -1; var bd = tol
        for (i in 1 until s.shots.size) {
            val d = abs(sx(xs[i] + s.shots[i].cut) - p.x)
            if (d < bd) { bd = d; best = i }
        }
        return best
    }

    fun endNear(line: FloatArray, p: Offset, tol: Float): Int {
        var best = -1; var bd = tol
        for (k in 0..1) {
            val d = hypot(sx(line[2 * k]) - p.x, sy(line[2 * k + 1]) - p.y)
            if (d < bd) { bd = d; best = k }
        }
        return best
    }

    fun cornerNear(p: Offset, tol: Float): Int {
        val c = s.crop ?: return -1
        var best = -1; var bd = tol
        for (k in 0..3) {
            val d = hypot(sx(c[2 * k]) - p.x, sy(c[2 * k + 1]) - p.y)
            if (d < bd) { bd = d; best = k }
        }
        return best
    }
}
