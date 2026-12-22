package com.office.app.ui.ink

import android.graphics.Color as AndroidColor
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import com.office.app.R

private fun rgbOf(hue: Float, saturation: Float, value: Float) = AndroidColor.HSVToColor(floatArrayOf(hue, saturation, value)) and 0xFFFFFF

/** Any colour: a field for how strong and bright it is, a bar for its hue, and its number for those who know it. */
@Composable
fun ColorPickerDialog(initial: Int, onDismiss: () -> Unit, onPick: (Int) -> Unit) {
    val start = remember { FloatArray(3).also { AndroidColor.colorToHSV(initial or (0xFF shl 24), it) } }
    var hue by remember { mutableFloatStateOf(start[0]) }
    var saturation by remember { mutableFloatStateOf(start[1]) }
    var value by remember { mutableFloatStateOf(start[2]) }
    var number by remember { mutableStateOf(hex(initial)) }
    fun set(h: Float = hue, s: Float = saturation, v: Float = value) { hue = h; saturation = s; value = v; number = hex(rgbOf(h, s, v)) }
    val rgb = rgbOf(hue, saturation, value)
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.penFirst(),
        // A hand resting beside it must not close it.
        properties = DialogProperties(dismissOnClickOutside = false),
        title = { Text(stringResource(R.string.tool_color)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                val pure = Color(rgbOf(hue, 1f, 1f) or (0xFF shl 24))
                Box(
                    Modifier.fillMaxWidth().height(170.dp).clip(RoundedCornerShape(12.dp)).testTag("color_field")
                        .slide { x, y -> set(s = x, v = 1 - y) }
                        .drawWithContent {
                            drawRect(Brush.horizontalGradient(listOf(Color.White, pure)))
                            drawRect(Brush.verticalGradient(listOf(Color.Transparent, Color.Black)))
                            val at = Offset(saturation * size.width, (1 - value) * size.height)
                            drawCircle(Color.Black.copy(alpha = 0.5f), 10.dp.toPx(), at, style = Stroke(1.dp.toPx()))
                            drawCircle(Color.White, 9.dp.toPx(), at, style = Stroke(2.5f.dp.toPx()))
                        },
                )
                Box(
                    Modifier.fillMaxWidth().height(26.dp).clip(CircleShape).testTag("color_hue")
                        .slide { x, _ -> set(h = (x * 360).coerceAtMost(359.9f)) }
                        .drawWithContent {
                            drawRect(Brush.horizontalGradient((0..6).map { Color(rgbOf(it * 60f % 360, 1f, 1f) or (0xFF shl 24)) }))
                            val at = Offset((hue / 360 * size.width).coerceIn(13.dp.toPx(), size.width - 13.dp.toPx()), size.height / 2)
                            drawCircle(Color.White, 10.dp.toPx(), at, style = Stroke(3.dp.toPx()))
                        },
                )
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Box(Modifier.size(48.dp).background(Color(rgb or (0xFF shl 24)), RoundedCornerShape(12.dp)).border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(12.dp)))
                    OutlinedTextField(
                        value = number,
                        onValueChange = { t ->
                            number = t.filter { it.isLetterOrDigit() }.take(6).uppercase()
                            if (number.length == 6) number.toIntOrNull(16)?.let { c ->
                                val hsv = FloatArray(3).also { AndroidColor.colorToHSV(c or (0xFF shl 24), it) }
                                hue = hsv[0]; saturation = hsv[1]; value = hsv[2]
                            }
                        },
                        prefix = { Text("#") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters, autoCorrectEnabled = false, imeAction = ImeAction.Done),
                        modifier = Modifier.weight(1f).testTag("color_hex"),
                    )
                }
            }
        },
        confirmButton = { TextButton(onClick = { onPick(rgb) }, modifier = Modifier.testTag("color_ok")) { Text(stringResource(R.string.action_ok)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}

private fun hex(rgb: Int) = String.format(java.util.Locale.ROOT, "%06X", rgb and 0xFFFFFF)

/** Reports where the finger is, from 0 to 1 in both directions, while it is down. */
@Composable
private fun Modifier.slide(onChange: (Float, Float) -> Unit): Modifier {
    val mirrored = LocalLayoutDirection.current == LayoutDirection.Rtl
    return pointerInput(mirrored) {
        fun tell(p: Offset) = onChange((p.x / size.width).coerceIn(0f, 1f), (p.y / size.height).coerceIn(0f, 1f))
        awaitEachGesture {
            val down = awaitFirstDown()
            down.consume()
            tell(down.position)
            drag(down.id) { it.consume(); tell(it.position) }
        }
    }
}
