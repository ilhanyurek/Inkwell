package com.office.app.ui.home

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.text.format.DateUtils
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.rounded.ViewList
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.CreateNewFolder
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SearchOff
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.material.icons.outlined.AddToDrive
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.office.app.AppContainer
import com.office.app.R
import androidx.compose.ui.graphics.vector.ImageVector
import com.office.app.data.DeviceDocuments
import com.office.app.data.GoogleDrive
import com.office.app.data.RecentFile
import com.office.app.ui.common.KindBadge
import com.office.app.ui.common.formatRelative
import com.office.app.ui.common.formatSize
import com.office.app.ui.design.CardRadius
import com.office.app.ui.design.SectionHeader
import com.office.app.ui.design.cardBorder
import com.office.app.ui.design.cardColor
import com.office.app.ui.theme.LocalKindColors
import com.office.core.FileKind
import kotlinx.coroutines.launch
import java.io.File
import java.text.Collator

/** The type tabs of the Files tab. */
enum class FilesFilter(val label: Int, val kinds: Set<FileKind>?) {
    ALL(R.string.filter_all, null),
    PDF(R.string.filter_pdf, setOf(FileKind.PDF)),
    DOCS(R.string.filter_documents, setOf(FileKind.DOCUMENT, FileKind.TEXT, FileKind.MARKDOWN)),
    SHEETS(R.string.filter_sheets, setOf(FileKind.SPREADSHEET, FileKind.CSV)),
    SLIDES(R.string.filter_slides, setOf(FileKind.PRESENTATION)),
}

/** How the Files tab orders its list; tapping a column heading picks one, tapping it again reverses it. */
enum class FilesSort(val label: Int, val newestFirst: Boolean) {
    NAME(R.string.files_col_name, false),
    SIZE(R.string.files_col_size, true),
    DATE(R.string.files_col_date, true),
}

/**
 * Every file the app knows, by type, with the user's folders above them. With "Find all documents" on, also
 * every document on the phone.
 */
