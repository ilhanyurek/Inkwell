package com.office.app.ui.home

import kotlinx.coroutines.flow.flowOf
import com.office.core.util.Finder
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.InsertDriveFile
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.outlined.AutoAwesomeMosaic
import androidx.compose.material.icons.outlined.Build
import androidx.compose.material.icons.outlined.DocumentScanner
import androidx.compose.material.icons.outlined.Draw
import androidx.compose.material.icons.outlined.AddToDrive
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.ManageSearch
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Tab
import androidx.compose.material.icons.outlined.TipsAndUpdates
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.office.app.AppContainer
import com.office.app.R
import com.office.app.data.Draft
import com.office.app.data.GoogleDrive
import com.office.app.data.Note
import com.office.app.data.RecentFile
import com.office.app.ui.common.KindBadge
import com.office.app.ui.common.badgeLabel
import com.office.app.ui.common.formatRelative
import com.office.app.ui.common.formatSize
import com.office.app.ui.common.shareUri
import com.office.app.ui.common.toast
import com.office.app.ui.drive.DriveMenuItem
import com.office.app.ui.drive.saveToDrive
import com.office.app.ui.design.CardDivider
import com.office.app.ui.design.CardGroup
import com.office.app.ui.design.CardRadius
import com.office.app.ui.design.IconTile
import com.office.app.ui.design.ListRow
import com.office.app.ui.design.PrimaryPillButton
import com.office.app.ui.design.SectionHeader
import com.office.app.ui.design.cardBorder
import com.office.app.ui.design.cardColor
import com.office.app.ui.notes.NewNoteSheet
import com.office.app.ui.notes.NotesPlace
import com.office.app.ui.notes.NotesTab
import com.office.app.ui.notes.rememberPdfNote
import com.office.app.ui.settings.SettingsScreen
import com.office.app.ui.theme.LocalKindColors
import com.office.app.ui.tools.ToolId
import com.office.app.ui.tools.ToolsTab
import com.office.core.FileKind
import kotlinx.coroutines.launch

/**
 * The main screen: Home, Files, Notes and Tools behind a bottom bar (a side rail on wide screens), with the create
 * button in the middle. Phones reach the settings from Home.
 */
