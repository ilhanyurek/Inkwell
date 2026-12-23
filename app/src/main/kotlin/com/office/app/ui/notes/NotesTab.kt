package com.office.app.ui.notes

import com.office.core.util.Finder
import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Draw
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SearchOff
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.office.app.AppContainer
import com.office.app.R
import com.office.app.ui.drive.saveToDrive
import com.office.app.data.GoogleDrive
import com.office.app.data.LockedPdfException
import com.office.app.data.Note
import com.office.app.data.NoteFolder
import com.office.app.data.NoteStore
import com.office.app.ui.common.formatRelative
import com.office.app.ui.common.shareUri
import com.office.app.ui.common.toast
import com.office.app.ui.design.IconTile
import com.office.app.ui.design.PillChip
import com.office.app.ui.design.PrimaryPillButton
import com.office.app.ui.design.cardBorder
import com.office.app.ui.design.cardColor
import com.office.app.ui.home.SearchField
import com.office.app.ui.ink.ChoiceLine
import com.office.app.ui.ink.InkIcons
import com.office.app.ui.ink.NoteOrder
import com.office.app.ui.ink.rgb
import com.office.app.ui.ink.sheetColor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.Collator
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** The part of the notes that is on show: one of these or the id of a folder. */
object NotesPlace {
    const val ALL = "all"
    const val FAVOURITES = "favourites"
    const val TRASH = "trash"

    fun folder(place: String): String? = place.takeIf { it != ALL && it != FAVOURITES && it != TRASH }
}

