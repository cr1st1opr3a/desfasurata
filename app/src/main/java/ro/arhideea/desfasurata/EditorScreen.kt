package ro.arhideea.desfasurata

import android.content.Intent
import android.graphics.Bitmap
import android.widget.Toast
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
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
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.roundToInt

private const val NUDGE = 0.004f

@Composable
fun EditorScreen(session: Session, version: Int, changed: () -> Unit, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val bitmaps: Map<String, Bitmap> = remember(session.shots.map { it.id }) {
        session.shots.mapNotNull { s -> session.loadSmall(s.id)?.let { s.id to it } }.toMap()
    }
    var selected by remember { mutableIntStateOf(-1) }
    var pan by remember { mutableFloatStateOf(0f) }        // screen px
    var zoom by remember { mutableFloatStateOf(1f) }       // multiplier on "fit height"
    var exporting by remember { mutableStateOf(false) }
    var local by remember { mutableIntStateOf(0) }         // local redraw counter
    var moving by remember { mutableIntStateOf(-1) }       // photo being dragged (shown see-through)

    Column(Modifier.fillMaxSize().background(Color(0xFF111111)).systemBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack) { Text("‹ Camera") }
            Spacer(Modifier.weight(1f))
            FilterChip(selected = session.evenLight, onClick = { session.evenLight = !session.evenLight; changed() },
                label = { Text("Even light") })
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

        Text(
            "Tap a photo to select it (blue frame), then drag it to line it up — it turns see-through. Drag the yellow handles to move a join onto a fence or gap.",
            color = Color.LightGray, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 12.dp)
        )

        Box(Modifier.weight(1f).fillMaxWidth()) {
            if (session.shots.isEmpty()) return@Box
            // force read so the canvas redraws after edits
            val tick = version + local
            val gains = remember(version, session.evenLight) {
                if (session.evenLight) Light.gains(session, bitmaps) else null
            }
            val handleR = with(density) { 14.dp.toPx() }

            Canvas(
                Modifier.fillMaxSize()
                    .pointerInput(session.shots.size, zoom) {
                        val slop = viewConfiguration.touchSlop
                        awaitEachGesture {
                            val down = awaitFirstDown()
                            val g = Geo(session, size.height.toFloat(), zoom, pan)
                            val seam = g.seamNear(down.position, handleR * 2.2f)
                            val under = g.photoAt(down.position.x)
                            val photo = if (seam < 0 && under >= 1 && under == selected) under else -1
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
                            if (!dragging) {
                                // a tap: select / deselect the photo under the finger
                                selected = if (seam >= 0) seam else if (under == selected) -1 else under
                            }
                            if (moving >= 0) {
                                val s = session.shots[moving]
                                s.cut = (session.aspect - s.dx).coerceAtLeast(0f) / 2f
                                session.clampCuts()
                            }
                            moving = -1
                            local++
                            if (dragging && (seam >= 0 || photo >= 1)) changed()
                        }
                    }
            ) {
                if (tick < 0) return@Canvas
                val g = Geo(session, size.height, zoom, pan)
                fun filt(i: Int) = gains?.getOrNull(i)?.let { k ->
                    ColorFilter.colorMatrix(ColorMatrix().apply { setToScale(k[0], k[1], k[2], 1f) })
                }
                val xs = session.xs(); val ys = session.ys()
                for (i in session.shots.indices) {
                    val b = bitmaps[session.shots[i].id] ?: continue
                    val (vl, vr) = session.visibleRange(i)
                    val l = g.sx(vl); val r = g.sx(vr)
                    clipRect(left = l, right = r, top = 0f, bottom = size.height) {
                        drawImage(
                            b.asImageBitmap(),
                            dstOffset = IntOffset(g.sx(xs[i]).roundToInt(), g.sy(ys[i]).roundToInt()),
                            dstSize = IntSize((session.aspect * g.ppu).roundToInt(), g.ppu.roundToInt()),
                            colorFilter = filt(i)
                        )
                    }
                    if (i == selected) drawRect(
                        Color(0xFF4FC3F7), Offset(l, g.sy(ys[i])), Size(r - l, g.ppu), style = Stroke(4f)
                    )
                }
                // while dragging a photo: show it whole and see-through over its full left neighbour
                if (moving >= 1) {
                    for (i in listOf(moving - 1, moving)) {
                        val b = bitmaps[session.shots[i].id] ?: continue
                        drawImage(
                            b.asImageBitmap(),
                            dstOffset = IntOffset(g.sx(xs[i]).roundToInt(), g.sy(ys[i]).roundToInt()),
                            dstSize = IntSize((session.aspect * g.ppu).roundToInt(), g.ppu.roundToInt()),
                            alpha = if (i == moving) 0.55f else 1f,
                            colorFilter = filt(i)
                        )
                    }
                }
                // seam handles
                for (i in 1 until session.shots.size) {
                    val x = g.sx(xs[i] + session.shots[i].cut)
                    val weak = session.shots[i].score < 0.5f
                    drawLine(Color(0xFFFFEB3B).copy(alpha = 0.7f), Offset(x, 0f), Offset(x, size.height), 2f)
                    drawCircle(if (weak) Color(0xFFFF7043) else Color(0xFFFFEB3B), handleR, Offset(x, size.height - handleR * 2))
                }
            }
            if (exporting) CircularProgressIndicator(Modifier.align(Alignment.Center))
        }

        // nudge panel for the selected photo
        if (selected in session.shots.indices && selected > 0) {
            val s = session.shots[selected]
            fun nudge(dx: Float, dy: Float) {
                s.dx += dx; s.dy += dy; session.clampCuts(); changed()
            }
            Column(Modifier.fillMaxWidth().padding(8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text("Photo ${selected + 1}: move relative to the previous one", color = Color.White, fontSize = 13.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedButton(onClick = { nudge(-NUDGE, 0f) }) { Text("←") }
                    OutlinedButton(onClick = { nudge(0f, -NUDGE) }) { Text("↑") }
                    OutlinedButton(onClick = { nudge(0f, NUDGE) }) { Text("↓") }
                    OutlinedButton(onClick = { nudge(NUDGE, 0f) }) { Text("→") }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedButton(onClick = { nudge(0f, -NUDGE * 10) }) { Text("↑↑") }
                    OutlinedButton(onClick = { nudge(0f, NUDGE * 10) }) { Text("↓↓") }
                    TextButton(onClick = { session.remove(selected); selected = -1; changed() }) {
                        Text("Delete photo", color = Color(0xFFFF7043))
                    }
                }
            }
        } else if (selected == 0) {
            Row(Modifier.fillMaxWidth().padding(8.dp), horizontalArrangement = Arrangement.Center) {
                TextButton(onClick = { session.remove(0); selected = -1; changed() }) {
                    Text("Delete first photo", color = Color(0xFFFF7043))
                }
            }
        } else Spacer(Modifier.width(1.dp).padding(bottom = 60.dp))
    }
}

/** Mapping between strip units and screen pixels. */
private class Geo(val s: Session, viewH: Float, zoom: Float, val pan: Float) {
    private val ys = s.ys()
    private val top = ys.min()
    private val spanH = ys.max() + 1f - top
    val ppu = viewH / spanH * zoom
    private val left = s.xs()[0] + s.shots[0].cut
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
}
