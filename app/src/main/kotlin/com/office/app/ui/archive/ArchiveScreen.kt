package com.office.app.ui.archive

import android.net.Uri
import android.text.format.Formatter
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.InsertDriveFile
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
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
import com.office.app.AppContainer
import com.office.app.R
import com.office.app.data.FileInfo
import com.office.app.ui.common.ErrorScreen
import com.office.app.ui.common.KindBadge
import com.office.app.ui.common.LoadingScreen
import com.office.app.ui.common.toast
import com.office.app.ui.design.CardDivider
import com.office.app.ui.design.CardGroup
import com.office.app.ui.design.IconTile
import com.office.app.ui.design.ListRow
import com.office.app.ui.design.PageScaffold
import com.office.core.FileKind
import com.office.core.archive.Archive
import com.office.core.archive.ArchiveEntry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * The files in a zip archive, folder by folder. Documents open in their editor from a copy taken out of the
 * archive; anything can be saved out as a copy.
 */
@Composable
fun ArchiveScreen(container: AppContainer, uri: Uri, info: FileInfo, onClose: () -> Unit, onOpenOther: (Uri) -> Unit) {
    com.office.app.ui.tabs.ReportTab(info.name, false)
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val opened by produceState<Result<Archive>?>(null, uri) {
        value = runCatching {
            val file = container.files.copyToCache(uri, info.name)
            withContext(Dispatchers.IO) { Archive.open(file) }
        }
    }
    val result = opened
    if (result == null) { LoadingScreen(onBack = onClose, title = info.name); return }
    val archive = result.getOrElse {
        ErrorScreen(stringResource(R.string.error_cannot_open), onBack = onClose, detail = it.message)
        return
    }
    DisposableEffect(archive) { onDispose { archive.close() } }

    var folder by rememberSaveable { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf<String?>(null) }
    val readFailed = stringResource(R.string.archive_read_failed)
    val unsupported = stringResource(R.string.archive_unsupported)

    BackHandler(enabled = folder.isNotEmpty()) { folder = folder.substringBeforeLast('/', "") }

    val saveCopy = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("*/*")) { target ->
        val path = saving
        saving = null
        if (target == null || path == null) return@rememberLauncherForActivityResult
        scope.launch {
            busy = true
            runCatching {
                withContext(Dispatchers.IO) {
                    archive.open(path).use { input ->
                        context.contentResolver.openOutputStream(target, "wt")?.use { input.copyTo(it) } ?: error("no output")
                    }
                }
            }
                .onSuccess { toast(context, context.getString(R.string.saved)) }
                .onFailure { toast(context, readFailed) }
            busy = false
        }
    }

    fun open(entry: ArchiveEntry) {
        if (entry.folder) { folder = entry.path; return }
        if (FileKind.detect(entry.name, null) == null) {
            toast(context, unsupported)
            return
        }
        scope.launch {
            busy = true
            runCatching {
                withContext(Dispatchers.IO) {
                    // Each archive gets its own folder; the entry keeps its own name, without its path.
                    val dir = File(context.cacheDir, "archives/${uri.toString().hashCode().toUInt()}").apply { mkdirs() }
                    val out = File(dir, entry.name.replace(Regex("[/\\\\:*?\"<>|]"), "_"))
                    archive.open(entry.path).use { input -> out.outputStream().use { input.copyTo(it) } }
                    Uri.fromFile(out)
                }
            }
                .onSuccess { withContext(Dispatchers.Main.immediate) { onOpenOther(it) } }
                .onFailure { toast(context, readFailed) }
            busy = false
        }
    }

    val items = remember(archive, folder) { archive.children(folder) }
    val title = if (folder.isEmpty()) info.name else folder.substringAfterLast('/')
    PageScaffold(title = title, onBack = { if (folder.isEmpty()) onClose() else folder = folder.substringBeforeLast('/', "") }) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            if (items.isEmpty()) {
                Text(
                    stringResource(R.string.archive_empty),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.align(Alignment.Center).padding(24.dp),
                )
            } else {
                LazyColumn(Modifier.fillMaxSize().testTag("archive_list"), contentPadding = PaddingValues(bottom = 24.dp)) {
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
                    item {
                        CardGroup {
                            items.forEachIndexed { i, entry ->
                                if (i > 0) CardDivider()
                                EntryRow(
                                    entry,
                                    onClick = { open(entry) },
                                    onSave = { saving = entry.path; saveCopy.launch(entry.name) },
                                )
                            }
                        }
                    }
                }
            }
            if (busy) CircularProgressIndicator(Modifier.align(Alignment.Center))
        }
    }
}

@Composable
private fun EntryRow(entry: ArchiveEntry, onClick: () -> Unit, onSave: () -> Unit) {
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
                IconButton(onClick = onSave, modifier = Modifier.testTag("archive_save_${entry.name}")) {
                    Icon(Icons.Outlined.Download, contentDescription = stringResource(R.string.archive_save_copy))
                }
            }
        },
        onClick = onClick,
        modifier = Modifier.testTag("archive_entry_${entry.name}"),
    )
}