/** Handwritten notes: covers of the notes, sorted into folders, with search, favourites, a trash and backups. */
@Composable
fun NotesTab(container: AppContainer, place: String, onPlace: (String) -> Unit, onOpenNote: (String) -> Unit, onNew: () -> Unit, onPdf: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val store = container.notes
    val settings = container.ink
    val order = settings.prefs.order
    val notes by store.notes.collectAsStateWithLifecycle()
    val folders by store.folders.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { store.load() }

    var searching by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    val folder = folders.firstOrNull { it.id == place }
    val trash = place == NotesPlace.TRASH
    // The folder was deleted.
    LaunchedEffect(place, folders, notes != null) { if (notes != null && NotesPlace.folder(place) != null && folder == null) onPlace(NotesPlace.ALL) }
    BackHandler(enabled = place != NotesPlace.ALL || searching) {
        if (searching) { searching = false; query = "" } else onPlace(NotesPlace.ALL)
    }

    val collator = remember { Collator.getInstance() }
    val shown = remember(notes, place, query, order) {
        val found = Finder.search(query)
        val by: Comparator<Note> = when (order) {
            NoteOrder.CHANGED -> compareByDescending { it.modified }
            NoteOrder.CREATED -> compareByDescending { it.created }
            // Notes without a name come last, the newest first.
            NoteOrder.NAME -> compareBy<Note> { it.title.isBlank() }.thenBy(collator) { it.title }.thenByDescending { it.modified }
        }
        notes.orEmpty().filter { n ->
            (n.trashed != null) == trash && (query.isBlank() || found(n.words)) && when (place) {
                NotesPlace.ALL, NotesPlace.TRASH -> true
                NotesPlace.FAVOURITES -> n.favourite
                else -> n.folder == place
            }
        }.sortedWith(if (trash) compareByDescending { it.trashed ?: 0L } else by)
    }
    val anyNote = notes.orEmpty().any { it.trashed == null }

    var newFolder by remember { mutableStateOf<((NoteFolder) -> Unit)?>(null) }
    var renamingFolder by remember { mutableStateOf(false) }
    var deletingFolder by remember { mutableStateOf(false) }
    var emptying by remember { mutableStateOf(false) }
    var waiting by remember { mutableStateOf(false) }

    fun failed() = toast(context, context.getString(R.string.note_export_failed))
    /** Runs one job at a time, with a message when it does not work. */
    fun work(wait: Boolean = true, job: suspend () -> Unit) {
        if (waiting) return
        waiting = wait
        scope.launch {
            try { job() } catch (e: CancellationException) { throw e } catch (_: Exception) { failed() } catch (_: OutOfMemoryError) { failed() } finally { waiting = false }
        }
    }

    val backup = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        if (uri != null) work {
            val whole = container.files.exportFile("backup-${System.nanoTime()}.zip")
            val count = try {
                container.files.filling(uri) { whole.outputStream().use { store.backup(it) }.also { container.files.writeFile(uri, whole) } }
            } finally {
                whole.delete()
            }
            toast(context, context.resources.getQuantityString(R.plurals.notes_backup_done, count, count))
        }
    }
    val restore = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) work {
            val count = withContext(Dispatchers.IO) { container.files.openInput(uri).use { store.restore(it) } }
            toast(
                context,
                when (count) {
                    null -> context.getString(R.string.notes_restore_failed)
                    0 -> context.getString(R.string.notes_restore_nothing)
                    else -> context.resources.getQuantityString(R.plurals.notes_restore_done, count, count)
                },
            )
        }
    }

    Column(Modifier.fillMaxSize().testTag("notes_tab")) {
        Row(Modifier.fillMaxWidth().statusBarsPadding().padding(start = 20.dp, end = 8.dp, top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.notes_title), style = MaterialTheme.typography.headlineMedium, modifier = Modifier.weight(1f))
            IconButton(onClick = { searching = !searching; if (!searching) query = "" }, modifier = Modifier.testTag("notes_search_button")) {
                Icon(if (searching) Icons.Rounded.SearchOff else Icons.Rounded.Search, contentDescription = stringResource(R.string.action_search))
            }
            SortMenu(order) { settings.update { copy(order = it) } }
            Box {
                var open by remember { mutableStateOf(false) }
                IconButton(onClick = { open = true }, modifier = Modifier.testTag("notes_menu")) { Icon(Icons.Rounded.MoreVert, contentDescription = stringResource(R.string.action_more)) }
                DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.notes_backup)) }, enabled = anyNote,
                        onClick = { open = false; launchOr(context) { backup.launch("Inkwell-notes-${SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())}.zip") } },
                    )
                    DropdownMenuItem(text = { Text(stringResource(R.string.notes_restore_backup)) }, onClick = { open = false; launchOr(context) { restore.launch(arrayOf("application/zip", "application/octet-stream")) } })
                    HorizontalDivider()
                    DropdownMenuItem(text = { Text(stringResource(R.string.notes_trash)) }, onClick = { open = false; onPlace(NotesPlace.TRASH) }, modifier = Modifier.testTag("notes_menu_trash"))
                }
            }
        }
        if (searching) SearchField(
            query, { query = it }, stringResource(R.string.notes_search), tag = "notes_search",
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 4.dp),
        )
        if (notes == null) return@Column
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PillChip(stringResource(R.string.filter_all), place == NotesPlace.ALL, { onPlace(NotesPlace.ALL) }, Modifier.testTag("notes_all"))
            PillChip(stringResource(R.string.notes_favourites), place == NotesPlace.FAVOURITES, { onPlace(NotesPlace.FAVOURITES) }, Modifier.testTag("notes_favourites"))
            folders.sortedWith(compareBy(collator) { it.name }).forEach { f -> PillChip(f.name, place == f.id, { onPlace(f.id) }, icon = NoteIcons.Folder) }
            // Only while it is open: it is a place to look into, not one to work in.
            if (trash) PillChip(stringResource(R.string.notes_trash), true, {}, icon = InkIcons.Trash)
            PillChip(stringResource(R.string.folder_new), false, { newFolder = { onPlace(it.id) } }, Modifier.testTag("notes_new_folder"), icon = NoteIcons.NewFolder)
        }

        LazyVerticalGrid(
            columns = GridCells.Adaptive(150.dp),
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 24.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            if (folder != null) item(key = "folder", span = { GridItemSpan(maxLineSpan) }) {
                FolderLine(folder.name, shown.size, onRename = { renamingFolder = true }, onDelete = { deletingFolder = true })
            }
            if (trash) item(key = "trash", span = { GridItemSpan(maxLineSpan) }) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        stringResource(R.string.notes_trash_desc, NoteStore.TRASH_DAYS), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f).padding(horizontal = 4.dp, vertical = 8.dp),
                    )
                    if (shown.isNotEmpty()) TextButton(onClick = { emptying = true }, modifier = Modifier.testTag("notes_trash_empty")) { Text(stringResource(R.string.notes_trash_empty)) }
                }
            }
            if (!anyNote && place == NotesPlace.ALL && query.isBlank()) {
                item(key = "empty", span = { GridItemSpan(maxLineSpan) }) { EmptyNotes(onNew, onPdf) }
                return@LazyVerticalGrid
            }
            if (query.isBlank() && (place == NotesPlace.ALL || folder != null)) item(key = "new") { NewTile(onNew) }
            items(shown, key = { it.id }) { note ->
                NoteTile(container, note, folders, onOpen = { onOpenNote(note.id) }, onNewFolder = { then -> newFolder = then }, work = ::work, modifier = Modifier.animateItem())
            }
            if (shown.isEmpty() && folder == null) item(key = "none", span = { GridItemSpan(maxLineSpan) }) {
                Text(
                    stringResource(if (query.isBlank()) R.string.notes_none_here else R.string.home_no_matches), style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center, modifier = Modifier.padding(32.dp),
                )
            }
        }
    }

    newFolder?.let { then ->
        NoteNameDialog(stringResource(R.string.folder_new), "", needed = true, onDismiss = { newFolder = null }) { name ->
            newFolder = null
            work(wait = false) { then(store.addFolder(name)) }
        }
    }
    if (renamingFolder && folder != null) NoteNameDialog(stringResource(R.string.action_rename), folder.name, needed = true, onDismiss = { renamingFolder = false }) { name ->
        renamingFolder = false
        work(wait = false) { store.renameFolder(folder.id, name) }
    }
    if (deletingFolder && folder != null) Confirm(
        stringResource(R.string.notes_folder_delete), folder.name + "\n\n" + stringResource(R.string.notes_folder_delete_desc), stringResource(R.string.action_delete), { deletingFolder = false },
    ) { onPlace(NotesPlace.ALL); work(wait = false) { store.deleteFolder(folder.id) } }
    if (emptying) Confirm(stringResource(R.string.notes_trash_empty), stringResource(R.string.notes_trash_empty_confirm), stringResource(R.string.notes_delete_forever), { emptying = false }) { work { store.emptyTrash() } }
    if (waiting) WaitDialog()
}