@Composable
fun HomeScreen(
    container: AppContainer,
    onOpen: (Uri) -> Unit,
    onNew: (FileKind) -> Unit,
    onOpenDraft: (String) -> Unit = {},
    onOpenFolder: (Uri, String) -> Unit = { _, _ -> },
    onPrivate: () -> Unit = {},
    onDrive: () -> Unit = {},
    onTool: (ToolId) -> Unit = {},
    onOpenTabs: () -> Unit = {},
    onTour: () -> Unit = {},
    onTemplates: () -> Unit = {},
    onOpenNote: (String) -> Unit = {},
    requestedTab: ShellTab? = null,
    onTabRequestHandled: () -> Unit = {},
) {
    var tab by rememberSaveable { mutableStateOf(ShellTab.HOME) }
    var askFindFiles by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(requestedTab) {
        if (requestedTab != null) { tab = requestedTab; onTabRequestHandled() }
    }
    BackHandler(enabled = tab != ShellTab.HOME) { tab = ShellTab.HOME }
    // Back on the home screen after work went well: Google Play may ask for a rating (Play build only).
    val activity = androidx.compose.ui.platform.LocalContext.current as? android.app.Activity
    val locked by container.lock.locked.collectAsStateWithLifecycle()
    LaunchedEffect(locked) {
        if (!locked && activity != null) {
            kotlinx.coroutines.delay(1500)
            container.review.maybeAsk(activity)
        }
    }
    // Files deleted, renamed or closed off since last time leave the recent list before anyone taps them.
    LifecycleResumeEffect(Unit) {
        val job = container.appScope.launch { container.checkRecents() }
        onPauseOrDispose { job.cancel() }
    }
    var showCreate by rememberSaveable { mutableStateOf(false) }
    var newNote by rememberSaveable { mutableStateOf(false) }
    var notesPlace by rememberSaveable { mutableStateOf(NotesPlace.ALL) }
    // A new note belongs to the folder that is open.
    val noteFolder = if (tab == ShellTab.NOTES) NotesPlace.folder(notesPlace) else null
    // Whoever comes back from a new note finds it in the list.
    val openNewNote = { id: String -> if (tab != ShellTab.NOTES) { tab = ShellTab.NOTES; notesPlace = NotesPlace.ALL }; onOpenNote(id) }
    val pdfNote = rememberPdfNote(container, noteFolder, openNewNote)

    val openLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) onOpen(uri)
    }
    val openFile = { openLauncher.launch(FileKind.openableMimeTypes + "*/*") }

    val wide = LocalConfiguration.current.screenWidthDp >= 600
    val create = { if (tab == ShellTab.NOTES) newNote = true else showCreate = true }
    Surface(color = MaterialTheme.colorScheme.background, contentColor = MaterialTheme.colorScheme.onBackground) { Row(Modifier.fillMaxSize()) {
        if (wide) ShellRail(tab, onSelect = { tab = it }, onCreate = create)
        Column(Modifier.weight(1f).fillMaxSize()) {
            Box(
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    // Phones: the bottom bar keeps clear of the navigation bar. Wide screens: the content does.
                    .then(
                        if (wide) Modifier.windowInsetsPadding(WindowInsets.navigationBars.only(WindowInsetsSides.Bottom + WindowInsetsSides.End))
                        else Modifier.consumeWindowInsets(WindowInsets.navigationBars),
                    ),
            ) {
                when (tab) {
                    ShellTab.HOME -> HomeTab(
                        container = container,
                        onOpen = onOpen,
                        onNew = onNew,
                        onOpenDraft = onOpenDraft,
                        onTool = onTool,
                        onOpenTabs = onOpenTabs,
                        onTour = onTour,
                        onOpenFile = openFile,
                        onTab = { tab = it },
                        onFindFiles = { askFindFiles = true; tab = ShellTab.FILES },
                        onTemplates = onTemplates,
                        onNewNote = { newNote = true },
                        onOpenNote = onOpenNote,
                        onDrive = onDrive,
                    )
                    ShellTab.FILES -> FilesTab(
                        container = container,
                        onOpen = onOpen,
                        onOpenFolder = onOpenFolder,
                        onOpenFile = openFile,
                        onPrivate = onPrivate,
                        onDrive = onDrive,
                        askFindFiles = askFindFiles,
                        onAskHandled = { askFindFiles = false },
                    )
                    ShellTab.NOTES -> NotesTab(container, notesPlace, onPlace = { notesPlace = it }, onOpenNote = onOpenNote, onNew = { newNote = true }, onPdf = pdfNote)
                    ShellTab.TOOLS -> ToolsTab(onTool = onTool)
                    ShellTab.SETTINGS -> SettingsScreen(container = container, onBack = if (wide) null else ({ tab = ShellTab.HOME }), onTour = onTour)
                }
            }
            if (!wide) ShellBottomBar(tab, onSelect = { tab = it }, onCreate = create)
        }
    } }

    if (showCreate) {
        CreateSheet(
            onDismiss = { showCreate = false },
            onPick = { showCreate = false; onNew(it) },
            onScan = { showCreate = false; onTool(ToolId.SCAN) },
            onOpenFile = { showCreate = false; openFile() },
            onTemplates = { showCreate = false; onTemplates() },
            onNewNote = { showCreate = false; newNote = true },
        )
    }
    if (newNote) {
        NewNoteSheet(container, noteFolder, onDismiss = { newNote = false }, onCreated = { newNote = false; openNewNote(it) }, onPdf = { newNote = false; pdfNote() })
    }
}

