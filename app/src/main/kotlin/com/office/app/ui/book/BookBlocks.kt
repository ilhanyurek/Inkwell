package com.office.app.ui.book

import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.BaselineShift
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.office.app.ui.common.Pictures
import com.office.core.epub.Book
import com.office.core.epub.BookBlock
import com.office.core.epub.BookRun
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.office.core.text.Alignment as TextPlace

internal data class BookColors(val background: Color, val text: Color, val muted: Color, val accent: Color)

/** The pictures of a book: their sizes are known from the start, the pictures themselves are read when they are seen. */
internal class BookPictures(private val book: Book) {

    private val sizes = HashMap<String, Pair<Int, Int>?>()
    private val memory = object : LruCache<String, ImageBitmap>((Runtime.getRuntime().maxMemory() / 6).coerceAtMost(96L * 1024 * 1024).toInt()) {
        override fun sizeOf(key: String, value: ImageBitmap) = value.width * value.height * 4
    }

    /** Reads the sizes, so that the text does not move when the pictures come in. Not on the main thread. */
    fun measure() {
        for (c in book.chapters) for (b in c.blocks) if (b is BookBlock.Image && b.path !in sizes) {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            runCatching { book.stream(b.path)?.buffered()?.use { BitmapFactory.decodeStream(it, null, bounds) } }
            sizes[b.path] = if (bounds.outWidth > 0 && bounds.outHeight > 0) bounds.outWidth to bounds.outHeight else null
        }
    }

    fun size(path: String): Pair<Int, Int>? = sizes[path]

    fun ready(path: String): ImageBitmap? = memory.get(path)

    suspend fun load(path: String): ImageBitmap? = memory.get(path) ?: withContext(Dispatchers.IO) {
        runCatching { book.resource(path)?.let { Pictures.decode(it, MAX_SIDE) }?.asImageBitmap() }.getOrNull()?.also { memory.put(path, it) }
    }

    private companion object {
        const val MAX_SIDE = 1600
    }
}

@Composable
internal fun BlockView(block: BookBlock, colors: BookColors, scale: Float, pictures: BookPictures, onLink: (String) -> Unit) {
    val body = TextStyle(fontFamily = FontFamily.Serif, fontSize = (18 * scale).sp, lineHeight = (29 * scale).sp, color = colors.text, textDirection = TextDirection.Content)
    when (block) {
        is BookBlock.Heading -> SelectionContainer {
            Text(
                bookText(block.runs, colors, 0f, onLink),
                style = body.copy(
                    fontFamily = FontFamily.SansSerif,
                    fontWeight = FontWeight.Bold,
                    fontSize = (when (block.level) { 1 -> 27; 2 -> 23; 3 -> 20; else -> 18 } * scale).sp,
                    lineHeight = (when (block.level) { 1 -> 34; 2 -> 30; 3 -> 27; else -> 25 } * scale).sp,
                    textAlign = block.align.text(),
                ),
                modifier = Modifier.fillMaxWidth().padding(top = 18.dp, bottom = 10.dp),
            )
        }
        is BookBlock.Text -> {
            val size = if (block.pre) 14f else 18f
            val largest = block.runs.maxOfOrNull { it.size }?.coerceAtLeast(1f) ?: 1f
            val style = when {
                block.pre -> body.copy(fontFamily = FontFamily.Monospace, fontSize = (14 * scale).sp, lineHeight = (21 * scale).sp)
                else -> body.copy(lineHeight = (29 * scale * largest).sp, textAlign = block.align.text())
            }
            // The place of the bullet belongs to the first level; each list in a list goes further in.
            val indent = ((block.level - 1).coerceAtLeast(0) * 20 * scale).dp
            SelectionContainer {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(start = indent, bottom = if (block.level > 0) 6.dp else 12.dp)
                        .then(if (block.quote) Modifier.quoteBar(colors) else Modifier)
                        .then(if (block.pre) Modifier.background(colors.muted.copy(alpha = 0.1f), RoundedCornerShape(6.dp)).padding(10.dp) else Modifier),
                ) {
                    if (block.level > 0) {
                        Text(block.marker.orEmpty(), style = body.copy(textAlign = TextAlign.Start), color = colors.muted, softWrap = false, modifier = Modifier.widthIn(min = (28 * scale).dp).padding(end = 6.dp))
                    }
                    Text(bookText(block.runs, colors, size * scale, onLink), style = style, modifier = Modifier.weight(1f))
                }
            }
        }
        is BookBlock.Image -> PictureView(block, colors, scale, pictures)
        is BookBlock.Table -> TableView(block, colors, body, scale, onLink)
        BookBlock.Rule -> HorizontalDivider(Modifier.padding(vertical = 16.dp), color = colors.muted.copy(alpha = 0.3f))
    }
}

/** A line along the whole quotation. */
private fun Modifier.quoteBar(colors: BookColors) = this
    .drawBehind {
        val w = 3.dp.toPx()
        drawRoundRect(colors.accent.copy(alpha = 0.6f), Offset(if (layoutDirection == LayoutDirection.Rtl) size.width - w else 0f, 0f), Size(w, size.height), CornerRadius(w / 2))
    }
    .padding(start = 17.dp)

private fun TextPlace.text() = when (this) {
    TextPlace.CENTER -> TextAlign.Center
    TextPlace.END -> TextAlign.End
    TextPlace.START, TextPlace.JUSTIFY -> TextAlign.Start
}

