package com.office.app.ui.ink

import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.office.app.R
import com.office.app.ui.design.appSwitchColors
import com.office.app.ui.design.shrinkToFit
import com.office.app.ui.pdf.MarkIcons
import com.office.core.ink.Dash
import com.office.core.ink.Paper
import com.office.core.ink.Pen
import com.office.core.ink.StrokeBuilder
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sin

internal val InkTool.icon: ImageVector get() = when (this) {
    InkTool.PEN -> MarkIcons.Pen
    InkTool.HIGHLIGHTER -> MarkIcons.Marker
    InkTool.ERASER -> MarkIcons.Erase
    InkTool.LASSO -> InkIcons.Lasso
    InkTool.SHAPE -> MarkIcons.Shapes
    InkTool.TEXT -> MarkIcons.TextBox
    InkTool.LASER -> InkIcons.Laser
}

@get:StringRes
internal val InkTool.label: Int get() = when (this) {
    InkTool.PEN -> R.string.pdf_mark_pen
    InkTool.HIGHLIGHTER -> R.string.pdf_mark_marker
    InkTool.ERASER -> R.string.pdf_mark_erase
    InkTool.LASSO -> R.string.ink_select
    InkTool.SHAPE -> R.string.pdf_mark_shapes
    InkTool.TEXT -> R.string.pdf_mark_text
    InkTool.LASER -> R.string.ink_laser
}

@get:StringRes
internal val Pen.label: Int get() = when (this) {
    Pen.BALLPOINT -> R.string.ink_pen_ball
    Pen.FOUNTAIN -> R.string.ink_pen_fountain
    Pen.BRUSH -> R.string.ink_pen_brush
    Pen.CALLIGRAPHY -> R.string.ink_pen_calligraphy
    Pen.PENCIL -> R.string.ink_pen_pencil
    Pen.HIGHLIGHTER -> R.string.pdf_mark_marker
}

internal fun rgb(c: Int) = Color(c or (0xFF shl 24))

/** What a screen reader calls a colour: its name, or its number when it has none. */
@Composable
internal fun colorName(rgb: Int): String = when (rgb) {
    0x1A1D23, Paper.BLACK -> stringResource(R.string.color_black)
    Paper.WHITE -> stringResource(R.string.color_white)
    Paper.CREAM -> stringResource(R.string.color_cream)
    0x5B6472, Paper.GREY -> stringResource(R.string.color_grey)
    Paper.SLATE, 0x3A3F47 -> stringResource(R.string.color_dark_grey)
    0xD93A2B -> stringResource(R.string.color_red)
    0xF97316, 0xFDBA74 -> stringResource(R.string.color_orange)
    0xEAB308, 0xFFE14D -> stringResource(R.string.color_yellow)
    0x16A34A, 0x8CE99A -> stringResource(R.string.color_green)
    0x0F766E -> stringResource(R.string.accent_turquoise)
    0x0EA5E9, 0x7DD3FC -> stringResource(R.string.color_light_blue)
    0x2563EB -> stringResource(R.string.color_blue)
    0x1E3A8A -> stringResource(R.string.color_navy)
    0x92400E -> stringResource(R.string.color_brown)
    0x7C3AED, 0xD8B4FE -> stringResource(R.string.color_violet)
    0xDB2777, 0xFDA4AF -> stringResource(R.string.color_pink)
    else -> String.format(Locale.ROOT, "#%06X", rgb)
}

/** A hand that rests on the controls while the pen writes must not press them. */
fun Modifier.palmSafe(penDown: () -> Boolean): Modifier = pointerInput(penDown) {
    awaitPointerEventScope {
        while (true) {
            val e = awaitPointerEvent(PointerEventPass.Initial)
            if (penDown()) e.changes.forEach { if (it.type == PointerType.Touch) it.consume() }
        }
    }
}

/**
 * The writing tools with the options of the one in use: in one row on a wide screen, in two on a narrow one.
 * Tapping the tool in use opens what else can be set.
 */
