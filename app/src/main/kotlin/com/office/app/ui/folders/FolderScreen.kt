package com.office.app.ui.folders

import androidx.lifecycle.compose.LifecycleResumeEffect
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.automirrored.outlined.InsertDriveFile
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.office.app.AppContainer
import com.office.app.R
import com.office.app.data.FolderEntry
import com.office.app.ui.drive.DriveMenuItem
import com.office.app.ui.drive.saveToDrive
import com.office.core.FileKind
import com.office.app.ui.common.BackButton
import com.office.app.ui.common.KindBadge
import com.office.app.ui.common.formatRelative
import com.office.app.ui.common.formatSize
import com.office.app.ui.common.openWithOtherApp
import com.office.app.ui.common.shareUri
import com.office.app.data.withEnding
import android.content.Context
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import com.office.app.ui.common.toast
import com.office.app.ui.design.cardSegment
import androidx.compose.foundation.lazy.itemsIndexed
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FolderScreen(
    container: AppContainer,
    folder: Uri,
    title: String,
    onBack: () -> Unit,
    onOpenFile: (Uri) -> Unit,
    onOpenFolder: (Uri, String) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var entries by remember { mutableStateOf<List<FolderEntry>?>(null) }
    var reload by remember { mutableIntStateOf(0) }
    var supportedOnly by rememberSaveable { mutableStateOf(container.settings.supportedOnly) }
    var newFolder by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf<FolderEntry?>(null) }
    var deleting by remember { mutableStateOf<FolderEntry?>(null) }
    val failed = stringResource(R.string.folder_action_failed)
    var unreadable by remember { mutableStateOf(false) }

    LaunchedEffect(folder, reload) {
        val found = runCatching { container.folders.list(folder) }
        unreadable = found.isFailure
        entries = found.getOrDefault(emptyList())
    }
    // Back from another app, which may have changed something here.
    var left by remember { mutableStateOf(false) }
    LifecycleResumeEffect(folder) {
        if (left) reload++
        left = false
        onPauseOrDispose { left = true }
    }

    com.office.app.ui.design.PageScaffold(
        title = title,
        onBack = onBack,
        actions = {
            IconButton(onClick = { newFolder = true }) { Icon(Icons.Default.CreateNewFolder, stringResource(R.string.folder_new)) }
        },
    ) { padding ->
        val list = entries
        Column(Modifier.fillMaxSize().padding(padding)) {
            Row(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                com.office.app.ui.design.PillChip(
                    label = stringResource(R.string.folder_supported_only),
                    selected = supportedOnly,
                    onClick = { supportedOnly = !supportedOnly; container.settings.supportedOnly = supportedOnly },
                )
            }
            val shown = list.orEmpty().filter { !supportedOnly || it.isDirectory || it.kind != null }
            when {
                list == null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                shown.isEmpty() -> Text(
                    stringResource(if (unreadable) R.string.folder_unreadable else if (list.isEmpty()) R.string.folder_empty else R.string.folder_none_supported),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 32.dp, vertical = 24.dp),
                )
                else -> {
                    LazyColumn(contentPadding = androidx.compose.foundation.layout.PaddingValues(top = 8.dp, bottom = 32.dp)) {
                        itemsIndexed(shown, key = { _, e -> e.uri.toString() }) { i, e ->
                            EntryRow(
                                e,
                                modifier = Modifier.cardSegment(i, shown.size),
                                onClick = {
                                    when {
                                        e.isDirectory -> onOpenFolder(e.uri, e.name)
                                        // Without a telling name the content shows what the file is.
                                        e.kind != null || e.mime == null || e.mime == "application/octet-stream" -> onOpenFile(e.uri)
                                        else -> openWithOtherApp(context, e.uri, e.mime)
                                    }
                                },
                                onRename = { renaming = e },
                                onDelete = { deleting = e },
                                onShare = { shareUri(context, e.uri, typeOf(e), context.getString(R.string.action_share)) },
                                onDrive = { saveToDrive(context, listOf(e.uri), typeOf(e)) },
                            )
                        }
                    }
                }
            }
        }
    }

    if (newFolder) {
        NameDialog(
            title = stringResource(R.string.folder_new),
            initial = "",
            onDismiss = { newFolder = false },
            onConfirm = { name ->
                newFolder = false
                scope.launch { if (container.folders.createFolder(folder, name)) reload++ else toast(context, failed) }
            },
        )
    }
    renaming?.let { e ->
        NameDialog(
            title = stringResource(R.string.action_rename),
            initial = e.name,
            onDismiss = { renaming = null },
            onConfirm = { name ->
                renaming = null
                scope.launch {
                    if (e.isDirectory) { if (container.folders.rename(e.uri, name) != null) reload++ else toast(context, failed) }
                    else if (renameFile(context, container, e.uri, e.name, name)) reload++
                }
            },
        )
    }
    deleting?.let { e ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text(stringResource(R.string.delete_confirm_title)) },
            text = { Text(stringResource(R.string.delete_confirm_message, e.name)) },
            confirmButton = {
                TextButton(onClick = {
                    deleting = null
                    scope.launch {
                        if (container.folders.delete(e.uri)) { container.recents.remove(e.uri); container.tabs.deleted(e.uri); reload++ } else toast(context, failed)
                    }
                }) { Text(stringResource(R.string.action_delete), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text(stringResource(R.string.action_cancel)) } },
        )
    }
}

