package com.office.app.ui.pdf

import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import com.office.app.R
import com.office.app.ui.design.ButtonShape
import com.office.app.ui.design.FloatingBar
import java.text.DateFormat
import java.util.Date
import kotlin.math.min

/** The annotation tools on the rail, in the order of the approved design. */
enum class MarkTool(@StringRes val label: Int) {
    PEN(R.string.pdf_mark_pen),
    MARKER(R.string.pdf_mark_marker),
    SHAPES(R.string.pdf_mark_shapes),
    TEXT(R.string.pdf_mark_text),
    STAMP(R.string.pdf_mark_stamp),
    SIGN(R.string.pdf_tool_sign),
    ERASE(R.string.pdf_mark_erase),
    ;

    val icon: ImageVector get() = when (this) {
        PEN -> MarkIcons.Pen
        MARKER -> MarkIcons.Marker
        SHAPES -> MarkIcons.Shapes
        TEXT -> MarkIcons.TextBox
        STAMP -> MarkIcons.Stamp
        SIGN -> MarkIcons.Sign
        ERASE -> MarkIcons.Erase
    }

    /** Tools that draw with one finger, so the pages scroll with two. */
    val draws: Boolean get() = this == PEN || this == MARKER || this == SHAPES || this == ERASE
}

/** What the marker does: mark the text under the finger, or draw freely like a highlighter pen. */
enum class MarkerKind(val markup: MarkupKind?, @StringRes val label: Int) {
    HIGHLIGHT(MarkupKind.HIGHLIGHT, R.string.pdf_tool_highlight),
    UNDERLINE(MarkupKind.UNDERLINE, R.string.format_underline),
    STRIKEOUT(MarkupKind.STRIKEOUT, R.string.format_strike),
    SQUIGGLY(MarkupKind.SQUIGGLY, R.string.pdf_mark_squiggly),
    FREEHAND(null, R.string.pdf_mark_freehand),
    ;

    val icon: ImageVector get() = when (this) {
        HIGHLIGHT -> MarkIcons.Highlight
        UNDERLINE -> MarkIcons.Underline
        STRIKEOUT -> MarkIcons.Strike
        SQUIGGLY -> MarkIcons.Squiggly
        FREEHAND -> MarkIcons.Freehand
    }
}

internal data class Swatch(val rgb: Int, @StringRes val name: Int)

internal val InkSwatches = listOf(
    Swatch(0x1B1C1E, R.string.color_black),
    Swatch(0x2F56B8, R.string.color_blue),
    Swatch(0xD93A2B, R.string.color_red),
    Swatch(0x1E8449, R.string.color_green),
    Swatch(0x7C4DFF, R.string.color_violet),
    Swatch(0xF29D38, R.string.color_orange),
)

internal val MarkerSwatches = listOf(
    Swatch(0xFFE45C, R.string.color_yellow),
    Swatch(0x7EE0A1, R.string.color_green),
    Swatch(0x8EC5FF, R.string.color_blue),
    Swatch(0xFF9EB5, R.string.color_pink),
)

private val PenWidths = listOf(1f, 2f, 4f)
private val MarkerWidths = listOf(8f, 12f, 18f)
private val ShapeWidths = listOf(1f, 2f, 4f)
private val TextSizes = listOf(9f, 12f, 16f, 24f)
private val WidthNames = listOf(R.string.pdf_mark_thin, R.string.pdf_mark_medium, R.string.pdf_mark_thick)

/** How each tool draws; kept while the document is open. */
data class MarkOptions(
    val penColor: Int = InkSwatches[0].rgb,
    val penWidth: Float = 2f,
    val marker: MarkerKind = MarkerKind.HIGHLIGHT,
    val markerColor: Int = MarkerSwatches[0].rgb,
    val markerWidth: Float = 12f,
    val shape: ShapeKind = ShapeKind.RECTANGLE,
    val shapeColor: Int = InkSwatches[2].rgb,
    val shapeWidth: Float = 2f,
    val textColor: Int = InkSwatches[0].rgb,
    val textSize: Float = 12f,
    val textBoxed: Boolean = false,
    val stamp: StampKind = StampKind.APPROVED,
    val stampDate: Boolean = true,
) {
    val penStyle: InkStyle get() = InkStyle(penColor, penWidth)
    val markerStyle: InkStyle get() = InkStyle(markerColor, markerWidth, marker = true)
}