@Composable
fun FilesTab(
    container: AppContainer,
    onOpen: (Uri) -> Unit,
    onOpenFolder: (Uri, String) -> Unit,
    onOpenFile: () -> Unit,
    onPrivate: () -> Unit = {},
    onDrive: () -> Unit = {},
    askFindFiles: Boolean = false,
    onAskHandled: () -> Unit = {},
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var filter by rememberSaveable { mutableStateOf(FilesFilter.ALL) }
    var grid by rememberSaveable { mutableStateOf(false) }
    var searching by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    var sort by rememberSaveable { mutableStateOf(FilesSort.DATE) }
    var descending by rememberSaveable { mutableStateOf(true) }
    var explain by rememberSaveable { mutableStateOf(false) }
    val recents by container.recents.files.collectAsStateWithLifecycle(initialValue = null)
    val folders by container.folders.folders.collectAsStateWithLifecycle(initialValue = emptyList())
    val access by container.deviceDocs.access.collectAsStateWithLifecycle()
    val deviceDocs by container.deviceDocs.documents.collectAsStateWithLifecycle()
    val settings by container.settings.settings.collectAsStateWithLifecycle(initialValue = null)
    val treeLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { tree ->
        if (tree != null) scope.launch { container.folders.add(tree) }
    }
    val requestAccess = rememberFindFilesRequest(container)
    val driveInstalled = remember { GoogleDrive.installed(context) }

    // Back in the app: files may have been downloaded, or the access changed in Android's settings.
    LifecycleResumeEffect(Unit) {
        val job = scope.launch { container.deviceDocs.refresh(minAgeMs = 10_000) }
        onPauseOrDispose { job.cancel() }
    }
    LaunchedEffect(askFindFiles) {
        if (askFindFiles) {
            if (!container.deviceDocs.hasAccess()) explain = true
            onAskHandled()
        }
    }

    // Files opened in Inkwell, then the other documents on the phone (the same file is listed once).
    val all = remember(recents, deviceDocs) {
        val opened = recents.orEmpty()
        val found = deviceDocs.orEmpty()
        if (found.isEmpty()) opened
        else {
            val known = opened.mapNotNullTo(HashSet()) { DeviceDocuments.pathOf(context, it.uri) }
            opened + found.filter { it.path !in known }.map { RecentFile(it.uri, it.name, it.kind, it.size, it.modified) }
        }
    }
    val collator = remember { Collator.getInstance() }
    val files = remember(all, filter, query, sort, descending) {
        val q = query.trim()
        val kinds = filter.kinds
        val shown = all.filter { f -> (kinds == null || f.kind in kinds) && (q.isEmpty() || f.name.contains(q, ignoreCase = true)) }
        val order: Comparator<RecentFile> = when (sort) {
            FilesSort.NAME -> compareBy(collator) { it.name }
            FilesSort.SIZE -> compareBy { it.size ?: -1L }
            FilesSort.DATE -> compareBy { it.lastOpened }
        }
        shown.sortedWith(if (descending) order.reversed() else order)
    }
    val onSort = { s: FilesSort ->
        if (s == sort) descending = !descending else { sort = s; descending = s.newestFirst }
    }
    val showCard = !access && settings?.findFilesHidden == false && query.isBlank()
    val searchingPhone = access && deviceDocs == null
    val filtered = query.isNotBlank() || filter != FilesFilter.ALL

    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().statusBarsPadding().padding(start = 20.dp, end = 8.dp, top = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(stringResource(R.string.home_title), style = MaterialTheme.typography.headlineMedium, modifier = Modifier.weight(1f))
            IconButton(onClick = { searching = !searching; if (!searching) query = "" }) {
                Icon(if (searching) Icons.Rounded.SearchOff else Icons.Rounded.Search, contentDescription = stringResource(R.string.action_search))
            }
            IconButton(onClick = { grid = !grid }) {
                Icon(
                    if (grid) Icons.AutoMirrored.Rounded.ViewList else Icons.Rounded.GridView,
                    contentDescription = stringResource(if (grid) R.string.home_list_view else R.string.home_grid_view),
                )
            }
        }
        if (searching) {
            SearchField(
                query = query,
                onQuery = { query = it },
                placeholder = stringResource(R.string.home_search_hint),
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 4.dp),
                tag = "files_search",
            )
        }
        UnderlineTabs(
            labels = FilesFilter.entries.map { stringResource(it.label) },
            selected = filter.ordinal,
            onSelect = { filter = FilesFilter.entries[it] },
            tags = FilesFilter.entries.map { "files_filter_${it.name.lowercase()}" },
        )
        if (searchingPhone) LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp).testTag("files_searching"))
        val card: @Composable (Modifier) -> Unit = { m ->
            FindFilesCard(
                onTurnOn = { explain = true },
                onNotNow = { scope.launch { container.settings.setFindFilesHidden(true) } },
                modifier = m,
            )
        }
        if (grid) {
            LazyVerticalGrid(
                columns = GridCells.Adaptive(150.dp),
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (showCard) item(key = "findFiles", span = { GridItemSpan(maxLineSpan) }) { card(Modifier.padding(top = 14.dp)) }
                item(key = "gridTop", span = { GridItemSpan(maxLineSpan) }) { Spacer(Modifier.height(4.dp)) }
                items(files, key = { "g" + it.uri }) { f -> ThumbCard(container, f, onOpen) }
                if (recents != null && files.isEmpty() && !searchingPhone) {
                    item(key = "none", span = { GridItemSpan(maxLineSpan) }) { NoFiles(filtered, access) }
                }
            }
            return@Column
        }
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
            if (showCard) item(key = "findFiles") { card(Modifier.padding(start = 16.dp, end = 16.dp, top = 14.dp)) }
            if (filter == FilesFilter.ALL && query.isBlank()) {
                item(key = "foldersHeader") {
                    SectionHeader(stringResource(R.string.home_folders)) {
                        TextButton(onClick = { treeLauncher.launch(null) }, modifier = Modifier.heightIn(min = 32.dp).testTag("folders_add")) {
                            Icon(Icons.Rounded.CreateNewFolder, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(stringResource(R.string.folders_add), style = MaterialTheme.typography.labelLarge)
                        }
                    }
                }
                if (folders.isEmpty()) {
                    item(key = "foldersEmpty") {
                        Text(
                            stringResource(R.string.folders_empty_body),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
                        )
                    }
                }
                items(folders, key = { "f$it" }) { uri ->
                    FolderLine(container, uri, onOpenFolder)
                }
                if (driveInstalled) item(key = "drive") { PlaceLine(Icons.Outlined.AddToDrive, GoogleDrive.NAME, stringResource(R.string.drive_desc), "files_drive", onDrive) }
                item(key = "private") { PlaceLine(Icons.Outlined.Lock, stringResource(R.string.private_files), stringResource(R.string.private_files_desc), "files_private", onPrivate) }
            }
            item(key = "columns") { ColumnHeader(sort, descending, onSort) }
            if (recents != null && files.isEmpty() && !searchingPhone) {
                item(key = "none") { NoFiles(filtered, access) }
            }
            items(files, key = { "r" + it.uri }) { f -> DenseFileRow(container, f, onOpen) }
        }
    }

    if (explain) {
        FindFilesSheet(
            onContinue = { explain = false; requestAccess() },
            onDismiss = { explain = false },
        )
    }
}