private inline fun launchOr(context: android.content.Context, launch: () -> Unit) {
    runCatching(launch).onFailure { toast(context, context.getString(R.string.error_no_app)) }
}

@Composable
private fun SortMenu(order: NoteOrder, onPick: (NoteOrder) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }, modifier = Modifier.testTag("notes_sort")) {
            Icon(NoteIcons.Sort, contentDescription = stringResource(R.string.files_sort_by, stringResource(order.label)))
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            NoteOrder.entries.forEach { o ->
                DropdownMenuItem(
                    text = { Text(stringResource(o.label)) }, onClick = { open = false; onPick(o) }, modifier = Modifier.testTag("notes_sort_${o.name.lowercase()}"),
                    trailingIcon = if (o == order) { { Icon(Icons.Rounded.Check, contentDescription = null, tint = MaterialTheme.colorScheme.primary) } } else null,
                )
            }
        }
    }
}

private val NoteOrder.label: Int get() = when (this) {
    NoteOrder.CHANGED -> R.string.notes_sort_changed
    NoteOrder.CREATED -> R.string.notes_sort_created
    NoteOrder.NAME -> R.string.files_col_name
}

@Composable
private fun FolderLine(name: String, count: Int, onRename: () -> Unit, onDelete: () -> Unit) {
    var open by remember { mutableStateOf(false) }
    Row(Modifier.padding(start = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
        Text("$count", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 10.dp))
        Spacer(Modifier.weight(1f))
        Box {
            IconButton(onClick = { open = true }, modifier = Modifier.testTag("notes_folder_menu")) { Icon(Icons.Rounded.MoreVert, contentDescription = stringResource(R.string.notes_folder_more)) }
            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                DropdownMenuItem(text = { Text(stringResource(R.string.action_rename)) }, onClick = { open = false; onRename() })
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.notes_folder_delete), color = MaterialTheme.colorScheme.error) }, onClick = { open = false; onDelete() }, modifier = Modifier.testTag("notes_folder_delete"),
                )
            }
        }
    }
}

private val CoverShape = RoundedCornerShape(12.dp)
private const val COVER_RATIO = 0.78f

/** The first tile: starts a note. */
@Composable
private fun NewTile(onNew: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Column(Modifier.clip(CoverShape).clickable(role = Role.Button, onClick = onNew).testTag("notes_new")) {
        Box(
            Modifier.fillMaxWidth().aspectRatio(COVER_RATIO).drawBehind {
                val line = 1.5.dp.toPx()
                drawRoundRect(
                    scheme.primary.copy(alpha = 0.7f), topLeft = androidx.compose.ui.geometry.Offset(line / 2, line / 2),
                    size = androidx.compose.ui.geometry.Size(size.width - line, size.height - line), cornerRadius = CornerRadius(12.dp.toPx()),
                    style = Stroke(line, pathEffect = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 5.dp.toPx()))),
                )
            },
            contentAlignment = Alignment.Center,
        ) {
            Box(Modifier.size(48.dp).clip(CircleShape).background(scheme.primary.copy(alpha = 0.14f)), contentAlignment = Alignment.Center) {
                Icon(Icons.Rounded.Add, contentDescription = null, tint = scheme.primary, modifier = Modifier.size(26.dp))
            }
        }
        Text(stringResource(R.string.notes_new), style = MaterialTheme.typography.titleSmall, color = scheme.primary, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 4.dp, top = 9.dp, bottom = 6.dp))
    }
}