@Composable
fun InkTools(
    editor: InkEditor,
    penDown: () -> Boolean,
    /** The colour of the page, so that samples look as they will. */
    paper: Int,
    modifier: Modifier = Modifier,
    tools: List<InkTool> = InkTool.entries,
    /** Null where pictures cannot be put in. */
    onPicture: ((camera: Boolean) -> Unit)? = null,
    onPaste: (() -> Unit)? = null,
    onSelectAll: () -> Unit = {},
    onClearPage: () -> Unit = {},
) {
    val line = MaterialTheme.colorScheme.outlineVariant
    Surface(modifier.fillMaxWidth().palmSafe(penDown), color = MaterialTheme.colorScheme.surfaceContainer) {
        BoxWithConstraints {
            val narrow = maxWidth < 380.dp
            if (maxWidth >= 720.dp) {
                Row(Modifier.height(50.dp).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    ToolButtons(editor, paper, tools, onPicture, onClearPage)
                    BarLine()
                    Row(Modifier.weight(1f).fillMaxHeight().horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
                        Options(editor, paper, onPaste, onSelectAll)
                    }
                }
            } else {
                Column {
                    Row(
                        Modifier.fillMaxWidth().height(46.dp).horizontalScroll(rememberScrollState()).padding(horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) { ToolButtons(editor, paper, tools, onPicture, onClearPage, width = if (narrow) 42.dp else 47.dp) }
                    HorizontalDivider(color = line)
                    Row(
                        Modifier.fillMaxWidth().height(46.dp).horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) { Options(editor, paper, onPaste, onSelectAll) }
                }
            }
            HorizontalDivider(Modifier.align(Alignment.BottomCenter), color = line)
        }
    }
}

@Composable
private fun ToolButtons(editor: InkEditor, paper: Int, tools: List<InkTool>, onPicture: ((camera: Boolean) -> Unit)?, onClearPage: () -> Unit, width: Dp = 46.dp) {
    val settings = editor.settings
    val prefs = settings.prefs
    var open by remember { mutableStateOf<InkTool?>(null) }
    var picture by remember { mutableStateOf(false) }
    tools.forEach { t ->
        Box {
            val on = prefs.tool == t
            ToolButton(
                t.icon, stringResource(t.label), on,
                color = when (t) { InkTool.PEN -> prefs.style.color; InkTool.HIGHLIGHTER -> prefs.marker.color; else -> null },
                more = on && t.hasMore,
                modifier = Modifier.width(width).testTag("ink_tool_${t.name.lowercase()}"),
            ) {
                if (on && t.hasMore) open = t
                else {
                    if (t != InkTool.TEXT) editor.endTyping()
                    if (t != InkTool.LASSO) editor.clearSelection()
                    settings.update { copy(tool = t) }
                }
            }
            if (open == t) InkPopover({ open = null }) {
                when (t) {
                    InkTool.PEN -> PenSettings(settings, paper)
                    InkTool.HIGHLIGHTER -> MarkerSettings(settings, paper)
                    InkTool.ERASER -> EraserSettings(settings) { open = null; onClearPage() }
                    InkTool.SHAPE -> ShapeSettings(settings, paper)
                    else -> Unit
                }
            }
        }
        // Pictures go between what is written and what only points.
        if (t == InkTool.TEXT && onPicture != null) {
            Box {
                ToolButton(InkIcons.Picture, stringResource(R.string.insert_image), false, modifier = Modifier.width(width).testTag("ink_picture")) { picture = true }
                if (picture) InkPopover({ picture = false }, width = 250.dp) {
                    Column {
                        ActionLine(InkIcons.Picture, stringResource(R.string.scan_import), tag = "ink_picture_gallery") { picture = false; onPicture(false) }
                        ActionLine(InkIcons.Camera, stringResource(R.string.tool_scan_add), tag = "ink_picture_camera") { picture = false; onPicture(true) }
                    }
                }
            }
        }
    }
}

private val InkTool.hasMore: Boolean get() = this == InkTool.PEN || this == InkTool.HIGHLIGHTER || this == InkTool.ERASER || this == InkTool.SHAPE

@Composable
private fun ToolButton(
    icon: ImageVector,
    label: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    color: Int? = null,
    more: Boolean = false,
    onClick: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    Box(
        modifier.height(40.dp).padding(horizontal = 1.dp).clip(RoundedCornerShape(11.dp))
            .background(if (selected) scheme.primary else Color.Transparent)
            .selectable(selected = selected, role = Role.Tab, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = label, tint = if (selected) scheme.onPrimary else scheme.onSurfaceVariant, modifier = Modifier.padding(bottom = if (color != null || more) 5.dp else 0.dp).size(20.dp))
        if (color != null) {
            Box(Modifier.align(Alignment.BottomCenter).padding(bottom = 5.dp).size(18.dp, 4.dp).border(0.5.dp, (if (selected) scheme.onPrimary else scheme.onSurfaceVariant).copy(alpha = 0.6f), CircleShape).padding(0.5.dp).background(rgb(color), CircleShape))
        } else if (more) {
            Row(Modifier.align(Alignment.BottomCenter).padding(bottom = 5.dp), horizontalArrangement = Arrangement.spacedBy(2.5.dp)) {
                repeat(3) { Box(Modifier.size(3.dp).background(scheme.onPrimary, CircleShape)) }
            }
        }
    }
}

@Composable
internal fun BarLine() {
    Box(Modifier.padding(horizontal = 6.dp).width(1.dp).height(24.dp).background(MaterialTheme.colorScheme.outlineVariant))
}

/** A card that opens under a control. */
@Composable
internal fun InkPopover(onDismiss: () -> Unit, width: Dp = 344.dp, content: @Composable ColumnScope.() -> Unit) {
    DropdownMenu(
        expanded = true,
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(20.dp),
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.width(width).testTag("ink_popover"),
    ) {
        // In the dark themes Material takes this colour for surfaceVariant, whose text is grey.
        CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurface) {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(12.dp), content = content)
        }
    }
}

