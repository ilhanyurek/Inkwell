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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.LockClock
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewmodel.compose.viewModel
import com.office.app.AppContainer
import com.office.app.R
import com.office.app.data.DraftStore
import com.office.app.data.FileAccessException
import com.office.app.data.FileInfo
import com.office.app.data.FileRepository
import com.office.app.data.FileUnreachableException
import com.office.app.data.GoogleDrive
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
    val file = uri?.let { viewModel(key = "file:$it") { OpenedFile(container.files, it) } }
    var failed by remember(uri) { mutableStateOf(false) }
    var lost by remember(uri) { mutableStateOf<FileAccessException?>(null) }
    var unreachable by remember(uri) { mutableStateOf(false) }
    var attempt by remember(uri) { mutableIntStateOf(0) }

    val context = LocalContext.current
    val reporter = com.office.app.ui.tabs.LocalTabReporter.current

    if (uri != null && file != null) {
        LaunchedEffect(uri, attempt) {
            val again = file.info != null
            runCatching {
                file.info ?: run {
                    container.files.takePersistablePermission(uri)
                    val found = container.files.info(uri)
                    file.name = found.name
                    container.files.fetch(uri)
                    container.files.checked(found)
                }
            }.onSuccess { i ->
                file.info = i
                if (i.kind != null) {
                    reporter?.let { it.tabs.setKind(it.id, i.kind) }
                    // Of a file in an archive there is only a passing copy; the archive itself is in the list.
                    if (!container.files.isUnpacked(uri)) {
                        container.recents.record(i)
                        com.office.app.data.LastFileShortcut.update(container.appContext, i)
                    }
                    // Shared by another app for a short time: keep a copy for the recent list.
                    if (!again) container.appScope.launch { runCatching { container.files.keepCopy(i) } }
                    if (i.fromCopy && container.copyNoticed.add(uri)) toast(context, context.getString(R.string.file_from_copy, i.name))
                }
            }.onFailure { e ->
                if (e is kotlinx.coroutines.CancellationException) throw e
                val hasDraft = container.drafts.get(DraftStore.keyFor(uri)) != null
                when {
                    // An online drive says "not found" also when there is no connection.
                    e is FileUnreachableException || container.files.isOnline(uri) && (e as? FileAccessException)?.noPermission != true -> unreachable = true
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

    val info = file?.info
    val kind = newKind ?: info?.kind
    when {
        uri == null && newKind != null -> Editor(container, null, null, newKind, onClose, onOpenOther, draftKey)
        lost != null && uri != null -> FileAccessLost(container, uri, lost!!.noPermission, onClose, onOpenOther)
        unreachable && uri != null -> FileUnreachable(container, uri, file?.name, onRetry = { unreachable = false; attempt++ }, onClose)
        failed -> ErrorScreen(stringResource(R.string.error_cannot_open), onBack = onClose)
        info == null -> {
            val place = remember(uri) { uri?.takeIf(container.files::isOnline)?.let { placeName(context, it) } }
            LoadingScreen(onBack = onClose, title = file?.name.orEmpty(), note = place?.let { stringResource(R.string.online_fetching, it) })
        }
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

/**
 * What is known about the file of a tab. It lives as long as the file's editor, so going to another file and coming back
 * does not read the file again, which could also have become impossible in the meantime.
 */
internal class OpenedFile(private val files: FileRepository, private val uri: Uri) : ViewModel() {
    var info by mutableStateOf<FileInfo?>(null)

    /** Known before the content is there. */
    var name by mutableStateOf<String?>(null)

    override fun onCleared() = files.release(uri)
}

/** Opens the system file picker, starting where the file was when Android can show that place. */
private class PickFileAgain : ActivityResultContract<Uri, Uri?>() {
    override fun createIntent(context: Context, input: Uri): Intent =
        Intent(Intent.ACTION_OPEN_DOCUMENT)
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
    val picker = rememberLauncherForActivityResult(PickFileAgain()) { picked ->
        if (picked != null) {
            container.files.takePersistablePermission(picked)
            scope.launch { if (picked != uri) container.recents.remove(uri) }
            onOpenOther(picked)
            onClose()
        }
    }
    FileProblem(
        container, uri, Icons.Outlined.LockClock, "access_lost",
        title = stringResource(R.string.error_access_title),
        text = stringResource(if (noPermission) R.string.error_access_permission else R.string.error_access_missing),
        onClose = onClose,
    ) {
        PrimaryPillButton(
            stringResource(R.string.action_choose_file_again),
            onClick = { picker.launch(uri) },
            icon = Icons.Outlined.FolderOpen,
            modifier = Modifier.testTag("access_pick"),
        )
    }
}

/** The content of an online drive's file could not be fetched, most often without a connection: offers to try again. */
@Composable
private fun FileUnreachable(container: AppContainer, uri: Uri, name: String?, onRetry: () -> Unit, onClose: () -> Unit) {
    val context = LocalContext.current
    FileProblem(
        container, uri, Icons.Outlined.CloudOff, "file_unreachable",
        title = stringResource(R.string.online_unreachable, remember(uri) { placeName(context, uri) }),
        text = stringResource(R.string.online_unreachable_why),
        onClose = onClose,
        known = name,
    ) {
        PrimaryPillButton(stringResource(R.string.action_try_again), onClick = onRetry, icon = Icons.Outlined.Refresh, modifier = Modifier.testTag("file_retry"))
    }
}

/** What the drive is called that [uri] is in. */
internal fun placeName(context: Context, uri: Uri): String =
    if (GoogleDrive.isFrom(uri)) GoogleDrive.NAME else com.office.app.ui.home.fileLocation(context, uri).ifEmpty { context.getString(R.string.online_place) }

/** Says why a file cannot be shown, with one way on ([action]) and the choice to take it off the list. */
@Composable
private fun FileProblem(
    container: AppContainer,
    uri: Uri,
    icon: ImageVector,
    tag: String,
    title: String,
    text: String,
    onClose: () -> Unit,
    known: String? = null,
    action: @Composable () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val listed by remember(uri) { container.recents.files.map { list -> list.firstOrNull { it.uri == uri }?.name } }.collectAsState(null)
    PageScaffold(title = "", onBack = onClose) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(horizontal = 32.dp).testTag(tag),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            IconTile(icon, selected = true, size = 64.dp)
            Spacer(Modifier.height(20.dp))
            Text(title, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
            (known ?: listed)?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.primary,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(top = 6.dp),
                )
            }
            Text(
                text,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(top = 12.dp).widthIn(max = 400.dp),
            )
            Spacer(Modifier.height(28.dp))
            action()
            TextButton(
                onClick = { scope.launch { container.recents.remove(uri) }; onClose() },
                modifier = Modifier.padding(top = 8.dp).testTag("access_remove"),
            ) { Text(stringResource(R.string.action_remove_from_list)) }
        }
    }
}
