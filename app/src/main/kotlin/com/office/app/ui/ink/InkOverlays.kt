package com.office.app.ui.ink

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextMotion
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.office.app.R
import com.office.app.ui.pdf.MarkIcons
import com.office.core.ink.ImageItem
import com.office.core.ink.InkItem
import com.office.core.ink.Paper
import com.office.core.ink.Pen
import com.office.core.ink.Stroke as InkStroke
import com.office.core.ink.TextItem
import kotlin.math.roundToInt

/** The bar over what is selected: change it, copy it, throw it away. Moves aside while something is moved. */
@Composable
internal fun InkSelectionBar(editor: InkEditor, view: InkCanvasView, onDuplicate: () -> Unit = editor::duplicateSelection) {
    val s = editor.selection ?: return
    if (view.busy || editor.typing != null) return
    val writing = s.items.any { it is InkStroke && !it.straight && !it.closed && it.pen != Pen.HIGHLIGHTER }
    var colors by remember(s.page) { mutableStateOf(false) }
    Beside({ view.selectionBounds(view.viewport)?.let { floatArrayOf(it.left, it.top, it.right, it.bottom) } }) {
        BarSurface(Modifier.palmSafe { view.penDown }.testTag("ink_selection_bar")) {
            Row(Modifier.horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
                if (s.items.any { it !is ImageItem }) Box(
                    Modifier.size(42.dp).clip(RoundedCornerShape(10.dp)).background(if (colors) MaterialTheme.colorScheme.primary.copy(alpha = 0.2f) else Color.Transparent)
                        .clickable(role = Role.Button, onClickLabel = stringResource(R.string.tool_color)) { colors = !colors }.testTag("ink_sel_color"),
                    contentAlignment = Alignment.Center,
                ) { ColorSpot(s.items.firstNotNullOfOrNull { it.ink } ?: 0) }
                if (s.strokes.isNotEmpty()) {
                    SelIcon(InkIcons.Thinner, stringResource(R.string.ink_thinner)) { editor.thicken(1 / 1.25f) }
                    SelIcon(InkIcons.Thicker, stringResource(R.string.ink_thicker)) { editor.thicken(1.25f) }
                }
                if (writing) SelIcon(InkIcons.Straighten, stringResource(R.string.ink_straighten), "ink_sel_straighten") { editor.straighten() }
                s.text?.let { t -> SelIcon(InkIcons.Edit, stringResource(R.string.slide_edit_text), "ink_sel_edit") { editor.startTyping(s.page, t, t.left, t.top) } }
                SelIcon(InkIcons.Copy, stringResource(R.string.sheet_copy), "ink_sel_copy") { editor.copySelection(); editor.clearSelection() }
                SelIcon(InkIcons.Cut, stringResource(R.string.sheet_cut), "ink_sel_cut") { editor.cutSelection() }
                SelIcon(InkIcons.Twin, stringResource(R.string.tool_duplicate), "ink_sel_duplicate", onClick = onDuplicate)
                SelIcon(InkIcons.Trash, stringResource(R.string.action_delete), "ink_sel_delete", MaterialTheme.colorScheme.error) { editor.deleteSelection() }
            }
            if (colors) SelectionColors(editor, s)
        }
    }
}

private val InkItem.ink: Int? get() = when (this) {
    is InkStroke -> color
    is TextItem -> color
    is ImageItem -> null
}

/** The colours for what is selected: those of the marker for what was marked, the others for what was written. */
@Composable
private fun SelectionColors(editor: InkEditor, s: InkSelection) {
    val paper = editor.doc.page(s.page).sheetColor()
    val marked = s.items.any { it is InkStroke && it.pen == Pen.HIGHLIGHTER }
    val written = s.items.any { it is TextItem || (it is InkStroke && it.pen != Pen.HIGHLIGHTER) }
    val now = s.items.firstNotNullOfOrNull { it.ink }
    val choice = buildList {
        val own = editor.settings.prefs.ownColors
        if (written) addAll(InkPrefs.onPaper(own.filter { it !in InkPrefs.COLORS } + InkPrefs.COLORS, now, paper))
        else own.forEach { add(InkColor(it, it)) }
        if (marked) InkPrefs.MARKER_COLORS.forEach { add(InkColor(it, it)) }
    }.distinctBy { it.rgb }
    HorizontalDivider(Modifier.padding(vertical = 3.dp), color = MaterialTheme.colorScheme.outlineVariant)
    ColorGrid(editor.settings, choice, (choice.firstOrNull { it.shown == now })?.rgb ?: now, 8, modifier = Modifier.testTag("ink_sel_colors")) { editor.recolor(it) }
}

/** Offers to paste where the user tapped an empty place with the selection tool. */
@Composable
internal fun InkPasteBubble(editor: InkEditor, view: InkCanvasView) {
    val spot = view.emptySpot ?: return
    if (view.busy || editor.selection != null || !editor.canPaste) return
    Beside({
        val v = view.viewport
        view.origin(spot.page)?.let { (x, y) -> val px = x + spot.x * v.scale; val py = y + spot.y * v.scale; floatArrayOf(px, py, px, py) }
    }) {
        BarSurface {
            Text(
                stringResource(R.string.sheet_paste), style = MaterialTheme.typography.labelLarge,
                modifier = Modifier.clip(RoundedCornerShape(10.dp)).clickable(role = Role.Button) { view.emptySpot = null; editor.paste(spot.page, spot.x, spot.y) }
                    .testTag("ink_paste_here").padding(horizontal = 14.dp, vertical = 11.dp),
            )
        }
    }
}

