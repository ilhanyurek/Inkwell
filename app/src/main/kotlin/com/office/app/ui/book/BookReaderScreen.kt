package com.office.app.ui.book

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.List
import androidx.compose.material.icons.outlined.TextFields
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.office.app.AppContainer
import com.office.app.R
import com.office.app.data.FileInfo
import com.office.app.data.FileRepository
import com.office.app.ui.common.ErrorScreen
import com.office.app.ui.common.LinkDialog
import com.office.app.ui.common.LoadingScreen
import com.office.app.ui.design.ChoiceRow
import com.office.app.ui.design.PrimaryPillButton
import com.office.app.ui.design.SectionHeader
import com.office.app.ui.pdf.PageColor
import com.office.app.ui.tabs.EditorBack
import com.office.core.epub.Book
import com.office.core.epub.BookBlock
import com.office.core.epub.Epub
import com.office.core.epub.ProtectedBookException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.NumberFormat
import kotlin.math.abs

/** One item of the reading list: a block of a chapter, or the space that starts a chapter. */
private sealed class Item {
    abstract val chapter: Int

    data class Block(override val chapter: Int, val block: BookBlock) : Item()
    data class ChapterStart(override val chapter: Int) : Item()
}

private class Loaded(val book: Book, val pictures: BookPictures) {
    val items = ArrayList<Item>()
    private val starts = ArrayList<Int>()

    init {
        book.chapters.forEachIndexed { c, chapter ->
            starts += items.size
            if (chapter.blocks.isNotEmpty() && items.isNotEmpty()) items += Item.ChapterStart(c)
            chapter.blocks.mapTo(items) { Item.Block(c, it) }
        }
    }

    /** How much there is to read before each item, and after the last one. */
    private val read = FloatArray(items.size + 1).also { sums ->
        items.forEachIndexed { i, item ->
            sums[i + 1] = sums[i] + when (val b = (item as? Item.Block)?.block) {
                is BookBlock.Image -> 300f
                null -> 0f
                else -> 20f + b.plainText.length
            }
        }
    }

    fun index(chapter: Int, block: Int): Int {
        val start = starts.getOrNull(chapter) ?: return 0
        val gap = if (items.getOrNull(start) is Item.ChapterStart) 1 else 0
        return (start + if (block == 0) 0 else gap + block).coerceIn(0, (items.size - 1).coerceAtLeast(0))
    }

    /** The part of the book before item [index], of which [part] is read as well. */
    fun progress(index: Int, part: Float): Float {
        val i = index.coerceIn(0, (items.size - 1).coerceAtLeast(0))
        return if (read.last() == 0f) 0f else (read[i] + (read[i + 1] - read[i]) * part.coerceIn(0f, 1f)) / read.last()
    }

    /** Where the entries of the contents are. */
    val toc = book.toc.map { index(it.chapter, it.block) }

    /** Books read from right to left keep their bullets and quotations on the right, whatever the app's own language. */
    val direction: LayoutDirection = run {
        var right = 0
        var left = 0
        for (item in items) {
            val text = (item as? Item.Block)?.block?.plainText ?: continue
            for (ch in text) when (Character.getDirectionality(ch)) {
                Character.DIRECTIONALITY_RIGHT_TO_LEFT, Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC -> right++
                Character.DIRECTIONALITY_LEFT_TO_RIGHT -> left++
            }
            if (right + left > 3000) break
        }
        if (right > left) LayoutDirection.Rtl else LayoutDirection.Ltr
    }
}

/** Where a link was followed from: the way back is offered until the reader has gone on from [target]. */
private class Origin(val index: Int, val offset: Int, val target: Int)

/** The book of a tab, read once. */
private class BookViewModel(files: FileRepository, uri: Uri, name: String) : ViewModel() {
    var loaded by mutableStateOf<Result<Loaded>?>(null)
        private set