@Composable
private fun HomeTab(
    container: AppContainer,
    onOpen: (Uri) -> Unit,
    onNew: (FileKind) -> Unit,
    onOpenDraft: (String) -> Unit,
    onTool: (ToolId) -> Unit,
    onOpenTabs: () -> Unit,
    onTour: () -> Unit,
    onOpenFile: () -> Unit,
    onTab: (ShellTab) -> Unit,
    onFindFiles: () -> Unit,
    onTemplates: () -> Unit,
    onNewNote: () -> Unit,
    onOpenNote: (String) -> Unit,
    onDrive: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val driveInstalled = remember { GoogleDrive.installed(context) }
    val recents by container.recents.files.collectAsStateWithLifecycle(initialValue = null)
    val allDrafts by container.drafts.drafts.collectAsStateWithLifecycle()
    // Private files are only named behind their own door.
    val drafts = remember(allDrafts) { allDrafts.filter { d -> d.uri == null || !container.privateFiles.isPrivate(d.uri) } }
    val notes by container.notes.notes.collectAsStateWithLifecycle()
    var query by rememberSaveable { mutableStateOf("") }

    val all = recents
    val openTabs = container.tabs.tabs
    val untitled = stringResource(R.string.untitled)
    val wide = LocalConfiguration.current.screenWidthDp >= 600
    val pinnedColumns = if (wide) 3 else 2
    // The search also looks into the notes and, where that is allowed, at the documents on the phone that were never opened here.
    val searchable by remember(query.isBlank()) { if (query.isBlank()) flowOf(null) else container.everyFile }.collectAsStateWithLifecycle(initialValue = null)
    LaunchedEffect(query.isBlank()) {
        if (query.isBlank()) return@LaunchedEffect
        launch { container.deviceDocs.refresh(minAgeMs = 60_000) }
        container.notes.load()
    }

    // On wide screens the content keeps a readable width in the middle.
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
    LazyColumn(Modifier.fillMaxHeight().widthIn(max = 840.dp), contentPadding = PaddingValues(bottom = 24.dp)) {
        item(key = "top") {
            Row(
                Modifier.fillMaxWidth().statusBarsPadding().padding(start = 20.dp, end = 8.dp, top = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Wordmark(Modifier.weight(1f))
                if (!wide) IconButton(onClick = { onTab(ShellTab.SETTINGS) }, modifier = Modifier.testTag(ShellTab.SETTINGS.tag)) {
                    Icon(Icons.Outlined.Settings, contentDescription = stringResource(R.string.settings_title))
                }
                HomeMenu(
                    onMerge = { onTool(ToolId.MERGE) },
                    onClearRecents = { scope.launch { container.recents.clear() } },
                    onTour = onTour,
                )
            }
        }
        item(key = "search") {
            SearchField(
                query = query,
                onQuery = { query = it },
                placeholder = stringResource(R.string.home_search_all),
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp),
            )
        }
        if (query.isNotBlank()) {
            item(key = "results") {
                SearchResults(
                    query = query.trim(),
                    files = searchable ?: all.orEmpty(),
                    notes = notes.orEmpty(),
                    onOpen = onOpen,
                    onOpenNote = onOpenNote,
                    onNewNote = onNewNote,
                    onTool = onTool,
                    onNew = onNew,
                    onOpenFile = onOpenFile,
                    onTab = onTab,
                    onTour = onTour,
                    onDrive = onDrive,
                )
            }
            return@LazyColumn
        }
        item(key = "quick") {
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, top = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                QuickAction(Icons.Outlined.DocumentScanner, stringResource(R.string.quick_scan), "quick_scan") { onTool(ToolId.SCAN) }
                QuickAction(Icons.Outlined.Draw, stringResource(R.string.note_handwritten), "quick_note") { onNewNote() }
                if (driveInstalled) QuickAction(Icons.Outlined.AddToDrive, GoogleDrive.NAME, "quick_drive") { onDrive() }
                QuickAction(Icons.Outlined.AutoAwesomeMosaic, stringResource(R.string.templates_title), "quick_templates") { onTemplates() }
                QuickAction(Icons.Outlined.ManageSearch, stringResource(R.string.quick_find_files), "quick_find") { onFindFiles() }
                QuickAction(Icons.Outlined.FolderOpen, stringResource(R.string.action_open_file), "quick_open") { onOpenFile() }
                QuickAction(Icons.Outlined.Build, stringResource(R.string.home_tools), "quick_tools") { onTab(ShellTab.TOOLS) }
            }
        }
        if (openTabs.isNotEmpty()) {
            item(key = "tabs") {
                OpenTabsCard(
                    openTabs.size,
                    openTabs.joinToString(", ") { container.tabs.title(it.id) ?: it.uri?.lastPathSegment?.substringAfterLast('/') ?: untitled },
                    onOpenTabs,
                )
            }
        }
        if (drafts.isNotEmpty()) {
            item(key = "draftsHeader") { SectionHeader(stringResource(R.string.home_drafts)) }
            items(drafts, key = { "d" + it.key }) { d ->
                DraftLine(d, onOpen = { onOpenDraft(d.key) }, onDiscard = { container.drafts.delete(d.key) })
            }
        }
        if (all == null) return@LazyColumn
        if (all.isEmpty() && drafts.isEmpty()) {
            item(key = "empty") { EmptyHome(onOpenFile = onOpenFile, onNew = { onNew(FileKind.DOCUMENT) }) }
            return@LazyColumn
        }
        val pinned = all.filter { it.pinned }
        val others = all.filterNot { it.pinned }
        if (pinned.isNotEmpty()) {
            item(key = "pinnedHeader") { SectionHeader(stringResource(R.string.home_pinned)) }
            items(pinned.chunked(pinnedColumns), key = { "p" + it.first().uri }) { row ->
                Row(Modifier.padding(horizontal = 16.dp, vertical = 5.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    row.forEach { f -> PinnedCard(container, f, onOpen, Modifier.weight(1f)) }
                    repeat(pinnedColumns - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
        if (others.isNotEmpty()) {
            item(key = "recentHeader") {
                SectionHeader(stringResource(R.string.home_recent)) {
                    TextButton(onClick = { onTab(ShellTab.FILES) }, modifier = Modifier.heightIn(min = 32.dp).testTag("home_all_files")) {
                        Text(stringResource(R.string.home_all_files), style = MaterialTheme.typography.labelLarge)
                    }
                }
            }
            items(others.take(RecentOnHome), key = { "r" + it.uri }) { f -> FileLine(container, f, onOpen) }
        }
    }
    }
}

/** How many unpinned recent files Home lists; the rest are on the Files tab. */
private const val RecentOnHome = 15

@Composable
private fun HomeMenu(onMerge: () -> Unit, onClearRecents: () -> Unit, onTour: () -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }, modifier = Modifier.testTag("home_menu")) {
            Icon(Icons.Rounded.MoreHoriz, contentDescription = stringResource(R.string.action_more))
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            DropdownMenuItem(text = { Text(stringResource(R.string.pdf_merge)) }, onClick = { open = false; onMerge() })
            DropdownMenuItem(text = { Text(stringResource(R.string.home_clear_recents)) }, onClick = { open = false; onClearRecents() })
            DropdownMenuItem(
                text = { Text(stringResource(R.string.settings_show_tour)) },
                onClick = { open = false; onTour() },
                modifier = Modifier.testTag("menu_tour"),
            )
        }
    }
}