// The options of the tool in use

@Composable
private fun Options(editor: InkEditor, paper: Int, onPaste: (() -> Unit)?, onSelectAll: () -> Unit) {
    val settings = editor.settings
    val prefs = settings.prefs
    when (prefs.tool) {
        InkTool.PEN -> {
            val s = prefs.style
            StyleChip(s, paper) { PenSettings(settings, paper) }
            BarLine()
            ColorRow(settings, InkPrefs.COLORS, s.color, prefs.ownColors) { settings.update { withStyle(style.copy(color = it)) } }
            BarLine()
            WidthDots(s) { settings.update { withStyle(style.copy(width = it)) } }
            BarLine()
            Favourites(settings, paper)
        }
        InkTool.HIGHLIGHTER -> {
            val s = prefs.marker
            StyleChip(s, paper) { MarkerSettings(settings, paper) }
            BarLine()
            ColorRow(settings, InkPrefs.MARKER_COLORS, s.color, prefs.ownColors) { settings.update { withStyle(marker.copy(color = it)) } }
            BarLine()
            WidthDots(s) { settings.update { withStyle(marker.copy(width = it)) } }
            BarLine()
            BarToggle(MarkIcons.Line, stringResource(R.string.ink_marker_straight), prefs.straightHighlighter, "ink_marker_straight") { settings.update { copy(straightHighlighter = it) } }
        }
        InkTool.ERASER -> {
            BarChoice(stringResource(R.string.ink_eraser_precise), prefs.eraser == EraserKind.PRECISE, "ink_eraser_precise") { settings.update { copy(eraser = EraserKind.PRECISE) } }
            BarChoice(stringResource(R.string.ink_eraser_stroke), prefs.eraser == EraserKind.STROKE, "ink_eraser_stroke") { settings.update { copy(eraser = EraserKind.STROKE) } }
            BarLine()
            ERASER_SIZES.forEachIndexed { i, d ->
                Dot((6 + 5 * i).dp, stringResource(WIDTH_NAMES[i]), prefs.eraserSize == d) { settings.update { copy(eraserSize = d) } }
            }
            BarLine()
            BarToggle(MarkIcons.Marker, stringResource(R.string.ink_erase_marker_only), prefs.eraseHighlighterOnly) { settings.update { copy(eraseHighlighterOnly = it) } }
        }
        InkTool.LASSO -> {
            if (onPaste != null) BarChoice(stringResource(R.string.sheet_paste), false, "ink_paste", role = Role.Button, onClick = onPaste)
            BarChoice(stringResource(R.string.sheet_filter_all), false, "ink_select_all", role = Role.Button, onClick = onSelectAll)
            BarLine()
            BarHint(R.string.ink_select_hint)
        }
        InkTool.SHAPE -> {
            val s = prefs.style
            ShapeChoice.entries.forEach { c ->
                BarIcon(c.icon, stringResource(c.label), prefs.shape == c, "ink_shape_${c.name.lowercase()}") { settings.update { copy(shape = c) } }
            }
            BarLine()
            BarToggle(InkIcons.Filled, stringResource(R.string.format_fill), prefs.shapeFill, "ink_shape_fill") { settings.update { copy(shapeFill = it) } }
            BarLine()
            ColorRow(settings, InkPrefs.COLORS, s.color, prefs.ownColors) { settings.update { withStyle(style.copy(color = it)) } }
            BarLine()
            WidthDots(s) { settings.update { withStyle(style.copy(width = it)) } }
        }
        InkTool.TEXT -> {
            val sizes = TEXT_SIZES
            Stepper(prefs.textSize.roundToInt().toString(), stringResource(R.string.format_size), "ink_text_size") { by ->
                settings.update {
                    val next = if (by > 0) sizes.firstOrNull { it > textSize + 0.1f } else sizes.lastOrNull { it < textSize - 0.1f }
                    copy(textSize = next ?: textSize)
                }
            }
            BarChoice("B", prefs.textBold, "ink_text_bold", role = Role.Checkbox, description = stringResource(R.string.format_bold)) { settings.update { copy(textBold = !textBold) } }
            BarLine()
            ColorRow(settings, InkPrefs.COLORS, prefs.textColor, prefs.ownColors) { settings.update { copy(textColor = it) } }
        }
        InkTool.LASER -> BarHint(R.string.ink_laser_hint)
    }
}

