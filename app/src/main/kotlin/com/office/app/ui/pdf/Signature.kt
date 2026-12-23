package com.office.app.ui.pdf

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.changedToDownIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.office.app.R
import com.office.app.ui.ink.InkPainter
import com.office.core.ink.Dash
import com.office.core.ink.Floats
import com.office.core.ink.InkBox
import com.office.core.ink.Pen
import com.office.core.ink.Stroke
import com.office.core.ink.StrokeBuilder
import java.io.File
import kotlin.math.max
import kotlin.math.min

/** Signatures the user has drawn, kept as transparent PNGs in app storage. */
class SignatureStore(context: Context) {
    private val dir = File(context.filesDir, "signatures").apply { mkdirs() }

    fun list(): List<File> = dir.listFiles { f -> f.extension == "png" }.orEmpty().sortedByDescending { it.lastModified() }

    /** Keeps [bitmap] for next time, if there is room for it. */
    fun save(bitmap: Bitmap) {
        val f = File(dir, "sig_${System.currentTimeMillis()}.png")
        val kept = runCatching { f.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) } }.getOrDefault(false)
        if (!kept) f.delete()
    }

    fun load(file: File): Bitmap? = BitmapFactory.decodeFile(file.path)
}

/** Lets the user pick a saved signature or draw a new one. */
@Composable
fun SignaturePicker(store: SignatureStore, onPick: (Bitmap) -> Unit, onDismiss: () -> Unit) {
    var drawing by remember { mutableStateOf(store.list().isEmpty()) }
    var saved by remember { mutableStateOf(store.list()) }
    if (drawing) {
        SignaturePadDialog(
            onDone = { bmp -> store.save(bmp); onPick(bmp) },
            onDismiss = { if (saved.isEmpty()) onDismiss() else drawing = false },
        )
        return
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.pdf_signature_choose)) },
        text = {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                items(saved, key = { it.path }) { f ->
                    val bmp = remember(f) { store.load(f) }
                    Box {
                        Box(
                            Modifier
                                .size(width = 160.dp, height = 80.dp)
                                .background(Color.White, MaterialTheme.shapes.small)
                                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, MaterialTheme.shapes.small)
                                .clickable { bmp?.let(onPick) }
                                .padding(6.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            bmp?.let { Image(it.asImageBitmap(), contentDescription = null) }
                        }
                        IconButton(
                            onClick = { f.delete(); saved = store.list() },
                            modifier = Modifier.align(Alignment.TopEnd).size(28.dp),
                        ) { Icon(Icons.Default.Close, stringResource(R.string.action_remove_from_list), Modifier.size(16.dp)) }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { drawing = true }) { Text(stringResource(R.string.pdf_signature_new)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}

/** What is written on the pad, in its dp. */
private class SignatureInk {
    val strokes = mutableStateListOf<Stroke>()

    /** Changes with every point, so that the pad is drawn again. */
    var version by mutableIntStateOf(0)
        private set

    private var line: StrokeBuilder? = null
    private val tail = Floats(60)
    private val painter = InkPainter { null }

    fun down(pen: Boolean) { line = StrokeBuilder(Pen.FOUNTAIN, WIDTH, 1f, smoothing = 0.35f, pressure = pen) }

    fun add(x: Float, y: Float, force: Float, time: Long) {
        line?.add(x, y, force, 0f, time)
        version++
    }

    fun up() {
        line?.finish(INK)?.let { strokes += it }
        drop()
    }

    /** The line that is being drawn was not meant. */
    fun drop() {
        line = null
        version++
    }

    /** @param canvas its unit is one dp, [scale] pixels large. */
    fun draw(canvas: android.graphics.Canvas, scale: Float) {
        painter.items(canvas, strokes, scale, dark = false)
        val l = line?.takeIf { it.count > 0 } ?: return
        tail.clear()
        l.tail(tail)
        val (points, n) = InkPainter.joined(l.points, l.count, tail)
        painter.live(canvas, points, n, Pen.FOUNTAIN, INK, Dash.SOLID, scale, dark = false)
    }

    /** The signature alone, on nothing. */
    fun picture(): Bitmap? {
        val box = InkBox.around(strokes)?.grow(1.5f) ?: return null
        val scale = min(4f, 2000f / max(box.width, box.height))
        val bmp = Bitmap.createBitmap((box.width * scale).toInt().coerceAtLeast(1), (box.height * scale).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(bmp)
        canvas.scale(scale, scale)
        canvas.translate(-box.left, -box.top)
        painter.items(canvas, strokes, scale, dark = false)
        return bmp
    }

    private companion object {
        const val WIDTH = 2.4f
        const val INK = 0x14284B
    }
}

/** Follows one finger or the pen. Once a pen is used, the hand resting beside it leaves no marks. */
@OptIn(ExperimentalComposeUiApi::class)
private suspend fun PointerInputScope.writeOn(ink: SignatureInk) = awaitPointerEventScope {
    var id: PointerId? = null
    var withPen = false
    var penSeen = false
    while (true) {
        for (c in awaitPointerEvent().changes) {
            val pen = c.type == PointerType.Stylus || c.type == PointerType.Eraser
            if (c.changedToDownIgnoreConsumed() && (if (pen) !withPen || id == null else id == null && !penSeen)) {
                if (id != null) ink.drop()
                id = c.id
                withPen = pen
                penSeen = penSeen || pen
                ink.down(pen)
                ink.add(c.position.x / density, c.position.y / density, c.pressure, c.uptimeMillis)
            } else if (c.id == id) {
                if (c.pressed) {
                    for (h in c.historical) ink.add(h.position.x / density, h.position.y / density, c.pressure, h.uptimeMillis)
                    ink.add(c.position.x / density, c.position.y / density, c.pressure, c.uptimeMillis)
                } else {
                    if (c.isConsumed) ink.drop() else ink.up()
                    id = null
                }
            }
            c.consume()
        }
    }
}

@Composable
private fun SignaturePadDialog(onDone: (Bitmap) -> Unit, onDismiss: () -> Unit) {
    val ink = remember { SignatureInk() }
    val scheme = MaterialTheme.colorScheme
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = scheme.surfaceContainerHigh,
            contentColor = scheme.onSurface,
            modifier = Modifier.padding(16.dp).widthIn(max = 640.dp),
        ) {
            Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 18.dp, bottom = 10.dp)) {
                Text(stringResource(R.string.pdf_signature_draw), style = MaterialTheme.typography.titleLarge)
                Spacer(Modifier.height(12.dp))
                Canvas(
                    Modifier
                        .weight(1f, fill = false)
                        .aspectRatio(2.2f)
                        .clip(MaterialTheme.shapes.medium)
                        .background(Color.White)
                        .border(1.dp, scheme.outline, MaterialTheme.shapes.medium)
                        .systemGestureExclusion()
                        .testTag("signature_pad")
                        .pointerInput(ink) { writeOn(ink) },
                ) {
                    ink.version
                    val y = size.height * 0.76f
                    drawLine(Color(0xFFD5DAE1), Offset(size.width * 0.08f, y), Offset(size.width * 0.92f, y), 1.dp.toPx())
                    drawIntoCanvas { c ->
                        c.save()
                        c.scale(density, density)
                        ink.draw(c.nativeCanvas, density)
                        c.restore()
                    }
                }
                Text(
                    stringResource(R.string.pdf_signature_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = scheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 10.dp),
                )
                Row(Modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = { ink.strokes.clear() }, enabled = ink.strokes.isNotEmpty()) { Text(stringResource(R.string.sheet_clear)) }
                    Spacer(Modifier.weight(1f))
                    TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) }
                    TextButton(onClick = { ink.picture()?.let(onDone) }, enabled = ink.strokes.isNotEmpty(), modifier = Modifier.testTag("signature_ok")) { Text(stringResource(R.string.action_ok)) }
                }
            }
        }
    }
}