@StringRes
internal fun StampKind.labelRes(): Int = when (this) {
    StampKind.APPROVED -> R.string.stamp_approved
    StampKind.REJECTED -> R.string.stamp_rejected
    StampKind.DRAFT -> R.string.stamp_draft
    StampKind.FINAL -> R.string.stamp_final
    StampKind.CONFIDENTIAL -> R.string.stamp_confidential
    StampKind.FOR_COMMENT -> R.string.stamp_for_comment
    StampKind.PAID -> R.string.stamp_paid
    StampKind.RECEIVED -> R.string.stamp_received
    StampKind.URGENT -> R.string.stamp_urgent
    StampKind.CHECK -> R.string.stamp_check
    StampKind.CROSS -> R.string.stamp_cross
}

/** The stamp as it will be written: its label in capitals in the app's language, and today's date if wanted. */
@Composable
internal fun stampSpec(kind: StampKind, withDate: Boolean): StampSpec {
    val locale = LocalConfiguration.current.locales[0]
    val name = stringResource(kind.labelRes())
    val label = if (kind.symbol) name else name.uppercase(locale)
    val date = if (withDate && !kind.symbol) remember(locale) { DateFormat.getDateInstance(DateFormat.MEDIUM, locale).format(Date()) } else null
    return remember(kind, label, date) { StampSpec(kind, label, date) }
}

/** The vertical tool rail on the right of the pages while annotating. */
@Composable
internal fun ToolRail(
    tool: MarkTool,
    onTool: (MarkTool) -> Unit,
    canUndo: Boolean,
    canRedo: Boolean,
    onUndo: () -> Unit,
    onRedo: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(
            Modifier.width(52.dp).verticalScroll(rememberScrollState()).padding(4.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            MarkTool.entries.forEach { t ->
                RailButton(
                    icon = t.icon,
                    label = stringResource(t.label),
                    selected = t == tool,
                    onClick = { onTool(t) },
                    modifier = Modifier.testTag("pdf_mark_" + t.name.lowercase()),
                )
            }
            HorizontalDivider(Modifier.padding(horizontal = 6.dp, vertical = 4.dp), color = MaterialTheme.colorScheme.outlineVariant)
            RailButton(MarkIcons.Undo, stringResource(R.string.action_undo), onClick = onUndo, enabled = canUndo)
            RailButton(MarkIcons.Redo, stringResource(R.string.action_redo), onClick = onRedo, enabled = canRedo)
        }
    }
}

@Composable
private fun RailButton(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    /** Null for an action like undo; true or false for a tool, which stays chosen. */
    selected: Boolean? = null,
    enabled: Boolean = true,
) {
    val scheme = MaterialTheme.colorScheme
    Box(
        modifier
            .size(44.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(if (selected == true) scheme.primary else Color.Transparent)
            .then(
                if (selected == null) {
                    Modifier.clickable(enabled = enabled, role = Role.Button, onClick = onClick)
                } else {
                    Modifier.selectable(selected = selected, enabled = enabled, role = Role.Tab, onClick = onClick)
                },
            ),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            icon,
            contentDescription = label,
            tint = when {
                selected == true -> scheme.onPrimary
                enabled -> scheme.onSurfaceVariant
                else -> scheme.onSurfaceVariant.copy(alpha = 0.35f)
            },
            modifier = Modifier.size(20.dp),
        )
    }
}