private val ERASER_SIZES = listOf(10f, 18f, 34f)
private val TEXT_SIZES = listOf(8f, 9f, 10f, 11f, 12f, 14f, 16f, 18f, 20f, 24f, 28f, 32f, 40f, 48f, 64f)
private val WIDTH_NAMES = listOf(R.string.pdf_mark_thin, R.string.pdf_mark_medium, R.string.pdf_mark_thick)

private val ShapeChoice.icon: ImageVector get() = when (this) {
    ShapeChoice.AUTO -> InkIcons.Auto
    ShapeChoice.LINE -> MarkIcons.Line
    ShapeChoice.ARROW -> MarkIcons.Arrow
    ShapeChoice.RECTANGLE -> MarkIcons.Rectangle
    ShapeChoice.ELLIPSE -> MarkIcons.Ellipse
    ShapeChoice.TRIANGLE -> InkIcons.Triangle
}

@get:StringRes
private val ShapeChoice.label: Int get() = when (this) {
    ShapeChoice.AUTO -> R.string.ink_shape_auto
    ShapeChoice.LINE -> R.string.pdf_shape_line
    ShapeChoice.ARROW -> R.string.pdf_shape_arrow
    ShapeChoice.RECTANGLE -> R.string.pdf_shape_rectangle
    ShapeChoice.ELLIPSE -> R.string.pdf_shape_ellipse
    ShapeChoice.TRIANGLE -> R.string.ink_shape_triangle
}

