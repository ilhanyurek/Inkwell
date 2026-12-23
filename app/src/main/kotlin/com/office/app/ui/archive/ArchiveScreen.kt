package com.office.app.ui.archive

import android.net.Uri
import android.text.format.Formatter
import android.webkit.MimeTypeMap
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.InsertDriveFile
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.office.app.AppContainer
import com.office.app.R
import com.office.app.data.FileInfo
import com.office.app.data.FileRepository
import com.office.app.ui.common.ErrorScreen
import com.office.app.ui.common.KindBadge
import com.office.app.ui.common.LoadingScreen
import com.office.app.ui.common.PasswordCard
import com.office.app.ui.common.openWithOtherApp
import com.office.app.ui.common.toast
import com.office.app.ui.design.IconTile
import com.office.app.ui.design.ListRow
import com.office.app.ui.design.PageScaffold
import com.office.app.ui.design.cardSegment
import com.office.core.FileKind
import com.office.core.archive.Archive
import com.office.core.archive.ArchiveEntry
import com.office.core.archive.ZipPasswordException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException

/** The archive of a tab. It is read once, and its password is known for as long as the tab is open, but written nowhere. */
class ArchiveViewModel(files: FileRepository, uri: Uri, name: String, language: String) : ViewModel() {
    var archive by mutableStateOf<Result<Archive>?>(null)
        private set

    // One password usually opens all files of an archive.
    var password: String? = null

    init {
        viewModelScope.launch {
            archive = runCatching {
                val file = files.copyToCache(uri, name)
                withContext(Dispatchers.IO) { Archive.open(file, language) }
            }
        }
    }
}

/**
 * The files in a zip archive, folder by folder. Documents open in their editor from a copy taken out of the
 * archive; anything can be saved out as a copy.
 */
