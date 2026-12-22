package com.office.app.ui.ink

import android.graphics.RectF
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.changedToDownIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.office.app.R
import com.office.app.ui.design.shrinkToFit
import com.office.core.ink.Dash
import com.office.core.ink.Pen
import java.util.Locale
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * What opens under a writing tool. It lies over the page in the same window, not in one of its own as menus do: a hand
 * resting on the page does not close it, and what the pen writes beside it is written.
 */
class InkCard(
    /** What it belongs to: opened for a second time, it closes. */
    internal val key: Any,
    internal val title: String,
    /** The middle of the control it opens under, in pixels of the window. */
    internal val x: Float,
    internal val width: Dp = 344.dp,
    internal val content: @Composable ColumnScope.() -> Unit,
)

/** Remembers where a control is, for the card that opens under it. */
internal class Anchor {
    private var at: LayoutCoordinates? = null
    val here: Modifier = Modifier.onGloballyPositioned { at = it }
    val x: Float get() = at?.takeIf { it.isAttached }?.let { it.positionInWindow().x + it.size.width / 2f } ?: 0f
}

/**
 * A hand that rests on controls must not press them: touches that begin while it rests there count for nothing, also
 * when the pen is gone before they end.
 */
fun Modifier.palmSafe(rests: () -> Boolean): Modifier = pointerInput(rests) {
    awaitPointerEventScope {
        val hand = HashSet<PointerId>()
        while (true) {
            val e = awaitPointerEvent(PointerEventPass.Initial)
            val now = rests()
            for (c in e.changes) {
                if (c.type == PointerType.Stylus || c.type == PointerType.Eraser || c.type == PointerType.Mouse) continue
                if (c.changedToDownIgnoreConsumed()) { if (now) hand += c.id else hand -= c.id }
                if (now || c.id in hand) c.consume()
            }
        }
    }
}

/** The same in a window of its own, which the page hears nothing of: around the time a pen is used there, touches are the hand that holds it. */
fun Modifier.penFirst(): Modifier = pointerInput(Unit) {
    awaitPointerEventScope {
        var pen = Long.MIN_VALUE / 2
        val hand = HashSet<PointerId>()
        while (true) {
            val e = awaitPointerEvent(PointerEventPass.Initial)
            e.changes.filter { it.type == PointerType.Stylus || it.type == PointerType.Eraser }.forEach { pen = it.uptimeMillis }
            for (c in e.changes) if (c.type == PointerType.Touch) {
                if (c.changedToDownIgnoreConsumed()) { if (c.uptimeMillis - pen < 1000) hand += c.id else hand -= c.id }
                if (c.id in hand) c.consume()
            }
        }
    }
}

/** The sheet that cards are made of. */
@Composable
internal fun CardSheet(view: InkCanvasView, title: String, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Surface(
        modifier.palmSafe { view.handRests }.semantics { paneTitle = title }.onGloballyPositioned {
            val at = IntArray(2).also(view::getLocationInWindow)
            val corner = it.positionInWindow()
            view.openFrame = RectF(corner.x - at[0], corner.y - at[1], corner.x - at[0] + it.size.width, corner.y - at[1] + it.size.height)
        },
        shape = RoundedCornerShape(20.dp),
        // In the dark themes Material takes this colour for surfaceVariant, whose text is grey.
        color = scheme.surfaceContainerHigh, contentColor = scheme.onSurface, border = BorderStroke(1.dp, scheme.outlineVariant), shadowElevation = 8.dp, content = content,
    )
}