/** The pen in hand, drawn as it writes; opens its settings. */
@Composable
private fun StyleChip(style: PenStyle, paper: Int, settings: @Composable ColumnScope.() -> Unit) {
    var open by remember { mutableStateOf(false) }
    val name = stringResource(style.pen.label)
    Box {
        PenSample(
            style, paper,
            Modifier.size(58.dp, 32.dp).clip(RoundedCornerShape(9.dp)).background(rgb(paper))
                .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(9.dp))
                .clickable(role = Role.Button) { open = true }
                .semantics { contentDescription = name }.testTag("ink_style"),
        )
        if (open) InkPopover({ open = false }, content = settings)
    }
}

@Composable
private fun WidthDots(style: PenStyle, onPick: (Float) -> Unit) {
    InkPrefs.presets(style.pen).forEachIndexed { i, w ->
        Dot((5 + 4 * i).dp, stringResource(WIDTH_NAMES[i]), abs(style.width - w) < 0.01f) { onPick(w) }
    }
}

@Composable
private fun Dot(size: Dp, name: String, on: Boolean, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Box(
        Modifier.size(36.dp).padding(1.dp).clip(CircleShape).background(if (on) scheme.primary.copy(alpha = 0.2f) else Color.Transparent)
            .selectable(selected = on, role = Role.RadioButton, onClick = onClick).semantics { contentDescription = name },
        contentAlignment = Alignment.Center,
    ) { Box(Modifier.size(size).background(if (on) scheme.primary else scheme.onSurfaceVariant, CircleShape)) }
}

/** Colours to tap, the user's own ones among them, and the way to any other. */
@Composable
internal fun ColorRow(settings: InkSettings, colors: List<Int>, selected: Int, own: List<Int>, onPick: (Int) -> Unit) {
    var picking by remember { mutableStateOf(false) }
    (own.filter { it !in colors } + colors).forEach { c -> ColorDot(c, c == selected) { onPick(c) } }
    MoreColors { picking = true }
    if (picking) ColorPickerDialog(selected, onDismiss = { picking = false }) { c ->
        picking = false
        settings.update { withOwnColor(c) }
        onPick(c)
    }
}

@Composable
internal fun ColorDot(color: Int, on: Boolean, size: Dp = 36.dp, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val name = colorName(color)
    Box(
        Modifier.size(size).clip(CircleShape).selectable(selected = on, role = Role.RadioButton, onClick = onClick).semantics { contentDescription = name },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.size(size - 5.dp).then(if (on) Modifier.border(2.dp, scheme.primary, CircleShape) else Modifier).padding(4.dp)
                .background(rgb(color), CircleShape).border(1.dp, scheme.outline.copy(alpha = 0.8f), CircleShape),
        )
    }
}

private val Rainbow = Brush.sweepGradient(listOf(0xFFEF4444, 0xFFEAB308, 0xFF22C55E, 0xFF06B6D4, 0xFF3B82F6, 0xFFA855F7, 0xFFEF4444).map { Color(it) })

