package com.office.app.ui

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.LockClock
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import com.office.app.AppContainer
import com.office.app.R
import com.office.app.data.DraftStore
import com.office.app.data.FileAccessException
import com.office.app.data.FileInfo
import com.office.app.ui.design.IconTile
import com.office.app.ui.design.PageScaffold
import com.office.app.ui.design.PrimaryPillButton
import com.office.app.ui.common.ErrorScreen
import com.office.app.ui.common.LoadingScreen
import com.office.app.ui.common.toast
import com.office.app.ui.document.DocumentEditorScreen
import com.office.app.ui.pdf.PdfViewerScreen
import com.office.app.ui.sheet.SheetEditorScreen
import com.office.app.ui.slides.NewPresentation
import com.office.app.ui.slides.PresentationScreen
import com.office.core.FileKind
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** Resolves a file's type and shows the matching editor. */
@Composable
fun EditorHost(
    container: AppContainer,
    uri: Uri?,
    newKind: FileKind?,
    onClose: () -> Unit,
    onOpenOther: (Uri) -> Unit,
    draftKey: String? = null,
    startTool: String? = null,
) {
    var info by remember(uri) { mutableStateOf<FileInfo?>(null) }
    var failed by remember(uri) { mutableStateOf(false) }
    var lost by remember(uri) { mutableStateOf<FileAccessException?>(null) }

    val context = LocalContext.current
    val reporter = com.office.app.ui.tabs.LocalTabReporter.current

    if (uri != null) {
        LaunchedEffect(uri) {
            runCatching {
                container.files.takePersistablePermission(uri)
                container.files.checked(container.files.info(uri))
            }.onSuccess { i ->
                info = i
                if (i.kind != null) {
                    reporter?.let { it.tabs.setKind(it.id, i.kind) }
                    container.recents.record(i)
                    com.office.app.data.LastFileShortcut.update(container.appContext, i)
                    // Shared by another app for a short time: keep a copy for the recent list.
                    container.appScope.launch { runCatching { container.files.keepCopy(i) } }
                    if (i.fromCopy && container.copyNoticed.add(uri)) toast(context, context.getString(R.string.file_from_copy, i.name))
                }
            }.onFailure { e ->
                if (e is kotlinx.coroutines.CancellationException) throw e
                val hasDraft = container.drafts.get(DraftStore.keyFor(uri)) != null
                when {
                    e !is FileAccessException -> failed = true
                    // Moved, renamed or deleted: there is nothing to open, so the entry goes too.
                    !e.noPermission && !hasDraft && container.files.storageAvailable(uri) -> {
                        val name = container.recents.files.first().firstOrNull { it.uri == uri }?.name ?: uri.lastPathSegment?.substringAfterLast('/').orEmpty()
                        container.recents.remove(uri)
                        com.office.app.data.LastFileShortcut.remove(container.appContext)
                        toast(context, context.getString(R.string.file_gone, name))
                        onClose()
                    }
                    else -> lost = e
                }
            }
        }
    }

    val kind = newKind ?: info?.kind
    when {
        uri == null && newKind != null -> Editor(container, null, null, newKind, onClose, onOpenOther, draftKey)
        lost != null && uri != null -> FileAccessLost(container, uri, lost!!.noPermission, onClose, onOpenOther)
        failed -> ErrorScreen(stringResource(R.string.error_cannot_open), onBack = onClose)
        info == null -> LoadingScreen(onBack = onClose)
        kind == null -> ErrorScreen(stringResource(R.string.error_unsupported_format), onBack = onClose)
        else -> Editor(container, uri, info, kind, onClose, onOpenOther, startTool = startTool)
    }
}