/** Text tabs with an accent underline under the chosen one. */
@Composable
fun UnderlineTabs(labels: List<String>, selected: Int, onSelect: (Int) -> Unit, tags: List<String> = emptyList()) {
    val line = MaterialTheme.colorScheme.outlineVariant
    val accent = MaterialTheme.colorScheme.primary
    Row(
        Modifier
            .fillMaxWidth()
            .drawBehind { drawLine(line, Offset(0f, size.height - 0.5.dp.toPx()), Offset(size.width, size.height - 0.5.dp.toPx()), 1.dp.toPx()) }
            .horizontalScroll(rememberScrollState())
            .padding(start = 16.dp, end = 16.dp, top = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        labels.forEachIndexed { i, label ->
            val isSel = i == selected
            Box(
                Modifier
                    .height(44.dp)
                    .clip(RoundedCornerShape(topStart = 8.dp, topEnd = 8.dp))
                    .selectable(selected = isSel, role = Role.Tab, onClick = { onSelect(i) })
                    .then(tags.getOrNull(i)?.let { Modifier.testTag(it) } ?: Modifier)
                    .drawBehind {
                        if (isSel) {
                            val y = size.height - 1.dp.toPx()
                            drawLine(accent, Offset(4.dp.toPx(), y), Offset(size.width - 4.dp.toPx(), y), 2.dp.toPx())
                        }
                    }
                    .padding(horizontal = 8.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    label,
                    style = MaterialTheme.typography.labelLarge,
                    color = if (isSel) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun ColumnHeader(sort: FilesSort, descending: Boolean, onSort: (FilesSort) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = 8.dp)) {
        SortHeading(FilesSort.NAME, sort, descending, onSort, Modifier.weight(1f), TextAlign.Start)
        SortHeading(FilesSort.SIZE, sort, descending, onSort, Modifier.widthIn(min = 68.dp), TextAlign.End)
        SortHeading(FilesSort.DATE, sort, descending, onSort, Modifier.widthIn(min = 64.dp), TextAlign.End)
    }
}

@Composable
private fun SortHeading(column: FilesSort, sort: FilesSort, descending: Boolean, onSort: (FilesSort) -> Unit, modifier: Modifier, align: TextAlign) {
    val active = column == sort
    val color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
    val label = stringResource(column.label)
    val sortLabel = stringResource(R.string.files_sort_by, label)
    Row(
        modifier
            .clip(RoundedCornerShape(8.dp))
            .clickable(onClickLabel = sortLabel, role = Role.Button) { onSort(column) }
            .heightIn(min = 36.dp)
            .padding(horizontal = 8.dp)
            .testTag("files_sort_${column.name.lowercase()}"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = if (align == TextAlign.End) Arrangement.End else Arrangement.Start,
    ) {
        Text(label, style = MaterialTheme.typography.bodySmall.copy(fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal), color = color)
        if (active) {
            Spacer(Modifier.width(2.dp))
            Icon(
                if (descending) Icons.Rounded.ArrowDownward else Icons.Rounded.ArrowUpward,
                contentDescription = null,
                tint = color,
                modifier = Modifier.size(12.dp),
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun DenseFileRow(container: AppContainer, file: RecentFile, onOpen: (Uri) -> Unit) {
    val context = LocalContext.current
    val divider = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f)
    val color = LocalKindColors.current.of(file.kind)
    val location = remember(file.uri) { fileLocation(context, file.uri) }
    FileMenuHost(container, file, onDevice = file.uri.scheme == "file") { openMenu, actions ->
        Row(
            Modifier
                .fillMaxWidth()
                .combinedClickable(onClick = { onOpen(file.uri) }, onLongClick = openMenu)
                .semantics { customActions = actions }
                .padding(horizontal = 20.dp)
                .heightIn(min = 52.dp)
                .rowDivider(divider)
                .padding(vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.size(width = 6.dp, height = 28.dp).background(color, RoundedCornerShape(3.dp)))
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        file.name,
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (file.pinned) {
                        Spacer(Modifier.width(4.dp))
                        Icon(Icons.Rounded.PushPin, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(12.dp))
                    }
                }
                if (location.isNotEmpty()) {
                    Text(location, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            Text(
                formatSize(context, file.size),
                style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.8f),
                textAlign = TextAlign.End,
                maxLines = 1,
                modifier = Modifier.widthIn(min = 68.dp),
            )
            Text(
                shortDate(context, file.lastOpened),
                style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.End,
                maxLines = 1,
                modifier = Modifier.widthIn(min = 64.dp),
            )
        }
    }
}

@Composable
private fun FolderLine(container: AppContainer, uri: Uri, onOpenFolder: (Uri, String) -> Unit) {
    val scope = rememberCoroutineScope()
    val name = remember(uri) { container.folders.displayName(uri) }
    var menu by remember { mutableStateOf(false) }
    val divider = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f)
    Row(
        Modifier
            .fillMaxWidth()
            .combinedClickableFolder(onClick = { onOpenFolder(uri, name) }, onLongClick = { menu = true })
            .padding(horizontal = 20.dp)
            .heightIn(min = 52.dp)
            .rowDivider(divider),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Outlined.Folder, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(22.dp))
        Spacer(Modifier.width(12.dp))
        Text(name, style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        Box {
            IconButton(onClick = { menu = true }) {
                Icon(Icons.Rounded.MoreVert, contentDescription = stringResource(R.string.action_more), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.action_remove_from_list)) },
                    onClick = { menu = false; scope.launch { container.folders.remove(uri) } },
                )
            }
        }
        Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.offset(x = 8.dp))
    }
}

/** A place with a page of its own, such as the private folder. */
@Composable
private fun PlaceLine(icon: ImageVector, title: String, desc: String, tag: String, onClick: () -> Unit) {
    val divider = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f)
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 20.dp)
            .heightIn(min = 52.dp)
            .rowDivider(divider)
            .testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(22.dp))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium))
            Text(desc, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.offset(x = 8.dp))
    }
}