/** The rounded search field of Home, Files and Tools. */
@Composable
fun SearchField(query: String, onQuery: (String) -> Unit, placeholder: String, modifier: Modifier = Modifier, tag: String = "search_field") {
    val focus = LocalFocusManager.current
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Row(
        modifier.fillMaxWidth().height(46.dp).outlinedField().padding(start = 12.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Rounded.Search, contentDescription = null, tint = muted, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(10.dp))
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
            if (query.isEmpty()) {
                Text(placeholder, style = MaterialTheme.typography.bodyLarge, color = muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            BasicTextField(
                value = query,
                onValueChange = onQuery,
                singleLine = true,
                textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface),
                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() }),
                modifier = Modifier.fillMaxWidth().testTag(tag),
            )
        }
        if (query.isNotEmpty()) {
            IconButton(onClick = { onQuery(""); focus.clearFocus() }) {
                Icon(Icons.Rounded.Close, contentDescription = stringResource(R.string.action_close), tint = muted)
            }
        } else {
            Spacer(Modifier.width(8.dp))
        }
    }
}

@Composable
private fun QuickAction(icon: ImageVector, label: String, tag: String, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(12.dp),
        color = cardColor(),
        border = cardBorder(),
        modifier = Modifier.heightIn(min = 40.dp).testTag(tag),
    ) {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(label, style = MaterialTheme.typography.labelLarge, maxLines = 1)
        }
    }
}

@Composable
private fun OpenTabsCard(count: Int, names: String, onClick: () -> Unit) {
    CardGroup(Modifier.padding(top = 14.dp)) {
        ListRow(
            title = stringResource(R.string.home_open_tabs, count),
            subtitle = names,
            subtitleMaxLines = 1,
            leading = { IconTile(Icons.Outlined.Tab, selected = true) },
            trailing = {
                Icon(
                    Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(end = 8.dp),
                )
            },
            onClick = onClick,
            modifier = Modifier.testTag("open_tabs"),
        )
    }
}

