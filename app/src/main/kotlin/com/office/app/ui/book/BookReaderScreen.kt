package com.office.app.ui.book

import android.graphics.BitmapFactory
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.List
import androidx.compose.material.icons.outlined.TextFields
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.office.app.AppContainer
import com.office.app.R
import com.office.app.data.FileInfo
import com.office.app.ui.common.ErrorScreen
import com.office.app.ui.common.LoadingScreen
import com.office.app.ui.design.BackChevron
import com.office.app.ui.design.ChoiceRow
import com.office.app.ui.design.SectionHeader
import com.office.app.ui.pdf.PageColor
import com.office.core.epub.Book
import com.office.core.epub.BookBlock
import com.office.core.epub.BookRun
import com.office.core.epub.Epub
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.NumberFormat

/** One item of the reading list: a block of a chapter, or the space that starts a chapter. */
private sealed class Item {
    data class Block(val chapter: Int, val block: BookBlock) : Item()
    data class ChapterStart(val chapter: Int) : Item()
}

private class Loaded(val book: Book, val items: List<Item>, val starts: List<Int>, val blockIndex: Map<Pair<Int, Int>, Int>)

private data class BookColors(val background: Color, val text: Color, val muted: Color, val accent: Color)

@OptIn(ExperimentalMaterial3Api::class, kotlinx.coroutines.FlowPreview::class)
@Composable
fun BookReaderScreen(container: AppContainer, uri: Uri, info: FileInfo, onClose: () -> Unit) {
    com.office.app.ui.tabs.ReportTab(info.name, false)
    val loaded by produceState<Result<Loaded>?>(null, uri) {
        value = runCatching {
            val bytes = container.files.readBytes(uri)
            withContext(Dispatchers.Default) {
                val book = Epub.read(bytes)
                val items = ArrayList<Item>()
                val starts = ArrayList<Int>()
                val index = HashMap<Pair<Int, Int>, Int>()
                book.chapters.forEachIndexed { c, chapter ->
                    starts += items.size
                    if (c > 0) items += Item.ChapterStart(c)
                    chapter.blocks.forEachIndexed { b, block ->
                        index[c to b] = items.size
                        items += Item.Block(c, block)
                    }
                }
                Loaded(book, items, starts, index)
            }
        }
    }
    val result = loaded
    if (result == null) { LoadingScreen(onBack = onClose, title = info.name); return }
    val data = result.getOrElse {
        ErrorScreen(stringResource(R.string.error_cannot_open), onBack = onClose, detail = it.message)
        return
    }
    if (data.items.isEmpty()) { ErrorScreen(stringResource(R.string.book_empty), onBack = onClose); return }
    val book = data.book

    val reading = container.reading
    val list = rememberLazyListState(initialFirstVisibleItemIndex = reading.get(uri).page.coerceIn(0, data.items.size - 1))
    val scope = rememberCoroutineScope()
    var scale by remember { mutableFloatStateOf(reading.bookTextScale) }
    var color by remember { mutableStateOf(runCatching { PageColor.valueOf(reading.pageColor) }.getOrDefault(PageColor.NORMAL)) }
    var showToc by rememberSaveable { mutableStateOf(false) }
    var showDisplay by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(list) {
        snapshotFlow { list.firstVisibleItemIndex }.debounce(500).collect { reading.setPage(uri, it) }
    }

    val scheme = MaterialTheme.colorScheme
    val colors = when (color) {
        PageColor.NORMAL -> BookColors(scheme.background, scheme.onBackground, scheme.onSurfaceVariant, scheme.primary)
        PageColor.SEPIA -> BookColors(Color(0xFFF4ECD8), Color(0xFF4A3B2A), Color(0xFF7A6A55), Color(0xFF9A5B13))
        PageColor.NIGHT -> BookColors(Color(0xFF000000), Color(0xFFC8C8C8), Color(0xFF8A8A8A), Color(0xFFE0B25C))
    }
    val progress by remember(data) { derivedStateOf { if (data.items.size <= 1) 1f else list.firstVisibleItemIndex / (data.items.size - 1).toFloat() } }
    val chapter by remember(data) {
        derivedStateOf { (data.items.getOrNull(list.firstVisibleItemIndex) as? Item.Block)?.chapter ?: (data.items.getOrNull(list.firstVisibleItemIndex) as? Item.ChapterStart)?.chapter ?: 0 }
    }
    val images = remember(data) { HashMap<String, ImageBitmap?>() }
    val wide = LocalConfiguration.current.screenWidthDp >= 600

    Column(Modifier.fillMaxSize().background(colors.background).testTag("book_reader")) {
        Row(
            Modifier.fillMaxWidth().statusBarsPadding().heightIn(min = 56.dp).padding(start = 6.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BackChevron(onClose)
            Column(Modifier.weight(1f).padding(start = 2.dp)) {
                Text(book.title.ifEmpty { info.name }, color = colors.text, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                book.chapters.getOrNull(chapter)?.title?.takeIf { it.isNotEmpty() && it != book.title }?.let {
                    Text(it, color = colors.muted, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            IconButton(onClick = { showToc = true }, modifier = Modifier.testTag("book_contents")) {
                Icon(Icons.AutoMirrored.Outlined.List, stringResource(R.string.book_contents), tint = colors.text)
            }
            IconButton(onClick = { showDisplay = true }, modifier = Modifier.testTag("book_display")) {
                Icon(Icons.Outlined.TextFields, stringResource(R.string.book_display), tint = colors.text)
            }
        }
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
            LazyColumn(
                state = list,
                modifier = Modifier.fillMaxSize().widthIn(max = 720.dp).testTag("book_text"),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = if (wide) 40.dp else 22.dp, vertical = 12.dp),
            ) {
                itemsIndexed(data.items) { _, item ->
                    when (item) {
                        is Item.ChapterStart -> Box(Modifier.fillMaxWidth().padding(vertical = 28.dp), contentAlignment = Alignment.Center) {
                            Box(Modifier.width(48.dp).height(2.dp).background(colors.muted.copy(alpha = 0.4f), CircleShape))
                        }
                        is Item.Block -> BlockView(item.block, book, colors, scale, images)
                    }
                }
            }
        }
        Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 16.dp, vertical = 6.dp)) {
            LinearProgressIndicator(
                progress = { progress },
                modifier = Modifier.fillMaxWidth().height(3.dp),
                color = colors.accent,
                trackColor = colors.muted.copy(alpha = 0.2f),
                drawStopIndicator = {},
            )
            Text(
                NumberFormat.getPercentInstance().format(progress.toDouble()),
                color = colors.muted,
                style = MaterialTheme.typography.labelSmall,
                modifier = Modifier.align(Alignment.End).padding(top = 4.dp).testTag("book_progress"),
            )
        }
    }

    if (showToc) {
        ModalBottomSheet(onDismissRequest = { showToc = false }) {
            Text(stringResource(R.string.book_contents), style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(start = 20.dp, bottom = 8.dp))
            LazyColumn(Modifier.fillMaxWidth().navigationBarsPadding().testTag("book_toc")) {
                itemsIndexed(book.toc) { i, entry ->
                    val target = data.blockIndex[entry.chapter to entry.block] ?: data.starts.getOrNull(entry.chapter) ?: 0
                    val current = entry.chapter == chapter
                    Text(
                        entry.title,
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = if (current) FontWeight.SemiBold else FontWeight.Normal,
                        color = if (current) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                showToc = false
                                scope.launch { list.scrollToItem(target) }
                            }
                            .padding(start = 20.dp + 16.dp * entry.depth, end = 20.dp, top = 12.dp, bottom = 12.dp)
                            .testTag("book_toc_$i"),
                    )
                }
            }
        }
    }

    if (showDisplay) {
        ModalBottomSheet(onDismissRequest = { showDisplay = false }) {
            Column(Modifier.navigationBarsPadding().padding(bottom = 16.dp)) {
                SectionHeader(stringResource(R.string.book_text_size))
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                    TextButton(
                        onClick = { scale = (scale - 0.1f).coerceAtLeast(0.7f); reading.bookTextScale = scale },
                        modifier = Modifier.testTag("book_text_smaller"),
                    ) { Text("A", fontSize = 16.sp, fontFamily = FontFamily.Serif) }
                    Text(NumberFormat.getPercentInstance().format(scale.toDouble()), style = MaterialTheme.typography.titleMedium)
                    TextButton(
                        onClick = { scale = (scale + 0.1f).coerceAtMost(2f); reading.bookTextScale = scale },
                        modifier = Modifier.testTag("book_text_larger"),
                    ) { Text("A", fontSize = 26.sp, fontFamily = FontFamily.Serif) }
                }
                SectionHeader(stringResource(R.string.pdf_page_color))
                for (c in PageColor.entries) {
                    ChoiceRow(
                        title = stringResource(
                            when (c) {
                                PageColor.NORMAL -> R.string.pdf_page_color_normal
                                PageColor.NIGHT -> R.string.pdf_page_color_night
                                PageColor.SEPIA -> R.string.pdf_page_color_sepia
                            },
                        ),
                        selected = c == color,
                        onClick = { color = c; reading.pageColor = c.name },
                        modifier = Modifier.testTag("book_color_${c.name}"),
                    )
                }
            }
        }
    }
}

