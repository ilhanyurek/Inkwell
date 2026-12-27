package com.office.app.ui.ink

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.os.Build
import android.os.SystemClock
import android.view.HapticFeedbackConstants
import android.view.InputDevice
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.widget.OverScroller
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.input.motionprediction.MotionEventPredictor
import com.office.core.ink.Dash
import com.office.core.ink.Floats
import com.office.core.ink.FoundShape
import com.office.core.ink.InkBox
import com.office.core.ink.InkEdit
import com.office.core.ink.InkItem
import com.office.core.ink.Pen
import com.office.core.ink.PlacedItem
import com.office.core.ink.ShapeFinder
import com.office.core.ink.Similarity
import com.office.core.ink.Stroke
import com.office.core.ink.StrokeBuilder
import com.office.core.ink.TextItem
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Where the pages are on the screen: pixels per point and the offset of the first page's corner. */
@Immutable
data class InkViewport(val scale: Float, val x: Float, val y: Float)

/**
 * What can be seen of the pages, whatever their size on the screen: the page at the top, how much of its height is
 * above the screen and how much of the width left of it, and how many times wider than the screen the pages are.
 */
@Immutable
data class InkPlace(val page: Int = 0, val above: Float = 0f, val left: Float = 0f, val zoom: Float = 1f)

/** A place on a page, in points. */
@Immutable
data class InkSpot(val page: String, val x: Float, val y: Float)

/** Where the tip of the pen was when its button opened the menu, in pixels of the view. */
@Immutable
data class InkQuick(val x: Float, val y: Float)

/**
 * The sheet of paper: shows the pages of an [InkEditor] and turns what pen and fingers do into ink. A pen always
 * writes. Fingers write until a pen is used; from then on they scroll and zoom, and a hand resting on the screen is
 * ignored ([PalmGuard]).
 */
