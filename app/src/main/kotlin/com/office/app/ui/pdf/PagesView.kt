package com.office.app.ui.pdf

import androidx.compose.animation.core.AnimationState
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateDecay
import androidx.compose.animation.core.tween
import androidx.compose.animation.splineBasedDecay
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.input.pointer.util.addPointerInputChange
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import com.office.app.ui.ink.InkPlace
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** A place on a page, in parts of its width and height. */
@Immutable
internal data class Spot(val page: Int, val x: Float, val y: Float)

/**
 * How the reader shows the pages: how large, and which part of them. All pages are equally wide, one below the other,
 * with [margin] pixels around them that do not grow.
 */
@Stable
internal class PagesView(val list: LazyListState, private val margin: Float, private val sizes: () -> List<Pair<Int, Int>>) {

    /** 1 when a page is as wide as the screen. */
    var scale by mutableFloatStateOf(1f)
        private set

    /** How far the pages are moved to the left, in pixels. */
    var panX by mutableFloatStateOf(0f)
        private set

    /** The room for the pages on the screen. */
    var room by mutableStateOf(IntSize.Zero)

    /** The size the pages have come to rest at; their pictures are made for it. */
    var restingScale by mutableFloatStateOf(1f)
        private set

    /** Counts how often the pages came to rest. */
    var rests by mutableIntStateOf(0)
        private set

    /** Very long pages, such as saved web pages, would get too tall to be laid out. */
    private val largest: Float get() = sizes().maxOfOrNull { (w, h) -> h / w.coerceAtLeast(1).toFloat() }
        ?.let { ratio -> (TALLEST / (room.width.coerceAtLeast(1) * ratio)).coerceIn(1f, MAX_SCALE) } ?: MAX_SCALE

    val zoomed: Boolean get() = scale > 1.01f
    val canGrow: Boolean get() = scale < largest - 0.01f

    fun pageWidth(scale: Float = this.scale): Float = room.width * scale - 2 * margin

    private fun pageHeight(page: Int, scale: Float): Float = sizes().getOrNull(page)?.let { (w, h) -> pageWidth(scale) * h / w.coerceAtLeast(1) } ?: 0f

    /** Which place of a page is at [at]; between two pages, a little above or below the nearer one. */
    fun spotAt(at: Offset): Spot? {
        val info = list.layoutInfo
        val y = at.y + info.viewportStartOffset
        val item = info.visibleItemsInfo.minByOrNull { max(max(it.offset - y, y - it.offset - it.size), 0f) } ?: return null
        return Spot(item.index, (panX + at.x - margin) / pageWidth(), (y - item.offset) / item.size.coerceAtLeast(1))
    }

    /** Where [spot] is on the screen now, if its page is there. */
    fun positionOf(spot: Spot): Offset? {
        val info = list.layoutInfo
        val item = info.visibleItemsInfo.firstOrNull { it.index == spot.page } ?: return null
        return Offset(margin + spot.x * pageWidth() - panX, item.offset - info.viewportStartOffset + spot.y * item.size)
    }

    /** Shows the pages [scale] times as wide as the screen with [spot] at [at]. */
    fun hold(spot: Spot, at: Offset, scale: Float = this.scale) {
        this.scale = scale.coerceIn(1f, largest)
        panX = (margin + spot.x * pageWidth() - at.x).coerceIn(0f, widest())
        list.requestScrollToItem(spot.page, (spot.y * pageHeight(spot.page, this.scale) - (at.y - margin)).roundToInt())
    }

    private fun widest() = room.width * (scale - 1f)

    /** Changes the size of the pages around what is at [at], or in the middle of the screen. */
    suspend fun zoomTo(target: Float, at: Offset = Offset(room.width / 2f, room.height / 2f)) {
        val spot = spotAt(at) ?: return
        animate(scale, target.coerceIn(1f, largest), animationSpec = tween(220)) { value, _ -> hold(spot, at, value) }
    }

    /** Moves the pages as a finger does. */
    fun moveBy(delta: Offset) {
        if (delta.x != 0f) panX = (panX - delta.x).coerceIn(0f, widest())
        if (delta.y != 0f) list.dispatchRawDelta(-delta.y)
    }

    /** Has [box] of a page come into view, a third down the screen, when it is not there already. */
    suspend fun show(page: Int, box: PageBox) {
        val top = positionOf(Spot(page, box.left, box.top))
        val end = positionOf(Spot(page, box.right, box.bottom))
        if (top != null && end != null && top.x >= 0f && end.x <= room.width && top.y >= 0f && end.y <= room.height) return
        panX = (margin + (box.left + box.right) / 2 * pageWidth() - room.width / 2f).coerceIn(0f, widest())
        list.scrollToItem(page, (box.top * pageHeight(page, scale) + margin - room.height / 3f).roundToInt())
    }