@Composable
private fun BlockView(block: BookBlock, book: Book, colors: BookColors, scale: Float, images: HashMap<String, ImageBitmap?>) {
    val body = TextStyle(fontFamily = FontFamily.Serif, fontSize = (18 * scale).sp, lineHeight = (29 * scale).sp, color = colors.text)
    when (block) {
        is BookBlock.Heading -> Text(
            runs(block.runs, colors),
            style = body.copy(
                fontFamily = FontFamily.SansSerif,
                fontWeight = FontWeight.Bold,
                fontSize = (when (block.level) { 1 -> 27; 2 -> 23; 3 -> 20; else -> 18 } * scale).sp,
                lineHeight = (when (block.level) { 1 -> 34; 2 -> 30; 3 -> 27; else -> 25 } * scale).sp,
            ),
            modifier = Modifier.padding(top = 18.dp, bottom = 10.dp),
        )
        is BookBlock.Text -> {
            val text = runs(block.runs, colors)
            when {
                block.marker != null -> Row(Modifier.padding(bottom = 6.dp, start = 4.dp)) {
                    Text(block.marker!!, style = body, color = colors.muted, modifier = Modifier.width((28 * scale).dp))
                    Text(text, style = body, modifier = Modifier.weight(1f))
                }
                block.quote -> Row(Modifier.padding(vertical = 6.dp)) {
                    Box(Modifier.width(3.dp).heightIn(min = 24.dp).background(colors.accent.copy(alpha = 0.6f), RoundedCornerShape(2.dp)))
                    Text(text, style = body.copy(fontStyle = FontStyle.Italic), modifier = Modifier.padding(start = 14.dp))
                }
                block.pre -> Text(
                    text,
                    style = body.copy(fontFamily = FontFamily.Monospace, fontSize = (14 * scale).sp, lineHeight = (21 * scale).sp),
                    modifier = Modifier.fillMaxWidth().background(colors.muted.copy(alpha = 0.1f), RoundedCornerShape(6.dp)).padding(10.dp),
                )
                else -> Text(text, style = body, modifier = Modifier.padding(bottom = 12.dp))
            }
        }
        is BookBlock.Image -> {
            val bitmap = remember(block.path) {
                images.getOrPut(block.path) {
                    book.resource(block.path)?.let { bytes ->
                        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                        var sample = 1
                        while (bounds.outWidth / sample > 1600) sample *= 2
                        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })?.asImageBitmap()
                    }
                }
            }
            if (bitmap != null) {
                // Pictures fill the column; small ones (icons, ornaments) keep their size.
                val big = bitmap.width >= 300
                Box(Modifier.fillMaxWidth().padding(vertical = 10.dp), contentAlignment = Alignment.Center) {
                    Image(
                        bitmap,
                        contentDescription = block.alt.ifEmpty { null },
                        contentScale = ContentScale.Fit,
                        modifier = if (big) Modifier.fillMaxWidth().heightIn(max = 560.dp).aspectRatio(bitmap.width / bitmap.height.toFloat(), matchHeightConstraintsFirst = true) else Modifier,
                    )
                }
            }
        }
        BookBlock.Rule -> HorizontalDivider(Modifier.padding(vertical = 16.dp), color = colors.muted.copy(alpha = 0.3f))
    }
}

private fun runs(runs: List<BookRun>, colors: BookColors): AnnotatedString = buildAnnotatedString {
    for (r in runs) {
        withStyle(
            SpanStyle(
                fontWeight = if (r.bold) FontWeight.Bold else null,
                fontStyle = if (r.italic) FontStyle.Italic else null,
                fontFamily = if (r.code) FontFamily.Monospace else null,
                background = if (r.code) colors.muted.copy(alpha = 0.12f) else Color.Unspecified,
            ),
        ) { append(r.text) }
    }
}