@SuppressLint("ViewConstructor")
class InkCanvasView(
    context: Context,
    val editor: InkEditor,
    private val source: PageSource,
    /** Paints pages in the background. */
    private val worker: Executor = WORKER,
) : View(context) {

    private val doc get() = editor.doc
    private val prefs get() = editor.settings.prefs
    private val density = resources.displayMetrics.density
    private val painter = InkPainter(source::image)
    private val backPainter = InkPainter(source::image)

    /** Changes the colours of the pages and of all that is written on them, for reading at night. */
    var pageColors: ColorMatrix? = null
        set(v) { if (field != v) { field = v; tint = v?.let { m -> Paint().apply { colorFilter = ColorMatrixColorFilter(m) } }; invalidate() } }
    private var tint: Paint? = null

    /** The colour around the pages. */
    var deskColor: Int = 0xFF11141A.toInt()
        set(v) { if (field != v) { field = v; invalidate() } }
    var accentColor: Int = 0xFF2DD4BF.toInt()
        set(v) { if (field != v) { field = v; invalidate() } }

    /** Pen and fingers only move the page. */
    var readOnly = false
        set(v) { if (field != v) { finishNow(); closeCards(); field = v; hovering = false; invalidate() } }

    /** The user tapped with the text tool: on [item], or on an empty place. */
    var onText: (page: String, item: TextItem?, x: Float, y: Float) -> Unit = { _, _, _, _ -> }

    /** The page was touched, before anything comes of it. */
    var onTouched: () -> Unit = {}

    /** Adds a page after the last one; null hides the button for it. */
    var onAddPage: (() -> Unit)? = null
        set(v) { field = v; relayout() }

    /** Room under the last page for bars that cover the bottom of the view, in pixels. */
    var bottomSpace = 0f
        set(v) { if (field != v) { field = v; if (scale != 0f) settle() } }

    /** For controls that follow the page. */
    var viewport by mutableStateOf(InkViewport(1f, 0f, 0f))
        private set

    /** A tap with the selection tool where nothing is: the place to paste. */
    var emptySpot: InkSpot? by mutableStateOf(null)

    /** Something is being drawn, moved or erased: controls step aside. */
    var busy by mutableStateOf(false)
        private set

    // What is open over the page. Using the page closes it: a line is drawn at once, a tap does no more than close.

    /** The card under a writing tool. */
    var card: InkCard? by mutableStateOf(null)
        private set

    /** The menu at the tip of the pen, which its button opens. */
    var quick: InkQuick? by mutableStateOf(null)
        private set

    /** Where the card or the menu lies, in pixels of the view. */
    internal var openFrame: RectF? = null

    /** Something was picked in the menu: it closes when the pen leaves it. */
    internal var quickUsed = false

    /** Opens a card, or closes it when it is open already. */
    fun toggle(next: InkCard) {
        quick = null
        openFrame = null
        card = next.takeIf { it.key != card?.key }
    }

    /** Returns whether anything was open. */
    fun closeCards(): Boolean {
        val open = card != null || quick != null
        card = null
        quick = null
        return open
    }

    private fun openQuick(x: Float, y: Float) {
        if (!prefs.quickMenu || readOnly) return
        card = null
        openFrame = null
        quickUsed = false
        quick = InkQuick(x, y)
        performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
    }

    // Geometry. Pages lie under each other; positions are in points, the first page starts at 0.

    private var pages: List<InkPage> = emptyList()
    private var tops = FloatArray(0)
    private var contentWidth = 1f
    private var contentHeight = 1f
    private var scale = 0f
    private var tx = 0f
    private var ty = 0f

    private fun leftOf(i: Int) = (contentWidth - pages[i].width) / 2
    private fun pageX(i: Int): Float = (leftOf(i) * scale + tx).roundToInt().toFloat()
    private fun pageY(i: Int): Float = (tops[i] * scale + ty).roundToInt().toFloat()
    private val fit: Float get() = max(width, 1) / contentWidth
    private val minScale: Float get() = min(fit, height / (pages.firstOrNull()?.height ?: InkPage.A4_HEIGHT)) * 0.6f
    private val maxScale: Float get() = max(fit * 6f, 9f * density)

    private fun relayout() {
        pages = doc.pages
        contentWidth = pages.maxOfOrNull { it.width } ?: InkPage.A4_WIDTH
        var y = GAP
        tops = FloatArray(pages.size) { i -> y.also { y += pages[i].height + GAP } }
        contentHeight = y + if (onAddPage != null) ADD_HEIGHT + GAP else 0f
        clamp()
        requestLayers()
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        if (w == 0 || h == 0) return
        if (guardEdges) keepAllGesturesAway()
        if (scale == 0f || oldw == 0) {
            relayout()
            scale = fit
            pendingPlace?.let(::show)
            pendingPlace = null
        } else {
            // Keep the zoom relative to the width, and the same place in the middle.
            val y = (oldh / 2f - ty) / scale
            val k = scale * w / oldw
            scale = k
            ty = h / 2f - y * k
        }
        clamp()
        moved()
        requestLayers()
    }

    private fun clamp() {
        if (width == 0 || scale == 0f) return
        scale = scale.coerceIn(minScale, maxScale)
        val w = contentWidth * scale
        val h = contentHeight * scale + bottomSpace
        val side = if (w > width + 1) 40 * density else 0f
        tx = if (w <= width + 1) (width - w) / 2 else tx.coerceIn(width - w - side, side)
        ty = if (h <= height) 0f else ty.coerceIn(height - h, 0f)
    }

    /** Tells the others where the pages are now. */
    private fun moved() {
        viewport = InkViewport(scale, tx, ty)
        if (pages.isNotEmpty()) {
            val middle = (height * 0.4f - ty) / scale
            var i = 0
            while (i < pages.size - 1 && tops[i + 1] < middle) i++
            if (editor.currentPage != i) editor.currentPage = i
        }
        invalidate()
    }

    /** The page that most of the view shows. */
    val pageInView: String? get() = doc.pages.getOrNull(editor.currentPage)?.id

    /** The page's corner on the screen, for controls placed over it. */
    fun origin(page: String): Pair<Float, Float>? {
        val i = pages.indexOfFirst { it.id == page }
        return if (i < 0) null else pageX(i) to pageY(i)
    }

    /** The middle of what can be seen of the current page: where new pictures go. */
    fun middle(): InkSpot? {
        if (scale == 0f) return null
        val i = editor.currentPage.coerceIn(pages.indices.takeIf { !it.isEmpty() } ?: return null)
        val seen = visiblePart(i) ?: InkBox(0f, 0f, pages[i].width, pages[i].height)
        return InkSpot(pages[i].id, seen.centerX, seen.centerY)
    }

    /** Where to start, while the view is not on the screen yet. */
    private var pendingPlace: InkPlace? = null

    var place: InkPlace
        get() {
            if (scale == 0f || pages.isEmpty()) return pendingPlace ?: InkPlace(editor.currentPage)
            val i = pages.indices.lastOrNull { tops[it] * scale + ty <= GAP * scale + 1 } ?: 0
            return InkPlace(i, -(tops[i] * scale + ty) / (pages[i].height * scale), max(0f, -tx / (contentWidth * scale)), scale / fit)
        }
        set(p) {
            if (width == 0 || scale == 0f) { pendingPlace = p; return }
            scroller.forceFinished(true)
            show(p)
            settle()
        }

    private fun show(p: InkPlace) {
        scale = (fit * p.zoom).coerceIn(minScale, maxScale)
        val i = p.page.coerceIn(0, max(0, pages.lastIndex))
        tx = -p.left * contentWidth * scale
        ty = -(tops.getOrElse(i) { 0f } + p.above * (pages.getOrNull(i)?.height ?: 0f)) * scale
    }

    fun scrollToPage(index: Int, smooth: Boolean = false) {
        if (width == 0 || scale == 0f) { pendingPlace = InkPlace(index, -GAP / (doc.pages.getOrNull(index)?.height ?: return)); return }
        val y = -(tops.getOrElse(index) { return } - GAP) * scale
        if (smooth) {
            scroller.startScroll(tx.toInt(), ty.toInt(), 0, (y - ty).toInt(), 350)
            postInvalidateOnAnimation()
        } else {
            scroller.forceFinished(true)
            ty = y
            settle()
        }
    }

    /** Scrolls only when nothing of the page can be seen. */
    fun showPage(id: String) {
        val i = pages.indexOfFirst { it.id == id }
        if (i < 0 || width == 0) return
        val top = pageY(i)
        if (top > height * 0.85f || top + pages[i].height * scale < height * 0.15f) scrollToPage(i, smooth = true)
    }

    /** Moves the page so that this height on it stays in sight above a keyboard. */
    fun reveal(page: String, top: Float, bottom: Float, free: Float) {
        val i = pages.indexOfFirst { it.id == page }
        if (i < 0) return
        val y0 = pageY(i) + top * scale
        val y1 = pageY(i) + bottom * scale
        val dy = if (y1 > free) free - y1 else if (y0 < 0) -y0 else return
        ty += dy
        moved()
        requestLayers()
    }

    fun zoomToFit() {
        val y = (height / 2f - ty) / scale
        scale = fit
        ty = height / 2f - y * scale
        settle()
    }

    private fun settle() { clamp(); moved(); requestLayers() }

    // Layers

    private class Shown {
        var base: InkLayer? = null
        var sharp: InkLayer? = null
        @Volatile var baseWanted: LayerSpec? = null
        @Volatile var sharpWanted: LayerSpec? = null
    }

    private val shown = ConcurrentHashMap<String, Shown>()

    private fun baseSpec(p: InkPage): LayerSpec {
        val s = min(fit, sqrt(MAX_PIXELS / (p.width * p.height)))
        return LayerSpec(s, 0f, 0f, ceil(p.width * s - 0.01f).toInt(), ceil(p.height * s - 0.01f).toInt())
    }

    /** Has the pictures made that are missing for what is on the screen now. */
    private fun requestLayers() {
        if (width == 0 || scale == 0f) return
        val near = pages.indices.filter { pageY(it) < height * 1.7f && pageY(it) + pages[it].height * scale > -height * 0.7f }
        val keep = near.map { pages[it].id }.toSet()
        shown.keys.filter { it !in keep }.forEach { shown.remove(it) }
        for (i in near.sortedBy { abs(pageY(it) + pages[it].height * scale / 2 - height / 2f) }) {
            val p = pages[i]
            val s = shown.getOrPut(p.id) { Shown() }
            doc.items(p.id) ?: continue
            val spec = baseSpec(p)
            if (s.base?.let { it.spec == spec && it.page == p } != true && s.baseWanted != spec) {
                s.baseWanted = spec
                paint(p, spec, sharp = false)
            }
            if (pinching) continue
            val seen = visiblePart(i)
            if (seen == null || scale < spec.scale * 1.03f) { s.sharp = null; s.sharpWanted = null; continue }
            val have = s.sharpWanted ?: s.sharp?.takeIf { it.page == p }?.spec
            if (have != null && have.scale == scale && have.covers(seen)) continue
            // Some more than what can be seen, so that moving the page a little needs nothing new.
            val mx = seen.width * 0.2f
            val my = seen.height * 0.2f
            val l = floor(max(0f, seen.left - mx) * scale) / scale
            val t = floor(max(0f, seen.top - my) * scale) / scale
            val r = min(p.width, seen.right + mx)
            val b = min(p.height, seen.bottom + my)
            val wanted = LayerSpec(scale, l, t, ceil((r - l) * scale - 0.01f).toInt().coerceAtLeast(1), ceil((b - t) * scale - 0.01f).toInt().coerceAtLeast(1))
            s.sharpWanted = wanted
            paint(p, wanted, sharp = true)
        }
    }

    private fun visiblePart(i: Int): InkBox? {
        val l = max(0f, -pageX(i) / scale)
        val t = max(0f, -pageY(i) / scale)
        val r = min(pages[i].width, (width - pageX(i)) / scale)
        val b = min(pages[i].height, (height - pageY(i)) / scale)
        return if (r > l && b > t) InkBox(l, t, r, b) else null
    }

    private fun paint(p: InkPage, spec: LayerSpec, sharp: Boolean) {
        val items = doc.items(p.id) ?: return
        worker.execute {
            // Nobody waits for it any more: the page was scrolled or zoomed on.
            val current = shown[p.id]
            if (current == null || (if (sharp) current.sharpWanted else current.baseWanted) != spec) return@execute
            val layer = runCatching { InkLayer(p, spec).apply { paint(items, backPainter, source) } }.getOrNull()
            if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) install(p, layer, spec, sharp) else post { install(p, layer, spec, sharp) }
        }
    }

    private fun install(p: InkPage, layer: InkLayer?, spec: LayerSpec, sharp: Boolean) {
        val s = shown[p.id] ?: return
        if ((if (sharp) s.sharpWanted else s.baseWanted) != spec) return
        if (sharp) s.sharpWanted = null else s.baseWanted = null
        if (layer == null) return
        val now = doc.items(p.id)
        // Written on in the meantime.
        if (now != null && !layer.update(now, painter)) {
            if (sharp) s.sharpWanted = spec else s.baseWanted = spec
            paint(p, spec, sharp)
        }
        if (sharp) s.sharp = layer else s.base = layer
        invalidate()
    }

    private val changes: (String?) -> Unit = { id ->
        if (id == null) relayout()
        else {
            val s = shown[id]
            val items = doc.items(id)
            val page = doc.page(id)
            if (s != null && items != null && page != null) {
                s.base?.let { l -> if (!l.update(items, painter)) { s.baseWanted = l.spec; paint(page, l.spec, sharp = false) } }
                s.sharp?.let { l -> if (!l.update(items, painter)) { s.sharpWanted = l.spec; paint(page, l.spec, sharp = true) } }
                if (s.base == null) requestLayers()
            } else if (items != null) {
                requestLayers()
            }
            if (items != null && early.isNotEmpty()) {
                val here = early.filter { it.page == id }
                early -= here.toSet()
                here.forEach { it.catchUp() }
            }
            invalidate()
        }
    }

    /** Pictures arrived: pages that show them are painted again. */
    fun refreshImages() {
        for ((id, s) in shown) {
            if (doc.items(id)?.any { it is com.office.core.ink.ImageItem } != true) continue
            val page = doc.page(id) ?: continue
            s.base?.let { s.baseWanted = it.spec; paint(page, it.spec, false) }
            s.sharp?.let { s.sharpWanted = it.spec; paint(page, it.spec, true) }
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        doc.listen(changes)
        PenWatch.add(penInWindow)
        relayout()
    }

    override fun onDetachedFromWindow() {
        finishNow()
        PenWatch.remove(penInWindow)
        doc.unlisten(changes)
        shown.clear()
        super.onDetachedFromWindow()
    }

    /** Ends what the pen is doing, as if it had lifted: the app is left, or something else needs the page. */
    fun finishNow() {
        removeCallbacks(penLost)
        guard.lost()
        if (touch == Touch.TOOL) touch = Touch.IGNORED
        end()
    }

    // Drawing

    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val box = RectF()

    override fun onDraw(canvas: Canvas) {
        canvas.drawColor(deskColor)
        if (scale == 0f) return
        val tinted = tint?.let { canvas.saveLayer(null, it) }
        for (i in pages.indices) {
            val x = pageX(i)
            val y = pageY(i)
            val p = pages[i]
            if (y > height || y + p.height * scale < 0) continue
            val s = shown[p.id]
            val base = s?.base
            if (base == null || base.page.width != p.width) {
                canvas.save()
                canvas.translate(x, y)
                canvas.scale(scale, scale)
                canvas.clipRect(0f, 0f, p.width, p.height)
                if (p.pdf == null) painter.paper(canvas, p) else { fill.color = 0xFFFFFFFF.toInt(); canvas.drawRect(0f, 0f, p.width, p.height, fill) }
                canvas.restore()
            } else {
                base.draw(canvas, x, y, scale, height)
            }
            s?.sharp?.takeIf { it.page == p }?.draw(canvas, x, y, scale, height)
            edge.color = 0x30808080
            edge.pathEffect = null
            edge.strokeWidth = density
            canvas.drawRect(x, y, x + p.width * scale, y + p.height * scale, edge)
        }
        // Ink changes its colours with the page; frames and handles do not.
        val writes = session?.takeIf { it.inks && tinted != null }
        writes?.drawSafely(canvas)
        if (tinted != null) canvas.restoreToCount(tinted)
        drawAddPage(canvas)
        drawSelection(canvas)
        if (writes == null) session?.drawSafely(canvas)
        drawLaser(canvas)
        drawHover(canvas)
    }

    /** Runs [block] with a canvas whose unit is a point on this page. */
    private inline fun onPage(canvas: Canvas, i: Int, clip: Boolean, block: () -> Unit) {
        canvas.save()
        canvas.translate(pageX(i), pageY(i))
        canvas.scale(scale, scale)
        if (clip) canvas.clipRect(0f, 0f, pages[i].width, pages[i].height)
        block()
        canvas.restore()
    }

    private fun addArea(): RectF? {
        if (onAddPage == null || pages.isEmpty() || readOnly) return null
        val i = pages.lastIndex
        val top = pageY(i) + (pages[i].height + GAP) * scale
        val h = ADD_HEIGHT * scale
        val w = min(pages[i].width * scale - 24 * density, 320 * density)
        val c = pageX(i) + pages[i].width * scale / 2
        return RectF(c - w / 2, top, c + w / 2, top + min(h, 64 * density))
    }

    private fun drawAddPage(canvas: Canvas) {
        val a = addArea() ?: return
        if (a.top > height) return
        edge.color = 0x90808A98.toInt()
        edge.strokeWidth = 1.5f * density
        edge.pathEffect = DashPathEffect(floatArrayOf(6 * density, 5 * density), 0f)
        canvas.drawRoundRect(a, 14 * density, 14 * density, edge)
        edge.pathEffect = null
        edge.color = accentColor
        edge.strokeWidth = 2.5f * density
        val r = 9 * density
        canvas.drawLine(a.centerX() - r, a.centerY(), a.centerX() + r, a.centerY(), edge)
        canvas.drawLine(a.centerX(), a.centerY() - r, a.centerX(), a.centerY() + r, edge)
    }

    // The pen near the screen

    private var hoverX = 0f
    private var hoverY = 0f
    private var hovering = false

    /** Shows what would be written or rubbed out here: the colour and the thickness of the line, the size of the eraser. */
    private fun drawHover(canvas: Canvas) {
        if (!hovering || session != null || readOnly) return
        val line = prefs.drawn
        var r = if (prefs.tool == InkTool.ERASER) prefs.eraserSize / 2 * density else 3f * density
        if (line != null) {
            r = max(line.width * scale / 2, 1.5f * density)
            val marks = line.pen == Pen.HIGHLIGHTER
            val color = if (marks) line.color else pageAt(hoverX, hoverY)?.let { pages[it].visible(line.color) } ?: line.color
            fill.color = ((if (marks) 0x90 else 0xFF) shl 24) or color
            canvas.drawCircle(hoverX, hoverY, r, fill)
            r += density
        }
        edge.pathEffect = null
        edge.strokeWidth = density
        edge.color = 0xB0808A98.toInt()
        canvas.drawCircle(hoverX, hoverY, r, edge)
    }

    /** The pen comes near, moves above the screen or goes away. */
    fun penHover(action: Int, x: Float, y: Float, time: Long) {
        penX = x; penY = y
        if (readOnly) return
        val near = action != MotionEvent.ACTION_HOVER_EXIT
        val over = near && x >= 0 && y >= 0 && x < width && y < height
        guard.hover(time, near)
        penSeen()
        if (near) stopTouches(time)
        if (over) keepGesturesAway(y)
        if (over || hovering) invalidate()
        hovering = over
        hoverX = x
        hoverY = y
        if (near && quick != null && quickUsed && !penAtOpen(28f)) quick = null
    }

    // Where the pen is or was last, also when that is outside the view.
    private var penX = 0f
    private var penY = 0f

    /** The pen is over what is open, or no further from it than this. */
    private fun penAtOpen(room: Float): Boolean {
        val f = openFrame ?: return true
        val r = room * density
        return penX >= f.left - r && penX <= f.right + r && penY >= f.top - r && penY <= f.bottom + r
    }

    // The button of a pen in the air. A click counts when it is let go: held down until the pen writes, it is something else.

    private var pressed = false
    private var clicking = false
    private var airTime = 0L

    /** The pen has just been away or on the page: how its button is now says nothing about a click. */
    private var newInAir = true

    private fun buttonInAir(e: MotionEvent, x: Float, y: Float) {
        // Some screens say that the pen went and came back when only its button changed.
        if (e.actionMasked == MotionEvent.ACTION_HOVER_ENTER && e.eventTime - airTime > 200) newInAir = true
        airTime = e.eventTime
        val now = when (e.actionMasked) {
            MotionEvent.ACTION_HOVER_EXIT -> return
            MotionEvent.ACTION_BUTTON_PRESS -> true
            MotionEvent.ACTION_BUTTON_RELEASE -> false
            else -> e.buttonState and PEN_BUTTONS != 0
        }
        if (newInAir) clicking = false
        else if (now && !pressed) clicking = x >= 0 && y >= 0 && x < width && y < height
        else if (!now && pressed && clicking) {
            clicking = false
            if (quick != null) quick = null else if (session == null) openQuick(x, y)
        }
        newInAir = false
        pressed = now
    }

    private val at = IntArray(2)

    /** Hears of the pen before anything else does, also when it is over the controls. */
    private val penInWindow: (MotionEvent) -> Unit = { e ->
        getLocationInWindow(at)
        val x = e.x - at[0]
        val y = e.y - at[1]
        when (val action = e.actionMasked) {
            MotionEvent.ACTION_HOVER_ENTER, MotionEvent.ACTION_HOVER_MOVE, MotionEvent.ACTION_HOVER_EXIT,
            MotionEvent.ACTION_BUTTON_PRESS, MotionEvent.ACTION_BUTTON_RELEASE -> {
                if (action != MotionEvent.ACTION_BUTTON_PRESS && action != MotionEvent.ACTION_BUTTON_RELEASE) penHover(action, x, y, e.eventTime)
                buttonInAir(e, x, y)
            }
            MotionEvent.ACTION_DOWN -> {
                newInAir = true
                penX = x; penY = y
                if (!readOnly) {
                    // The end of the last line may have got lost: the pen is up when it comes down, also on the controls.
                    if (touch != Touch.TOOL) end()
                    guard.pen(e.eventTime, false)
                    guard.hover(e.eventTime, true)
                    stopTouches(e.eventTime)
                }
            }
            MotionEvent.ACTION_MOVE -> guard.hover(e.eventTime, true)
            // Whoever gets the event, the pen is up.
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> guard.pen(e.eventTime, false)
        }
    }

    private var quietAround = Float.NaN

    /** Swipes from the sides of the screen belong to the page all along it, not only beside the pen. */
    var guardEdges = false
        set(on) {
            if (field == on) return
            field = on
            quietAround = Float.NaN
            if (on) keepAllGesturesAway() else if (Build.VERSION.SDK_INT >= 29) systemGestureExclusionRects = emptyList()
        }

    private fun keepAllGesturesAway() {
        if (Build.VERSION.SDK_INT >= 29) systemGestureExclusionRects = listOf(Rect(0, 0, width, height))
    }

    /** Swiping back from the edge of the screen is off beside the pen, or writing near the edge would leave the page. */
    private fun keepGesturesAway(y: Float) {
        if (Build.VERSION.SDK_INT < 29 || guardEdges || abs(y - quietAround) < 40 * density) return
        quietAround = y
        val half = (95 * density).toInt()
        systemGestureExclusionRects = listOf(Rect(0, (y.toInt() - half).coerceAtLeast(0), width, (y.toInt() + half).coerceAtMost(height)))
    }

    override fun onHoverEvent(event: MotionEvent): Boolean {
        val type = event.getToolType(0)
        if (type != MotionEvent.TOOL_TYPE_STYLUS && type != MotionEvent.TOOL_TYPE_ERASER) return super.onHoverEvent(event)
        penHover(event.actionMasked, event.x, event.y, event.eventTime)
        return true
    }

    override fun onGenericMotionEvent(event: MotionEvent): Boolean {
        if (event.isFromSource(InputDevice.SOURCE_CLASS_POINTER) && event.actionMasked == MotionEvent.ACTION_SCROLL) {
            val v = event.getAxisValue(MotionEvent.AXIS_VSCROLL)
            if (event.metaState and android.view.KeyEvent.META_CTRL_ON != 0) zoom(if (v > 0) 1.15f else 1 / 1.15f, event.x, event.y)
            else { ty += v * 64 * density; tx += event.getAxisValue(MotionEvent.AXIS_HSCROLL) * 64 * density }
            settle()
            return true
        }
        return super.onGenericMotionEvent(event)
    }

    // Touch

    private val guard = PalmGuard(25.4f / resources.displayMetrics.xdpi.let { if (it > 60) it else 160 * density })
    private val slop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    private val scroller = OverScroller(context)
    private var velocity: VelocityTracker? = null
    private val predictor: MotionEventPredictor? by lazy { runCatching { MotionEventPredictor.newInstance(this) }.getOrNull() }

    /** What a pen, or one finger, is doing right now. */
    private var session: Session? = null
        set(v) { field = v; busy = v != null && v !is Laser }

    private enum class Touch { NONE, TOOL, PAN, PINCH, IGNORED }

    private var touch = Touch.NONE
    private var finger = -1
    private var second = -1
    private var downTime = 0L
    private var downX = 0f
    private var downY = 0f
    private var lastX = 0f
    private var lastY = 0f
    private var span = 0f
    private var spanStart = 0f
    private var dragging = false
    private var startTx = 0f
    private var startTy = 0f
    private var startScale = 0f
    private val pinching get() = touch == Touch.PINCH

    /** The last line a finger drew, should it turn out to have been the hand of somebody with a pen. */
    private var fingerLine: InkItem? = null
    private var fingerLineTime = 0L

    private fun penSeen() { if (!prefs.penSeen) editor.settings.update { copy(penSeen = true) } }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (pages.isEmpty() || scale == 0f) return true
        val action = e.actionMasked
        if (action == MotionEvent.ACTION_DOWN) {
            parent?.requestDisallowInterceptTouchEvent(true)
            requestUnbufferedDispatch(e)
            onTouched()
        }
        val tool = e.getToolType(0)
        when {
            readOnly -> onFingers(e, action)
            tool == MotionEvent.TOOL_TYPE_STYLUS || tool == MotionEvent.TOOL_TYPE_ERASER -> onPen(e, action, real = true)
            tool == MotionEvent.TOOL_TYPE_MOUSE -> onPen(e, action, real = false)
            else -> {
                // Compose ends a gesture without saying whose it was. The pen may go on in a moment.
                if (action == MotionEvent.ACTION_CANCEL && guard.penDown) { removeCallbacks(penLost); postDelayed(penLost, 150) }
                onFingers(e, action)
            }
        }
        return true
    }

    private val penLost = Runnable { guard.lost(); end() }

    /** The pen is on the page: a hand resting on the controls must not press them. */
    val penDown: Boolean get() = guard.penDown

    /** The pen is writing, or over what is open to pick something: what else touches that is the hand that holds the pen. */
    val handRests: Boolean get() = guard.penDown || (guard.blocks(SystemClock.uptimeMillis()) && penAtOpen(0f))

    /** Something was open over the page when it was touched. */
    private var closes = false

    private fun onPen(e: MotionEvent, action: Int, real: Boolean) {
        if (real) runCatching { predictor?.record(e) }
        removeCallbacks(penLost)
        when (action) {
            MotionEvent.ACTION_DOWN -> {
                // The end of the last line got lost. What a finger draws now is another matter.
                if (touch != Touch.TOOL) end()
                hovering = false
                keepGesturesAway(e.y)
                stopTouches(e.eventTime)
                if (real) { guard.pen(e.eventTime, true); penSeen(); forgetPalmLine(e.eventTime) }
                scroller.forceFinished(true)
                emptySpot = null
                val erasing = e.getToolType(0) == MotionEvent.TOOL_TYPE_ERASER
                val button = e.buttonState and PEN_BUTTONS != 0 || SPen.button
                val tool = when {
                    erasing -> InkTool.ERASER
                    button && prefs.button == PenButton.ERASER -> InkTool.ERASER
                    button && prefs.button == PenButton.LASSO -> InkTool.LASSO
                    else -> prefs.tool
                }
                closes = closeCards()
                val pressure = real && e.pressure < 0.98f
                val x = e.x
                val y = e.y
                session = if (button && !erasing && prefs.quickMenu) Held(x, y) { begin(x, y, tool, pressure, pen = true) } else begin(x, y, tool, pressure, pen = true)
                feed(e, 0)
            }
            MotionEvent.ACTION_MOVE -> { if (real) guard.pen(e.eventTime, true); feed(e, 0) }
            MotionEvent.ACTION_UP -> {
                if (real) guard.pen(e.eventTime, false)
                feed(e, 0)
                end()
            }
            // The system took the pen away; what is written stays.
            MotionEvent.ACTION_CANCEL -> { if (real) guard.pen(e.eventTime, false); end() }
        }
    }

    /** The pen is here: whatever the hand started is over, and what it moved goes back. */
    private fun stopTouches(now: Long) {
        when (touch) {
            Touch.TOOL -> { session?.abort(); session = null }
            Touch.PAN, Touch.PINCH -> {
                scroller.forceFinished(true)
                if (now - downTime < 1500 || (hypot(tx - startTx, ty - startTy) < 60 * density && abs(scale / startScale - 1) < 0.1f)) {
                    tx = startTx; ty = startTy; scale = startScale
                    settle()
                }
            }
            else -> Unit
        }
        if (touch != Touch.NONE) touch = Touch.IGNORED
        dragging = false
    }

    /** A dot or line the hand left just before the pen came down goes away again. */
    private fun forgetPalmLine(now: Long) {
        val line = fingerLine ?: return
        fingerLine = null
        if (now - fingerLineTime > 700) return
        if (pages.any { doc.items(it.id)?.lastOrNull() === line }) doc.forgetLast()
    }

    private fun onFingers(e: MotionEvent, action: Int) {
        val now = e.eventTime
        when (action) {
            MotionEvent.ACTION_DOWN -> {
                finger = e.getPointerId(0)
                second = -1
                downTime = now
                downX = e.x; downY = e.y; lastX = e.x; lastY = e.y
                startTx = tx; startTy = ty; startScale = scale
                dragging = false
                val flying = !scroller.isFinished
                scroller.forceFinished(true)
                if (!readOnly && guard.blocks(now)) { touch = Touch.IGNORED; return }
                emptySpot = null
                if (guard.large(e, 0)) { touch = Touch.IGNORED; finger = -1; return }
                touch = Touch.PAN
                velocity?.recycle()
                velocity = VelocityTracker.obtain().apply { addMovement(e) }
                // Text is put down with a tap, so a moving finger can scroll.
                val tools = !readOnly && !flying && (prefs.drawsWithFinger && prefs.tool != InkTool.TEXT || onSelection(e.x, e.y))
                if (tools && addArea()?.contains(e.x, e.y) != true) draw(e, 0)
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                val i = e.actionIndex
                when (touch) {
                    Touch.IGNORED -> {
                        // The palm was first; now the finger or a simple pen it belongs to comes down.
                        if (finger == -1 && !readOnly && prefs.drawsWithFinger && !guard.blocks(now) && !guard.large(e, i)) {
                            finger = e.getPointerId(i)
                            draw(e, i)
                        }
                    }
                    Touch.TOOL -> {
                        // Two fingers put down together zoom. One that comes later is the hand.
                        val early = now - downTime < 220 || (now - downTime < 450 && session?.small() == true)
                        if (early && !guard.large(e, i)) { session?.abort(); session = null; startPinch(e, i) }
                    }
                    Touch.PAN -> if (!guard.large(e, i)) startPinch(e, i)
                    else -> Unit
                }
            }
            MotionEvent.ACTION_MOVE -> when (touch) {
                Touch.TOOL -> {
                    val i = e.findPointerIndex(finger)
                    // The hand came down edge first and now lies flat: it was no finger tip.
                    if (i >= 0 && guard.large(e, i) && (now - downTime < 400 || session?.small() == true)) {
                        session?.abort()
                        session = null
                        touch = Touch.IGNORED
                        finger = -1
                    } else if (i >= 0) feed(e, i)
                }
                Touch.PAN -> pan(e)
                Touch.PINCH -> pinch(e)
                else -> Unit
            }
            MotionEvent.ACTION_POINTER_UP -> {
                val id = e.getPointerId(e.actionIndex)
                if (touch == Touch.TOOL && id == finger) {
                    if (cancelled(e)) { session?.abort(); session = null } else { feed(e, e.actionIndex); end(byFinger = true, now = now) }
                    touch = Touch.IGNORED
                } else if (touch == Touch.PINCH && (id == finger || id == second)) {
                    // The other finger goes on moving the page.
                    finger = if (id == finger) second else finger
                    second = -1
                    val i = e.findPointerIndex(finger)
                    if (i >= 0) { lastX = e.getX(i); lastY = e.getY(i) }
                    touch = Touch.PAN
                    dragging = true
                    velocity?.clear()
                    // The page likes its full width.
                    if (scale != fit && abs(scale / fit - 1) < 0.05f) zoom(fit / scale, lastX, lastY)
                    settle()
                }
            }
            MotionEvent.ACTION_UP -> {
                when (touch) {
                    Touch.TOOL -> { feed(e, 0); if (cancelled(e)) { session?.abort(); session = null } else end(byFinger = true, now = now) }
                    Touch.PAN -> if (dragging) fling(e) else if (now - downTime < 400) tap(e.x, e.y, now)
                    else -> Unit
                }
                touch = Touch.NONE
            }
            MotionEvent.ACTION_CANCEL -> {
                if (touch == Touch.TOOL) { session?.abort(); session = null }
                touch = Touch.NONE
                settle()
            }
        }
    }

    /** A finger starts to draw. */
    private fun draw(e: MotionEvent, i: Int) {
        session = begin(e.getX(i), e.getY(i), prefs.tool, pressure = false, pen = false) ?: return
        closes = closeCards()
        touch = Touch.TOOL
        feed(e, i)
    }

    private fun cancelled(e: MotionEvent) = Build.VERSION.SDK_INT >= 33 && e.flags and MotionEvent.FLAG_CANCELED != 0

    private fun pan(e: MotionEvent) {
        val i = e.findPointerIndex(finger)
        if (i < 0) return
        velocity?.addMovement(e)
        val x = e.getX(i)
        val y = e.getY(i)
        if (!dragging) {
            if (hypot(x - downX, y - downY) < slop) return
            dragging = true
            closeCards()
            lastX = x; lastY = y
        }
        tx += x - lastX
        ty += y - lastY
        lastX = x
        lastY = y
        settle()
    }

    private fun fling(e: MotionEvent) {
        val v = velocity ?: return
        v.addMovement(e)
        v.computeCurrentVelocity(1000, ViewConfiguration.get(context).scaledMaximumFlingVelocity.toFloat())
        val vx = v.xVelocity
        val vy = v.yVelocity
        if (hypot(vx, vy) < ViewConfiguration.get(context).scaledMinimumFlingVelocity * 3) { settle(); return }
        val w = contentWidth * scale
        val h = contentHeight * scale + bottomSpace
        val side = if (w > width + 1) 40 * density else 0f
        val x0 = if (w <= width + 1) tx else width - w - side
        val x1 = if (w <= width + 1) tx else side
        scroller.fling(tx.toInt(), ty.toInt(), vx.toInt(), vy.toInt(), x0.toInt(), x1.toInt(), min(0f, height - h).toInt(), 0)
        postInvalidateOnAnimation()
    }

    override fun computeScroll() {
        if (scroller.computeScrollOffset()) {
            tx = scroller.currX.toFloat()
            ty = scroller.currY.toFloat()
            settle()
            postInvalidateOnAnimation()
        }
    }

    private fun startPinch(e: MotionEvent, i: Int) {
        second = e.getPointerId(i)
        val a = e.findPointerIndex(finger)
        if (a < 0) { touch = Touch.IGNORED; return }
        touch = Touch.PINCH
        closeCards()
        span = hypot(e.getX(a) - e.getX(i), e.getY(a) - e.getY(i))
        spanStart = span
        dragging = false
        lastX = (e.getX(a) + e.getX(i)) / 2
        lastY = (e.getY(a) + e.getY(i)) / 2
    }

    private fun pinch(e: MotionEvent) {
        val a = e.findPointerIndex(finger)
        val b = e.findPointerIndex(second)
        if (a < 0 || b < 0) return
        val x = (e.getX(a) + e.getX(b)) / 2
        val y = (e.getY(a) + e.getY(b)) / 2
        val d = hypot(e.getX(a) - e.getX(b), e.getY(a) - e.getY(b))
        // Two fingers that only move the page do not change its size.
        if (!dragging && abs(d - spanStart) > 14 * density) { dragging = true; span = d }
        tx += x - lastX
        ty += y - lastY
        if (dragging && span > 1 && d > 1) { zoom(d / span, x, y); span = d }
        lastX = x
        lastY = y
        settle()
    }

    private fun zoom(by: Float, x: Float, y: Float) {
        val to = (scale * by).coerceIn(minScale, maxScale).let { if (abs(it / fit - 1) < 1e-4f) fit else it }
        val k = to / scale
        tx = x - (x - tx) * k
        ty = y - (y - ty) * k
        scale = to
    }

    private var lastTap = 0L

    /** A short touch of a finger that does not write. */
    private fun tap(x: Float, y: Float, now: Long) {
        if (closeCards()) return
        if (addArea()?.contains(x, y) == true) { onAddPage?.invoke(); return }
        if (now - lastTap < 320 && abs(scale / fit - 1) > 0.02f) { zoomToFit(); lastTap = 0; return }
        lastTap = now
        // With a pen for writing, a finger can still open text and pick what the selection tool shows.
        if (readOnly) return
        val i = pageAt(x, y) ?: return
        val px = (x - pageX(i)) / scale
        val py = (y - pageY(i)) / scale
        if (prefs.tool == InkTool.TEXT) onText(pages[i].id, textAt(i, px, py), px, py)
        else if (prefs.tool == InkTool.LASSO) pick(i, px, py)
    }

    private fun pageAt(x: Float, y: Float): Int? = pages.indices.firstOrNull { i ->
        x >= pageX(i) - 1 && x <= pageX(i) + pages[i].width * scale + 1 && y >= pageY(i) - 1 && y <= pageY(i) + pages[i].height * scale + 1
    }

    private fun textAt(i: Int, x: Float, y: Float): TextItem? =
        doc.items(pages[i].id)?.lastOrNull { it is TextItem && it.hit(x, y, 6 * density / scale) } as TextItem?

    private fun pick(i: Int, x: Float, y: Float) {
        val items = doc.items(pages[i].id) ?: return
        val at = InkEdit.at(items, x, y, 10 * density / scale)
        if (at >= 0) editor.select(pages[i].id, listOf(items[at]))
        else { editor.clearSelection(); emptySpot = InkSpot(pages[i].id, x, y) }
    }

    // Sessions

    private fun feed(e: MotionEvent, i: Int) {
        // A finger's touch still flattens when it lifts; the pen's last point is where it was anyway.
        for (h in 0 until e.historySize) {
            session?.move(e.getHistoricalX(i, h), e.getHistoricalY(i, h), e.getHistoricalPressure(i, h), e.getHistoricalAxisValue(MotionEvent.AXIS_TILT, i, h), e.getHistoricalEventTime(h))
        }
        session?.move(e.getX(i), e.getY(i), e.getPressure(i), e.getAxisValue(MotionEvent.AXIS_TILT, i), e.eventTime)
        session?.moved()
        invalidate()
    }

    private fun end(byFinger: Boolean = false, now: Long = 0) {
        removeCallbacks(hold)
        val s = session ?: return
        session = null
        val line = if (closes && s.small()) { s.abort(); null } else s.finish()
        fingerLine = line.takeIf { byFinger }
        fingerLineTime = now
        invalidate()
    }

    private fun begin(x: Float, y: Float, tool: InkTool, pressure: Boolean, pen: Boolean): Session? {
        if (pen && addArea()?.contains(x, y) == true) return Press { onAddPage?.invoke() }
        handleAt(x, y)?.let { return Transform(it, x, y) }
        val i = pageAt(x, y) ?: return if (pen) Pan(x, y) else null
        if (tool != InkTool.LASSO) editor.clearSelection()
        val id = pages[i].id
        if (doc.isUnreadable(id)) return Pan(x, y)
        if (doc.items(id) == null) return Early(id) { begin(x, y, tool, pressure, pen) }
        return when (tool) {
            InkTool.PEN -> Writing(i, prefs.style, pressure)
            InkTool.HIGHLIGHTER -> Writing(i, prefs.marker, false, line = prefs.straightHighlighter)
            InkTool.SHAPE -> if (prefs.shape == ShapeChoice.AUTO) Writing(i, prefs.shapeStyle, pressure, shape = true) else ShapeDrag(i, prefs.shape)
            InkTool.ERASER -> Erasing(i)
            InkTool.LASSO -> Lasso(i)
            InkTool.TEXT -> Press { val px = (x - pageX(i)) / scale; val py = (y - pageY(i)) / scale; onText(pages[i].id, textAt(i, px, py), px, py) }
            InkTool.LASER -> Laser()
        }
    }

    private abstract inner class Session {
        /** The pen is at ([x], [y]) in the view. */
        abstract fun move(x: Float, y: Float, force: Float, tilt: Float, time: Long)
        /** All points of one event are in. */
        open fun moved() = Unit
        open fun draw(canvas: Canvas) = Unit
        fun drawSafely(canvas: Canvas) { canvas.save(); draw(canvas); canvas.restore() }
        /** It shows ink, not only a frame or a ring. */
        open val inks: Boolean get() = false
        /** The pen lifted. Returns the line it drew, if it did. */
        open fun finish(): InkItem? = null
        open fun abort() = Unit
        /** Hardly anything happened yet. */
        open fun small(): Boolean = false
        open fun held() = Unit
    }

    /** A button on the page: counts when the pen lifts where it came down. */
    private inner class Press(val action: () -> Unit) : Session() {
        private var x0 = Float.NaN
        private var y0 = 0f
        private var far = false
        override fun move(x: Float, y: Float, force: Float, tilt: Float, time: Long) {
            if (x0.isNaN()) { x0 = x; y0 = y }
            if (hypot(x - x0, y - y0) > 2 * slop) far = true
        }
        override fun small() = !far
        override fun finish(): InkItem? { if (!far) action(); return null }
    }

    /** The pen touches the page with its button held: a tap opens the menu, a pen that moves does what the button stands for. */
    private inner class Held(val x0: Float, val y0: Float, val begin: () -> Session?) : Session() {
        private var force0 = Float.NaN
        private var tilt0 = 0f
        private var time0 = 0L
        override fun move(x: Float, y: Float, force: Float, tilt: Float, time: Long) {
            if (force0.isNaN()) { force0 = force; tilt0 = tilt; time0 = time }
            if (hypot(x - x0, y - y0) < slop / 2) return
            session = begin()
            session?.move(x0, y0, force0, tilt0, time0)
            session?.move(x, y, force, tilt, time)
        }
        override fun small() = true
        override fun finish(): InkItem? { openQuick(x0, y0); return null }
    }

    /** The page is still being read from its file. What the pen does until it is there is not lost: it is done then. */
    private inner class Early(val page: String, val begin: () -> Session?) : Session() {
        private val moves = ArrayList<(Session) -> Unit>()
        private var x0 = Float.NaN
        private var y0 = 0f
        private var far = 0f
        override fun move(x: Float, y: Float, force: Float, tilt: Float, time: Long) {
            if (x0.isNaN()) { x0 = x; y0 = y }
            far = max(far, hypot(x - x0, y - y0))
            moves += { it.move(x, y, force, tilt, time) }
            if (doc.items(page) != null) session = start()
        }
        private fun start(): Session? = begin()?.also { s -> moves.forEach { it(s) } }
        override fun small() = far < slop
        override fun finish(): InkItem? { early += this; return null }
        fun catchUp() {
            if (doc.isUnreadable(page)) return
            val s = start() ?: return
            removeCallbacks(hold)
            s.moved()
            s.finish()
        }
    }

    /** What the pen has already done on pages that are not there yet. */
    private val early = ArrayList<Early>()

    /** The pen moves the page. */
    private inner class Pan(private var x0: Float, private var y0: Float) : Session() {
        override fun move(x: Float, y: Float, force: Float, tilt: Float, time: Long) { tx += x - x0; ty += y - y0; x0 = x; y0 = y }
        override fun moved() = settle()
    }

    private val hold = Runnable { session?.held(); invalidate() }

    /** Writing with a pen or the highlighter. */
    private inner class Writing(val i: Int, chosen: PenStyle, pressure: Boolean, val shape: Boolean = false, val line: Boolean = false) : Session() {
        override val inks get() = true
        private val page = pages[i]
        private val style = if (chosen.pen == Pen.HIGHLIGHTER) chosen else chosen.copy(color = page.visible(chosen.color))
        private val dpPerPt = scale / density
        private val b = StrokeBuilder(style.pen, style.width, dpPerPt, prefs.smoothing, pressure)
        private val tail = Floats(60)
        private var x = 0f
        private var y = 0f
        private var x0 = Float.NaN
        private var y0 = 0f
        private var time = 0L

        // Where the pen has been resting since.
        private var restX = Float.NaN
        private var restY = 0f

        private var found: FoundShape? = null
        private var foundX = 0f
        private var foundY = 0f

        // Finished parts of a long line, so that only its end is worked out anew for every frame.
        private val done = ArrayList<Stroke>()
        private var doneCount = 0

        override fun move(x: Float, y: Float, force: Float, tilt: Float, time: Long) {
            this.x = ((x - pageX(i)) / scale).coerceIn(-4f, page.width + 4f)
            this.y = ((y - pageY(i)) / scale).coerceIn(-4f, page.height + 4f)
            this.time = time
            if (x0.isNaN()) { x0 = this.x; y0 = this.y }
            if (found == null) b.add(this.x, this.y, force, tilt, time)
            if (restX.isNaN() || hypot(x - restX, y - restY) > 3.5f * density) {
                restX = x
                restY = y
                removeCallbacks(hold)
                if (found == null && !line && (prefs.holdForShape || shape)) postDelayed(hold, HOLD_MS)
            }
        }

        override fun held() {
            if (found != null) return
            val f = ShapeFinder.find(b.track(), dpPerPt) ?: return
            found = f
            foundX = x
            foundY = y
            performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        }

        private fun current(): FoundShape? = when {
            line -> FoundShape.line(x0, y0, x, y)
            else -> found?.follow(foundX, foundY, x, y)
        }

        override fun small() = b.length < 10f

        override fun draw(canvas: Canvas) = onPage(canvas, i, clip = true) {
            val s = current()
            if (s != null) {
                painter.stroke(canvas, s.stroke(style.pen, style.color, evenWidth(style), style.dash), scale, page.dark)
                return@onPage
            }
            if (b.count == 0) return@onPage
            val joins = style.pen != Pen.HIGHLIGHTER && style.dash == Dash.SOLID
            if (joins && b.count - doneCount > 220) {
                val end = b.count - 30
                done += Stroke(style.pen, style.color, style.width, b.points.copyOfRange(3 * doneCount, 3 * end))
                doneCount = end - 1
            }
            done.forEach { painter.stroke(canvas, it, scale, page.dark) }
            tail.clear()
            b.tail(tail, predicted())
            val from = b.points.copyOfRange(3 * doneCount, 3 * b.count)
            val (points, count) = InkPainter.joined(from, b.count - doneCount, tail)
            painter.live(canvas, points, count, style.pen, style.color, style.dash, scale, page.dark)
        }

        /** Where the pen will be when this frame is on the screen: x, y, force and time per point. */
        private fun predicted(): FloatArray? {
            if (!guard.penDown) return null
            val e = runCatching { predictor?.predict() }.getOrNull() ?: return null
            val out = Floats(12)
            var t = time
            for (h in 0..e.historySize) {
                val at = if (h < e.historySize) e.getHistoricalEventTime(h) else e.eventTime
                // Further ahead it is a guess that has to be taken back.
                if (at <= t || at - time > 18) continue
                val px = if (h < e.historySize) e.getHistoricalX(h) else e.x
                val py = if (h < e.historySize) e.getHistoricalY(h) else e.y
                val f = if (h < e.historySize) e.getHistoricalPressure(h) else e.pressure
                out.add((px - pageX(i)) / scale, (py - pageY(i)) / scale)
                out.add(f, (at - t).toFloat())
                t = at
            }
            e.recycle()
            return if (out.size == 0) null else out.toArray()
        }

        override fun finish(): InkItem? {
            val clean = current() ?: if (shape) ShapeFinder.find(b.track(), dpPerPt) else null
            val fill = if (shape && prefs.shapeFill) page.inside(style.color) else null
            val s = if (clean != null && !(line && hypot(x - x0, y - y0) < 1f)) clean.stroke(style.pen, style.color, evenWidth(style), style.dash, fill)
            else b.finish(style.color, style.dash) ?: return null
            editor.add(page.id, s)
            return s
        }
    }

    /** The thickness of a clean shape: that of the middle of a line drawn with this pen. */
    private fun evenWidth(s: PenStyle) = s.width * when (s.pen) { Pen.BRUSH -> 0.7f; Pen.CALLIGRAPHY -> 0.8f; else -> 1f }

    /** Drawing a chosen shape from corner to corner. */
    private inner class ShapeDrag(val i: Int, val kind: ShapeChoice) : Session() {
        private var x0 = Float.NaN
        private var y0 = 0f
        private var x = 0f
        private var y = 0f

        override fun move(x: Float, y: Float, force: Float, tilt: Float, time: Long) {
            this.x = ((x - pageX(i)) / scale).coerceIn(0f, pages[i].width)
            this.y = ((y - pageY(i)) / scale).coerceIn(0f, pages[i].height)
            if (x0.isNaN()) { x0 = this.x; y0 = this.y }
        }

        private fun stroke(): Stroke? {
            if (hypot(x - x0, y - y0) * scale < 8 * density) return null
            val l = min(x, x0); val r = max(x, x0); val t = min(y, y0); var b = max(y, y0)
            var right = r
            // Nearly as high as wide is meant to be a square or a circle.
            if (abs((r - l) - (b - t)) < 0.06f * max(r - l, b - t)) { b = t + (r - l); right = r }
            val s = when (kind) {
                ShapeChoice.LINE -> FoundShape.line(x0, y0, x, y)
                ShapeChoice.ARROW -> FoundShape.line(x0, y0, x, y).xy.let { FoundShape.arrow(it[0], it[1], it[2], it[3]) }
                ShapeChoice.ELLIPSE -> FoundShape.ellipse((l + right) / 2, (t + b) / 2, (right - l) / 2, (b - t) / 2)
                ShapeChoice.TRIANGLE -> FoundShape(FoundShape.Kind.TRIANGLE, floatArrayOf((l + right) / 2, t, right, b, l, b))
                else -> FoundShape.rectangle(l, t, right, b)
            }
            val style = prefs.shapeStyle.let { it.copy(color = pages[i].visible(it.color)) }
            return s.stroke(style.pen, style.color, evenWidth(style), style.dash, if (prefs.shapeFill) pages[i].inside(style.color) else null)
        }

        override fun small() = hypot(x - x0, y - y0) * scale < 10 * density
        override val inks get() = true
        override fun draw(canvas: Canvas) { stroke()?.let { s -> onPage(canvas, i, clip = true) { painter.stroke(canvas, s, scale, pages[i].dark) } } }
        override fun finish(): InkItem? = stroke()?.also { editor.add(pages[i].id, it) }
    }

    private inner class Erasing(val i: Int) : Session() {
        private val page = pages[i]
        private val before = doc.items(page.id).orEmpty()
        private var now = before
        private val radius = prefs.eraserSize / 2 * density / scale
        private var x = Float.NaN
        private var y = 0f
        private var sx = 0f
        private var sy = 0f
        private var x0 = Float.NaN
        private var y0 = 0f
        private var far = 0f

        override fun small() = far < 10 * density

        override fun move(x: Float, y: Float, force: Float, tilt: Float, time: Long) {
            sx = x; sy = y
            if (x0.isNaN()) { x0 = x; y0 = y }
            far = max(far, hypot(x - x0, y - y0))
            val nx = (x - pageX(i)) / scale
            val ny = (y - pageY(i)) / scale
            val ox = if (this.x.isNaN()) nx else this.x
            val oy = if (this.x.isNaN()) ny else this.y
            this.x = nx
            this.y = ny
            val markerOnly = prefs.eraseHighlighterOnly
            var out: ArrayList<InkItem>? = null
            for ((k, item) in now.withIndex()) {
                val left: List<InkItem>? = when {
                    item !is Stroke || (markerOnly && item.pen != Pen.HIGHLIGHTER) -> null
                    prefs.eraser == EraserKind.PRECISE && item.fill == null -> InkEdit.cut(item, ox, oy, nx, ny, radius)
                    InkEdit.touches(item, ox, oy, nx, ny, radius) -> emptyList()
                    else -> null
                }
                if (left != null && out == null) out = ArrayList<InkItem>(now.size + 4).apply { addAll(now.subList(0, k)) }
                if (left != null) out!!.addAll(left) else out?.add(item)
            }
            out?.let { now = it }
        }

        override fun moved() { if (doc.items(page.id) !== now) doc.show(page.id, now) }
        override fun finish(): InkItem? { doc.commit(mapOf(page.id to before)); return null }
        override fun abort() { if (now !== before) doc.show(page.id, before) }

        override fun draw(canvas: Canvas) {
            fill.color = 0x30808A98
            canvas.drawCircle(sx, sy, prefs.eraserSize / 2 * density, fill)
            edge.pathEffect = null
            edge.color = 0xC0808A98.toInt()
            edge.strokeWidth = 1.2f * density
            canvas.drawCircle(sx, sy, prefs.eraserSize / 2 * density, edge)
        }
    }

    private inner class Lasso(val i: Int) : Session() {
        private val xy = Floats(200)
        private val path = Path()
        private var far = 0f

        override fun move(x: Float, y: Float, force: Float, tilt: Float, time: Long) {
            val px = (x - pageX(i)) / scale
            val py = (y - pageY(i)) / scale
            if (xy.size == 0) path.moveTo(px, py) else path.lineTo(px, py)
            xy.add(px, py)
            far = max(far, hypot(px - xy.data[0], py - xy.data[1]) * scale)
            if (far > slop) editor.clearSelection()
        }

        override fun small() = far < 10 * density

        override fun draw(canvas: Canvas) = onPage(canvas, i, clip = false) {
            fill.color = (accentColor and 0xFFFFFF) or (0x18 shl 24)
            canvas.drawPath(path, fill)
            edge.color = accentColor
            edge.strokeWidth = 1.6f * density / scale
            edge.pathEffect = DashPathEffect(floatArrayOf(6 * density / scale, 5 * density / scale), 0f)
            canvas.drawPath(path, edge)
            edge.pathEffect = null
        }

        override fun finish(): InkItem? {
            val items = doc.items(pages[i].id) ?: return null
            if (far < 1.5f * slop) pick(i, xy.data[0], xy.data[1])
            else editor.select(pages[i].id, InkEdit.caught(items, xy.toArray()).map { items[it] })
            return null
        }
    }

    // The selection and its handles

    private enum class Handle { MOVE, TOP_LEFT, TOP_RIGHT, BOTTOM_RIGHT, BOTTOM_LEFT, TURN, WIDTH }

    /** The frame around the selection on its page, in points: the corners of a turned picture, or a box with some room. */
    private fun frame(s: InkSelection): FloatArray {
        val one = s.items.singleOrNull()
        if (one is PlacedItem) return one.corners()
        // A dot or a level line still gets a frame that can be held.
        val room = 5 * density / scale
        val least = 26 * density / scale
        val mx = max(room, (least - s.bounds.width) / 2)
        val my = max(room, (least - s.bounds.height) / 2)
        val b = InkBox(s.bounds.left - mx, s.bounds.top - my, s.bounds.right + mx, s.bounds.bottom + my)
        return floatArrayOf(b.left, b.top, b.right, b.top, b.right, b.bottom, b.left, b.bottom)
    }

    /** The frame in the view: four corners, the handle for turning, and the one for the width of a text. */
    private fun handles(s: InkSelection): FloatArray? {
        val i = pages.indexOfFirst { it.id == s.page }
        if (i < 0) return null
        val f = frame(s)
        val out = FloatArray(12)
        for (k in 0..3) { out[2 * k] = pageX(i) + f[2 * k] * scale; out[2 * k + 1] = pageY(i) + f[2 * k + 1] * scale }
        val mx = (out[0] + out[2]) / 2
        val my = (out[1] + out[3]) / 2
        val bx = (out[4] + out[6]) / 2
        val by = (out[5] + out[7]) / 2
        val d = hypot(mx - bx, my - by).coerceAtLeast(1f)
        val ux = (mx - bx) / d * 30 * density
        val uy = (my - by) / d * 30 * density
        // Above the frame, or below it when there is no room above.
        if (my + uy > 14 * density) { out[8] = mx + ux; out[9] = my + uy } else { out[8] = bx - ux; out[9] = by - uy }
        out[10] = (out[2] + out[4]) / 2
        out[11] = (out[3] + out[5]) / 2
        return out
    }

    private fun handleAt(x: Float, y: Float): Handle? {
        val s = editor.selection ?: return null
        if (readOnly) return null
        val h = handles(s) ?: return null
        val reach = 20 * density
        fun near(k: Int) = hypot(x - h[2 * k], y - h[2 * k + 1]) < reach
        val inside = InkEdit.inside(x, y, h, 4, 2)
        // A small selection is all corners; inside it, moving is what is meant.
        val small = min(hypot(h[2] - h[0], h[3] - h[1]), hypot(h[4] - h[2], h[5] - h[3])) < 60 * density
        if (inside && small) return Handle.MOVE
        if (near(4)) return Handle.TURN
        if (s.text != null && near(5)) return Handle.WIDTH
        for (k in 0..3) if (near(k)) return Handle.entries[1 + k]
        return if (inside) Handle.MOVE else null
    }

    private fun onSelection(x: Float, y: Float) = handleAt(x, y) != null

    private inner class Transform(val handle: Handle, val x0: Float, val y0: Float) : Session() {
        override val inks get() = true
        private val s = editor.selection!!
        private val i = pages.indexOfFirst { it.id == s.page }
        private val before = doc.items(s.page).orEmpty()
        private val f = frame(s)
        private var t = Similarity.NONE
        private var text: TextItem? = null
        private var started = false

        override fun move(x: Float, y: Float, force: Float, tilt: Float, time: Long) {
            if (!started) {
                if (hypot(x - x0, y - y0) < slop / 2) return
                started = true
                val gone = InkEditor.identitySet(s.items)
                doc.show(s.page, before.filter { it !in gone })
            }
            val ax = (x0 - pageX(i)) / scale
            val ay = (y0 - pageY(i)) / scale
            val bx = (x - pageX(i)) / scale
            val by = (y - pageY(i)) / scale
            val cx = (f[0] + f[4]) / 2
            val cy = (f[1] + f[5]) / 2
            t = when (handle) {
                Handle.MOVE -> Similarity.move(bx - ax, by - ay)
                Handle.TURN -> {
                    var a = atan2(by - cy, bx - cx) - atan2(ay - cy, ax - cx)
                    // Upright and level are easy to hit again, counted from how the item stands now.
                    val own = (s.items.singleOrNull() as? PlacedItem)?.angle ?: 0f
                    val quarter = (PI / 2).toFloat()
                    val near = ((own + a) / quarter).roundToInt() * quarter - own
                    if (abs(a - near) < 0.06f) a = near
                    Similarity.about(cx, cy, 1f, a)
                }
                Handle.WIDTH -> {
                    val item = s.text!!
                    // Along the text's own direction.
                    val ux = kotlin.math.cos(item.angle)
                    val uy = kotlin.math.sin(item.angle)
                    val w = (item.width + (bx - ax) * ux + (by - ay) * uy).coerceIn(item.size * 1.5f, pages[i].width)
                    val h = InkPainter.textHeight(item.text, w, item.size, item.bold)
                    // The left edge stays where it is.
                    val c = Similarity.about(0f, 0f, 1f, item.angle)
                    val px = f[0] + c.x(w / 2, h / 2)
                    val py = f[1] + c.y(w / 2, h / 2)
                    text = item.copy(left = px - w / 2, top = py - h / 2, width = w, height = h)
                    Similarity.NONE
                }
                else -> {
                    // The corner across stays where it is.
                    val k = handle.ordinal - 1
                    val o = (k + 2) % 4
                    val dx = f[2 * k] - f[2 * o]
                    val dy = f[2 * k + 1] - f[2 * o + 1]
                    val l2 = (dx * dx + dy * dy).coerceAtLeast(1e-3f)
                    val along = ((f[2 * k] + bx - ax - f[2 * o]) * dx + (f[2 * k + 1] + by - ay - f[2 * o + 1]) * dy) / l2
                    Similarity.about(f[2 * o], f[2 * o + 1], along.coerceIn(0.08f, 12f), 0f)
                }
            }
        }

        override fun small() = !started

        override fun draw(canvas: Canvas) {
            if (!started) return
            val show = text?.let { listOf(it) } ?: s.items
            onPage(canvas, i, clip = false) {
                canvas.translate(t.tx, t.ty)
                canvas.rotate(Math.toDegrees(t.angle.toDouble()).toFloat())
                canvas.scale(t.scale, t.scale)
                painter.items(canvas, show, scale, pages[i].dark)
                val c = text?.corners() ?: f
                val p = Path().apply { moveTo(c[0], c[1]); lineTo(c[2], c[3]); lineTo(c[4], c[5]); lineTo(c[6], c[7]); close() }
                edge.color = accentColor
                edge.pathEffect = null
                edge.strokeWidth = 1.5f * density / scale / t.scale
                canvas.drawPath(p, edge)
            }
        }

        override fun finish(): InkItem? {
            if (!started) {
                // A tap inside the frame: open the text, or pick another item.
                val px = (x0 - pageX(i)) / scale
                val py = (y0 - pageY(i)) / scale
                val written = s.text
                if (handle == Handle.MOVE) { if (written != null) onText(s.page, written, px, py) else pick(i, px, py) }
                return null
            }
            doc.show(s.page, before, quiet = true)
            val item = text
            if (item != null) { editor.replace(s.page, s.items[0], item); editor.select(s.page, listOf(item)); return null }
            // Where its middle is now decides on which page it lands.
            val bx = t.x(s.bounds.centerX, s.bounds.centerY)
            val by = t.y(s.bounds.centerX, s.bounds.centerY)
            val on = pageAt(pageX(i) + bx * scale, pageY(i) + by * scale) ?: i
            if (on == i || doc.editable(pages[on].id) == null) editor.transformSelection(t)
            else editor.transformSelection(t.then(Similarity.move(leftOf(i) - leftOf(on), tops[i] - tops[on])), pages[on].id)
            return null
        }

        override fun abort() { if (started) doc.show(s.page, before) }
    }

    private fun drawSelection(canvas: Canvas) {
        val s = editor.selection ?: return
        if ((session as? Transform)?.small() == false) return
        val h = handles(s) ?: return
        val p = Path().apply { moveTo(h[0], h[1]); lineTo(h[2], h[3]); lineTo(h[4], h[5]); lineTo(h[6], h[7]); close() }
        fill.color = (accentColor and 0xFFFFFF) or (0x14 shl 24)
        canvas.drawPath(p, fill)
        edge.color = accentColor
        edge.strokeWidth = 1.5f * density
        edge.pathEffect = DashPathEffect(floatArrayOf(7 * density, 4 * density), 0f)
        canvas.drawPath(p, edge)
        edge.pathEffect = null
        val above = hypot((h[0] + h[2]) / 2 - h[8], (h[1] + h[3]) / 2 - h[9]) < hypot((h[4] + h[6]) / 2 - h[8], (h[5] + h[7]) / 2 - h[9])
        val k0 = if (above) 0 else 4
        canvas.drawLine((h[k0] + h[k0 + 2]) / 2, (h[k0 + 1] + h[k0 + 3]) / 2, h[8], h[9], edge)
        fun knob(x: Float, y: Float) {
            fill.color = 0xFFFFFFFF.toInt()
            canvas.drawCircle(x, y, 6.5f * density, fill)
            edge.strokeWidth = 2f * density
            canvas.drawCircle(x, y, 6.5f * density, edge)
        }
        for (k in 0..4) knob(h[2 * k], h[2 * k + 1])
        if (s.text != null) {
            box.set(h[10] - 4 * density, h[11] - 9 * density, h[10] + 4 * density, h[11] + 9 * density)
            fill.color = 0xFFFFFFFF.toInt()
            canvas.drawRoundRect(box, 4 * density, 4 * density, fill)
            canvas.drawRoundRect(box, 4 * density, 4 * density, edge)
        }
    }

    /** The selection's frame in the view: left, top, right, bottom. Reads [viewport], so controls follow. */
    fun selectionBounds(v: InkViewport = viewport): RectF? {
        if (v.scale == 0f) return null
        val h = editor.selection?.let(::handles) ?: return null
        val r = RectF(h[0], h[1], h[0], h[1])
        for (k in 1..4) r.union(h[2 * k], h[2 * k + 1])
        return r
    }

    // The laser pointer: a line that fades and leaves nothing behind.

    private class Spark(val x: Float, val y: Float, val time: Long, val start: Boolean)

    private val sparks = ArrayDeque<Spark>()

    private inner class Laser : Session() {
        private var first = true
        override fun move(x: Float, y: Float, force: Float, tilt: Float, time: Long) {
            sparks.addLast(Spark((x - tx) / scale, (y - ty) / scale, SystemClock.uptimeMillis(), first))
            first = false
        }
        override fun small() = sparks.size < 4
    }

    private fun drawLaser(canvas: Canvas) {
        if (sparks.isEmpty()) return
        val now = SystemClock.uptimeMillis()
        while (sparks.isNotEmpty() && now - sparks.first().time > LASER_MS) sparks.removeFirst()
        for (glow in listOf(true, false)) {
            for (k in sparks.indices) {
                val a = sparks[k]
                val b = sparks.getOrNull(k - 1)?.takeIf { !a.start } ?: a
                val left = 1f - (now - a.time) / LASER_MS.toFloat()
                edge.pathEffect = null
                edge.strokeCap = Paint.Cap.ROUND
                edge.strokeWidth = (if (glow) 11f else 4f) * density * (0.3f + 0.7f * left)
                val alpha = ((if (glow) 70 else 255) * left).toInt().coerceIn(0, 255)
                edge.color = (alpha shl 24) or (if (glow) 0xFF2A2A else 0xFF5A4A)
                canvas.drawLine(b.x * scale + tx, b.y * scale + ty, a.x * scale + tx + 0.01f, a.y * scale + ty, edge)
            }
        }
        edge.strokeCap = Paint.Cap.BUTT
        if (sparks.isNotEmpty()) postInvalidateOnAnimation()
    }

    companion object {
        /** Between two pages, in points. */
        private const val GAP = 10f
        private const val ADD_HEIGHT = 48f

        /** Pens call their button one or the other, or both at once. */
        private const val PEN_BUTTONS = MotionEvent.BUTTON_STYLUS_PRIMARY or MotionEvent.BUTTON_SECONDARY

        /** Longer than a pause in writing, shorter than waiting. */
        private const val HOLD_MS = 480L
        private const val LASER_MS = 1100L

        /** The largest picture kept of a whole page. Zoomed in, a sharp one of the visible part lies over it. */
        private const val MAX_PIXELS = 4_200_000f

        private val WORKER: Executor = Executors.newSingleThreadExecutor { r -> Thread(r, "ink-paint").apply { priority = Thread.NORM_PRIORITY - 1 } }
    }
}