@Composable
internal fun MoreColors(size: Dp = 36.dp, onClick: () -> Unit) {
    val name = stringResource(R.string.ink_more_colors)
    Box(
        Modifier.size(size).clip(CircleShape).clickable(role = Role.Button, onClick = onClick).semantics { contentDescription = name }.testTag("ink_more_colors"),
        contentAlignment = Alignment.Center,
    ) { Box(Modifier.size(size - 13.dp).background(Rainbow, CircleShape)) }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Favourites(settings: InkSettings, paper: Int) {
    val prefs = settings.prefs
    prefs.favourites.forEach { f ->
        val on = prefs.active == f
        val name = stringResource(f.pen.label) + ", " + colorName(f.color)
        var menu by remember(f) { mutableStateOf(false) }
        Box {
            PenSample(
                f, paper,
                Modifier.padding(horizontal = 2.dp).size(40.dp, 32.dp).clip(RoundedCornerShape(9.dp)).background(rgb(paper))
                    .border(if (on) 2.dp else 1.dp, if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline, RoundedCornerShape(9.dp))
                    .combinedClickable(role = Role.RadioButton, onLongClick = { menu = true }) { settings.update { using(f) } }
                    .semantics { contentDescription = name },
            )
            if (menu) InkPopover({ menu = false }, width = 220.dp) {
                ActionLine(InkIcons.Trash, stringResource(R.string.ink_favourite_remove)) { menu = false; settings.update { copy(favourites = favourites - f) } }
            }
        }
    }
    if (prefs.style !in prefs.favourites) {
        BarIcon(InkIcons.Star, stringResource(R.string.ink_favourite_add), false, "ink_favourite_add") { settings.update { copy(favourites = (favourites + style).takeLast(MAX_FAVOURITES)) } }
    }
}

private const val MAX_FAVOURITES = 10

@Composable
private fun BarIcon(icon: ImageVector, label: String, on: Boolean, tag: String = "", onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Box(
        Modifier.size(38.dp).padding(1.dp).clip(RoundedCornerShape(10.dp)).background(if (on) scheme.primary else Color.Transparent)
            .selectable(selected = on, role = Role.RadioButton, onClick = onClick).testTag(tag),
        contentAlignment = Alignment.Center,
    ) { Icon(icon, contentDescription = label, tint = if (on) scheme.onPrimary else scheme.onSurfaceVariant, modifier = Modifier.size(19.dp)) }
}

@Composable
private fun BarToggle(icon: ImageVector, label: String, on: Boolean, tag: String = "", onChange: (Boolean) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Box(
        Modifier.size(38.dp).padding(1.dp).clip(RoundedCornerShape(10.dp)).background(if (on) scheme.primary.copy(alpha = 0.2f) else Color.Transparent)
            .toggleable(value = on, role = Role.Switch, onValueChange = onChange).testTag(tag),
        contentAlignment = Alignment.Center,
    ) { Icon(icon, contentDescription = label, tint = if (on) scheme.primary else scheme.onSurfaceVariant, modifier = Modifier.size(19.dp)) }
}

@Composable
private fun BarChoice(text: String, on: Boolean, tag: String, role: Role = Role.RadioButton, description: String? = null, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Box(
        Modifier.padding(horizontal = 2.dp).heightIn(min = 34.dp).widthIn(min = 38.dp).clip(RoundedCornerShape(10.dp))
            .background(if (on) scheme.primary else scheme.surfaceVariant)
            .then(if (role == Role.Button) Modifier.clickable(role = role, onClick = onClick) else Modifier.selectable(selected = on, role = role, onClick = onClick))
            .then(if (description != null) Modifier.semantics { contentDescription = description } else Modifier).testTag(tag)
            .padding(horizontal = 12.dp),
        contentAlignment = Alignment.Center,
    ) { Text(text, style = MaterialTheme.typography.labelLarge, color = if (on) scheme.onPrimary else scheme.onSurface, maxLines = 1) }
}

@Composable
private fun BarHint(@StringRes text: Int) {
    Text(stringResource(text), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 8.dp), maxLines = 1)
}

@Composable
private fun Stepper(value: String, name: String, tag: String, onStep: (Int) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Row(Modifier.semantics { contentDescription = "$name $value" }, verticalAlignment = Alignment.CenterVertically) {
        for (by in listOf(-1, 1)) {
            Box(
                Modifier.size(36.dp).clip(RoundedCornerShape(10.dp)).clickable(role = Role.Button) { onStep(by) }.testTag(tag + if (by > 0) "_up" else "_down"),
                contentAlignment = Alignment.Center,
            ) { Icon(if (by > 0) InkIcons.Plus else InkIcons.Minus, contentDescription = name + if (by > 0) " +" else " −", tint = scheme.onSurfaceVariant, modifier = Modifier.size(17.dp)) }
            if (by < 0) Text(value, style = MaterialTheme.typography.labelLarge, textAlign = TextAlign.Center, modifier = Modifier.widthIn(min = 24.dp).testTag(tag))
        }
    }
}