@Composable
private fun PictureView(block: BookBlock.Image, colors: BookColors, scale: Float, pictures: BookPictures) {
    val size = pictures.size(block.path)
    if (size == null) {
        // Kinds of pictures Android cannot show (drawings, mostly): what the book says about them.
        if (block.alt.isNotBlank()) {
            Text(
                block.alt,
                style = TextStyle(fontFamily = FontFamily.Serif, fontStyle = FontStyle.Italic, fontSize = (16 * scale).sp, lineHeight = (24 * scale).sp, textAlign = TextAlign.Center, textDirection = TextDirection.Content),
                color = colors.muted,
                modifier = Modifier.fillMaxWidth().padding(vertical = 10.dp),
            )
        }
        return
    }
    val (w, h) = size
    val bitmap by produceState(pictures.ready(block.path), block.path) { value = pictures.load(block.path) }
    val tallest = (LocalConfiguration.current.screenHeightDp * 0.75f).coerceAtLeast(300f).dp
    Box(Modifier.fillMaxWidth().padding(vertical = 10.dp), contentAlignment = Alignment.Center) {
        // Pictures fill the column; small ones (icons, ornaments) keep their size.
        val place = if (w >= 300) Modifier.fillMaxWidth().heightIn(max = tallest) else Modifier.width(w.dp)
        Box(
            place.aspectRatio((w / h.toFloat()).coerceIn(0.05f, 20f), matchHeightConstraintsFirst = w >= 300)
                .then(if (block.alt.isNotBlank()) Modifier.semantics { contentDescription = block.alt } else Modifier),
        ) {
            bitmap?.let { Image(it, contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.matchParentSize()) }
        }
    }
}

@Composable
private fun TableView(block: BookBlock.Table, colors: BookColors, body: TextStyle, scale: Float, onLink: (String) -> Unit) {
    val columns = block.rows.maxOf { r -> r.sumOf { it.span } }
    // Wide columns for long texts, but none so narrow that words break.
    val letters = FloatArray(columns) { 3f }
    val words = FloatArray(columns) { 3f }
    for (row in block.rows) {
        var c = 0
        for (cell in row) {
            if (cell.span == 1) {
                val text = cell.runs.joinToString("") { it.text }
                letters[c] = maxOf(letters[c], text.length.coerceAtMost(60).toFloat())
                words[c] = maxOf(words[c], text.split(' ', '\n', '\u00A0').maxOf { it.length }.coerceAtMost(18).toFloat())
            }
            c += cell.span
        }
    }
    val size = 15f * scale
    val line = colors.muted.copy(alpha = 0.35f)
    BoxWithConstraints(Modifier.fillMaxWidth().padding(vertical = 10.dp)) {
        val least = words.map { it * size * 0.56f + 17f }
        val spare = (maxWidth.value - least.sum()).coerceAtLeast(0f)
        val widths = least.mapIndexed { i, w -> w + spare * letters[i] / letters.sum() }
        val wide = least.sum() > maxWidth.value + 1f
        Column((if (wide) Modifier.horizontalScroll(rememberScrollState()) else Modifier).border(1.dp, line)) {
            for (row in block.rows) {
                Row(Modifier.height(IntrinsicSize.Min)) {
                    var c = 0
                    for (cell in row) {
                        val w = widths.subList(c.coerceAtMost(columns), (c + cell.span).coerceAtMost(columns)).sum()
                        c += cell.span
                        Box(
                            Modifier.width(w.dp).fillMaxHeight().border(0.5.dp, line)
                                .background(if (cell.head) colors.muted.copy(alpha = 0.12f) else Color.Transparent)
                                .padding(horizontal = 8.dp, vertical = 6.dp),
                        ) {
                            SelectionContainer {
                                Text(bookText(cell.runs, colors, size, onLink), style = body.copy(fontSize = size.sp, lineHeight = (size * 1.4f).sp))
                            }
                        }
                    }
                }
            }
        }
    }
}

/** The text of a paragraph whose normal size is [size] sp; 0 keeps the size of the style around it. */
internal fun bookText(runs: List<BookRun>, colors: BookColors, size: Float, onLink: (String) -> Unit): AnnotatedString = buildAnnotatedString {
    for (r in runs) {
        val own = SpanStyle(
            fontWeight = if (r.bold) FontWeight.Bold else null,
            fontStyle = if (r.italic) FontStyle.Italic else null,
            fontFamily = if (r.code) FontFamily.Monospace else null,
            background = if (r.code) colors.muted.copy(alpha = 0.12f) else Color.Unspecified,
            textDecoration = when {
                r.underline && r.strike -> TextDecoration.combine(listOf(TextDecoration.Underline, TextDecoration.LineThrough))
                r.underline -> TextDecoration.Underline
                r.strike -> TextDecoration.LineThrough
                else -> null
            },
            baselineShift = when (r.script) { 1 -> BaselineShift.Superscript; -1 -> BaselineShift.Subscript; else -> null },
        ).let { s ->
            val times = r.size * if (r.script != 0) 0.7f else 1f
            if (size > 0f && times != 1f) s.copy(fontSize = (size * times).sp) else s
        }
        val link = r.link
        if (link == null) withStyle(own) { append(r.text) }
        else withLink(LinkAnnotation.Clickable(link, TextLinkStyles(SpanStyle(color = colors.accent))) { onLink(link) }) { withStyle(own) { append(r.text) } }
    }
}