@Composable
fun ArchiveScreen(container: AppContainer, uri: Uri, info: FileInfo, onClose: () -> Unit, onOpenOther: (Uri) -> Unit) {
    com.office.app.ui.tabs.ReportTab(info.name, false)
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val vm: ArchiveViewModel = viewModel(key = "zip:$uri") { ArchiveViewModel(container.files, uri, info.name, context.resources.configuration.locales[0].language) }
    val result = vm.archive
    if (result == null) { LoadingScreen(onBack = onClose, title = info.name); return }
    val archive = result.getOrElse {
        ErrorScreen(stringResource(R.string.error_cannot_open), onBack = onClose, detail = it.message)
        return
    }

    var folder by rememberSaveable { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var saving by rememberSaveable { mutableStateOf<String?>(null) }
    var asking by remember { mutableStateOf<Asking?>(null) }
    val list = rememberLazyListState()

    fun up() { folder = folder.substringBeforeLast('/', "") }
    BackHandler(enabled = folder.isNotEmpty()) { up() }
    BackHandler(enabled = asking != null) { asking = null }

    fun failed(e: Throwable) = toast(
        context,
        context.getString(
            when {
                e is ZipPasswordException -> R.string.pdf_password_wrong
                e is IOException && e.message.orEmpty().contains("ENOSPC") -> R.string.archive_no_space
                else -> R.string.archive_read_failed
            },
        ),
    )

    val saveCopy = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("*/*")) { target ->
        val path = saving
        saving = null
        if (target == null || path == null) return@rememberLauncherForActivityResult
        scope.launch {
            busy = true
            runCatching {
                container.files.filling(target) { container.files.write(target) { out -> archive.open(path, vm.password).use { it.copyTo(out) } } }
            }
                .onSuccess { toast(context, context.getString(R.string.saved)) }
                .onFailure(::failed)
            busy = false
        }
    }

    fun open(entry: ArchiveEntry) {
        busy = true
        scope.launch {
            val supported = FileKind.detect(entry.name, null) != null
            runCatching {
                withContext(Dispatchers.IO) {
                    // What Inkwell cannot show, a picture for example, goes to another app.
                    val out = if (supported) container.files.unpacked(uri, entry.path) else container.files.exportFile(entry.name)
                    archive.open(entry.path, vm.password).use { input -> out.outputStream().use { input.copyTo(it) } }
                    Uri.fromFile(out)
                }
            }
                .onSuccess {
                    withContext(Dispatchers.Main.immediate) {
                        if (supported) onOpenOther(it) else openWithOtherApp(context, it, typeOf(entry.name))
                    }
                }
                .onFailure(::failed)
            busy = false
        }
    }

    fun go(entry: ArchiveEntry, save: Boolean) {
        if (save) { saving = entry.path; saveCopy.launch(entry.name) } else open(entry)
    }

    /** Opens the entry or saves a copy of it, once its password is known when it has one. */
    fun act(entry: ArchiveEntry, save: Boolean, given: String? = vm.password) {
        if (entry.folder) { asking = null; folder = entry.path; return }
        if (busy) return
        if (!entry.locked) { go(entry, save); return }
        busy = true
        scope.launch {
            val fits = given != null && withContext(Dispatchers.IO) { runCatching { archive.accepts(entry.path, given) }.getOrDefault(true) }
            withContext(Dispatchers.Main.immediate) {
                busy = false
                if (fits) { vm.password = given; asking = null; go(entry, save) } else { asking = Asking(entry, save, wrong = given != null && asking != null) }
            }
        }
    }
    LaunchedEffect(asking) { if (asking != null) list.scrollToItem(0) }

    val items = remember(archive, folder) { archive.children(folder) }
    val title = if (folder.isEmpty()) info.name else folder.substringAfterLast('/')
    val leave = com.office.app.ui.tabs.leaving(onClose)
    PageScaffold(title = title, onBack = { if (folder.isEmpty()) leave() else up() }) { padding ->
        Box(Modifier.fillMaxSize().padding(padding).imePadding()) {
            if (items.isEmpty()) {
                Text(
                    stringResource(R.string.archive_empty),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.align(Alignment.Center).padding(24.dp),
                )
            } else {
                LazyColumn(Modifier.fillMaxSize().testTag("archive_list"), state = list, contentPadding = PaddingValues(bottom = 24.dp)) {
                    asking?.let { a ->
                        item {
                            PasswordCard(
                                stringResource(R.string.archive_password_title), a.entry.name, attempt = a, wrong = a.wrong,
                                action = stringResource(if (a.save) R.string.archive_save_copy else R.string.tool_open_result),
                                onPassword = { act(a.entry, a.save, it) },
                                onCancel = { asking = null },
                                modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
                            )
                        }
                    }
                    item {
                        if (folder.isNotEmpty()) {
                            Text(
                                info.name + " / " + folder.replace("/", " / "),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(start = 20.dp, end = 20.dp, bottom = 8.dp),
                            )
                        }
                    }
                    itemsIndexed(items, key = { _, e -> e.path }) { i, entry ->
                        EntryRow(
                            entry,
                            onClick = { act(entry, save = false) },
                            onSave = { act(entry, save = true) },
                            modifier = Modifier.cardSegment(i, items.size),
                        )
                    }
                }
            }
            if (busy) CircularProgressIndicator(Modifier.align(Alignment.Center))
        }
    }
}

/** A file whose password is needed, and what is to be done with it then. */
private class Asking(val entry: ArchiveEntry, val save: Boolean, val wrong: Boolean)

private fun typeOf(name: String): String = MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase()) ?: "*/*"

@Composable
private fun EntryRow(entry: ArchiveEntry, onClick: () -> Unit, onSave: () -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val kind = if (entry.folder) null else FileKind.detect(entry.name, null)
    ListRow(
        title = entry.name,
        subtitle = if (entry.folder) null else Formatter.formatShortFileSize(context, entry.size.coerceAtLeast(0)),
        leading = {
            when {
                entry.folder -> IconTile(Icons.Outlined.Folder)
                kind != null -> KindBadge(kind, size = 36.dp)
                else -> IconTile(Icons.Outlined.InsertDriveFile)
            }
        },
        trailing = if (entry.folder) null else {
            {
                if (entry.locked) Icon(Icons.Outlined.Lock, stringResource(R.string.archive_password_title), Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                IconButton(onClick = onSave, modifier = Modifier.testTag("archive_save_${entry.name}")) {
                    Icon(Icons.Outlined.Download, contentDescription = stringResource(R.string.archive_save_copy))
                }
            }
        },
        onClick = onClick,
        modifier = modifier.testTag("archive_entry_${entry.name}"),
    )
}