private fun typeOf(e: FolderEntry): String = e.mime?.takeIf { it != "application/octet-stream" } ?: FileKind.mimeOf(e.name) ?: "*/*"

@Composable
private fun EntryRow(e: FolderEntry, modifier: Modifier, onClick: () -> Unit, onRename: () -> Unit, onDelete: () -> Unit, onShare: () -> Unit, onDrive: () -> Unit) {
    val context = LocalContext.current
    var menu by remember { mutableStateOf(false) }
    Row(
        modifier.fillMaxWidth().clickable(onClick = onClick).padding(start = 16.dp, end = 4.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        when {
            e.isDirectory -> IconBox { Icon(Icons.Outlined.Folder, null, tint = MaterialTheme.colorScheme.primary) }
            e.kind != null -> KindBadge(e.kind)
            else -> IconBox { Icon(Icons.AutoMirrored.Outlined.InsertDriveFile, null, tint = MaterialTheme.colorScheme.outline) }
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(
                e.name,
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                color = if (e.isDirectory || e.kind != null) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (!e.isDirectory) {
                Text(
                    listOf(if (e.modified > 0) formatRelative(e.modified) else "", formatSize(context, e.size)).filter { it.isNotEmpty() }.joinToString("  ·  "),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Box {
            IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, stringResource(R.string.action_more), tint = MaterialTheme.colorScheme.onSurfaceVariant) }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                if (!e.isDirectory) DropdownMenuItem(text = { Text(stringResource(R.string.action_share)) }, onClick = { menu = false; onShare() })
                if (!e.isDirectory) DriveMenuItem { menu = false; onDrive() }
                if (e.canRename) DropdownMenuItem(text = { Text(stringResource(R.string.action_rename)) }, onClick = { menu = false; onRename() })
                if (e.canDelete) DropdownMenuItem(text = { Text(stringResource(R.string.action_delete)) }, onClick = { menu = false; onDelete() })
            }
        }
    }
}

@Composable
private fun IconBox(content: @Composable () -> Unit) {
    Box(
        Modifier.size(40.dp).background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(12.dp)),
        contentAlignment = Alignment.Center,
    ) { content() }
}

/** Renames a file wherever it is shown; its entries in the lists and its tab follow. Says so when it does not work. */
suspend fun renameFile(context: Context, container: AppContainer, uri: Uri, old: String, typed: String): Boolean {
    val name = withEnding(old, typed)
    if (name == old) return false
    // A Google document has no ending of its own; the one in the list is that of its copy.
    val given = if (withContext(Dispatchers.IO) { container.files.isConverted(uri) }) name.substringBeforeLast('.') else name
    if (!container.tabs.canMove(uri)) {
        toast(context, context.getString(R.string.rename_unsaved))
        return false
    }
    val new = container.folders.rename(uri, given)
    val info = new?.let { runCatching { container.files.info(it) }.getOrNull() }
    if (new == null) {
        toast(context, context.getString(R.string.folder_action_failed))
        return false
    }
    container.tabs.moved(uri, new, info?.name ?: name)
    // Before the entry changes: one that leaves the list takes its picture and its shortcut along.
    container.moved(uri, new, info?.name ?: name)
    if (info != null) container.recents.replace(uri, info) else container.recents.remove(uri)
    return true
}

private const val INVALID_NAME_CHARS = "/\\:*?\"<>|"

@Composable
fun NameDialog(title: String, initial: String, onDismiss: () -> Unit, onConfirm: (String) -> Unit) {
    // The name without its ending is selected, so typing replaces it.
    var field by remember { mutableStateOf(TextFieldValue(initial, TextRange(0, initial.lastIndexOf('.').takeIf { it > 0 } ?: initial.length))) }
    val name = field.text.trim()
    val valid = name.isNotEmpty() && name != "." && name != ".." && name.none { it in INVALID_NAME_CHARS || it < ' ' }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(
                value = field,
                onValueChange = { field = it },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { if (valid) onConfirm(name) }),
                modifier = Modifier.focusRequester(focus),
            )
        },
        confirmButton = { TextButton(onClick = { onConfirm(name) }, enabled = valid) { Text(stringResource(R.string.action_ok)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}