/** The options of the chosen tool, under the pages, with Done to go back to reading. */
@Composable
internal fun MarkOptionsBar(
    tool: MarkTool,
    options: MarkOptions,
    onOptions: (MarkOptions) -> Unit,
    onPickStamp: () -> Unit,
    onDone: () -> Unit,
) {
    FloatingBar(Modifier.navigationBarsPadding()) {
        Row(
            Modifier.fillMaxWidth().padding(start = 4.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                Modifier.weight(1f).horizontalScroll(rememberScrollState()),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                when (tool) {
                    MarkTool.PEN -> {
                        Swatches(InkSwatches, options.penColor) { onOptions(options.copy(penColor = it)) }
                        BarDivider()
                        Widths(PenWidths, options.penWidth) { onOptions(options.copy(penWidth = it)) }
                    }
                    MarkTool.MARKER -> {
                        MarkerKind.entries.forEach { k ->
                            OptionIcon(k.icon, stringResource(k.label), options.marker == k, Modifier.testTag("pdf_marker_" + k.name.lowercase())) {
                                onOptions(options.copy(marker = k))
                            }
                        }
                        BarDivider()
                        Swatches(MarkerSwatches, options.markerColor) { onOptions(options.copy(markerColor = it)) }
                        if (options.marker == MarkerKind.FREEHAND) {
                            BarDivider()
                            Widths(MarkerWidths, options.markerWidth) { onOptions(options.copy(markerWidth = it)) }
                        }
                    }
                    MarkTool.SHAPES -> {
                        ShapeKind.entries.forEach { s ->
                            val (icon, label) = when (s) {
                                ShapeKind.RECTANGLE -> MarkIcons.Rectangle to R.string.pdf_shape_rectangle
                                ShapeKind.ELLIPSE -> MarkIcons.Ellipse to R.string.pdf_shape_ellipse
                                ShapeKind.LINE -> MarkIcons.Line to R.string.pdf_shape_line
                                ShapeKind.ARROW -> MarkIcons.Arrow to R.string.pdf_shape_arrow
                            }
                            OptionIcon(icon, stringResource(label), options.shape == s) { onOptions(options.copy(shape = s)) }
                        }
                        BarDivider()
                        Swatches(InkSwatches, options.shapeColor) { onOptions(options.copy(shapeColor = it)) }
                        BarDivider()
                        Widths(ShapeWidths, options.shapeWidth) { onOptions(options.copy(shapeWidth = it)) }
                    }
                    MarkTool.TEXT -> {
                        TextSizes.forEach { s ->
                            SizeOption("${s.toInt()}", options.textSize == s) { onOptions(options.copy(textSize = s)) }
                        }
                        ToggleIcon(MarkIcons.Box, stringResource(R.string.pdf_mark_box), options.textBoxed) { onOptions(options.copy(textBoxed = it)) }
                        BarDivider()
                        Swatches(InkSwatches, options.textColor) { onOptions(options.copy(textColor = it)) }
                        BarDivider()
                        Hint(R.string.pdf_mark_text_hint)
                    }
                    MarkTool.STAMP -> {
                        StampButton(stampSpec(options.stamp, options.stampDate), onPickStamp)
                        if (!options.stamp.symbol) {
                            ToggleIcon(MarkIcons.Calendar, stringResource(R.string.pdf_stamp_date), options.stampDate) { onOptions(options.copy(stampDate = it)) }
                        }
                        BarDivider()
                        Hint(R.string.pdf_mark_stamp_hint)
                    }
                    MarkTool.SIGN -> Hint(R.string.pdf_mark_sign_hint)
                    MarkTool.ERASE -> Hint(R.string.pdf_mark_erase_hint)
                }
            }
            Spacer(Modifier.width(4.dp))
            Button(onClick = onDone, shape = ButtonShape, modifier = Modifier.testTag("pdf_mark_done")) {
                Text(stringResource(R.string.action_done))
            }
        }
    }
}

@Composable
private fun BarDivider() {
    Box(Modifier.padding(horizontal = 4.dp).width(1.dp).height(24.dp).background(MaterialTheme.colorScheme.outlineVariant))
}

@Composable
private fun Hint(@StringRes text: Int) {
    Text(
        stringResource(text),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 8.dp),
        maxLines = 2,
    )
}

@Composable
private fun Swatches(list: List<Swatch>, selected: Int, onPick: (Int) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    list.forEach { s ->
        val name = stringResource(s.name)
        val on = s.rgb == selected
        Box(
            Modifier
                .size(36.dp)
                .clip(CircleShape)
                .selectable(selected = on, role = Role.RadioButton, onClick = { onPick(s.rgb) })
                .semantics { contentDescription = name },
            contentAlignment = Alignment.Center,
        ) {
            Box(
                Modifier
                    .size(30.dp)
                    .then(if (on) Modifier.border(2.dp, scheme.primary, CircleShape) else Modifier)
                    .padding(4.dp)
                    .background(rgbColor(s.rgb), CircleShape)
                    .border(1.dp, scheme.outlineVariant, CircleShape),
            )
        }
    }
}

@Composable
private fun Widths(list: List<Float>, selected: Float, onPick: (Float) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    list.forEachIndexed { i, w ->
        val name = stringResource(WidthNames[i])
        val on = w == selected
        Box(
            Modifier
                .size(36.dp)
                .clip(CircleShape)
                .background(if (on) scheme.primary.copy(alpha = 0.2f) else Color.Transparent)
                .selectable(selected = on, role = Role.RadioButton, onClick = { onPick(w) })
                .semantics { contentDescription = name },
            contentAlignment = Alignment.Center,
        ) {
            Box(Modifier.size((5 + 4 * i).dp).background(if (on) scheme.primary else scheme.onSurfaceVariant, CircleShape))
        }
    }
}