// What opens when the tool in use is tapped

@Composable
internal fun ColumnScope.PenSettings(settings: InkSettings, paper: Int) {
    val prefs = settings.prefs
    val s = prefs.style
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        Pen.entries.filter { it != Pen.HIGHLIGHTER }.forEach { p ->
            val on = p == prefs.pen
            val scheme = MaterialTheme.colorScheme
            Column(
                Modifier.weight(1f).clip(RoundedCornerShape(10.dp)).selectable(selected = on, role = Role.RadioButton) { settings.update { copy(pen = p, tool = if (tool == InkTool.SHAPE) tool else InkTool.PEN) } }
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
    WidthSlider(s) { w -> settings.update { withStyle(style.copy(width = w)) } }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(R.string.ink_line_kind), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        DashChoice(s.dash) { d -> settings.update { withStyle(style.copy(dash = d)) } }
    }
    Column {
        LabelValue(stringResource(R.string.ink_smoothing), percent(prefs.smoothing))
        Slider(prefs.smoothing, onValueChange = { v -> settings.update { copy(smoothing = v) } }, modifier = Modifier.height(32.dp).testTag("ink_smoothing"))
    }
    SwitchLine(stringResource(R.string.ink_hold), stringResource(R.string.ink_hold_desc), prefs.holdForShape, "ink_hold") { settings.update { copy(holdForShape = it) } }
}

@Composable
private fun ColumnScope.MarkerSettings(settings: InkSettings, paper: Int) {
    val s = settings.prefs.marker
    PenSample(s, paper, Modifier.fillMaxWidth().height(52.dp).background(rgb(paper), RoundedCornerShape(12.dp)).border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(12.dp)))
    WidthSlider(s) { w -> settings.update { withStyle(marker.copy(width = w)) } }
    SwitchLine(stringResource(R.string.ink_marker_straight), stringResource(R.string.ink_marker_straight_desc), settings.prefs.straightHighlighter) { settings.update { copy(straightHighlighter = it) } }
    SwitchLine(stringResource(R.string.ink_hold), stringResource(R.string.ink_hold_desc), settings.prefs.holdForShape) { settings.update { copy(holdForShape = it) } }
}

