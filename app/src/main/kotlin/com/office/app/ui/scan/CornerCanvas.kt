package com.office.app.ui.scan

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.magnifier
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathOperation
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.office.core.scan.Pt
import com.office.core.scan.Quad
import kotlin.math.hypot
import kotlin.math.roundToInt

/** The four corners, then the middles of the top, right, bottom and left edges. */
private fun handles(q: Quad): List<Pt> {
    val c = q.corners
    return c + List(4) { i -> val a = c[i]; val b = c[(i + 1) % 4]; Pt((a.x + b.x) / 2, (a.y + b.y) / 2) }
}

/**
 * Moves handle [index] by ([dx], [dy]) photo pixels. A corner follows the finger; an edge moves straight out
 * or in, taking both of its corners along. Everything stays inside the photo.
 */
internal fun moveHandle(q: Quad, index: Int, dx: Float, dy: Float, width: Int, height: Int): Quad {
    fun clamp(p: Pt) = Pt(p.x.coerceIn(0f, width.toFloat()), p.y.coerceIn(0f, height.toFloat()))
    if (index < 4) {
        val p = q.corners[index]
        return q.withCorner(index, clamp(Pt(p.x + dx, p.y + dy)))
    }
    val e = index - 4
    val a = q.corners[e]
    val b = q.corners[(e + 1) % 4]
    val len = hypot((b.x - a.x).toDouble(), (b.y - a.y).toDouble()).toFloat().takeIf { it > 0f } ?: return q
    val nx = -(b.y - a.y) / len
    val ny = (b.x - a.x) / len
    val d = dx * nx + dy * ny
    return q.withCorner(e, clamp(Pt(a.x + d * nx, a.y + d * ny))).withCorner((e + 1) % 4, clamp(Pt(b.x + d * nx, b.y + d * ny)))
}

/** The photo with the page outline over it; corners and edges are dragged, with a magnifier under the finger. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun CornerCanvas(photo: Bitmap, photoWidth: Int, photoHeight: Int, quad: Quad, onChange: (Quad) -> Unit) {
    val density = LocalDensity.current
    val accent = MaterialTheme.colorScheme.primary
    val bad = MaterialTheme.colorScheme.error
    val image = remember(photo) { photo.asImageBitmap() }
    val latest by rememberUpdatedState(quad)
    val change by rememberUpdatedState(onChange)
    var active by remember { mutableIntStateOf(-1) }
    var touch by remember { mutableStateOf(Offset.Unspecified) }
    // Where the finger went down and how the outline was then: a corner that was held at the photo's edge meets the finger again.
    var from by remember { mutableStateOf(Offset.Unspecified) }
    var before by remember { mutableStateOf(quad) }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val cw = constraints.maxWidth.toFloat()
        val ch = constraints.maxHeight.toFloat()
        // Around the photo there is room to take hold of a corner that lies on its edge.
        val f = with(density) { minOf((cw - 44.dp.toPx()) / photoWidth, (ch - 28.dp.toPx()) / photoHeight) }.coerceAtLeast(0.001f)
        val ox = (cw - photoWidth * f) / 2
        val oy = (ch - photoHeight * f) / 2
        fun screen(p: Pt) = Offset(ox + p.x * f, oy + p.y * f)
        val grab = with(density) { 40.dp.toPx() }
        val lift = with(density) { 90.dp.toPx() }
        val ends = with(density) { 28.dp.toPx() }
        Canvas(
            // A corner near the side of the screen is dragged, not taken for the gesture that goes back.
            handles(quad).fold(Modifier.fillMaxSize()) { m, h -> m.systemGestureExclusion { screen(h).let { Rect(it.x - grab, it.y - ends, it.x + grab, it.y + ends) } } }
                .testTag("scan_corner_canvas")
                .magnifier(
                    // What is under the corner, which may be beside the finger.
                    sourceCenter = { if (touch.isSpecified && active >= 0) screen(handles(latest)[active]) else Offset.Unspecified },
                    // Above the finger, or below it when there is no room.
                    magnifierCenter = { if (touch.isSpecified) touch + Offset(0f, if (touch.y > lift * 1.4f) -lift else lift) else Offset.Unspecified },
                    zoom = 2.5f,
                    size = DpSize(110.dp, 110.dp),
                    cornerRadius = 55.dp,
                )
                .pointerInput(photoWidth, photoHeight, f, ox, oy) {
                    detectDragGestures(
                        onDragStart = { pos ->
                            val near = handles(latest).map { screen(it) }.withIndex().minByOrNull { (_, h) -> (h - pos).getDistance() }
                            active = if (near != null && (near.value - pos).getDistance() <= grab) near.index else -1
                            touch = if (active >= 0) pos else Offset.Unspecified
                            from = pos
                            before = latest
                        },
                        onDragEnd = { active = -1; touch = Offset.Unspecified },
                        onDragCancel = { active = -1; touch = Offset.Unspecified },
                        onDrag = { event, _ ->
                            if (active < 0) return@detectDragGestures
                            event.consume()
                            touch = event.position
                            change(moveHandle(before, active, (touch.x - from.x) / f, (touch.y - from.y) / f, photoWidth, photoHeight))
                        },
                    )
                },
        ) {
            drawImage(
                image,
                dstOffset = IntOffset(ox.roundToInt(), oy.roundToInt()),
                dstSize = IntSize((photoWidth * f).roundToInt(), (photoHeight * f).roundToInt()),
                filterQuality = FilterQuality.Medium,
            )
            val pts = quad.corners.map { screen(it) }
            val outline = Path().apply {
                moveTo(pts[0].x, pts[0].y)
                for (i in 1 until 4) lineTo(pts[i].x, pts[i].y)
                close()
            }
            val photoArea = Path().apply { addRect(Rect(ox, oy, ox + photoWidth * f, oy + photoHeight * f)) }
            drawPath(Path.combine(PathOperation.Difference, photoArea, outline), Color.Black.copy(alpha = 0.5f))
            val line = if (quad.isConvex) accent else bad
            drawPath(outline, line, style = Stroke(width = 2.dp.toPx()))
            handles(quad).forEachIndexed { i, h ->
                val c = screen(h)
                val corner = i < 4
                val r = (if (corner) (if (active == i) 15.dp else 11.dp) else (if (active == i) 9.dp else 7.dp)).toPx()
                drawCircle(Color.White, radius = r, center = c)
                drawCircle(line, radius = r, center = c, style = Stroke(width = (if (corner) 3.dp else 2.dp).toPx()))
            }
        }
    }
}