@Composable
private fun Editor(
    container: AppContainer,
    uri: Uri?,
    info: FileInfo?,
    kind: FileKind,
    onClose: () -> Unit,
    onOpenOther: (Uri) -> Unit,
    draftKey: String? = null,
    startTool: String? = null,
) {
    when (kind) {
        FileKind.DOCUMENT, FileKind.TEXT, FileKind.MARKDOWN ->
            DocumentEditorScreen(container, uri, info, kind, onClose, onOpenOther, draftKey)
        FileKind.SPREADSHEET, FileKind.CSV ->
            SheetEditorScreen(container, uri, info, kind, onClose, onOpenOther, draftKey)
        FileKind.PDF -> if (uri != null && info != null) PdfViewerScreen(container, uri, info, onClose, onOpenOther, startTool) else ErrorScreen(stringResource(R.string.error_cannot_open), onBack = onClose)
        FileKind.PRESENTATION -> when {
            uri != null && info != null -> PresentationScreen(container, uri, info, onClose)
            uri == null -> NewPresentation(container, onClose, onOpenOther)
            else -> ErrorScreen(stringResource(R.string.error_cannot_open), onBack = onClose)
        }
        FileKind.ARCHIVE -> if (uri != null && info != null) com.office.app.ui.archive.ArchiveScreen(container, uri, info, onClose, onOpenOther) else ErrorScreen(stringResource(R.string.error_cannot_open), onBack = onClose)
        FileKind.EBOOK -> if (uri != null && info != null) com.office.app.ui.book.BookReaderScreen(container, uri, info, onClose) else ErrorScreen(stringResource(R.string.error_cannot_open), onBack = onClose)
    }
}

/** Opens the system file picker, starting where the file was when Android can show that place. */
private class PickFileAgain : ActivityResultContract<Uri, Uri?>() {
    override fun createIntent(context: Context, input: Uri): Intent =
        Intent(Intent.ACTION_OPEN_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .setType("*/*")
            .putExtra(Intent.EXTRA_MIME_TYPES, FileKind.openableMimeTypes + "*/*")
            .apply { if (DocumentsContract.isDocumentUri(context, input)) putExtra(DocumentsContract.EXTRA_INITIAL_URI, input) }

    override fun parseResult(resultCode: Int, intent: Intent?): Uri? = intent?.data.takeIf { resultCode == Activity.RESULT_OK }
}

/**
 * A file from the recent list that Inkwell can no longer read: says why, and offers to choose it again (this time
 * with lasting access) or to take it off the list.
 */
@Composable
private fun FileAccessLost(
    container: AppContainer,
    uri: Uri,
    noPermission: Boolean,
    onClose: () -> Unit,
    onOpenOther: (Uri) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val name by remember(uri) { container.recents.files.map { list -> list.firstOrNull { it.uri == uri }?.name } }.collectAsState(null)
    val picker = rememberLauncherForActivityResult(PickFileAgain()) { picked ->
        if (picked != null) {
            container.files.takePersistablePermission(picked)
            scope.launch { if (picked != uri) container.recents.remove(uri) }
            onOpenOther(picked)
            onClose()
        }
    }
    PageScaffold(title = "", onBack = onClose) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).padding(horizontal = 32.dp).testTag("access_lost"),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            IconTile(Icons.Outlined.LockClock, selected = true, size = 64.dp)
            Spacer(Modifier.height(20.dp))
            Text(
                stringResource(R.string.error_access_title),
                style = MaterialTheme.typography.titleLarge,
                textAlign = TextAlign.Center,
            )
            name?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.primary,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(top = 6.dp),
                )
            }
            Text(
                stringResource(if (noPermission) R.string.error_access_permission else R.string.error_access_missing),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(top = 12.dp).widthIn(max = 400.dp),
            )
            Spacer(Modifier.height(28.dp))
            PrimaryPillButton(
                stringResource(R.string.action_choose_file_again),
                onClick = { picker.launch(uri) },
                icon = Icons.Outlined.FolderOpen,
                modifier = Modifier.testTag("access_pick"),
            )
            TextButton(
                onClick = { scope.launch { container.recents.remove(uri) }; onClose() },
                modifier = Modifier.padding(top = 8.dp).testTag("access_remove"),
            ) { Text(stringResource(R.string.action_remove_from_list)) }
        }
    }
}
