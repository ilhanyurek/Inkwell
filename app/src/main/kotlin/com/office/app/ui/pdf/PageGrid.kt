package com.office.app.ui.pdf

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
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.MoreVert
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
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
import kotlinx.coroutines.delay

/**
 * All pages as thumbnails: tap one to go there, touch and hold to drag it somewhere else. The second tab lists
 * the bookmarked pages.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PageGrid(vm: PdfViewerViewModel, current: Int, onGoTo: (Int) -> Unit, onDismiss: () -> Unit) {
    var bookmarksOnly by remember { mutableStateOf(false) }
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Scaffold(
            modifier = Modifier.fillMaxSize().testTag("pdf_page_grid"),
            topBar = {
                Column {
                    TopAppBar(
                        navigationIcon = { IconButton(onClick = onDismiss, modifier = Modifier.testTag("pdf_pages_close")) { Icon(Icons.Default.Close, stringResource(R.string.action_close)) } },
                        title = { Text(stringResource(R.string.pdf_pages)) },
                    )
                    TabRow(selectedTabIndex = if (bookmarksOnly) 1 else 0) {
                        Tab(selected = !bookmarksOnly, onClick = { bookmarksOnly = false }, text = { Text(stringResource(R.string.pdf_pages_all)) })
                        Tab(
                            selected = bookmarksOnly,
                            onClick = { bookmarksOnly = true },
                            text = { Text(stringResource(R.string.pdf_bookmarks_count, vm.bookmarks.size)) },
                            modifier = Modifier.testTag("pdf_bookmarks_tab"),
                        )
                    }
                }
            },
        ) { padding ->
            Box(Modifier.fillMaxSize().padding(padding)) {
                if (bookmarksOnly && vm.bookmarks.isEmpty()) {
                    Text(
                        stringResource(R.string.pdf_bookmarks_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.align(Alignment.Center).padding(32.dp),
                    )
                } else {
                    Pages(vm, current, bookmarksOnly, onGoTo)
                }
            }
        }
    }
}

@Composable
private fun Pages(vm: PdfViewerViewModel, current: Int, bookmarksOnly: Boolean, onGoTo: (Int) -> Unit) {
    val count = vm.pageSizes.size
    // The order shown while a page is dragged; written to the file when it is dropped.
    val order = remember(vm.version, count) { mutableStateListOf<Int>().apply { addAll(0 until count) } }
    val shown = if (bookmarksOnly) vm.bookmarks.filter { it < count } else order
    val gridState = rememberLazyGridState()
    var dragged by remember { mutableStateOf<Int?>(null) }
    var dragOffset by remember { mutableStateOf(Offset.Zero) }
    var autoScroll by remember { mutableStateOf(0f) }

    fun itemAt(p: Offset): LazyGridItemInfo? = gridState.layoutInfo.visibleItemsInfo.firstOrNull {
        p.x >= it.offset.x && p.x < it.offset.x + it.size.width && p.y >= it.offset.y && p.y < it.offset.y + it.size.height
    }
    // The places of the pages are counted from inside the space around them.
    val space = 12.dp
    val inside = with(LocalDensity.current) { Offset(space.toPx(), space.toPx()) }

    fun dragTo() {
        val key = dragged ?: return
        val me = gridState.layoutInfo.visibleItemsInfo.firstOrNull { it.key == key } ?: return
        val center = Offset(me.offset.x + dragOffset.x + me.size.width / 2f, me.offset.y + dragOffset.y + me.size.height / 2f)
        val target = itemAt(center)?.takeIf { it.key != key } ?: return
        val from = order.indexOf(key)
        val to = order.indexOf(target.key as Int)
        if (from < 0 || to < 0) return
        order.add(to, order.removeAt(from))
        // The page now takes the target's place in the layout; keep it under the finger.
        dragOffset += Offset((me.offset.x - target.offset.x).toFloat(), (me.offset.y - target.offset.y).toFloat())
    }

    LaunchedEffect(autoScroll) {
        while (autoScroll != 0f) {
            gridState.scrollBy(autoScroll)
            dragTo()
            delay(16)
        }
    }

    LaunchedEffect(Unit) { if (current in 0 until count) gridState.scrollToItem(current) }

    LazyVerticalGrid(
        columns = GridCells.Adaptive(112.dp),
        state = gridState,
        contentPadding = PaddingValues(space),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
        modifier = Modifier.fillMaxSize()
            .pointerInput(shown.toList()) { detectTapGestures { p -> (itemAt(p - inside)?.key as? Int)?.let(onGoTo) } }
            .then(
            if (bookmarksOnly) {
                Modifier
            } else {
                Modifier.pointerInput(count, order) {
                    detectDragGesturesAfterLongPress(
                        onDragStart = { p ->
                            dragged = itemAt(p - inside)?.key as? Int
                            dragOffset = Offset.Zero
                        },
                        onDrag = { change, amount ->
                            if (dragged == null) return@detectDragGesturesAfterLongPress
                            change.consume()
                            dragOffset += amount
                            dragTo()
                            val y = change.position.y
                            val edge = 56.dp.toPx()
                            autoScroll = when {
                                y < edge -> -12f
                                y > size.height - edge -> 12f
                                else -> 0f
                            }
                        },
                        onDragEnd = {
                            autoScroll = 0f
                            dragged = null
                            vm.movePages(order.toList())
                        },
                        onDragCancel = {
                            autoScroll = 0f
                            dragged = null
                            order.clear()
                            order.addAll(0 until count)
                        },
                    )
                }
            },
        ),
    ) {
        itemsIndexed(shown, key = { _, page -> page }) { position, page ->
            val isDragged = dragged == page
            PageThumb(
                vm = vm,
                page = page,
                number = if (bookmarksOnly) page + 1 else position + 1,
                current = page == current && !isDragged,
                bookmarked = page in vm.bookmarks,
                canMove = !bookmarksOnly,
                onClick = { onGoTo(page) },
                onMove = { by ->
                    val at = order.indexOf(page)
                    val to = (at + by).coerceIn(0, order.lastIndex)
                    if (at >= 0 && to != at) vm.movePages(order.toMutableList().apply { add(to, removeAt(at)) })
                },
                modifier = if (isDragged) {
                    Modifier
                        .zIndex(1f)
                        .graphicsLayer {
                            translationX = dragOffset.x
                            translationY = dragOffset.y
                            scaleX = 1.06f
                            scaleY = 1.06f
                        }
                } else {
                    Modifier.animateItem()
                },
            )
        }
    }
}

@Composable
private fun PageThumb(
    vm: PdfViewerViewModel,
    page: Int,
    number: Int,
    current: Boolean,
    bookmarked: Boolean,
    canMove: Boolean,
    onClick: () -> Unit,
    onMove: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val (pw, ph) = vm.pageSizes.getOrNull(page) ?: (612 to 792)
    val bitmap by produceState<Bitmap?>(null, page, vm.version) { value = vm.render(page, 320) }
    val scheme = MaterialTheme.colorScheme
    var menu by remember { mutableStateOf(false) }
    val label = stringResource(R.string.pdf_page_number, number)
    val description = if (bookmarked) label + ", " + stringResource(R.string.pdf_bookmarked) else label
    Column(modifier.testTag("pdf_thumb_$page"), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(pw.toFloat() / ph)
                .shadow(2.dp, RoundedCornerShape(6.dp))
                .clip(RoundedCornerShape(6.dp))
                .background(Color.White)
                .border(if (current) BorderStroke(2.dp, scheme.primary) else BorderStroke(1.dp, scheme.outlineVariant), RoundedCornerShape(6.dp))
                .semantics {
                    contentDescription = description
                    onClick(label = null) { onClick(); true }
                },
        ) {
            bitmap?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.FillBounds) }
            MarkLayer(page, vm.annotations, pw.toFloat(), emptyMap(), emptyList(), emptyList(), ink = vm.pen?.ahead?.get(page))
            if (bookmarked) {
                Icon(
                    Icons.Default.Bookmark,
                    null,
                    tint = scheme.primary,
                    modifier = Modifier.align(Alignment.TopEnd).padding(end = 4.dp).size(22.dp),
                )
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "$number",
                style = MaterialTheme.typography.labelMedium,
                color = if (current) scheme.primary else scheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 12.dp),
            )
            Box {
                IconButton(onClick = { menu = true }, modifier = Modifier.size(36.dp).testTag("pdf_thumb_menu_$page")) {
                    Icon(Icons.Default.MoreVert, stringResource(R.string.action_more), Modifier.size(18.dp))
                }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(
                        text = { Text(stringResource(if (bookmarked) R.string.pdf_bookmark_remove else R.string.pdf_bookmark_add)) },
                        onClick = { menu = false; vm.toggleBookmark(page) },
                    )
                    DropdownMenuItem(text = { Text(stringResource(R.string.pdf_rotate_page)) }, onClick = { menu = false; vm.rotate(page, 90) })
                    if (canMove) {
                        DropdownMenuItem(text = { Text(stringResource(R.string.pdf_page_move_earlier)) }, onClick = { menu = false; onMove(-1) })
                        DropdownMenuItem(text = { Text(stringResource(R.string.pdf_page_move_later)) }, onClick = { menu = false; onMove(1) })
                    }
                    if (vm.pageSizes.size > 1) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.pdf_delete_page), color = scheme.error) },
                            onClick = { menu = false; vm.deletePage(page) },
                        )
                    }
                }
            }
        }
    }
}