    init {
        viewModelScope.launch {
            loaded = runCatching {
                // The pictures are read from the copy as they come into view; books of pictures do not fit into memory.
                val file = files.copyToCache(uri, name)
                withContext(Dispatchers.IO) { Epub.read(file).let { Loaded(it, BookPictures(it).apply { measure() }) } }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, kotlinx.coroutines.FlowPreview::class)
@Composable
fun BookReaderScreen(container: AppContainer, uri: Uri, info: FileInfo, onClose: () -> Unit) {
    com.office.app.ui.tabs.ReportTab(info.name, false)
    val vm: BookViewModel = viewModel(key = "book:$uri") { BookViewModel(container.files, uri, info.name) }
    val result = vm.loaded
    if (result == null) { LoadingScreen(onBack = onClose, title = info.name); return }
    val data = result.getOrElse {
        if (it is ProtectedBookException) ErrorScreen(stringResource(R.string.book_protected), onBack = onClose)
        else ErrorScreen(stringResource(R.string.error_cannot_open), onBack = onClose, detail = it.message)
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
    var openLink by rememberSaveable { mutableStateOf<String?>(null) }
    val origins = remember(data) { mutableStateListOf<Origin>() }

    LaunchedEffect(list) {
        snapshotFlow { list.firstVisibleItemIndex }.debounce(500).collect { reading.setPage(uri, it) }
    }
    DisposableEffect(list) { onDispose { reading.setPage(uri, list.firstVisibleItemIndex) } }

    fun back() {
        val o = origins.removeAt(origins.size - 1)
        scope.launch { list.scrollToItem(o.index, o.offset) }
    }
    BackHandler(enabled = origins.isNotEmpty()) { back() }
    LaunchedEffect(list, origins) {
        // Once the reader has read on from where the link led, that is their place.
        snapshotFlow { list.firstVisibleItemIndex }.collect { at -> if (origins.isNotEmpty() && abs(at - origins.last().target) > 25) origins.clear() }
    }

    fun follow(link: String) {
        val target = book.target(link)
        if (target != null) {
            val to = data.index(target.first, target.second)
            scope.launch {
                val from = Origin(list.firstVisibleItemIndex, list.firstVisibleItemScrollOffset, to)
                list.scrollToItem(to)
                origins += from
            }
        } else if (link.substringBefore(':', "").lowercase() in setOf("http", "https", "mailto", "tel")) {
            openLink = link
        }
    }

    val scheme = MaterialTheme.colorScheme
    val colors = when (color) {
        PageColor.NORMAL -> BookColors(scheme.background, scheme.onBackground, scheme.onSurfaceVariant, scheme.primary)
        PageColor.SEPIA -> BookColors(Color(0xFFF4ECD8), Color(0xFF4A3B2A), Color(0xFF7A6A55), Color(0xFF9A5B13))
        PageColor.NIGHT -> BookColors(Color(0xFF000000), Color(0xFFC8C8C8), Color(0xFF8A8A8A), Color(0xFFE0B25C))
    }
    val progress by remember(data) {
        derivedStateOf {
            val first = list.layoutInfo.visibleItemsInfo.firstOrNull()
            if (!list.canScrollForward && first != null) 1f
            else data.progress(list.firstVisibleItemIndex, if (first == null || first.size == 0) 0f else list.firstVisibleItemScrollOffset / first.size.toFloat())
        }
    }
    val chapter by remember(data) { derivedStateOf { data.items.getOrNull(list.firstVisibleItemIndex)?.chapter ?: 0 } }
    val wide = LocalConfiguration.current.screenWidthDp >= 600

    Column(Modifier.fillMaxSize().background(colors.background).testTag("book_reader")) {
        Row(
            Modifier.fillMaxWidth().statusBarsPadding().heightIn(min = 56.dp).padding(start = 6.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            EditorBack(onClose)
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
        val focus = LocalFocusManager.current
        // A tap beside the marked text lets go of it.
        Box(Modifier.weight(1f).fillMaxWidth().pointerInput(Unit) { detectTapGestures { focus.clearFocus() } }, contentAlignment = Alignment.TopCenter) {
            CompositionLocalProvider(LocalLayoutDirection provides data.direction) {
                LazyColumn(
                    state = list,
                    modifier = Modifier.fillMaxSize().testTag("book_text"),
                    contentPadding = PaddingValues(horizontal = if (wide) 40.dp else 22.dp, vertical = 12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    itemsIndexed(data.items) { _, item ->
                        when (item) {
                            is Item.ChapterStart -> Box(Modifier.fillMaxWidth().padding(vertical = 28.dp), contentAlignment = Alignment.Center) {
                                Box(Modifier.width(48.dp).height(2.dp).background(colors.muted.copy(alpha = 0.4f), CircleShape))
                            }
                            is Item.Block -> Box(Modifier.widthIn(max = 640.dp)) { BlockView(item.block, colors, scale, data.pictures, ::follow) }
                        }
                    }
                }
            }
            if (origins.isNotEmpty()) {
                PrimaryPillButton(stringResource(R.string.book_back), ::back, Modifier.align(Alignment.BottomCenter).padding(bottom = 12.dp).testTag("book_back"))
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
            // The entry that the open page belongs to, and the list opened at it.
            val here = remember { data.toc.indexOfLast { it <= list.firstVisibleItemIndex } }
            LazyColumn(Modifier.fillMaxWidth().navigationBarsPadding().testTag("book_toc"), state = rememberLazyListState((here - 2).coerceAtLeast(0))) {
                itemsIndexed(book.toc) { i, entry ->
                    val target = data.toc[i]
                    val current = i == here
                    Text(
                        entry.title,
                        style = MaterialTheme.typography.bodyLarge.copy(textDirection = TextDirection.Content),
                        fontWeight = if (current) FontWeight.SemiBold else FontWeight.Normal,
                        color = if (current) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                showToc = false
                                origins.clear()
                                scope.launch { list.scrollToItem(target) }
                            }
                            .padding(start = 20.dp + 16.dp * entry.depth.coerceAtMost(6), end = 20.dp, top = 12.dp, bottom = 12.dp)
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

    openLink?.let { LinkDialog(it, onDismiss = { openLink = null }) }
}
