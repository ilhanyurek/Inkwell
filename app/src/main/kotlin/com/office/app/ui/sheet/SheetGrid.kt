package com.office.app.ui.sheet

import android.graphics.Paint
import android.graphics.Typeface
import android.view.accessibility.AccessibilityManager
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.gestures.scrollable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.office.app.export.SheetColors
import com.office.app.export.SheetPainter
import com.office.app.export.SheetScale
import com.office.core.formula.MAX_COLS
import com.office.core.formula.MAX_ROWS
import com.office.core.sheet.CellRef
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Where a sheet is scrolled to, and what was selected when it was left. */
@Stable
class GridPosition {
    val rows = LazyListState()
    val side = SideScroll()
    internal var selection: Selection? = null
}

/** How far the columns are scrolled, in pixels. */
@Stable
class SideScroll {
    var value by mutableFloatStateOf(0f)
        private set
    var max = 0f

    val state = ScrollableState { delta ->
        val old = value
        moveTo(old - delta)
        old - value
    }

    fun moveTo(v: Float) {
        value = v.coerceIn(0f, max(0f, max))
    }
}

/** The left edges of the columns, counted from the first one. */
private class Columns(painter: SheetPainter, val count: Int) {
    val starts = FloatArray(count + 1)

    init {
        for (c in 0 until count) starts[c + 1] = starts[c] + painter.width(c)
    }

    fun width(col: Int) = starts[col + 1] - starts[col]

    /** The column at [x], or the nearest one. */
    fun at(x: Float): Int {
        var a = 0
        var b = count - 1
        while (a < b) {
            val m = (a + b) / 2
            if (starts[m + 1] <= x) a = m + 1 else b = m
        }
        return a
    }
}

/** The rows below the pinned ones, without the hidden ones. */
private class Rows(val from: Int, private val to: Int, hidden: Set<Int>) {
    private val list = if (hidden.isEmpty()) null else (from until to).filter { it !in hidden }.toIntArray()
    val count get() = list?.size ?: (to - from)
    operator fun get(index: Int) = list?.get(index) ?: (from + index)

    /** Where [row] is in the list, or the row that comes after a hidden one. */
    fun indexOf(row: Int): Int = if (list == null) row - from else list.binarySearch(row).let { if (it < 0) -it - 1 else it }
}

/** What is under a finger: a cell, the head of a row ([col] is -1) or of a column ([row] is -1), or the corner. */
private data class Hit(val row: Int, val col: Int)

private val HEADER = 28.dp

@Composable
internal fun SheetGrid(vm: SheetEditorViewModel, modifier: Modifier = Modifier) {
    @Suppress("UNUSED_VARIABLE") val rev = vm.revision // read to recompose on mutations
    // Columns go from left to right in every language; so does the arithmetic below.
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        BoxWithConstraints(modifier.clipToBounds().testTag("sheet_grid")) {
            key(vm.sheet.id) { Grid(vm, constraints.maxWidth.toFloat(), constraints.maxHeight) }
        }
    }
}