@Composable
private fun OptionIcon(icon: ImageVector, label: String, selected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Box(
        modifier
            .size(40.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(if (selected) scheme.primary else Color.Transparent)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = label, tint = if (selected) scheme.onPrimary else scheme.onSurfaceVariant, modifier = Modifier.size(20.dp))
    }
}

@Composable
private fun ToggleIcon(icon: ImageVector, label: String, on: Boolean, onChange: (Boolean) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Box(
        Modifier
            .size(40.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(if (on) scheme.primary else Color.Transparent)
            .toggleable(value = on, role = Role.Checkbox, onValueChange = onChange),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = label, tint = if (on) scheme.onPrimary else scheme.onSurfaceVariant, modifier = Modifier.size(20.dp))
    }
}

@Composable
private fun SizeOption(label: String, selected: Boolean, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Box(
        Modifier
            .size(36.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(if (selected) scheme.primary else Color.Transparent)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, style = MaterialTheme.typography.labelLarge, color = if (selected) scheme.onPrimary else scheme.onSurfaceVariant)
    }
}

/** The chosen stamp as it will look; opens the stamp picker. */
@Composable
private fun StampButton(spec: StampSpec, onClick: () -> Unit) {
    val name = stringResource(R.string.pdf_stamp_choose)
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(10.dp),
        color = Color.White,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.padding(horizontal = 2.dp).size(width = 96.dp, height = 40.dp).semantics { contentDescription = name }.testTag("pdf_stamp_pick"),
    ) {
        StampPreview(spec, Modifier.fillMaxSize().padding(horizontal = 8.dp, vertical = 5.dp))
    }
}

/** A stamp drawn as large as fits, centred. */
@Composable
internal fun StampPreview(spec: StampSpec, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val ratio = stampHeight(spec, 1f)
        val w = min(size.width, size.height / ratio)
        val h = w * ratio
        drawStampSpec(spec, Offset((size.width - w) / 2, (size.height - h) / 2), w)
    }
}

@Composable
internal fun StampPicker(selected: StampKind, withDate: Boolean, onPick: (StampKind) -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.pdf_stamp_choose)) },
        text = {
            LazyVerticalGrid(
                columns = GridCells.Fixed(2),
                modifier = Modifier.heightIn(max = 440.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(StampKind.entries, key = { it.name }) { kind ->
                    val spec = stampSpec(kind, withDate)
                    val name = stringResource(kind.labelRes())
                    Surface(
                        onClick = { onPick(kind) },
                        shape = RoundedCornerShape(12.dp),
                        color = Color.White,
                        border = if (kind == selected) BorderStroke(2.dp, MaterialTheme.colorScheme.primary) else BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        modifier = Modifier.height(64.dp).semantics { contentDescription = name }.testTag("pdf_stamp_" + kind.name.lowercase()),
                    ) {
                        StampPreview(spec, Modifier.fillMaxSize().padding(horizontal = 10.dp, vertical = 9.dp))
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}

/** Writing a new text box, or changing or removing one that is there. */
@Composable
internal fun TextBoxDialog(initial: String, editing: Boolean, onDismiss: () -> Unit, onDelete: () -> Unit, onConfirm: (String) -> Unit) {
    var value by remember { mutableStateOf(TextFieldValue(initial, TextRange(initial.length))) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(if (editing) R.string.pdf_text_box_edit else R.string.pdf_add_text)) },
        text = {
            OutlinedTextField(
                value = value,
                onValueChange = { value = it },
                minLines = 2,
                modifier = Modifier.fillMaxWidth().focusRequester(focus).testTag("pdf_text_box_input"),
            )
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(value.text) }, enabled = value.text.isNotBlank(), modifier = Modifier.testTag("pdf_text_box_ok")) {
                Text(stringResource(if (editing) R.string.action_done else R.string.action_add))
            }
        },
        dismissButton = {
            Row {
                if (editing) {
                    TextButton(onClick = onDelete) { Text(stringResource(R.string.action_delete), color = MaterialTheme.colorScheme.error) }
                }
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) }
            }
        },
    )
}