/** Places its content above a frame given in pixels, or below it, or where there is room. */
@Composable
private fun Beside(frame: () -> FloatArray?, content: @Composable () -> Unit) {
    Layout(content = { Box { content() } }) { measurables, constraints ->
        val edge = 8.dp.roundToPx()
        val p = measurables[0].measure(Constraints(maxWidth = (constraints.maxWidth - 2 * edge).coerceAtLeast(0), maxHeight = constraints.maxHeight))
        layout(constraints.maxWidth, constraints.maxHeight) {
            val f = frame() ?: return@layout
            val gap = 14.dp.roundToPx()
            val x = ((f[0] + f[2]) / 2 - p.width / 2f).roundToInt().coerceIn(edge, (constraints.maxWidth - p.width - edge).coerceAtLeast(edge))
            val above = f[1].roundToInt() - gap - p.height
            val below = f[3].roundToInt() + gap
            val last = constraints.maxHeight - p.height - edge - 24.dp.roundToPx()
            p.place(x, if (above >= edge) above.coerceAtMost(last) else if (below <= last) below else edge)
        }
    }
}

@Composable
private fun BarSurface(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Surface(
        modifier, shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh, contentColor = MaterialTheme.colorScheme.onSurface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline), shadowElevation = 6.dp,
    ) { Column(Modifier.padding(3.dp).width(IntrinsicSize.Max)) { content() } }
}

@Composable
private fun ColorSpot(color: Int) {
    val line = MaterialTheme.colorScheme.outline
    Box(Modifier.size(22.dp).clip(CircleShape).drawBehind { drawRect(rgb(color)); drawCircle(line, size.minDimension / 2 - 0.5.dp.toPx(), style = Stroke(1.dp.toPx())) })
}

@Composable
private fun SelIcon(icon: ImageVector, label: String, tag: String = "", tint: Color = MaterialTheme.colorScheme.onSurface, onClick: () -> Unit) {
    Box(
        Modifier.size(42.dp).clip(RoundedCornerShape(10.dp)).clickable(role = Role.Button, onClick = onClick).testTag(tag),
        contentAlignment = Alignment.Center,
    ) { Icon(icon, contentDescription = label, tint = tint, modifier = Modifier.size(20.dp)) }
}

/** The text being typed, in its place on the page and at the size it will have. */
@Composable
internal fun InkTypingField(editor: InkEditor, view: InkCanvasView) {
    val t = editor.typing ?: return
    val page = editor.doc.page(t.page) ?: return
    val prefs = editor.settings.prefs
    val v = view.viewport
    val (ox, oy) = view.origin(t.page) ?: return
    val density = LocalDensity.current
    val focus = remember(t) { FocusRequester() }
    var laidOut by remember(t) { mutableStateOf<TextLayoutResult?>(null) }
    val accent = MaterialTheme.colorScheme.primary
    val keyboard = WindowInsets.ime.getBottom(density)
    LaunchedEffect(t) { focus.requestFocus() }
    // The line with the cursor stays above the keyboard.
    LaunchedEffect(t, keyboard, t.value, v.scale, prefs.textSize) {
        val layout = laidOut
        val line = if (layout == null) 0f to prefs.textSize * 1.3f
        else layout.getCursorRect(t.value.selection.end.coerceAtMost(layout.layoutInput.text.length)).let { it.top / v.scale to it.bottom / v.scale }
        view.reveal(t.page, t.y + line.first, t.y + line.second, view.height - keyboard - 24 * density.density)
    }
    val room = with(density) { (t.room * v.scale).toDp() }
    BasicTextField(
        value = t.value,
        onValueChange = { t.value = it },
        textStyle = TextStyle(
            color = rgb(page.visible(prefs.textColor)),
            fontSize = with(density) { (prefs.textSize * v.scale).toSp() },
            fontFamily = FontFamily.Default,
            fontWeight = if (prefs.textBold) FontWeight.Bold else FontWeight.Normal,
            platformStyle = PlatformTextStyle(includeFontPadding = false),
            textMotion = TextMotion.Animated,
        ),
        cursorBrush = SolidColor(accent),
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
        onTextLayout = { laidOut = it },
        modifier = Modifier
            .offset { IntOffset((ox + t.x * v.scale).roundToInt(), (oy + t.y * v.scale).roundToInt()) }
            .graphicsLayer { rotationZ = Math.toDegrees(t.angle.toDouble()).toFloat(); transformOrigin = TransformOrigin(0f, 0f) }
            .drawBehind {
                val m = 5.dp.toPx()
                drawRoundRect(accent, Offset(-m, -m), Size(size.width + 2 * m, size.height + 2 * m), CornerRadius(4.dp.toPx()), style = Stroke(1.5f.dp.toPx()))
            }
            .then(if (t.fixed) Modifier.width(room) else Modifier.widthIn(min = 28.dp.coerceAtMost(room), max = room))
            .focusRequester(focus)
            .testTag("ink_text_field"),
    )
}

/** Paper colour under the samples in the bars. */
internal fun InkPage?.sheetColor(): Int = if (this == null || pdf != null) Paper.WHITE else paper.color
