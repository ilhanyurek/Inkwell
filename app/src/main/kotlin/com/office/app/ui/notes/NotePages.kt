package com.office.app.ui.notes

import androidx.compose.ui.platform.LocalDensity
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.DisposableEffect
import android.graphics.Bitmap
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridItemInfo
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.zIndex
import com.office.app.R
import com.office.app.ui.ink.InkEditor
import com.office.app.ui.ink.InkPage
import com.office.app.ui.ink.InkRender
import com.office.app.ui.ink.rgb
import com.office.app.ui.ink.sheetColor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * All pages of a note: tap one to go there, touch and hold to drag it somewhere else; pages can be added, copied and
 * deleted. The second tab lists the bookmarked ones.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun NotePages(vm: NoteViewModel, editor: InkEditor, onGoTo: (Int) -> Unit, onAddPdf: (at: Int) -> Unit, onDismiss: () -> Unit) {
    val doc = editor.doc
    var bookmarksOnly by remember { mutableStateOf(false) }
    var adding by remember { mutableStateOf(false) }
    val bookmarks = doc.pages.count { it.bookmarked }
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Scaffold(
            modifier = Modifier.fillMaxSize().testTag("note_pages"),
            topBar = {
                Column {
                    TopAppBar(
                        navigationIcon = { IconButton(onClick = onDismiss, modifier = Modifier.testTag("note_pages_close")) { Icon(Icons.Default.Close, stringResource(R.string.action_close)) } },
                        title = { Text(stringResource(R.string.pdf_pages)) },
                        actions = {
                            IconButton(onClick = { editor.undo() }, enabled = doc.canUndo, modifier = Modifier.testTag("note_pages_undo")) {
                                Icon(Icons.AutoMirrored.Filled.Undo, stringResource(R.string.action_undo))
                            }
                            Box {
                                IconButton(onClick = { adding = true }, modifier = Modifier.testTag("note_pages_add")) { Icon(Icons.Rounded.Add, stringResource(R.string.scan_add_page)) }
                                DropdownMenu(expanded = adding, onDismissRequest = { adding = false }) {
                                    DropdownMenuItem(text = { Text(stringResource(R.string.scan_add_page)) }, onClick = { adding = false; vm.addPage(doc.pages.size) }, modifier = Modifier.testTag("note_pages_add_blank"))
                                    DropdownMenuItem(text = { Text(stringResource(R.string.note_add_pdf_pages)) }, onClick = { adding = false; onAddPdf(doc.pages.size) })
                                }
                            }
                        },
                    )
                    TabRow(selectedTabIndex = if (bookmarksOnly) 1 else 0) {
                        Tab(selected = !bookmarksOnly, onClick = { bookmarksOnly = false }, text = { Text(stringResource(R.string.pdf_pages_all)) })
                        Tab(selected = bookmarksOnly, onClick = { bookmarksOnly = true }, text = { Text(stringResource(R.string.pdf_bookmarks_count, bookmarks)) }, modifier = Modifier.testTag("note_bookmarks_tab"))
                    }
                }
            },
        ) { padding ->
            Box(Modifier.fillMaxSize().padding(padding)) {
                if (bookmarksOnly && bookmarks == 0) {
                    Text(
                        stringResource(R.string.notes_none_here), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.align(Alignment.Center).padding(32.dp),
                    )
                } else {
                    Grid(vm, editor, bookmarksOnly, onGoTo)
                }
            }
        }
    }
}