/** One note: the top of its first page, its name and what can be done with it. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun NoteTile(
    container: AppContainer,
    note: Note,
    folders: List<NoteFolder>,
    onOpen: () -> Unit,
    onNewFolder: (then: (NoteFolder) -> Unit) -> Unit,
    work: (wait: Boolean, job: suspend () -> Unit) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val store = container.notes
    val covers = container.noteCovers
    val picture by produceState<Bitmap?>(covers.ready(note), note.id, note.modified) { covers.cover(note)?.let { value = it } }
    val scheme = MaterialTheme.colorScheme
    val title = note.title.ifBlank { stringResource(R.string.untitled) }
    val inTrash = note.trashed != null
    var menu by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf(false) }
    var moving by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    val savePdf = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { uri: Uri? ->
        if (uri != null) work(true) {
            val f = File(container.files.exportsDir(), noteFileName(title) + ".pdf")
            container.files.filling(uri) {
                store.writePdf(note.id, note.pages, f)
                container.files.writeFile(uri, f)
            }
            toast(context, context.getString(R.string.exported))
        }
    }

    Column(modifier.clip(CoverShape).combinedClickable(onClick = { if (inTrash) menu = true else onOpen() }, onLongClick = { menu = true }).testTag("note_tile")) {
        Box(Modifier.fillMaxWidth().aspectRatio(COVER_RATIO).clip(CoverShape).background(rgb(note.pages.first().sheetColor())).border(1.dp, scheme.outlineVariant, CoverShape)) {
            picture?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxSize(), alignment = Alignment.TopStart, contentScale = ContentScale.Crop) }
            if (note.favourite) Box(Modifier.align(Alignment.TopEnd).padding(8.dp).size(26.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.55f)), contentAlignment = Alignment.Center) {
                Icon(Icons.Rounded.Star, contentDescription = stringResource(R.string.notes_favourites), tint = Color(0xFFFACC15), modifier = Modifier.size(18.dp))
            }
        }
        Row {
            Column(Modifier.weight(1f).padding(start = 4.dp, top = 8.dp, bottom = 4.dp)) {
                Text(title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    formatRelative(note.trashed ?: note.modified) + " · " + pluralStringResource(R.plurals.notes_pages, note.pages.size, note.pages.size),
                    style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
            Box {
                IconButton(onClick = { menu = true }, modifier = Modifier.size(40.dp).testTag("note_tile_menu")) {
                    Icon(Icons.Rounded.MoreVert, contentDescription = stringResource(R.string.action_more), tint = scheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
                }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    @Composable
                    fun entry(label: Int, tag: String, color: Color = Color.Unspecified, action: () -> Unit) =
                        DropdownMenuItem(text = { Text(stringResource(label), color = color) }, onClick = { menu = false; action() }, modifier = Modifier.testTag(tag))
                    if (inTrash) {
                        entry(R.string.draft_restore, "note_put_back") { work(false) { store.putBack(note.id) } }
                        entry(R.string.notes_delete_forever, "note_delete_forever", scheme.error) { deleting = true }
                    } else {
                        entry(R.string.action_rename, "note_rename") { renaming = true }
                        entry(if (note.favourite) R.string.ink_favourite_remove else R.string.ink_favourite_add, "note_favourite") { work(false) { store.setFavourite(note.id, !note.favourite) } }
                        entry(R.string.private_move, "note_move") { moving = true }
                        entry(R.string.tool_duplicate, "note_duplicate") { work(true) { store.duplicate(note.id, note.title) } }
                        HorizontalDivider()
                        entry(R.string.action_export_pdf, "note_export") { launchOr(context) { savePdf.launch(noteFileName(title) + ".pdf") } }
                        fun asPdf(to: (Uri) -> Unit) = work(true) {
                            val f = File(container.files.exportsDir(), noteFileName(title) + ".pdf")
                            store.writePdf(note.id, note.pages, f)
                            to(Uri.fromFile(f))
                        }
                        entry(R.string.note_share_pdf, "note_share") { asPdf { shareUri(context, it, "application/pdf", context.getString(R.string.action_share)) } }
                        if (GoogleDrive.installed(context)) entry(R.string.drive_save, "note_drive") { asPdf { saveToDrive(context, listOf(it), "application/pdf") } }
                        HorizontalDivider()
                        entry(R.string.action_delete, "note_delete", scheme.error) { work(false) { store.trash(note.id); toast(context, context.getString(R.string.notes_moved_to_trash)) } }
                    }
                }
            }
        }
    }

    if (renaming) NoteNameDialog(stringResource(R.string.action_rename), note.title, needed = false, onDismiss = { renaming = false }) { renaming = false; work(false) { store.rename(note.id, it) } }
    if (moving) MoveDialog(note, folders, onDismiss = { moving = false }, onNewFolder = { moving = false; onNewFolder { f -> work(false) { store.move(note.id, f.id) } } }) { moving = false; work(false) { store.move(note.id, it) } }
    if (deleting) Confirm(stringResource(R.string.delete_confirm_title), stringResource(R.string.delete_confirm_message, title), stringResource(R.string.notes_delete_forever), { deleting = false }) { work(false) { store.delete(note.id) } }
}

@Composable
private fun MoveDialog(note: Note, folders: List<NoteFolder>, onDismiss: () -> Unit, onNewFolder: () -> Unit, onMove: (String?) -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.private_move)) },
        text = {
            Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
                ChoiceLine(stringResource(R.string.notes_no_folder), null, folders.none { it.id == note.folder }, "move_none") { onMove(null) }
                folders.forEach { f -> ChoiceLine(f.name, null, f.id == note.folder, "move_folder") { onMove(f.id) } }
            }
        },
        confirmButton = { TextButton(onClick = onNewFolder, modifier = Modifier.testTag("move_new_folder")) { Text(stringResource(R.string.folder_new)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}

@Composable
private fun Confirm(title: String, text: String, action: String, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text(text) },
        confirmButton = { TextButton(onClick = { onDismiss(); onConfirm() }, modifier = Modifier.testTag("notes_confirm")) { Text(action, color = MaterialTheme.colorScheme.error) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}

@Composable
private fun EmptyNotes(onNew: () -> Unit, onPdf: () -> Unit) {
    Surface(shape = RoundedCornerShape(14.dp), color = cardColor(), border = cardBorder(), modifier = Modifier.padding(top = 4.dp)) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            IconTile(Icons.Outlined.Draw, size = 56.dp, selected = true)
            Spacer(Modifier.height(18.dp))
            Text(stringResource(R.string.notes_empty_title), style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
            Spacer(Modifier.height(6.dp))
            Text(
                stringResource(R.string.notes_empty_body), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center,
                modifier = Modifier.widthIn(max = 420.dp),
            )
            Spacer(Modifier.height(20.dp))
            PrimaryPillButton(stringResource(R.string.notes_new), onNew, Modifier.testTag("notes_new"), icon = Icons.Rounded.Add)
            Spacer(Modifier.height(10.dp))
            OutlinedButton(onClick = onPdf, shape = RoundedCornerShape(14.dp), modifier = Modifier.heightIn(min = 50.dp).testTag("notes_on_pdf")) {
                Icon(NoteIcons.OnPdf, contentDescription = null, modifier = Modifier.size(20.dp))
                Text(stringResource(R.string.notes_on_pdf), modifier = Modifier.padding(start = 8.dp))
            }
        }
    }
}

/** Shown while something takes longer than a moment. It cannot be closed: the work goes on. */
@Composable
internal fun WaitDialog(text: String? = null) {
    Dialog(onDismissRequest = {}, properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false)) {
        Surface(shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh, contentColor = MaterialTheme.colorScheme.onSurface) {
            Row(Modifier.padding(24.dp), verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(strokeWidth = 3.dp, modifier = Modifier.size(28.dp))
                if (text != null) Text(text, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(start = 18.dp))
            }
        }
    }
}

/** Lets the user pick a PDF and makes a note of its pages. Returns what starts it. */
@Composable
fun rememberPdfNote(container: AppContainer, folder: String?, onCreated: (String) -> Unit): () -> Unit {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val into by rememberUpdatedState(folder)
    val created by rememberUpdatedState(onCreated)
    var reading by remember { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null || reading) return@rememberLauncherForActivityResult
        reading = true
        scope.launch {
            val problem = try {
                val name = container.files.info(uri).name.substringBeforeLast('.')
                val note = container.notes.importPdf(name, into) { container.files.openInput(uri) }
                withContext(Dispatchers.Main) { created(note.id) }
                null
            } catch (e: CancellationException) {
                throw e
            } catch (_: LockedPdfException) {
                R.string.note_pdf_locked
            } catch (_: Exception) {
                R.string.error_cannot_read_pdf
            }
            reading = false
            if (problem != null) toast(context, context.getString(problem))
        }
    }
    if (reading) WaitDialog(stringResource(R.string.note_pdf_reading))
    return { launchOr(context) { picker.launch(arrayOf("application/pdf")) } }
}