@OptIn(ExperimentalFoundationApi::class)
private fun Modifier.combinedClickableFolder(onClick: () -> Unit, onLongClick: () -> Unit) =
    this.combinedClickable(onClick = onClick, onLongClick = onLongClick)

@Composable
private fun NoFiles(filtered: Boolean, onPhone: Boolean) {
    Text(
        stringResource(
            when {
                filtered -> R.string.home_no_matches
                onPhone -> R.string.files_none_found
                else -> R.string.home_empty_body
            },
        ),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 28.dp),
    )
}

@Composable
private fun ThumbCard(container: AppContainer, file: RecentFile, onOpen: (Uri) -> Unit) {
    val thumb by produceState<android.graphics.Bitmap?>(null, file.uri, file.lastOpened) { value = container.thumbnails.get(file) }
    Surface(
        onClick = { onOpen(file.uri) },
        shape = RoundedCornerShape(CardRadius),
        color = cardColor(),
        border = cardBorder(),
    ) {
        Column(Modifier.padding(8.dp)) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .aspectRatio(0.8f)
                    .clip(RoundedCornerShape(10.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant),
                contentAlignment = Alignment.Center,
            ) {
                val t = thumb
                if (t != null) {
                    // Slides are landscape: show them whole instead of cropping the sides off.
                    val landscape = t.width > t.height
                    Image(
                        t.asImageBitmap(),
                        contentDescription = null,
                        contentScale = if (landscape) ContentScale.Fit else ContentScale.Crop,
                        alignment = if (landscape) Alignment.Center else Alignment.TopCenter,
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    KindBadge(file.kind, size = 48.dp)
                }
                if (file.pinned) {
                    Icon(Icons.Rounded.PushPin, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.align(Alignment.TopEnd).padding(6.dp).size(16.dp))
                }
            }
            Row(Modifier.padding(start = 4.dp, end = 4.dp, top = 8.dp, bottom = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                KindLabel(file.kind, Modifier.width(40.dp), name = file.name)
                Column(Modifier.weight(1f)) {
                    Text(file.name, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(formatRelative(file.lastOpened), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                }
            }
        }
    }
}

/** Time today, otherwise the date without the year (with it for older years). */
fun shortDate(context: Context, time: Long): String {
    val now = System.currentTimeMillis()
    val flags = when {
        DateUtils.isToday(time) -> DateUtils.FORMAT_SHOW_TIME
        now - time < 300L * DateUtils.DAY_IN_MILLIS -> DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_NO_YEAR or DateUtils.FORMAT_ABBREV_MONTH
        else -> DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_NUMERIC_DATE
    }
    return DateUtils.formatDateTime(context, time, flags)
}

/** Where a file lives, for the second line of a file row: its folder, or the app that provides it. */
fun fileLocation(context: Context, uri: Uri): String = runCatching {
    when (uri.scheme) {
        "file" -> uri.path?.let { File(it).parentFile?.name }.orEmpty()
        "content" -> {
            val authority = uri.authority.orEmpty()
            if (GoogleDrive.isFrom(uri)) {
                GoogleDrive.NAME
            } else if (authority == "com.android.externalstorage.documents" && DocumentsContract.isDocumentUri(context, uri)) {
                // "primary:Download/Invoices/x.pdf" -> "Download/Invoices"
                DocumentsContract.getDocumentId(uri).substringAfter(':').substringBeforeLast('/', "")
            } else {
                val pm = context.packageManager
                pm.resolveContentProvider(authority, 0)?.loadLabel(pm)?.toString().orEmpty()
            }
        }
        else -> ""
    }
}.getOrDefault("")