/** The file type as a short coloured word, as in the dense lists: the file's own extension when it has one. */
@Composable
fun KindLabel(kind: FileKind, modifier: Modifier = Modifier, name: String? = null) {
    val ext = name?.substringAfterLast('.', "")?.uppercase()?.takeIf { it.length in 2..4 && it.all(Char::isLetterOrDigit) }
    Text(
        ext ?: kind.badgeLabel(),
        color = LocalKindColors.current.of(kind),
        fontFamily = androidx.compose.ui.text.font.FontFamily.Default,
        fontWeight = FontWeight.Bold,
        fontSize = 11.sp,
        letterSpacing = 0.3.sp,
        maxLines = 1,
        modifier = modifier,
    )
}

/** Pin, share, rename and remove for a known file; [content] gets the call that opens the menu. */
@Composable
fun FileMenuHost(
    container: AppContainer,
    file: RecentFile,
    onDevice: Boolean = false,
    content: @Composable (openMenu: () -> Unit, actions: List<CustomAccessibilityAction>) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var menu by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    val pinLabel = stringResource(if (file.pinned) R.string.action_unpin else R.string.action_pin)
    val shareLabel = stringResource(R.string.action_share)
    val renameLabel = stringResource(R.string.action_rename)
    // Files found on the phone are not just entries of a list: they can be deleted instead.
    val removeLabel = stringResource(if (onDevice) R.string.action_delete else R.string.action_remove_from_list)
    val pin = { scope.launch { container.recents.setPinned(file, !file.pinned) }; Unit }
    val mime = FileKind.mimeOf(file.name) ?: file.kind.primaryMime
    // Other apps cannot read a Google document; they are given its copy, which may have to be fetched first.
    fun handOver(to: (Uri) -> Unit) {
        scope.launch {
            runCatching { container.files.toHandOver(file.uri) }.onSuccess(to).onFailure { toast(context, context.getString(R.string.error_cannot_open)) }
        }
    }
    val share = { handOver { shareUri(context, it, mime, shareLabel) } }
    val remove = { if (onDevice) deleting = true else scope.launch { container.recents.remove(file.uri) }; Unit }
    val actions = listOf(
        CustomAccessibilityAction(pinLabel) { pin(); true },
        CustomAccessibilityAction(shareLabel) { share(); true },
        CustomAccessibilityAction(renameLabel) { renaming = true; true },
        CustomAccessibilityAction(removeLabel) { remove(); true },
    )
    Box {
        content({ menu = true }, actions)
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            DropdownMenuItem(text = { Text(pinLabel) }, onClick = { menu = false; pin() })
            DropdownMenuItem(text = { Text(shareLabel) }, onClick = { menu = false; share() })
            if (!GoogleDrive.isFrom(file.uri)) DriveMenuItem { menu = false; handOver { saveToDrive(context, listOf(it), mime) } }
            DropdownMenuItem(text = { Text(renameLabel) }, onClick = { menu = false; renaming = true })
            DropdownMenuItem(
                text = { Text(removeLabel, color = if (onDevice) MaterialTheme.colorScheme.error else androidx.compose.ui.graphics.Color.Unspecified) },
                onClick = { menu = false; remove() },
                modifier = Modifier.testTag(if (onDevice) "file_delete" else "file_remove"),
            )
        }
    }
    if (renaming) {
        com.office.app.ui.folders.NameDialog(
            title = renameLabel,
            initial = file.name,
            onDismiss = { renaming = false },
            onConfirm = { name ->
                renaming = false
                scope.launch { com.office.app.ui.folders.renameFile(context, container, file.uri, file.name, name) }
            },
        )
    }
    if (deleting) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { deleting = false },
            title = { Text(stringResource(R.string.delete_confirm_title)) },
            text = { Text(stringResource(R.string.delete_confirm_message, file.name)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        deleting = false
                        scope.launch {
                            if (container.folders.delete(file.uri)) { container.recents.remove(file.uri); container.tabs.deleted(file.uri) }
                            else toast(context, context.getString(R.string.folder_action_failed))
                        }
                    },
                    modifier = Modifier.testTag("delete_confirm"),
                ) { Text(stringResource(R.string.action_delete), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { deleting = false }) { Text(stringResource(R.string.action_cancel)) } },
        )
    }
}