@Composable
private fun Grid(vm: NoteViewModel, editor: InkEditor, bookmarksOnly: Boolean, onGoTo: (Int) -> Unit) {
    val doc = editor.doc
    val pages = doc.pages
    // The order shown while a page is dragged; it counts when the page is dropped.
    val order = remember(pages) { mutableStateListOf<InkPage>().apply { addAll(pages) } }
    val shown = if (bookmarksOnly) pages.filter { it.bookmarked } else order
    val grid = rememberLazyGridState()
    val scope = rememberCoroutineScope()
    var dragged by remember { mutableStateOf<String?>(null) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    var autoScroll by remember { mutableStateOf(0f) }

    fun itemAt(p: Offset): LazyGridItemInfo? = grid.layoutInfo.visibleItemsInfo.firstOrNull {
        p.x >= it.offset.x && p.x < it.offset.x + it.size.width && p.y >= it.offset.y && p.y < it.offset.y + it.size.height
    }
    // The places of the pages are counted from inside the space around them.
    val space = 12.dp
    val inside = with(LocalDensity.current) { Offset(space.toPx(), space.toPx()) }

    // "Undo" can also take back something that was written on a page: its picture is made again.
    val changes = remember(doc) { mutableStateMapOf<String, Int>() }
    DisposableEffect(doc) {
        val listener = { id: String? -> if (id != null) changes[id] = (changes[id] ?: 0) + 1 }
        doc.listen(listener)
        onDispose { doc.unlisten(listener) }
    }

    fun dragTo() {
        val key = dragged ?: return
        val me = grid.layoutInfo.visibleItemsInfo.firstOrNull { it.key == key } ?: return
        val center = Offset(me.offset.x + offset.x + me.size.width / 2f, me.offset.y + offset.y + me.size.height / 2f)
        val target = itemAt(center)?.takeIf { it.key != key } ?: return
        val from = order.indexOfFirst { it.id == key }
        val to = order.indexOfFirst { it.id == target.key }
        if (from < 0 || to < 0) return
        order.add(to, order.removeAt(from))
        // The page now takes the target's place in the layout; keep it under the finger.
        offset += Offset((me.offset.x - target.offset.x).toFloat(), (me.offset.y - target.offset.y).toFloat())
    }

    LaunchedEffect(autoScroll) {
        while (autoScroll != 0f) {
            grid.scrollBy(autoScroll)
            dragTo()
            delay(16)
        }
    }
    LaunchedEffect(Unit) { if (!bookmarksOnly && editor.currentPage in pages.indices) grid.scrollToItem(editor.currentPage) }

    val go = { id: String -> doc.indexOf(id).takeIf { it >= 0 }?.let(onGoTo); Unit }
    LazyVerticalGrid(
        columns = GridCells.Adaptive(112.dp),
        state = grid,
        contentPadding = PaddingValues(space),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
        modifier = Modifier.fillMaxSize()
            .pointerInput(pages, bookmarksOnly) { detectTapGestures { p -> (itemAt(p - inside)?.key as? String)?.let(go) } }
            .then(
                if (bookmarksOnly) Modifier
                else Modifier.pointerInput(order) {
                    detectDragGesturesAfterLongPress(
                        onDragStart = { p -> dragged = itemAt(p - inside)?.key as? String; offset = Offset.Zero },
                        onDrag = { change, amount ->
                            if (dragged == null) return@detectDragGesturesAfterLongPress
                            change.consume()
                            offset += amount
                            dragTo()
                            val edge = 56.dp.toPx()
                            autoScroll = if (change.position.y < edge) -12f else if (change.position.y > size.height - edge) 12f else 0f
                        },
                        onDragEnd = { autoScroll = 0f; dragged = null; vm.movePages(order.map { it.id }) },
                        onDragCancel = { autoScroll = 0f; dragged = null; order.clear(); order.addAll(pages) },
                    )
                },
            ),
    ) {
        itemsIndexed(shown, key = { _, p -> p.id }) { position, page ->
            val isDragged = dragged == page.id
            val number = if (bookmarksOnly) doc.indexOf(page.id) + 1 else position + 1
            Thumb(
                vm, page, changes[page.id] ?: 0, number, current = pages.getOrNull(editor.currentPage)?.id == page.id && !isDragged, last = pages.size == 1,
                onClick = { go(page.id) },
                onMove = if (bookmarksOnly) null else { by ->
                    val at = order.indexOfFirst { it.id == page.id }
                    val to = (at + by).coerceIn(0, order.lastIndex)
                    if (at >= 0 && to != at) vm.movePages(order.map { it.id }.toMutableList().apply { add(to, removeAt(at)) })
                },
                onDuplicate = { scope.launch { vm.duplicatePage(page.id) } },
                modifier = if (isDragged) Modifier.zIndex(1f).graphicsLayer { translationX = offset.x; translationY = offset.y; scaleX = 1.06f; scaleY = 1.06f } else Modifier.animateItem(),
            )
        }
    }
}

@Composable
private fun Thumb(
    vm: NoteViewModel,
    page: InkPage,
    version: Int,
    number: Int,
    current: Boolean,
    last: Boolean,
    onClick: () -> Unit,
    onMove: ((Int) -> Unit)?,
    onDuplicate: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val picture by produceState<Bitmap?>(null, page, version) {
        val items = vm.contents(page.id).orEmpty()
        value = withContext(Dispatchers.Default) { runCatching { InkRender.page(page, items, vm.files, 330) }.getOrNull() }
    }
    val scheme = MaterialTheme.colorScheme
    var menu by remember { mutableStateOf(false) }
    val label = stringResource(R.string.pdf_page_number, number)
    val description = if (page.bookmarked) label + ", " + stringResource(R.string.pdf_bookmarked) else label
    Column(modifier.testTag("note_thumb_$number"), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(page.width / page.height)
                .shadow(2.dp, RoundedCornerShape(6.dp))
                .clip(RoundedCornerShape(6.dp))
                .background(rgb(page.sheetColor()))
                .border(if (current) BorderStroke(2.dp, scheme.primary) else BorderStroke(1.dp, scheme.outlineVariant), RoundedCornerShape(6.dp))
                .semantics { contentDescription = description; onClick(label = null) { onClick(); true } },
        ) {
            picture?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.FillBounds) }
            if (page.bookmarked) Icon(Icons.Default.Bookmark, null, tint = scheme.primary, modifier = Modifier.align(Alignment.TopEnd).padding(end = 4.dp).size(22.dp))
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("$number", style = MaterialTheme.typography.labelMedium, color = if (current) scheme.primary else scheme.onSurfaceVariant, modifier = Modifier.padding(start = 12.dp))
            Box {
                IconButton(onClick = { menu = true }, modifier = Modifier.size(36.dp).testTag("note_thumb_menu_$number")) { Icon(Icons.Default.MoreVert, stringResource(R.string.action_more), Modifier.size(18.dp)) }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    fun pick(action: () -> Unit): () -> Unit = { menu = false; action() }
                    DropdownMenuItem(
                        text = { Text(stringResource(if (page.bookmarked) R.string.pdf_bookmark_remove else R.string.pdf_bookmark_add)) },
                        onClick = pick { vm.toggleBookmark(page.id) }, modifier = Modifier.testTag("note_thumb_bookmark"),
                    )
                    DropdownMenuItem(text = { Text(stringResource(R.string.tool_duplicate)) }, onClick = pick(onDuplicate), modifier = Modifier.testTag("note_thumb_duplicate"))
                    if (onMove != null && !last) {
                        DropdownMenuItem(text = { Text(stringResource(R.string.pdf_page_move_earlier)) }, onClick = pick { onMove(-1) })
                        DropdownMenuItem(text = { Text(stringResource(R.string.pdf_page_move_later)) }, onClick = pick { onMove(1) })
                    }
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.scan_delete_page), color = scheme.error) }, onClick = pick { vm.deletePage(page.id) },
                        modifier = Modifier.testTag("note_thumb_delete"),
                    )
                }
            }
        }
    }
}