@Composable
private fun Grid(vm: SheetEditorViewModel, viewWidth: Float, viewHeight: Int) {
    val revision = vm.revision
    val structure = vm.structure
    val sheet = vm.sheet
    val position = remember(sheet.id) { vm.position() }
    val density = LocalDensity.current
    val px = density.density * density.fontScale.coerceIn(1f, 1.6f)
    val scheme = MaterialTheme.colorScheme
    val painter = remember(revision, structure, sheet, scheme, px) {
        SheetPainter(
            vm.workbook, sheet, vm.engine, SheetScale.screen(px),
            SheetColors(scheme.surfaceContainerLowest.toArgb(), scheme.onSurface.toArgb(), scheme.outlineVariant.toArgb(), scheme.error.toArgb(), scheme.primary.toArgb()),
            SheetEditorViewModel.DEFAULT_WIDTH,
        )
    }

    // The sheet goes on for as long as somebody scrolls.
    var moreRows by remember { mutableIntStateOf(100) }
    var moreCols by remember { mutableIntStateOf(26) }
    val whole = vm.selection.whole
    val selectedRow = if (whole == null) vm.selection.bottom else vm.selection.focus.row
    val selectedCol = if (whole == null) vm.selection.right else vm.selection.focus.col
    val rowCount = maxOf(painter.lastRow + 40, selectedRow + 20, moreRows).coerceAtMost(MAX_ROWS)
    val colCount = maxOf(painter.lastCol + 6, selectedCol + 4, moreCols).coerceAtMost(MAX_COLS)
    val columns = remember(painter, colCount) { Columns(painter, colCount) }

    val headWidth = max(44f, rowCount.toString().length * 8f + 14f) * px
    val headHeight = with(density) { (HEADER.toPx() * density.fontScale.coerceIn(1f, 1.6f)).roundToInt().toFloat() }
    val hidden = remember(structure, revision, vm.activeFilter) { vm.hiddenByFilter() + sheet.hiddenRows }

    // Pinned rows and columns must leave room for the others.
    val screen = LocalConfiguration.current
    val pinnedRows = remember(painter, hidden, screen) {
        val rows = (0 until min(sheet.frozenRows, 200)).filter { it !in hidden }
        if (sheet.frozenRows <= 200 && rows.sumOf { painter.height(it).toDouble() } < screen.screenHeightDp * density.density * 0.4) rows else emptyList()
    }
    val firstRow = if (pinnedRows.isEmpty() && sheet.frozenRows > 0) 0 else sheet.frozenRows
    val firstCol = remember(columns, screen) { sheet.frozenCols.let { if (it < columns.count && columns.starts[it] < screen.screenWidthDp * density.density * 0.6f) it else 0 } }
    val rows = remember(firstRow, rowCount, hidden) { Rows(firstRow, max(rowCount, firstRow + 1), hidden) }

    val pinnedWidth = columns.starts[firstCol]
    val divider = 2 * density.density
    /** Where the columns that move begin. */
    val base = headWidth + pinnedWidth + if (firstCol > 0) divider else 0f
    val room = max(1f, viewWidth - base)
    position.side.max = columns.starts[colCount] - pinnedWidth - room
    if (position.side.value > max(0f, position.side.max)) position.side.moveTo(position.side.value)
    val pinnedHeight = pinnedRows.sumOf { painter.height(it).toDouble() }.toFloat()
    val top = headHeight + pinnedHeight + if (pinnedRows.isNotEmpty()) divider else 0f

    fun visibleColumns(): IntRange {
        val from = position.side.value + pinnedWidth
        val first = columns.at(from).coerceAtLeast(firstCol)
        return first..columns.at(from + room - 0.5f).coerceAtLeast(first)
    }

    /** The left edge of a column on the screen. */
    fun x(col: Int): Float = if (col < firstCol) headWidth + columns.starts[col] else base + columns.starts[col] - pinnedWidth - position.side.value

    fun hit(p: Offset): Hit? {
        val row = when {
            p.y < headHeight -> -1
            p.y < top -> {
                var y = headHeight
                pinnedRows.firstOrNull { r -> y += painter.height(r); p.y < y } ?: pinnedRows.last()
            }
            else -> {
                val items = position.rows.layoutInfo.visibleItemsInfo
                val y = p.y - top
                (items.firstOrNull { y < it.offset + it.size } ?: items.lastOrNull())?.let { if (it.index < rows.count) rows[it.index] else null } ?: return null
            }
        }
        val col = when {
            p.x < headWidth -> -1
            p.x < headWidth + pinnedWidth -> columns.at(p.x - headWidth)
            else -> columns.at(max(p.x, base) - base + pinnedWidth + position.side.value).coerceAtLeast(firstCol)
        }
        return Hit(row, col)
    }

    /** The bottom edge of a row on the screen, null when it is not there. */
    fun bottom(row: Int): Float? {
        if (row < firstRow) {
            var y = headHeight
            for (r in pinnedRows) { y += painter.height(r); if (r == row) return y }
            return null
        }
        val index = rows.indexOf(row)
        val item = position.rows.layoutInfo.visibleItemsInfo.firstOrNull { it.index == index } ?: return null
        return (top + item.offset + item.size).takeIf { it > top }
    }

    /** The corner of the selection that can be dragged. */
    fun corner(): Offset? {
        val s = vm.selection
        if (s.whole != null || vm.editing || s.right >= columns.count) return null
        val right = x(s.right) + columns.width(s.right)
        val low = if (s.right < firstCol) headWidth else base
        val y = bottom(s.bottom) ?: return null
        return if (right <= low || right > viewWidth + 1) null else Offset(right, y)
    }

    fun extend(p: Offset) {
        val h = hit(p) ?: return
        val s = vm.selection
        when {
            s.whole == Selection.Whole.ROWS -> if (h.row >= 0) vm.extendSelection(CellRef(h.row, 0))
            s.whole == Selection.Whole.COLUMNS -> if (h.col >= 0) vm.extendSelection(CellRef(0, h.col))
            else -> vm.extendSelection(CellRef(max(0, h.row), max(0, h.col)))
        }
    }

    val hitNow by rememberUpdatedState(::hit)
    val cornerNow by rememberUpdatedState(::corner)
    val extendNow by rememberUpdatedState(::extend)
    val topNow by rememberUpdatedState(top)
    val baseNow by rememberUpdatedState(base)
    val haptics = LocalHapticFeedback.current
    var finger by remember { mutableStateOf<Offset?>(null) }

    fun tap(h: Hit, again: Boolean) {
        when {
            h.row < 0 && h.col < 0 -> vm.selectAll()
            h.row < 0 -> vm.selectColumn(h.col)
            h.col < 0 -> vm.selectRow(h.row)
            else -> {
                vm.tapCell(CellRef(h.row, h.col))
                if (again && !vm.editing) vm.beginEditing()
            }
        }
    }

    /** A long press takes the cells up to the finger in; on a row number or column letter it starts with that one. */
    fun longPress(h: Hit, p: Offset) {
        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
        val s = vm.selection.whole
        when {
            h.row < 0 && h.col < 0 -> vm.selectAll()
            h.row < 0 && s != Selection.Whole.COLUMNS -> vm.selectColumn(h.col)
            h.col < 0 && s != Selection.Whole.ROWS -> vm.selectRow(h.row)
            h.row >= 0 && h.col >= 0 && s != null -> vm.tapCell(CellRef(h.row, h.col))
            else -> extendNow(p)
        }
    }

    val gestures = Modifier.pointerInput(Unit) {
        var last: Pair<Hit, Long>? = null
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            if (cornerNow()?.let { (it - down.position).getDistance() < 22.dp.toPx() } == true) {
                down.consume()
            } else {
                var up: PointerInputChange? = null
                // Scrolling has the first say: it takes moves, and the touch that stops a fling.
                val ended = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Final)
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        if (change.isConsumed || event.changes.size > 1 || (change.position - down.position).getDistance() > viewConfiguration.touchSlop) break
                        if (change.changedToUp()) { up = change; break }
                    }
                    true
                }
                val h = hitNow(down.position)
                if (ended != null) {
                    val end = up
                    if (end == null || h == null) { last = null; return@awaitEachGesture }
                    end.consume()
                    tap(h, again = last?.let { it.first == h && end.uptimeMillis - it.second < 450 } == true)
                    last = h to end.uptimeMillis
                    return@awaitEachGesture
                }
                if (h == null) return@awaitEachGesture
                longPress(h, down.position)
            }
            last = null
            try {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val change = event.changes.firstOrNull { it.id == down.id }
                    event.changes.forEach { it.consume() }
                    if (change == null || !change.pressed) break
                    if (finger == null && (change.position - down.position).getDistance() < viewConfiguration.touchSlop) continue
                    finger = change.position
                    extendNow(change.position)
                }
            } finally {
                finger = null
            }
        }
    }

    LaunchedEffect(finger != null) {
        // Dragging to an edge brings the cells behind it.
        val edge = 36 * density.density
        while (finger != null) {
            withFrameNanos { }
            val p = finger ?: break
            val dy = if (p.y > viewHeight - edge) p.y - (viewHeight - edge) else if (p.y < topNow + edge) p.y - (topNow + edge) else 0f
            val dx = if (p.x > viewWidth - edge) p.x - (viewWidth - edge) else if (p.x < baseNow + edge) p.x - (baseNow + edge) else 0f
            if (dx == 0f && dy == 0f) continue
            if (dy != 0f) position.rows.scrollBy(dy * 0.4f)
            if (dx != 0f) position.side.moveTo(position.side.value + dx * 0.4f)
            extendNow(p)
        }
    }

    // More rows and columns when the end comes near.
    val atEnd by remember(rowCount) { derivedStateOf { (position.rows.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0) >= rows.count - 5 } }
    LaunchedEffect(atEnd) { if (atEnd) moreRows = rowCount + 100 }
    val atSide by remember(colCount) { derivedStateOf { position.side.value > position.side.max - 40 } }
    LaunchedEffect(atSide) { if (atSide && position.side.value > 0) moreCols = colCount + 12 }

    // The active cell stays in view when it moves on or the keyboard comes up.
    var opened by remember { mutableStateOf(false) }
    LaunchedEffect(vm.selection.focus, viewHeight) {
        if (!opened) { opened = true; return@LaunchedEffect }
        if (vm.selection.whole != null) return@LaunchedEffect
        val f = vm.selection.focus
        if (f.col >= firstCol && f.col < columns.count) {
            val left = columns.starts[f.col] - pinnedWidth
            val right = left + columns.width(f.col)
            val at = position.side.value
            if (left < at) position.side.moveTo(left) else if (right > at + room) position.side.moveTo(min(left, right - room))
        }
        if (f.row >= firstRow) {
            // The new height is known after the next layout.
            withFrameNanos { }
            val index = rows.indexOf(f.row)
            if (index >= rows.count) return@LaunchedEffect
            val info = position.rows.layoutInfo
            val item = info.visibleItemsInfo.firstOrNull { it.index == index }
            when {
                item == null -> position.rows.scrollToItem(index, -info.viewportSize.height / 3)
                item.offset < 0 -> position.rows.scrollBy(item.offset.toFloat())
                item.offset + item.size > info.viewportEndOffset -> position.rows.scrollBy(min(item.offset, item.offset + item.size - info.viewportEndOffset).toFloat())
            }
        }
    }

    val headBack = scheme.surfaceVariant
    val headSelected = scheme.primary.copy(alpha = 0.16f)
    val tint = scheme.primary.copy(alpha = 0.10f)
    val number = remember(px) { Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 11 * px; textAlign = Paint.Align.CENTER; typeface = Typeface.DEFAULT } }
    val shown by remember(columns, firstCol, base, room) { derivedStateOf { visibleColumns() } }
    val context = LocalContext.current
    val spoken = remember(context) { context.getSystemService(AccessibilityManager::class.java)?.isTouchExplorationEnabled == true }
    val filterCol = vm.activeFilter?.col

    fun DrawScope.head(text: String, left: Float, width: Float, selected: Boolean) {
        drawRect(headBack, Offset(left, 0f), Size(width, size.height))
        if (selected) drawRect(headSelected, Offset(left, 0f), Size(width, size.height))
        val line = 1f
        drawLine(scheme.outlineVariant, Offset(left + width - line / 2, 0f), Offset(left + width - line / 2, size.height), line)
        drawLine(scheme.outlineVariant, Offset(left, size.height - line / 2), Offset(left + width, size.height - line / 2), line)
        number.color = (if (selected) scheme.primary else scheme.onSurfaceVariant).toArgb()
        drawIntoCanvas { it.nativeCanvas.drawText(text, left + width / 2, (size.height - number.ascent() - number.descent()) / 2, number) }
    }

    /** The part of the selection that lies in a row: a tint over the cells and a frame around the active one. */
    fun DrawScope.selection(row: Int) {
        val s = vm.selection
        if (row !in s.top..s.bottom) return
        val h = size.height
        val left = x(min(s.left, columns.count - 1))
        val right = if (s.right >= columns.count) size.width else x(s.right) + columns.width(s.right)
        val merged = painter.mergedAt(s.focus)
        val fTop = merged?.top ?: s.focus.row
        val fBottom = merged?.bottom ?: s.focus.row
        val fLeft = x(min(s.focus.col, columns.count - 1))
        val fRight = min(merged?.right ?: s.focus.col, columns.count - 1).let { x(it) + columns.width(it) }
        val stroke = 2.dp.toPx()
        if (!s.isSingle) {
            if (row in fTop..fBottom) {
                if (fLeft > left) drawRect(tint, Offset(left, 0f), Size(fLeft - left, h))
                if (right > fRight) drawRect(tint, Offset(fRight, 0f), Size(right - fRight, h))
            } else drawRect(tint, Offset(left, 0f), Size(right - left, h))
            val thin = 1.dp.toPx()
            if (row == s.top) drawRect(scheme.primary, Offset(left, 0f), Size(right - left, thin))
            if (row == s.bottom) drawRect(scheme.primary, Offset(left, h - thin), Size(right - left, thin))
            drawRect(scheme.primary, Offset(left, 0f), Size(thin, h))
            drawRect(scheme.primary, Offset(right - thin, 0f), Size(thin, h))
        }
        if (row !in fTop..fBottom) return
        if (row == fTop) drawRect(scheme.primary, Offset(fLeft, 0f), Size(fRight - fLeft, stroke))
        if (row == fBottom) drawRect(scheme.primary, Offset(fLeft, h - stroke), Size(fRight - fLeft, stroke))
        drawRect(scheme.primary, Offset(fLeft, 0f), Size(stroke, h))
        drawRect(scheme.primary, Offset(fRight - stroke, 0f), Size(stroke, h))
    }

    @Composable
    fun Line(row: Int) {
        val height = painter.height(row)
        Box(
            Modifier.fillMaxWidth().height(with(density) { height.toDp() }).graphicsLayer { clip = true }.drawBehind {
                val moving = visibleColumns()
                clipRect(base, 0f, size.width, size.height) {
                    drawIntoCanvas { painter.drawRow(it.nativeCanvas, row, moving, x(moving.first), 0f, firstCol) }
                    selection(row)
                }
                if (firstCol > 0) {
                    clipRect(headWidth, 0f, headWidth + pinnedWidth, size.height) {
                        drawIntoCanvas { painter.drawRow(it.nativeCanvas, row, 0 until firstCol, headWidth, 0f, 0) }
                        selection(row)
                    }
                    drawRect(scheme.outline, Offset(headWidth + pinnedWidth, 0f), Size(divider, size.height))
                }
                head((row + 1).toString(), 0f, headWidth, row in vm.selection.top..vm.selection.bottom)
            },
        ) {
            // What screen readers read and tests look for.
            for (col in (0 until firstCol) + shown) {
                if (columns.width(col) <= 0f) continue
                val ref = CellRef(row, col)
                val said = painter.content(ref)?.text
                if (said == null && !spoken) continue
                key(col) {
                    Box(
                        Modifier.offset { IntOffset(x(col).roundToInt(), 0) }
                            .size(with(density) { columns.width(col).toDp() }, with(density) { height.toDp() })
                            .semantics {
                                if (said != null) text = AnnotatedString(said)
                                if (spoken) contentDescription = if (said == null) ref.toString() else "$ref, $said"
                                selected = ref in vm.selection
                                onClick { vm.tapCell(ref); true }
                            },
                    )
                }
            }
        }
    }

    Box(Modifier.fillMaxSize().then(gestures).scrollable(position.side.state, Orientation.Horizontal)) {
        Column(Modifier.fillMaxSize()) {
            Box(
                Modifier.fillMaxWidth().height(with(density) { headHeight.toDp() }).background(headBack).drawBehind {
                    val s = vm.selection
                    fun column(c: Int) {
                        val w = columns.width(c)
                        if (w <= 0f) return
                        head(CellRef.columnName(c), x(c), w, c in s.left..s.right)
                        if (c == filterCol) {
                            val r = 3.5f * px
                            val at = Offset(x(c) + w - 3 * r, size.height / 2)
                            drawPath(Path().apply { moveTo(at.x - r, at.y - r * 0.6f); lineTo(at.x + r, at.y - r * 0.6f); lineTo(at.x, at.y + r * 0.8f); close() }, scheme.primary)
                        }
                    }
                    clipRect(base, 0f, size.width, size.height) { for (c in visibleColumns()) column(c) }
                    for (c in 0 until firstCol) column(c)
                    if (firstCol > 0) drawRect(scheme.outline, Offset(headWidth + pinnedWidth, 0f), Size(divider, size.height))
                    drawRect(headBack, Offset.Zero, Size(headWidth, size.height))
                    drawLine(scheme.outlineVariant, Offset(0f, size.height - 0.5f), Offset(headWidth, size.height - 0.5f), 1f)
                },
            ) {
                for (col in (0 until firstCol) + shown) {
                    if (columns.width(col) <= 0f) continue
                    key(col) {
                        Box(
                            Modifier.offset { IntOffset(x(col).roundToInt(), 0) }
                                .size(with(density) { columns.width(col).toDp() }, with(density) { headHeight.toDp() })
                                .semantics {
                                    text = AnnotatedString(CellRef.columnName(col))
                                    onClick { vm.selectColumn(col); true }
                                },
                        )
                    }
                }
            }
            pinnedRows.forEach { r -> key(r) { Line(r) } }
            if (pinnedRows.isNotEmpty()) Box(Modifier.fillMaxWidth().height(2.dp).background(scheme.outline))
            LazyColumn(state = position.rows, modifier = Modifier.fillMaxSize()) {
                items(rows.count, key = { rows[it] }) { Line(rows[it]) }
            }
        }
        Canvas(Modifier.fillMaxSize()) {
            val c = corner() ?: return@Canvas
            if (c.y > size.height + 6.dp.toPx()) return@Canvas
            drawCircle(scheme.primary, 6.dp.toPx(), c)
            drawCircle(scheme.surface, 6.dp.toPx(), c, style = Stroke(1.5.dp.toPx()))
        }
    }
}
