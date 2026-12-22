package com.office.app.ui.ink

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.office.app.R
import com.office.core.ink.Paper
import com.office.core.ink.Pen
import kotlin.math.roundToInt

/**
 * Opens at the tip of the pen when its button is pressed: other pens and colours without the way to the bar and back.
 * It stays until the pen goes on writing, or leaves it after something was picked.
 */
@Composable
internal fun InkQuickMenu(view: InkCanvasView, onSettings: (() -> Unit)?) {
    val at = view.quick ?: return
    val gap = with(LocalDensity.current) { 18.dp.toPx() }
    OverPage(at, TransformOrigin.Center, { card, room, _, _ ->
        // Above the tip, where the hand does not lie; beside or below it near the edge.
        val x = at.x - card.width / 2f
        val y = at.y - card.height - gap
        val spot = when {
            y >= 0 -> x to y
            at.x - card.width - gap >= 0 -> (at.x - card.width - gap) to (at.y - card.height / 2f)
            at.x + card.width + gap <= room.width -> (at.x + gap) to (at.y - card.height / 2f)
            else -> x to at.y + gap
        }
        spot.first.roundToInt() to spot.second.roundToInt()
    }) {
        CardSheet(view, stringResource(R.string.pen_quick_menu), Modifier.width(CELL * COLUMNS + 20.dp).testTag("ink_quick")) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { Quick(view, onSettings) }
        }
    }
}

private val CELL = 42.dp
private const val COLUMNS = 7

@Composable
private fun Quick(view: InkCanvasView, onSettings: (() -> Unit)?) {
    val editor = view.editor
    val settings = editor.settings
    val prefs = settings.prefs
    val paper = editor.doc.page(view.pageInView.orEmpty()).sheetColor()
    fun pick(change: InkPrefs.() -> InkPrefs) {
        settings.update(change)
        view.quickUsed = true
    }
    Row(Modifier.fillMaxWidth()) {
        PENS.forEach { p ->
            val style = prefs.pens[p] ?: InkPrefs.DEFAULT_PENS.getValue(p)
            PenInTray(p, stringResource(p.label), style.color, paper, prefs.tool == InkTool.PEN && prefs.pen == p, "ink_quick_${p.name.lowercase()}") {
                view.take(InkTool.PEN)
                pick { copy(pen = p) }
            }
        }
        PenInTray(Pen.HIGHLIGHTER, stringResource(R.string.pdf_mark_marker), prefs.marker.color, paper, prefs.tool == InkTool.HIGHLIGHTER, "ink_quick_highlighter") { view.take(InkTool.HIGHLIGHTER); view.quickUsed = true }
        PenInTray(null, stringResource(R.string.pdf_mark_erase), 0, paper, prefs.tool == InkTool.ERASER, "ink_quick_eraser") { view.take(InkTool.ERASER); view.quickUsed = true }
    }
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    // With a tool that has no colour in hand, a colour is for the pen.
    val colored = if (prefs.color == null) prefs.copy(tool = InkTool.PEN) else prefs
    // Few enough to see them at once: without white on a white sheet, and with the newest of the user's own.
    val colors = colored.copy(ownColors = prefs.ownColors.take(COLUMNS)).palette(paper).filter { it.shown != paper || it.rgb == prefs.color }
    ColorGrid(settings, colors, prefs.color, COLUMNS, 40.dp, Modifier.testTag("ink_quick_colors")) { c -> pick { colored(c) } }
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    Row(Modifier.fillMaxWidth()) {
        if (prefs.tool == InkTool.ERASER) EraserDots(settings, CELL) { view.quickUsed = true }
        else WidthDots(settings, colored.drawn ?: prefs.style, CELL) { view.quickUsed = true }
        QuickButton(InkIcons.Lasso, stringResource(R.string.ink_select), "ink_quick_lasso", on = prefs.tool == InkTool.LASSO) { view.take(InkTool.LASSO); view.quickUsed = true }
        QuickButton(Icons.AutoMirrored.Filled.Undo, stringResource(R.string.action_undo), "ink_quick_undo", enabled = editor.doc.canUndo) { editor.undo()?.let(view::showPage) }
        QuickButton(Icons.AutoMirrored.Filled.Redo, stringResource(R.string.action_redo), "ink_quick_redo", enabled = editor.doc.canRedo) { editor.redo()?.let(view::showPage) }
        if (onSettings != null) QuickButton(Icons.Outlined.Settings, stringResource(R.string.pen_settings), "ink_quick_settings") { view.closeCards(); onSettings() }
    }
}

@Composable
private fun QuickButton(icon: ImageVector, label: String, tag: String, on: Boolean = false, enabled: Boolean = true, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Box(
        Modifier.size(CELL).clip(RoundedCornerShape(12.dp)).then(if (on) Modifier.background(scheme.primary.copy(alpha = 0.2f)) else Modifier)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick).testTag(tag),
        contentAlignment = Alignment.Center,
    ) { Icon(icon, contentDescription = label, tint = if (on) scheme.primary else scheme.onSurface.copy(alpha = if (enabled) 1f else 0.35f), modifier = Modifier.size(20.dp)) }
}