/** One dense row of Home's recent list: type, name, time. Long press opens the file menu. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun FileLine(container: AppContainer, file: RecentFile, onOpen: (Uri) -> Unit) {
    val divider = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f)
    FileMenuHost(container, file) { openMenu, actions ->
        Row(
            Modifier
                .fillMaxWidth()
                .combinedClickable(onClick = { onOpen(file.uri) }, onLongClick = openMenu)
                .semantics { customActions = actions }
                .padding(horizontal = 16.dp)
                .heightIn(min = 52.dp)
                .rowDivider(divider)
                .padding(start = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            KindLabel(file.kind, Modifier.width(44.dp), name = file.name)
            Text(
                file.name,
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(12.dp))
            Text(
                formatRelative(file.lastOpened),
                style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
            )
            IconButton(onClick = openMenu, modifier = Modifier.size(36.dp)) {
                Icon(
                    Icons.Rounded.MoreVert,
                    contentDescription = stringResource(R.string.action_more),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PinnedCard(container: AppContainer, file: RecentFile, onOpen: (Uri) -> Unit, modifier: Modifier) {
    val context = LocalContext.current
    val meta = listOf(formatRelative(file.lastOpened), formatSize(context, file.size)).filter { it.isNotEmpty() }.joinToString(" · ")
    Box(modifier) {
        FileMenuHost(container, file) { openMenu, actions ->
            Column(
                Modifier
                    .fillMaxWidth()
                    .outlinedField(14)
                    .combinedClickable(onClick = { onOpen(file.uri) }, onLongClick = openMenu)
                    .semantics { customActions = actions }
                    .padding(12.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    KindLabel(file.kind, Modifier.weight(1f), name = file.name)
                    Icon(Icons.Rounded.PushPin, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(14.dp))
                }
                Spacer(Modifier.height(6.dp))
                Text(file.name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.height(2.dp))
                Text(meta, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
private fun DraftLine(draft: Draft, onOpen: () -> Unit, onDiscard: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    var discarding by remember { mutableStateOf(false) }
    // A new document that nobody has named yet.
    val name = if (draft.uri == null && draft.name.startsWith("Untitled.")) stringResource(R.string.untitled) else draft.name
    val divider = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f)
    Row(
        Modifier
            .fillMaxWidth()
            .combinedClickableCompat(onOpen) { menu = true }
            .padding(horizontal = 16.dp)
            .heightIn(min = 56.dp)
            .rowDivider(divider)
            .padding(start = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        KindLabel(draft.kind, Modifier.width(44.dp), name = draft.name)
        Column(Modifier.weight(1f)) {
            Text(name, style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                stringResource(R.string.draft_unsaved, formatRelative(draft.savedAt)),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary,
                maxLines = 1,
            )
        }
        Box {
            IconButton(onClick = { menu = true }, modifier = Modifier.testTag("draft_menu")) {
                Icon(Icons.Rounded.MoreVert, contentDescription = stringResource(R.string.action_more), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.draft_discard)) },
                    onClick = { menu = false; discarding = true },
                    modifier = Modifier.testTag("draft_discard"),
                )
            }
        }
    }
    if (discarding) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { discarding = false },
            title = { Text(stringResource(R.string.draft_discard_title)) },
            text = { Text(stringResource(R.string.draft_discard_body, name)) },
            confirmButton = {
                TextButton(onClick = { discarding = false; onDiscard() }, modifier = Modifier.testTag("draft_discard_confirm")) {
                    Text(stringResource(R.string.draft_discard), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = { discarding = false }) { Text(stringResource(R.string.action_cancel)) } },
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
private fun Modifier.combinedClickableCompat(onClick: () -> Unit, onLongClick: () -> Unit) =
    this.combinedClickable(onClick = onClick, onLongClick = onLongClick)

@Composable
private fun EmptyHome(onOpenFile: () -> Unit, onNew: () -> Unit) {
    Column(
        Modifier
            .padding(start = 16.dp, end = 16.dp, top = 20.dp)
            .fillMaxWidth()
            .outlinedField(CardRadius.value.toInt())
            .padding(horizontal = 24.dp, vertical = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        IconTile(Icons.AutoMirrored.Outlined.InsertDriveFile, size = 56.dp, selected = true)
        Spacer(Modifier.height(18.dp))
        Text(stringResource(R.string.home_empty_title), style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
        Spacer(Modifier.height(6.dp))
        Text(
            stringResource(R.string.home_empty_body),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(20.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            PrimaryPillButton(text = stringResource(R.string.action_open_file), icon = Icons.Outlined.FolderOpen, onClick = onOpenFile)
            OutlinedButton(onClick = onNew, shape = RoundedCornerShape(14.dp), modifier = Modifier.heightIn(min = 50.dp)) {
                Text(stringResource(R.string.action_new))
            }
        }
    }
}

/** Files, tools and actions whose names contain the query. */
@Composable
private fun SearchResults(
    query: String,
    files: List<RecentFile>,
    notes: List<Note>,
    onOpen: (Uri) -> Unit,
    onOpenNote: (String) -> Unit,
    onNewNote: () -> Unit,
    onTool: (ToolId) -> Unit,
    onNew: (FileKind) -> Unit,
    onOpenFile: () -> Unit,
    onTab: (ShellTab) -> Unit,
    onTour: () -> Unit,
    onDrive: () -> Unit,
) {
    val context = LocalContext.current
    val found = remember(query) { Finder.search(query) }
    fun String.hit() = found(this)
    val fileHits = remember(query, files) { files.asSequence().filter { found(it.name) }.take(20).toList() }
    val noteHits = remember(query, notes) { notes.filter { it.trashed == null && found(it.words) }.sortedByDescending { it.modified }.take(10) }
    val toolHits = ToolId.entries.filter { context.getString(it.title).hit() || context.getString(it.desc).hit() }
    val newTitle = stringResource(R.string.new_title)
    val creates = listOf(
        FileKind.DOCUMENT to R.string.new_document,
        FileKind.SPREADSHEET to R.string.new_sheet,
        FileKind.PRESENTATION to R.string.new_presentation,
        FileKind.MARKDOWN to R.string.new_note,
        FileKind.TEXT to R.string.new_text,
        FileKind.CSV to R.string.new_csv,
    ).filter { (_, s) -> context.getString(s).hit() || newTitle.hit() }
    data class Action(val title: String, val icon: ImageVector, val run: () -> Unit)
    val actions = listOf(
        Action(context.getString(R.string.note_handwritten), Icons.Outlined.Draw, onNewNote),
        Action(context.getString(R.string.action_open_file), Icons.Outlined.FolderOpen, onOpenFile),
        Action(GoogleDrive.NAME, Icons.Outlined.AddToDrive, onDrive),
        Action(context.getString(R.string.settings_title), Icons.Outlined.Settings) { onTab(ShellTab.SETTINGS) },
        Action(context.getString(R.string.settings_show_tour), Icons.Outlined.TipsAndUpdates, onTour),
    ).filter { it.title.hit() }

    Column(Modifier.padding(top = 4.dp).testTag("search_results")) {
        if (fileHits.isEmpty() && noteHits.isEmpty() && toolHits.isEmpty() && creates.isEmpty() && actions.isEmpty()) {
            Text(
                stringResource(R.string.home_no_matches),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 24.dp),
            )
            return@Column
        }
        if (fileHits.isNotEmpty()) {
            SectionHeader(stringResource(R.string.home_title))
            CardGroup {
                fileHits.forEachIndexed { i, f ->
                    if (i > 0) CardDivider()
                    ListRow(
                        title = f.name,
                        subtitle = formatRelative(f.lastOpened),
                        leading = { KindBadge(f.kind, size = 36.dp) },
                        onClick = { onOpen(f.uri) },
                    )
                }
            }
        }
        if (noteHits.isNotEmpty()) {
            SectionHeader(stringResource(R.string.notes_title))
            CardGroup {
                noteHits.forEachIndexed { i, n ->
                    if (i > 0) CardDivider()
                    ListRow(
                        title = n.title.ifBlank { stringResource(R.string.untitled) },
                        subtitle = formatRelative(n.modified),
                        leading = { IconTile(Icons.Outlined.Draw) },
                        onClick = { onOpenNote(n.id) },
                        modifier = Modifier.testTag("search_note"),
                    )
                }
            }
        }
        if (toolHits.isNotEmpty()) {
            SectionHeader(stringResource(R.string.home_tools))
            CardGroup {
                toolHits.forEachIndexed { i, t ->
                    if (i > 0) CardDivider()
                    ListRow(
                        title = stringResource(t.title),
                        subtitle = stringResource(t.desc),
                        leading = { IconTile(t.icon) },
                        onClick = { onTool(t) },
                        modifier = Modifier.testTag("search_tool_${t.name}"),
                    )
                }
            }
        }
        if (creates.isNotEmpty() || actions.isNotEmpty()) {
            SectionHeader(stringResource(R.string.search_section_actions))
            CardGroup {
                creates.forEachIndexed { i, (kind, s) ->
                    if (i > 0) CardDivider()
                    ListRow(title = stringResource(s), subtitle = newTitle, leading = { KindBadge(kind, size = 36.dp) }, onClick = { onNew(kind) })
                }
                actions.forEachIndexed { i, a ->
                    if (i > 0 || creates.isNotEmpty()) CardDivider()
                    ListRow(title = a.title, leading = { IconTile(a.icon) }, onClick = a.run)
                }
            }
        }
    }
}