@Composable
private fun ColumnScope.EraserSettings(settings: InkSettings, onClearPage: () -> Unit) {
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
private fun ColumnScope.ShapeSettings(settings: InkSettings, paper: Int) {
    val s = settings.prefs.style
    PenSample(s, paper, Modifier.fillMaxWidth().height(52.dp).background(rgb(paper), RoundedCornerShape(12.dp)).border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(12.dp)))
    WidthSlider(s) { w -> settings.update { withStyle(style.copy(width = w)) } }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(R.string.ink_line_kind), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        DashChoice(s.dash) { d -> settings.update { withStyle(style.copy(dash = d)) } }
    }
    SwitchLine(stringResource(R.string.format_fill), null, settings.prefs.shapeFill) { settings.update { copy(shapeFill = it) } }
    Text(stringResource(R.string.ink_shape_auto_desc), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun WidthSlider(s: PenStyle, onChange: (Float) -> Unit) {
    val range = InkPrefs.widths(s.pen)
    Column {
        LabelValue(stringResource(R.string.ink_thickness), String.format(java.util.Locale.getDefault(), "%.1f", s.width))
        // Thin lines need the finer steps, so the slider goes by the square root.
        val from = kotlin.math.sqrt(range.start)
        val to = kotlin.math.sqrt(range.endInclusive)
        Slider(
            kotlin.math.sqrt(s.width.coerceIn(range)), onValueChange = { v -> onChange((v * v * 10).roundToInt() / 10f) },
            valueRange = from..to, modifier = Modifier.height(32.dp).testTag("ink_thickness"),
        )
    }
}

@Composable
private fun DashChoice(dash: Dash, onPick: (Dash) -> Unit) {
    listOf(Dash.SOLID to R.string.ink_line_solid, Dash.DASHED to R.string.ink_line_dashed, Dash.DOTTED to R.string.ink_line_dotted).forEach { (d, name) ->
        BarIcon(when (d) { Dash.SOLID -> InkIcons.Solid; Dash.DASHED -> InkIcons.Dashed; Dash.DOTTED -> InkIcons.Dotted }, stringResource(name), d == dash, "ink_dash_${d.name.lowercase()}") { onPick(d) }
    }
}

@Composable
internal fun LabelValue(label: String, value: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        Text(value, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
internal fun SwitchLine(label: String, detail: String?, on: Boolean, tag: String = "", onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().toggleable(value = on, role = Role.Switch, onValueChange = onChange).testTag(tag), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(label, style = MaterialTheme.typography.bodyMedium)
            if (detail != null) Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(on, onCheckedChange = null, colors = appSwitchColors())
    }
}

@Composable
internal fun ChoiceLine(label: String, detail: String?, on: Boolean, tag: String = "", onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(if (on) scheme.primaryContainer else Color.Transparent)
            .selectable(selected = on, role = Role.RadioButton, onClick = onClick).testTag(tag).padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.titleSmall, color = if (on) scheme.onPrimaryContainer else scheme.onSurface)
            if (detail != null) Text(detail, style = MaterialTheme.typography.bodySmall, color = if (on) scheme.onPrimaryContainer.copy(alpha = 0.8f) else scheme.onSurfaceVariant)
        }
    }
}

@Composable
internal fun ActionLine(icon: ImageVector, label: String, color: Color = MaterialTheme.colorScheme.onSurface, tag: String = "", onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable(role = Role.Button, onClick = onClick).testTag(tag).padding(horizontal = 8.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(icon, contentDescription = null, tint = color, modifier = Modifier.size(20.dp))
        Text(label, style = MaterialTheme.typography.bodyMedium, color = color)
    }
}

private fun percent(v: Float) = java.text.NumberFormat.getPercentInstance().format(v.toDouble())

/** A line drawn with a pen as a hand would: slowly pressed, quick in the middle, lifted at the end. */
@Composable
internal fun PenSample(style: PenStyle, paper: Int, modifier: Modifier = Modifier) {
    val painter = remember { InkPainter { null } }
    val dark = Paper(color = paper).dark
    Canvas(modifier) {
        val k = density
        val w = size.width / k
        val h = size.height / k
        // Wide pens would fill the sample.
        val room = if (style.pen == Pen.HIGHLIGHTER) h * 0.5f else h * 0.26f
        val width = style.width.coerceAtMost(room)
        val stroke = StrokeBuilder(style.pen, width, 1f, 0f, pressure = true).run {
            val n = 48
            val x0 = 7f + width / 2
            val x1 = w - 7f - width / 2
            for (i in 0..n) {
                val t = i / n.toFloat()
                val wave = if (style.pen == Pen.HIGHLIGHTER) 0f else sin(t * 2 * Math.PI).toFloat() * h * 0.2f
                val force = 0.25f + 0.55f * sin(t * Math.PI).toFloat()
                add(x0 + (x1 - x0) * t, h / 2 - wave, force, 0f, (i * 7).toLong())
            }
            finish(if (dark && style.pen != Pen.HIGHLIGHTER) Paper.readable(style.color, paper) else style.color, style.dash)
        }
        if (stroke != null) drawIntoCanvas { c ->
            c.nativeCanvas.save()
            c.nativeCanvas.scale(k, k)
            painter.stroke(c.nativeCanvas, stroke, k, dark)
            c.nativeCanvas.restore()
        }
    }
}