/** Puts a card where [place] says, in what the bars of the system leave of the page. It grows out of [from] when it opens. */
@Composable
internal fun OverPage(key: Any, from: TransformOrigin, place: (card: IntSize, room: IntSize, left: Float, top: Float) -> Pair<Int, Int>, content: @Composable () -> Unit) {
    val shown = remember(key) { Animatable(0f) }
    LaunchedEffect(key) { shown.animateTo(1f, tween(110)) }
    Layout(
        content = { Box(Modifier.graphicsLayer { alpha = shown.value; scaleX = 0.92f + 0.08f * shown.value; scaleY = scaleX; transformOrigin = from }) { content() } },
        modifier = Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.systemBars.union(WindowInsets.displayCutout).only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom)),
    ) { measurables, constraints ->
        val edge = 8.dp.roundToPx()
        val room = IntSize(constraints.maxWidth, constraints.maxHeight)
        val card = measurables[0].measure(Constraints(maxWidth = (room.width - 2 * edge).coerceAtLeast(0), maxHeight = (room.height - 2 * edge).coerceAtLeast(0)))
        layout(room.width, room.height) {
            val corner = coordinates?.positionInWindow()
            val (x, y) = place(IntSize(card.width, card.height), room, corner?.x ?: 0f, corner?.y ?: 0f)
            card.place(x.coerceIn(edge, (room.width - card.width - edge).coerceAtLeast(edge)), y.coerceIn(edge, (room.height - card.height - edge).coerceAtLeast(edge)))
        }
    }
}

/** The card that is open under a writing tool. */
@Composable
internal fun InkCardOverPage(view: InkCanvasView) {
    val card = view.card ?: return
    OverPage(card, TransformOrigin(0.5f, 0f), { size, _, left, _ -> (card.x - left - size.width / 2f).roundToInt() to 0 }) {
        CardSheet(view, card.title, Modifier.width(card.width).testTag("ink_popover")) {
            Column(
                Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(12.dp),
            ) { card.content(this) }
        }
    }
}

// What the cards of the tools hold

@Composable
internal fun ColumnScope.PenSettings(settings: InkSettings, paper: Int) {
    val prefs = settings.prefs
    val s = prefs.style
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        PENS.forEach { p ->
            val on = p == prefs.pen
            val scheme = MaterialTheme.colorScheme
            Column(
                Modifier.weight(1f).clip(RoundedCornerShape(10.dp)).selectable(selected = on, role = Role.RadioButton) { settings.update { copy(pen = p, tool = InkTool.PEN) } }
                    .testTag("ink_pen_${p.name.lowercase()}"),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                PenSample(
                    prefs.pens[p] ?: InkPrefs.DEFAULT_PENS.getValue(p), paper,
                    Modifier.fillMaxWidth().height(44.dp).background(rgb(paper), RoundedCornerShape(10.dp)).border(if (on) 2.dp else 1.dp, if (on) scheme.primary else scheme.outline, RoundedCornerShape(10.dp)),
                )
                Text(
                    stringResource(p.label), style = MaterialTheme.typography.labelSmall, letterSpacing = 0.sp, color = if (on) scheme.primary else scheme.onSurfaceVariant,
                    maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 3.dp).shrinkToFit(),
                )
            }
        }
    }
    Colors(settings, paper)
    WidthSlider(settings, s)
    DashLine(settings, s)
    Column {
        LabelValue(stringResource(R.string.ink_smoothing), percent(prefs.smoothing))
        Slider(prefs.smoothing, onValueChange = { v -> settings.update { copy(smoothing = v) } }, modifier = Modifier.height(32.dp).testTag("ink_smoothing"))
    }
    SwitchLine(stringResource(R.string.ink_hold), stringResource(R.string.ink_hold_desc), prefs.holdForShape, "ink_hold") { settings.update { copy(holdForShape = it) } }
}

@Composable
internal fun ColumnScope.MarkerSettings(settings: InkSettings, paper: Int) {
    val s = settings.prefs.marker
    Sample(s, paper)
    Colors(settings, paper)
    WidthSlider(settings, s)
    SwitchLine(stringResource(R.string.ink_marker_straight), stringResource(R.string.ink_marker_straight_desc), settings.prefs.straightHighlighter) { settings.update { copy(straightHighlighter = it) } }
    SwitchLine(stringResource(R.string.ink_hold), stringResource(R.string.ink_hold_desc), settings.prefs.holdForShape) { settings.update { copy(holdForShape = it) } }
}