/** The create sheet behind the + button. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CreateSheet(onDismiss: () -> Unit, onPick: (FileKind) -> Unit, onScan: () -> Unit, onOpenFile: () -> Unit, onTemplates: () -> Unit, onNewNote: () -> Unit) {
    val state = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = state,
        containerColor = MaterialTheme.colorScheme.background,
    ) {
        Column(Modifier.verticalScroll(rememberScrollState()).navigationBarsPadding().padding(bottom = 16.dp)) {
            Text(
                stringResource(R.string.new_title),
                style = MaterialTheme.typography.headlineSmall,
                modifier = Modifier.padding(start = 20.dp, end = 20.dp, bottom = 12.dp),
            )
            Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                CreateTile(FileKind.DOCUMENT, R.string.new_document, R.string.new_document_desc, onPick, Modifier.weight(1f))
                CreateTile(FileKind.SPREADSHEET, R.string.new_sheet, R.string.new_sheet_desc, onPick, Modifier.weight(1f))
                CreateTile(FileKind.PRESENTATION, R.string.new_presentation, R.string.new_presentation_desc, onPick, Modifier.weight(1f))
            }
            Spacer(Modifier.height(12.dp))
            CardGroup {
                ListRow(
                    title = stringResource(R.string.new_from_template),
                    subtitle = stringResource(R.string.new_from_template_desc),
                    leading = { IconTile(Icons.Outlined.AutoAwesomeMosaic) },
                    onClick = onTemplates,
                    modifier = Modifier.testTag("create_template"),
                )
                CardDivider()
                ListRow(
                    title = stringResource(R.string.note_handwritten),
                    subtitle = stringResource(R.string.notes_new_desc),
                    leading = { IconTile(Icons.Outlined.Draw) },
                    onClick = onNewNote,
                    modifier = Modifier.testTag("create_note"),
                )
            }
            Spacer(Modifier.height(12.dp))
            CardGroup {
                CreateRow(FileKind.MARKDOWN, R.string.new_note, R.string.new_note_desc, onPick)
                CardDivider()
                CreateRow(FileKind.TEXT, R.string.new_text, R.string.new_text_desc, onPick)
                CardDivider()
                CreateRow(FileKind.CSV, R.string.new_csv, R.string.new_csv_desc, onPick)
            }
            Spacer(Modifier.height(12.dp))
            CardGroup {
                ListRow(
                    title = stringResource(R.string.tool_scan),
                    subtitle = stringResource(R.string.tool_scan_desc),
                    leading = { IconTile(Icons.Outlined.DocumentScanner) },
                    onClick = onScan,
                    modifier = Modifier.testTag("create_scan"),
                )
                CardDivider()
                ListRow(
                    title = stringResource(R.string.action_open_file),
                    leading = { IconTile(Icons.Outlined.FolderOpen) },
                    onClick = onOpenFile,
                )
            }
        }
    }
}

@Composable
private fun CreateTile(kind: FileKind, title: Int, desc: Int, onPick: (FileKind) -> Unit, modifier: Modifier) {
    Surface(
        onClick = { onPick(kind) },
        shape = RoundedCornerShape(CardRadius),
        color = cardColor(),
        border = cardBorder(),
        modifier = modifier,
    ) {
        Column(Modifier.padding(12.dp)) {
            KindBadge(kind, size = 40.dp)
            Spacer(Modifier.height(10.dp))
            Text(stringResource(title), style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(
                stringResource(desc),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun CreateRow(kind: FileKind, title: Int, desc: Int, onPick: (FileKind) -> Unit) {
    ListRow(
        title = stringResource(title),
        subtitle = stringResource(desc),
        leading = { KindBadge(kind, size = 36.dp) },
        onClick = { onPick(kind) },
    )
}