    /** Goes to [page], or to a place [y] parts down on it. */
    suspend fun jump(page: Int, y: Float? = null) = list.scrollToItem(page, ((y ?: 0f) * pageHeight(page, scale)).roundToInt())

    /** Which part of the pages is shown, in the terms of the pens' canvas. */
    var place: InkPlace
        get() {
            val pad = -list.layoutInfo.viewportStartOffset
            val first = list.layoutInfo.visibleItemsInfo.firstOrNull { it.offset + it.size + pad > 0 } ?: return InkPlace(list.firstVisibleItemIndex)
            return InkPlace(first.index, -(first.offset + pad) / first.size.coerceAtLeast(1).toFloat(), panX / max(1f, room.width * scale), scale)
        }
        set(value) {
            scale = value.zoom.coerceIn(1f, largest)
            panX = (value.left * room.width * scale).coerceIn(0f, widest())
            list.requestScrollToItem(value.page, (value.above * pageHeight(value.page, scale) + margin).toInt().coerceAtLeast(0))
        }

    /** The part of page [index] that is on the screen, in pixels of the page. */
    fun seen(index: Int): IntRect? {
        val info = list.layoutInfo
        val item = info.visibleItemsInfo.firstOrNull { it.index == index } ?: return null
        val top = item.offset - info.viewportStartOffset
        val left = (panX - margin).coerceAtLeast(0f)
        val right = min(pageWidth(), panX - margin + room.width)
        val from = max(0, -top)
        val to = min(item.size, room.height - top)
        return if (right - left < 1f || to - from < 1) null else IntRect(left.toInt(), from, right.toInt(), to)
    }

    /** Keeps [restingScale] and [rests] up to date. */
    suspend fun watch() = snapshotFlow { listOf(scale, panX, list.firstVisibleItemIndex, list.firstVisibleItemScrollOffset, room) }.collectLatest {
        delay(REST_MS)
        restingScale = scale
        rests++
    }

    /** Lays the pages out as wide as they are and moves them sideways; the list does the rest. */
    fun wide(): Modifier = Modifier.layout { measurable, constraints ->
        val w = (constraints.maxWidth * scale).roundToInt()
        val pages = measurable.measure(constraints.copy(minWidth = w, maxWidth = w))
        layout(constraints.maxWidth, pages.height) { pages.place(-panX.roundToInt(), 0) }
    }

    /**
     * Two fingers zoom and move the pages, whatever the tool. One finger moves enlarged pages in any direction while
     * [free]; otherwise it is left to the page and the list. So it is when it rests on a word first.
     */
    suspend fun gestures(input: PointerInputScope, free: () -> Boolean) = coroutineScope {
        var fling: Job? = null
        input.awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            fling?.cancel()
            var held: Spot? = null
            var at = Offset.Unspecified
            var left = !(zoomed && free())
            var moving = false
            var way = Offset.Zero
            val speed = VelocityTracker().apply { addPointerInputChange(down) }
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                val change = event.changes.firstOrNull { it.pressed }
                if (event.changes.count { it.pressed } >= 2) {
                    left = true
                    moving = false
                    if (held == null) {
                        // The finger that has just come down counts as well.
                        val fingers = event.changes.filter { it.pressed }
                        at = fingers.fold(Offset.Zero) { sum, f -> sum + if (f.previousPressed) f.previousPosition else f.position } / fingers.size.toFloat()
                        held = spotAt(at)
                    }
                    // Not simply the middle of the fingers, which jumps when a third one comes down.
                    at += event.calculatePan()
                    held?.let { hold(it, at, scale * event.calculateZoom()) }
                    event.changes.forEach { it.consume() }
                } else if (change == null) {
                    if (moving) {
                        event.changes.forEach { it.consume() }
                        val v = speed.calculateVelocity()
                        fling = launch { glide(v.x, v.y, input) }
                    }
                    break
                } else {
                    held = null
                    if (left) continue
                    if (!moving) {
                        way += change.positionChange()
                        if (change.uptimeMillis - down.uptimeMillis >= viewConfiguration.longPressTimeoutMillis) left = true
                        else if (way.getDistance() > viewConfiguration.touchSlop) moving = true
                    }
                    if (moving) {
                        speed.addPointerInputChange(change)
                        moveBy(change.positionChange())
                        change.consume()
                    }
                }
            }
        }
    }

    /** The pages run on after a quick move and come to rest. */
    private suspend fun glide(vx: Float, vy: Float, density: Density) = coroutineScope {
        val decay = splineBasedDecay<Float>(density)
        launch {
            var last = 0f
            AnimationState(0f, vx).animateDecay(decay) { moveBy(Offset(value - last, 0f)); last = value }
        }
        launch {
            var last = 0f
            AnimationState(0f, vy).animateDecay(decay) { moveBy(Offset(0f, value - last)); last = value }
        }
    }

    companion object {
        const val MAX_SCALE = 8f
        private const val TALLEST = 200_000f
        private const val REST_MS = 140L
    }
}