@Composable
internal fun ColumnScope.ShapeSettings(settings: InkSettings, paper: Int) {
    val s = settings.prefs.shapeStyle
    Sample(s, paper)
    Colors(settings, paper)
    WidthSlider(settings, s)
    DashLine(settings, s)
    SwitchLine(stringResource(R.string.format_fill), null, settings.prefs.shapeFill) { settings.update { copy(shapeFill = it) } }
    Text(stringResource(R.string.ink_shape_auto_desc), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
internal fun ColumnScope.EraserSettings(settings: InkSettings, onClearPage: () -> Unit) {
    val prefs = settings.prefs
    ChoiceLine(stringResource(R.string.ink_eraser_precise), stringResource(R.string.ink_eraser_precise_desc), prefs.eraser == EraserKind.PRECISE) { settings.update { copy(eraser = EraserKind.PRECISE) } }
    ChoiceLine(stringResource(R.string.ink_eraser_stroke), stringResource(R.string.ink_eraser_stroke_desc), prefs.eraser == EraserKind.STROKE) { settings.update { copy(eraser = EraserKind.STROKE) } }
    Column {
        LabelValue(stringResource(R.string.tool_size), prefs.eraserSize.roundToInt().toString())
        Slider(prefs.eraserSize, onValueChange = { v -> settings.update { copy(eraserSize = v.roundToInt().toFloat()) } }, valueRange = 6f..60f, modifier = Modifier.height(32.dp))
    }
    SwitchLine(stringResource(R.string.ink_erase_marker_only), null, prefs.eraseHighlighterOnly) { settings.update { copy(eraseHighlighterOnly = it) } }
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    ActionLine(InkIcons.Trash, stringResource(R.string.ink_clear_page), MaterialTheme.colorScheme.error, "ink_clear_page", onClearPage)
}

@Composable
private fun Sample(s: PenStyle, paper: Int) = PenSample(
    s, paper, Modifier.fillMaxWidth().height(52.dp).background(rgb(paper), RoundedCornerShape(12.dp)).border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(12.dp)),
)

/** Every colour of the tool in hand at once: nothing to scroll for. */
@Composable
private fun Colors(settings: InkSettings, paper: Int) = ColorGrid(settings, settings.prefs.palette(paper), settings.prefs.color, 8) { settings.update { colored(it) } }

@Composable
private fun WidthSlider(settings: InkSettings, s: PenStyle) {
    val range = InkPrefs.widths(s.pen)
    Column {
        LabelValue(stringResource(R.string.ink_thickness), String.format(Locale.getDefault(), "%.1f", s.width))
        // Thin lines need the finer steps, so the slider goes by the square root.
        Slider(
            sqrt(s.width.coerceIn(range)), onValueChange = { v -> settings.update { drawing { copy(width = (v * v * 10).roundToInt() / 10f) } } },
            valueRange = sqrt(range.start)..sqrt(range.endInclusive), modifier = Modifier.height(32.dp).testTag("ink_thickness"),
        )
    }
}

@Composable
private fun DashLine(settings: InkSettings, s: PenStyle) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(R.string.ink_line_kind), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        listOf(Dash.SOLID to R.string.ink_line_solid, Dash.DASHED to R.string.ink_line_dashed, Dash.DOTTED to R.string.ink_line_dotted).forEach { (d, name) ->
            BarIcon(when (d) { Dash.SOLID -> InkIcons.Solid; Dash.DASHED -> InkIcons.Dashed; Dash.DOTTED -> InkIcons.Dotted }, stringResource(name), d == s.dash, "ink_dash_${d.name.lowercase()}") {
                settings.update { drawing { copy(dash = d) } }
            }
        }
    }
}

private fun percent(v: Float) = java.text.NumberFormat.getPercentInstance().format(v.toDouble())

/** The pens; the marker is a tool of its own. */
internal val PENS = Pen.entries - Pen.HIGHLIGHTER