/** A pen standing in a tray with its tip in its colour; the one in hand sticks out. No pen is the eraser. */
@Composable
private fun RowScope.PenInTray(pen: Pen?, name: String, color: Int, paper: Int, on: Boolean, tag: String, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val dark = Paper(color = paper).dark
    val tip = when (pen) {
        null -> Color(0xFFF2A7B5)
        Pen.HIGHLIGHTER -> rgb(color)
        else -> rgb(if (dark) Paper.readable(color, paper) else color)
    }
    Box(
        Modifier.weight(1f).height(56.dp).clip(RoundedCornerShape(topStart = 12.dp, topEnd = 12.dp)).selectable(selected = on, role = Role.RadioButton, onClick = onClick)
            .semantics { contentDescription = name }.testTag(tag),
    ) {
        Canvas(Modifier.fillMaxWidth().height(56.dp)) { drawPen(pen, tip, if (on) 6.dp.toPx() else 18.dp.toPx(), if (on) scheme.primary else scheme.onSurfaceVariant, scheme.surface) }
    }
}

/** Draws a pen from [top] down to the lower edge. */
private fun DrawScope.drawPen(pen: Pen?, color: Color, top: Float, line: Color, body: Color) {
    val c = size.width / 2
    val u = 1.dp.toPx()
    // Half as wide as the pen, and how long its tip is.
    val (half, tip) = when (pen) {
        Pen.BALLPOINT -> 5.5f * u to 11f * u
        Pen.FOUNTAIN -> 6.5f * u to 15f * u
        Pen.BRUSH -> 6f * u to 17f * u
        Pen.CALLIGRAPHY -> 6.5f * u to 11f * u
        Pen.PENCIL -> 6f * u to 13f * u
        Pen.HIGHLIGHTER -> 8.5f * u to 12f * u
        null -> 8.5f * u to 14f * u
    }
    val neck = top + tip
    val shaft = Path().apply { addRoundRect(RoundRect(c - half, neck, c + half, size.height + 8 * u, CornerRadius(2.5f * u))) }
    drawPath(shaft, body)
    val head = Path()
    when (pen) {
        Pen.BALLPOINT -> head.apply { moveTo(c - half, neck); lineTo(c - 1.3f * u, top); lineTo(c + 1.3f * u, top); lineTo(c + half, neck); close() }
        // A nib with its slit.
        Pen.FOUNTAIN -> head.apply { moveTo(c, top); quadraticTo(c + half * 1.1f, top + tip * 0.55f, c + half * 0.55f, neck); lineTo(c - half * 0.55f, neck); quadraticTo(c - half * 1.1f, top + tip * 0.55f, c, top); close() }
        Pen.BRUSH -> head.apply { moveTo(c + 1.5f * u, top); quadraticTo(c + half * 1.5f, top + tip * 0.7f, c + half * 0.75f, neck); lineTo(c - half * 0.75f, neck); quadraticTo(c - half * 1.2f, top + tip * 0.6f, c + 1.5f * u, top); close() }
        Pen.CALLIGRAPHY -> head.apply { moveTo(c - half * 0.8f, neck); lineTo(c - half * 0.8f, top + 5 * u); lineTo(c + half * 0.8f, top); lineTo(c + half * 0.8f, neck); close() }
        Pen.PENCIL -> head.apply { moveTo(c - half, neck); lineTo(c, top); lineTo(c + half, neck); close() }
        Pen.HIGHLIGHTER -> head.apply { moveTo(c - half * 0.6f, neck); lineTo(c - half * 0.6f, top + 6 * u); lineTo(c + half * 0.6f, top + 2 * u); lineTo(c + half * 0.6f, neck); close() }
        null -> head.addRoundRect(RoundRect(c - half, top, c + half, neck + 3 * u, CornerRadius(4f * u)))
    }
    if (pen == Pen.PENCIL) {
        // Wood, and the lead in its colour.
        drawPath(head, Color(0xFFE3C196))
        drawPath(Path().apply { moveTo(c - half * 0.42f, top + tip * 0.42f); lineTo(c, top); lineTo(c + half * 0.42f, top + tip * 0.42f); close() }, color)
    } else drawPath(head, color)
    val thin = Stroke(1.2f * u, join = StrokeJoin.Round)
    drawPath(head, line, style = thin)
    drawPath(shaft, line, style = thin)
    when (pen) {
        Pen.FOUNTAIN -> { drawLine(line, Offset(c, top + 3 * u), Offset(c, top + tip * 0.6f), u); drawCircle(line, 1.1f * u, Offset(c, top + tip * 0.66f)) }
        Pen.PENCIL -> for (x in listOf(-0.35f, 0.35f)) drawLine(line.copy(alpha = 0.5f), Offset(c + half * x, neck + 2 * u), Offset(c + half * x, size.height), 0.8f * u)
        null -> drawLine(line.copy(alpha = 0.6f), Offset(c - half, neck + 7 * u), Offset(c + half, neck + 7 * u), u)
        // A band in the colour, which shows more of it than a thin tip.
        else -> drawRect(color, Offset(c - half + 0.8f * u, neck + 6 * u), Size(2 * half - 1.6f * u, 4 * u))
    }
}
