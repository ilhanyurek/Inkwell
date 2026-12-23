package com.office.app.ui.tools

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.provider.DocumentsContract
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.RotateRight
import androidx.compose.material.icons.outlined.Save
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.documentfile.provider.DocumentFile
import com.office.app.AppContainer
import com.office.app.R
import com.office.app.data.GoogleDrive
import com.office.app.data.safeFileName
import com.office.app.scan.OcrUnavailableException
import com.office.app.tools.PdfOps
import com.office.app.ui.common.formatSize
import com.office.app.ui.common.shareUri
import com.office.app.ui.common.toast
import com.office.app.ui.design.ButtonShape
import com.office.app.ui.design.CardRadius
import com.office.app.ui.design.cardBorder
import com.office.app.ui.design.cardColor
import com.office.app.ui.drive.saveToDrive
import com.office.app.ui.scan.ocrErrorText
import com.office.core.FileKind
import com.office.core.util.PageRanges
import com.office.core.util.TextDiff
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private sealed interface Phase {
    data object Setup : Phase
    data object Running : Phase
    /** The system's dialog is open, or the result is being written. */
    data object Saving : Phase
    /** The result is there, but nobody has said yet where it goes. */
    data object Waiting : Phase
    /** [text] is what was recognised, to go back to. */
    class Saved(val uri: Uri?, val mime: String, val message: String, val text: Text?) : Phase
    class Diff(val lines: List<TextDiff.Line>) : Phase
    class Text(val text: String, val baseName: String) : Phase
}

private fun ToolInput.mimes(): Array<String> {
    // Some apps do not know the type of an office file they hand over.
    fun types(vararg kinds: FileKind) = kinds.flatMap { it.mimeTypes }.toTypedArray() + "application/octet-stream"
    return when (this) {
        ToolInput.PDF, ToolInput.PDFS, ToolInput.TWO_PDFS -> arrayOf(MIME_PDF)
        ToolInput.IMAGES, ToolInput.CAMERA -> arrayOf("image/*")
        ToolInput.WORD -> types(FileKind.DOCUMENT)
        ToolInput.SHEET -> types(FileKind.SPREADSHEET, FileKind.CSV) + "text/plain"
        ToolInput.SLIDES -> types(FileKind.PRESENTATION)
        ToolInput.TEXT -> types(FileKind.TEXT, FileKind.MARKDOWN) + "text/*"
        ToolInput.SCANS -> arrayOf("image/*", MIME_PDF)
    }
}

/** A page of the new order; [id] stays the same when it is moved or turned. */
internal class PlacedPage(val id: Int, val spec: PdfOps.PageSpec)

/** Option values for every tool; only the ones the current tool shows are used. */
internal class Options {
    var pages by mutableStateOf("")
    var splitEvery by mutableStateOf(false)
    var everyN by mutableStateOf("1")
    var degrees by mutableIntStateOf(90)
    var compressLevel by mutableIntStateOf(1)
    var pageSize by mutableStateOf(PdfOps.PageSize.A4)
    var margin by mutableIntStateOf(1)
    var documentFilter by mutableStateOf(false)
    var imageFormat by mutableStateOf(PdfOps.ImageFormat.JPG)
    var dpi by mutableIntStateOf(150)
    var text by mutableStateOf("")
    var textSize by mutableFloatStateOf(56f)
    var opacity by mutableFloatStateOf(0.25f)
    var angle by mutableIntStateOf(45)
    var color by mutableIntStateOf(0xC62828)
    var position by mutableStateOf(PdfOps.Position.BOTTOM_CENTER)
    var numberFormat by mutableStateOf(PdfOps.NumberFormat.OF_TOTAL)
    var start by mutableStateOf("1")
    var password by mutableStateOf("")
    var password2 by mutableStateOf("")
    var allowPrint by mutableStateOf(true)
    var allowCopy by mutableStateOf(false)
    var allowEdit by mutableStateOf(false)
    val cropMm = mutableStateListOf("10", "10", "10", "10")
    var meta by mutableStateOf(PdfOps.Metadata())
    var metaLoaded by mutableStateOf(false)
    /** Organize: current page list. */
    val organize = mutableStateListOf<PlacedPage>()
    private var placed = 0

    fun place(spec: PdfOps.PageSpec) = PlacedPage(placed++, spec)

    /** What belongs to the file that was chosen before. */
    fun forget() {
        organize.clear()
        meta = PdfOps.Metadata()
        metaLoaded = false
    }
}

/** Asks for a place to save a file, given its type and name. */
private class SaveAs : ActivityResultContract<Pair<String, String>, Uri?>() {
    override fun createIntent(context: Context, input: Pair<String, String>): Intent = Intent(Intent.ACTION_CREATE_DOCUMENT)
        .addCategory(Intent.CATEGORY_OPENABLE).setType(input.first).putExtra(Intent.EXTRA_TITLE, input.second)

    override fun parseResult(resultCode: Int, intent: Intent?): Uri? = intent?.data.takeIf { resultCode == Activity.RESULT_OK }
}

private val OutputSaver = Saver<Output?, List<String>>(
    save = { out -> out?.let { o -> listOf(o.note.orEmpty()) + o.files.map { it.path } } },
    restore = { kept -> Output(kept.drop(1).map(::File), kept[0].ifEmpty { null }).takeIf { out -> out.files.isNotEmpty() && out.files.all { it.exists() } } },
)

@Composable
fun ToolScreen(
    container: AppContainer,
    tool: ToolId,
    onBack: () -> Unit,
    onOpen: (Uri) -> Unit,
    onOpenInViewer: (Uri, String) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val inputs = remember { mutableStateListOf<Picked>() }
    val opts = remember { Options() }
    // Kept for when Android ends the app behind the system's save dialog.
    var pending by rememberSaveable(stateSaver = OutputSaver) { mutableStateOf<Output?>(null) }
    var phase by remember { mutableStateOf(if (pending == null) Phase.Setup else Phase.Waiting) }
    var pageCount by remember { mutableIntStateOf(0) }
    var thumbs by remember { mutableStateOf<PageThumbs?>(null) }
    var locked by remember { mutableStateOf<LockedFile?>(null) }
    /** Whether the tool goes on once the password is there. */
    var goOn by remember { mutableStateOf(false) }
    var passwords by remember { mutableIntStateOf(0) }
    var error by remember { mutableStateOf<String?>(null) }
    var progress by remember { mutableStateOf<String?>(null) }
    var job by remember { mutableStateOf<Job?>(null) }
    val workDir = remember { File(context.cacheDir, "tools/${System.currentTimeMillis()}").apply { mkdirs() } }
    val copies = remember { WorkingCopies(container.files, workDir) }
    val defaultWatermark = stringResource(R.string.tool_watermark_default)
    LaunchedEffect(Unit) {
        if (opts.text.isEmpty()) opts.text = defaultWatermark
    }
    DisposableEffect(Unit) {
        onDispose {
            thumbs?.close()
            val last = job
            // What is being saved when the screen is left still goes where it was meant to go. A result that waits
            // stays: then it is Android that closes the screen, and brings it back later.
            container.appScope.launch(Dispatchers.IO) { last?.join(); if (pending == null) workDir.deleteRecursively() }
        }
    }

    /** For work that changes what is shown, which has to be done on the main thread. */
    fun onScreen(work: suspend CoroutineScope.() -> Unit) = scope.launch(Dispatchers.Main.immediate, block = work)

    fun describe(e: Throwable): String = when (e) {
        is ToolError -> context.getString(e.message0, *e.args)
        is OcrUnavailableException -> ocrErrorText(context, e)
        is InvalidPasswordException -> context.getString(R.string.pdf_password_wrong)
        is OutOfMemoryError -> context.getString(R.string.tool_too_large)
        else -> context.getString(R.string.tool_error, e.localizedMessage ?: e.javaClass.simpleName)
    }

    fun forgetFiles() {
        inputs.clear()
        opts.forget()
        thumbs?.close()
        thumbs = null
        pageCount = 0
        error = null
    }

    fun pick(uris: List<Uri>, replace: Boolean) = onScreen {
        val picked = uris.map { u ->
            runCatching { container.files.info(u) }.map { Picked(u, it.name, it.size) }.getOrElse { Picked(u, u.lastPathSegment?.substringAfterLast('/') ?: "file", null) }
        }
        if (replace) forgetFiles()
        error = null
        inputs.addAll(if (tool.input == ToolInput.TWO_PDFS) picked.take(2 - inputs.size) else picked)
    }

    // PDFs are looked at as soon as they are chosen: those with a password ask for it, and the pages are counted.
    LaunchedEffect(inputs.toList(), passwords) {
        locked = null
        if (tool.input !in setOf(ToolInput.PDF, ToolInput.PDFS, ToolInput.TWO_PDFS) || tool == ToolId.UNLOCK) return@LaunchedEffect
        withContext(Dispatchers.Main.immediate) {
            try {
                copies.keep(inputs.toList())
                for (p in inputs.toList()) copies.of(p)
                val first = inputs.singleOrNull()?.takeIf { tool.input == ToolInput.PDF } ?: return@withContext
                val file = copies.of(first).file
                val count = PdfOps.pageCount(file)
                pageCount = count
                if (tool == ToolId.ORGANIZE && opts.organize.isEmpty()) {
                    thumbs = PageThumbs(file)
                    opts.organize.addAll((0 until count).map { opts.place(PdfOps.PageSpec(it)) })
                }
                if (tool == ToolId.METADATA && !opts.metaLoaded) {
                    opts.meta = PdfOps.readMetadata(file)
                    opts.metaLoaded = true
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: LockedFile) {
                goOn = false
                locked = e
            } catch (e: Throwable) {
                error = describe(e)
            }
        }
    }

    val single = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) tool.viewerTool?.let { onOpenInViewer(uri, it) } ?: pick(listOf(uri), replace = true)
    }
    val multiple = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) pick(uris, replace = false)
    }

    // Saving: one file → "Save as" dialog; several → a folder. Until that is done the result is kept.
    fun save(write: suspend (Output) -> Phase) {
        val out = pending ?: return
        job = onScreen {
            val text = phase as? Phase.Text
            if (text == null) phase = Phase.Saving
            try {
                phase = withContext(NonCancellable) { write(out) }
                pending = null
                withContext(Dispatchers.IO) { out.files.firstOrNull()?.parentFile?.deleteRecursively() }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                val message = context.getString(R.string.error_save_failed)
                if (text != null) toast(context, message) else { error = message; phase = Phase.Waiting }
            }
        }
    }
    fun notSaved() {
        // Recognised text is still there to be saved another time.
        if (phase is Phase.Text) pending = null else if (pending != null) phase = Phase.Waiting
    }
    val saveFile = rememberLauncherForActivityResult(SaveAs()) { target ->
        if (target == null) notSaved() else save { out ->
            try {
                container.files.writeFile(target, out.files[0])
            } catch (e: Exception) {
                // The system has made a file for it already; an empty one is of no use.
                if (runCatching { container.files.info(target).size }.getOrNull() == 0L) {
                    withContext(Dispatchers.IO) { runCatching { DocumentsContract.deleteDocument(context.contentResolver, target) } }
                }
                throw e
            }
            val name = runCatching { container.files.info(target).name }.getOrDefault(out.files[0].name)
            Phase.Saved(target, out.mime, out.note ?: context.getString(R.string.tool_saved_to, name), phase as? Phase.Text)
        }
    }
    val saveFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { tree ->
        if (tree == null) notSaved() else save { out ->
            withContext(Dispatchers.IO) {
                val dir = DocumentFile.fromTreeUri(context, tree) ?: error("No folder")
                for (f in out.files) {
                    val doc = dir.createFile(mimeOf(f.name), f.name) ?: error("Cannot create ${f.name}")
                    container.files.writeFile(doc.uri, f)
                }
            }
            Phase.Saved(null, "", out.note ?: context.getString(R.string.tool_files_saved, out.files.size), null)
        }
    }

    fun askWhere() {
        val out = pending ?: return
        error = null
        if (phase !is Phase.Text) phase = Phase.Saving
        if (out.files.size == 1) saveFile.launch(out.mime to out.files[0].name) else saveFolder.launch(null)
    }

    fun run() {
        error = null
        progress = null
        phase = Phase.Running
        job = onScreen {
            try {
                val result = runTool(context, tool, inputs.toList(), opts, workDir, pageCount, copies) { step -> onScreen { progress = step } }
                when (result) {
                    is RunResult.Files -> { pending = result.output; askWhere() }
                    is RunResult.Compare -> phase = Phase.Diff(result.lines)
                    is RunResult.Text -> phase = Phase.Text(result.text, result.baseName)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: LockedFile) {
                phase = Phase.Setup
                goOn = true
                locked = e
            } catch (e: Throwable) {
                phase = Phase.Setup
                error = describe(e)
            }
        }
    }

    fun stop() {
        job?.cancel()
        phase = Phase.Setup
    }

    // Recognised text: copy, share or save it as a text or Word file.
    fun saveText(text: Phase.Text, word: Boolean) = onScreen {
        val file = runCatching {
            withContext(Dispatchers.IO) {
                val dir = File(workDir, "text-${System.nanoTime()}").apply { mkdirs() }
                if (word) File(dir, safeFileName("${text.baseName}.docx")).also { PdfOps.textToWord(text.text, it) }
                else File(dir, safeFileName("${text.baseName}.txt")).also { it.writeText(text.text) }
            }
        }.getOrNull()
        if (file == null) toast(context, context.getString(R.string.error_save_failed)) else { pending = Output(listOf(file)); askWhere() }
    }

    fun back() {
        val now = phase
        when {
            now is Phase.Running -> stop()
            now is Phase.Saved && now.text != null -> phase = now.text
            now is Phase.Diff -> phase = Phase.Setup
            else -> { if (now is Phase.Waiting) pending = null; onBack() }
        }
    }
    BackHandler(enabled = phase.let { it is Phase.Running || it is Phase.Waiting || it is Phase.Diff || it is Phase.Saved && it.text != null }) { back() }

    // Long work would stop when the screen goes dark.
    val view = LocalView.current
    val busy = phase is Phase.Running || phase is Phase.Saving
    DisposableEffect(busy) {
        view.keepScreenOn = busy
        onDispose { view.keepScreenOn = false }
    }

    Scaffold(
        topBar = {
            com.office.app.ui.design.PageTitleBar(title = stringResource(tool.title), onBack = ::back)
        },
    ) { padding ->
        // The lowest button stays above the keyboard.
        val inside = Modifier.padding(padding).consumeWindowInsets(padding).imePadding()
        when (val ph = phase) {
            is Phase.Diff -> DiffView(ph.lines, inside)
            is Phase.Text -> TextResult(
                text = ph.text,
                modifier = inside,
                onSaveText = { saveText(ph, word = false) },
                onSaveWord = { saveText(ph, word = true) },
                onShareFile = {
                    onScreen {
                        val file = container.files.exportFile(ph.baseName + ".txt")
                        withContext(Dispatchers.IO) { runCatching { file.writeText(ph.text) } }
                        shareUri(context, Uri.fromFile(file), "text/plain", context.getString(R.string.action_share))
                    }
                },
                onAgain = { forgetFiles(); phase = Phase.Setup },
            )
            is Phase.Waiting -> Done(Icons.Outlined.Save, stringResource(R.string.tool_not_saved), padding) {
                error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(bottom = 12.dp)) }
                Button(shape = ButtonShape, onClick = ::askWhere, modifier = Modifier.testTag("tool_save")) { Text(stringResource(R.string.action_save)) }
                TextButton(onClick = { pending = null; error = null; phase = Phase.Setup }, modifier = Modifier.testTag("tool_discard")) { Text(stringResource(R.string.action_cancel)) }
            }
            is Phase.Saved -> Done(Icons.Outlined.CheckCircle, ph.message, padding) {
                if (ph.uri != null) {
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Button(shape = ButtonShape, onClick = { onOpen(ph.uri) }) { Text(stringResource(R.string.tool_open_result)) }
                        OutlinedButton(shape = ButtonShape, onClick = { shareUri(context, ph.uri, ph.mime, context.getString(R.string.action_share)) }) {
                            Text(stringResource(R.string.tool_share_result))
                        }
                    }
                    if (!GoogleDrive.isFrom(ph.uri) && remember { GoogleDrive.installed(context) }) {
                        TextButton(onClick = { saveToDrive(context, listOf(ph.uri), ph.mime) }, modifier = Modifier.padding(top = 4.dp).testTag("tool_drive")) {
                            Text(stringResource(R.string.drive_save))
                        }
                    }
                }
                TextButton(onClick = { forgetFiles(); phase = Phase.Setup }, modifier = Modifier.testTag("tool_again")) {
                    Text(stringResource(R.string.tool_again))
                }
            }
            else -> Column(inside.fillMaxSize()) {
                Column(
                    Modifier.weight(1f).fillMaxWidth().then(
                        if (tool == ToolId.ORGANIZE && opts.organize.isNotEmpty()) Modifier else Modifier.verticalScroll(rememberScrollState()),
                    ).padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(stringResource(tool.desc), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    InputSection(
                        tool, inputs, pageCount, !busy,
                        onPickSingle = { single.launch(tool.input.mimes()) },
                        onPickMore = { multiple.launch(tool.input.mimes()) },
                    )
                    error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag("tool_error")) }
                    locked?.let { l ->
                        LockedCard(l) { password ->
                            locked = null
                            copies.unlock(l.picked, password)
                            if (goOn) run() else passwords++
                        }
                    }
                    if (inputs.isNotEmpty() && locked == null) {
                        if (tool.input == ToolInput.PDFS && inputs.size < 2) Text(stringResource(R.string.pdf_merge_need_two), style = MaterialTheme.typography.bodyMedium)
                        ToolOptions(tool, opts, pageCount, thumbs, Modifier.weight(1f))
                    }
                }
                com.office.app.ui.design.FloatingBar(Modifier.navigationBarsPadding()) {
                    Column(Modifier.fillMaxWidth().padding(16.dp)) {
                        if (busy) {
                            LinearProgressIndicator(Modifier.fillMaxWidth())
                            Spacer(Modifier.height(8.dp))
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(progress ?: stringResource(R.string.tool_working), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f).testTag("tool_progress"))
                                if (ph is Phase.Running) TextButton(onClick = ::stop, modifier = Modifier.testTag("tool_stop")) { Text(stringResource(R.string.action_cancel)) }
                            }
                        } else {
                            Button(
                                shape = ButtonShape,
                                onClick = ::run,
                                enabled = locked == null && ready(tool, inputs.size, opts, pageCount),
                                modifier = Modifier.fillMaxWidth().testTag("tool_run"),
                            ) { Text(stringResource(R.string.tool_run)) }
                        }
                    }
                }
            }
        }
    }
}

/** What there is to say and do when a tool has finished. */
@Composable
private fun Done(icon: ImageVector, message: String, padding: PaddingValues, actions: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(icon, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(56.dp))
        Spacer(Modifier.height(12.dp))
        Text(message, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center, modifier = Modifier.testTag("tool_result"))
        Spacer(Modifier.height(20.dp))
        actions()
    }
}

/** Asks for the password of one of the files. */
@Composable
private fun LockedCard(l: LockedFile, onPassword: (String) -> Unit) {
    var password by remember(l) { mutableStateOf("") }
    val focus = remember { FocusRequester() }
    val done = { if (password.isNotEmpty()) onPassword(password) }
    LaunchedEffect(l) { focus.requestFocus() }
    OutlinedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.Lock, null, tint = MaterialTheme.colorScheme.primary)
                Column(Modifier.padding(start = 12.dp)) {
                    Text(stringResource(R.string.pdf_password_title), style = MaterialTheme.typography.titleSmall)
                    Text(l.picked.name, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.testTag("tool_locked_file"))
                }
            }
            val wrong = l.wrong && password.isEmpty()
            OutlinedTextField(
                password, { password = it },
                label = { Text(stringResource(R.string.pdf_password_label)) },
                singleLine = true,
                isError = wrong,
                supportingText = if (wrong) ({ Text(stringResource(R.string.pdf_password_wrong)) }) else null,
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { done() }),
                modifier = Modifier.fillMaxWidth().focusRequester(focus).testTag("tool_file_password"),
            )
            Button(shape = ButtonShape, onClick = done, enabled = password.isNotEmpty(), modifier = Modifier.align(Alignment.End).testTag("tool_file_unlock")) {
                Text(stringResource(R.string.pdf_unlock))
            }
        }
    }
}

private fun ready(tool: ToolId, count: Int, o: Options, pages: Int): Boolean = when (tool.input) {
    ToolInput.PDFS -> count >= 2
    ToolInput.TWO_PDFS -> count == 2
    ToolInput.IMAGES, ToolInput.CAMERA, ToolInput.SCANS -> count >= 1
    else -> count == 1
} && when (tool) {
    ToolId.SPLIT -> if (o.splitEvery) (o.everyN.toIntOrNull() ?: 0) >= 1 else PageRanges.parse(o.pages, pages) != null
    ToolId.ROTATE -> o.pages.isBlank() || PageRanges.parse(o.pages, pages) != null
    ToolId.CROP -> o.cropMm.all { millimetres(it) != null } && (o.pages.isBlank() || PageRanges.parse(o.pages, pages) != null)
    ToolId.DELETE_PAGES -> PageRanges.parse(o.pages, pages).let { it != null && it.size < pages }
    ToolId.PROTECT -> o.password.isNotEmpty() && o.password == o.password2
    ToolId.UNLOCK -> o.password.isNotEmpty()
    ToolId.WATERMARK -> o.text.isNotBlank()
    ToolId.PAGE_NUMBERS -> o.start.toIntOrNull() != null
    ToolId.ORGANIZE -> o.organize.isNotEmpty()
    else -> true
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun InputSection(
    tool: ToolId,
    inputs: MutableList<Picked>,
    pageCount: Int,
    enabled: Boolean,
    onPickSingle: () -> Unit,
    onPickMore: () -> Unit,
) {
    val context = LocalContext.current
    val many = tool.input in setOf(ToolInput.PDFS, ToolInput.IMAGES, ToolInput.CAMERA, ToolInput.TWO_PDFS, ToolInput.SCANS)
    if (inputs.isEmpty()) {
        Button(shape = ButtonShape, onClick = if (many) onPickMore else onPickSingle, modifier = Modifier.fillMaxWidth().testTag("tool_pick")) {
            Text(stringResource(if (tool.input == ToolInput.IMAGES) R.string.tool_choose_images else if (many) R.string.tool_choose_files else R.string.tool_choose_file))
        }
        return
    }
    inputs.forEachIndexed { i, p ->
        OutlinedCard(Modifier.fillMaxWidth()) {
            Row(Modifier.padding(start = 12.dp, end = 4.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        if (tool == ToolId.COMPARE) stringResource(if (i == 0) R.string.tool_compare_first else R.string.tool_compare_second) + " · " + p.name else p.name,
                        style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                    val detail = listOfNotNull(
                        p.size?.let { formatSize(context, it) },
                        if (!many && pageCount > 0) stringResource(R.string.tool_page_count, pageCount) else null,
                    ).joinToString(" · ")
                    if (detail.isNotEmpty()) Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (many) {
                    IconButton(onClick = { if (i > 0) inputs.add(i - 1, inputs.removeAt(i)) }, enabled = enabled && i > 0) {
                        Icon(Icons.Default.KeyboardArrowUp, stringResource(R.string.tool_move_up))
                    }
                    IconButton(onClick = { if (i < inputs.size - 1) inputs.add(i + 1, inputs.removeAt(i)) }, enabled = enabled && i < inputs.size - 1) {
                        Icon(Icons.Default.KeyboardArrowDown, stringResource(R.string.tool_move_down))
                    }
                    IconButton(onClick = { inputs.removeAt(i) }, enabled = enabled) { Icon(Icons.Default.Close, stringResource(R.string.tool_remove)) }
                }
            }
        }
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        when {
            tool.input == ToolInput.TWO_PDFS -> if (inputs.size < 2) OutlinedButton(shape = ButtonShape, onClick = onPickMore, enabled = enabled) { Text(stringResource(R.string.tool_add_more)) }
            many -> OutlinedButton(shape = ButtonShape, onClick = onPickMore, enabled = enabled) {
                Icon(Icons.Default.Add, null)
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.tool_add_more))
            }
            else -> OutlinedButton(shape = ButtonShape, onClick = onPickSingle, enabled = enabled) { Text(stringResource(R.string.tool_change_file)) }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun <T> ChoiceRow(label: Int, choices: List<Pair<T, String>>, selected: T, onSelect: (T) -> Unit) {
    Column {
        Text(stringResource(label), style = MaterialTheme.typography.labelLarge)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            choices.forEach { (v, text) -> FilterChip(selected = v == selected, onClick = { onSelect(v) }, label = { Text(text) }) }
        }
    }
}

@Composable
private fun PagesField(o: Options, pageCount: Int, allowAll: Boolean = false) {
    val valid = o.pages.isBlank() && allowAll || PageRanges.parse(o.pages, pageCount) != null
    OutlinedTextField(
        o.pages, { o.pages = it },
        label = { Text(stringResource(if (allowAll) R.string.tool_pages_optional else R.string.tool_pages)) },
        placeholder = { Text(stringResource(R.string.tool_pages_hint)) },
        isError = !valid && o.pages.isNotBlank(),
        supportingText = { if (!valid && o.pages.isNotBlank() && pageCount > 0) Text(stringResource(R.string.tool_pages_invalid, pageCount)) },
        singleLine = true,
        modifier = Modifier.fillMaxWidth().testTag("tool_pages"),
    )
}

@Composable
private fun SwitchRow(label: Int, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Text(stringResource(label), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        Switch(checked, onChange)
    }
}

@Composable
private fun CheckRow(label: Int, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Checkbox(checked, onChange)
        Text(stringResource(label), style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun SliderRow(label: Int, value: Float, range: ClosedFloatingPointRange<Float>, display: String, onChange: (Float) -> Unit) {
    Column {
        Row {
            Text(stringResource(label), Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
            Text(display, style = MaterialTheme.typography.labelLarge)
        }
        Slider(value, onChange, valueRange = range)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ToolOptions(tool: ToolId, o: Options, pageCount: Int, thumbs: PageThumbs?, modifier: Modifier) {
    when (tool) {
        ToolId.MERGE -> Text(stringResource(R.string.tool_merge_order), style = MaterialTheme.typography.bodySmall)
        ToolId.SPLIT -> {
            ChoiceRow(
                R.string.tool_split_mode,
                listOf(false to stringResource(R.string.tool_split_mode_extract), true to stringResource(R.string.tool_split_mode_every)),
                o.splitEvery,
            ) { o.splitEvery = it }
            if (o.splitEvery) {
                OutlinedTextField(
                    o.everyN, { v -> o.everyN = v.filter { it.isDigit() }.take(4) },
                    label = { Text(stringResource(R.string.tool_split_every_n)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth(),
                )
            } else PagesField(o, pageCount)
        }
        ToolId.ROTATE -> {
            ChoiceRow(R.string.tool_rotate_by, listOf(90 to "90°", 180 to "180°", 270 to "270°"), o.degrees) { o.degrees = it }
            PagesField(o, pageCount, allowAll = true)
        }
        ToolId.DELETE_PAGES -> PagesField(o, pageCount)
        ToolId.ORGANIZE -> OrganizeGrid(o, thumbs, modifier)
        ToolId.COMPRESS -> ChoiceRow(
            R.string.tool_compress_level,
            listOf(0 to stringResource(R.string.tool_compress_low), 1 to stringResource(R.string.tool_compress_medium), 2 to stringResource(R.string.tool_compress_high)),
            o.compressLevel,
        ) { o.compressLevel = it }
        ToolId.IMAGES_TO_PDF -> {
            ChoiceRow(
                R.string.tool_page_size,
                listOf(PdfOps.PageSize.A4 to "A4", PdfOps.PageSize.LETTER to "Letter", PdfOps.PageSize.FIT to stringResource(R.string.tool_page_size_fit)),
                o.pageSize,
            ) { o.pageSize = it }
            ChoiceRow(
                R.string.tool_margin,
                listOf(0 to stringResource(R.string.tool_margin_none), 1 to stringResource(R.string.tool_margin_small), 2 to stringResource(R.string.tool_margin_large)),
                o.margin,
            ) { o.margin = it }
            SwitchRow(R.string.tool_document_filter, o.documentFilter) { o.documentFilter = it }
        }
        ToolId.PDF_TO_IMAGES -> {
            ChoiceRow(R.string.tool_image_format, listOf(PdfOps.ImageFormat.JPG to "JPG", PdfOps.ImageFormat.PNG to "PNG"), o.imageFormat) { o.imageFormat = it }
            ChoiceRow(
                R.string.tool_quality,
                listOf(72 to stringResource(R.string.tool_dpi_screen), 150 to stringResource(R.string.tool_dpi_standard), 300 to stringResource(R.string.tool_dpi_high)),
                o.dpi,
            ) { o.dpi = it }
        }
        ToolId.PDF_TO_WORD -> Text(stringResource(R.string.tool_pdf_to_word_note), style = MaterialTheme.typography.bodySmall)
        ToolId.OCR, ToolId.SEARCHABLE_PDF -> Text(stringResource(R.string.tool_ocr_note), style = MaterialTheme.typography.bodySmall)
        ToolId.WATERMARK -> {
            OutlinedTextField(o.text, { o.text = it }, label = { Text(stringResource(R.string.tool_watermark_text)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
            SliderRow(R.string.tool_size, o.textSize, 16f..120f, "${o.textSize.toInt()} pt") { o.textSize = it }
            SliderRow(R.string.tool_opacity, o.opacity, 0.05f..1f, "${(o.opacity * 100).toInt()}%") { o.opacity = it }
            ChoiceRow(R.string.tool_angle, listOf(0 to "0°", 45 to "45°", 90 to "90°"), o.angle) { o.angle = it }
            Column {
                Text(stringResource(R.string.tool_color), style = MaterialTheme.typography.labelLarge)
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.padding(top = 6.dp)) {
                    listOf(0xC62828, 0x1B1C1E, 0x2F5BC4, 0x2E7D32, 0x757575).forEach { c ->
                        val selected = o.color == c
                        Box(
                            Modifier.size(32.dp)
                                .background(Color(0xFF000000 or c.toLong()), CircleShape)
                                .border(if (selected) 3.dp else 0.dp, MaterialTheme.colorScheme.primary, CircleShape)
                                .clickable { o.color = c },
                        )
                    }
                }
            }
        }
        ToolId.PAGE_NUMBERS -> {
            ChoiceRow(
                R.string.tool_position,
                listOf(
                    PdfOps.Position.TOP_LEFT to stringResource(R.string.tool_pos_top_left),
                    PdfOps.Position.TOP_CENTER to stringResource(R.string.tool_pos_top_center),
                    PdfOps.Position.TOP_RIGHT to stringResource(R.string.tool_pos_top_right),
                    PdfOps.Position.BOTTOM_LEFT to stringResource(R.string.tool_pos_bottom_left),
                    PdfOps.Position.BOTTOM_CENTER to stringResource(R.string.tool_pos_bottom_center),
                    PdfOps.Position.BOTTOM_RIGHT to stringResource(R.string.tool_pos_bottom_right),
                ),
                o.position,
            ) { o.position = it }
            val word = stringResource(R.string.tool_number_page_word)
            ChoiceRow(
                R.string.tool_number_format,
                listOf(PdfOps.NumberFormat.PLAIN to "1", PdfOps.NumberFormat.OF_TOTAL to "1 / N", PdfOps.NumberFormat.PAGE_WORD to "$word 1"),
                o.numberFormat,
            ) { o.numberFormat = it }
            OutlinedTextField(
                o.start, { v -> o.start = v.filter { it.isDigit() }.take(5) },
                label = { Text(stringResource(R.string.tool_start_number)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.fillMaxWidth(),
            )
        }
        ToolId.PROTECT -> {
            PasswordField(R.string.tool_password, o.password) { o.password = it }
            PasswordField(R.string.tool_password_confirm, o.password2, isError = o.password2.isNotEmpty() && o.password != o.password2) { o.password2 = it }
            if (o.password2.isNotEmpty() && o.password != o.password2) {
                Text(stringResource(R.string.tool_password_mismatch), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            }
            CheckRow(R.string.tool_allow_print, o.allowPrint) { o.allowPrint = it }
            CheckRow(R.string.tool_allow_copy, o.allowCopy) { o.allowCopy = it }
            CheckRow(R.string.tool_allow_edit, o.allowEdit) { o.allowEdit = it }
        }
        ToolId.UNLOCK -> PasswordField(R.string.tool_password, o.password) { o.password = it }
        ToolId.CROP -> {
            Text(stringResource(R.string.tool_crop_margins), style = MaterialTheme.typography.labelLarge)
            val labels = listOf(R.string.tool_crop_left, R.string.tool_crop_top, R.string.tool_crop_right, R.string.tool_crop_bottom)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                labels.forEachIndexed { i, l ->
                    OutlinedTextField(
                        o.cropMm[i], { v -> o.cropMm[i] = v.filter { it.isDigit() || it in ".,\u066B" }.take(6) },
                        label = { Text(stringResource(l), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        singleLine = true,
                        isError = millimetres(o.cropMm[i]) == null,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        modifier = Modifier.width(80.dp).testTag("tool_crop_$i"),
                    )
                }
            }
            PagesField(o, pageCount, allowAll = true)
        }
        ToolId.FLATTEN -> Text(stringResource(R.string.tool_flatten_note), style = MaterialTheme.typography.bodySmall)
        ToolId.METADATA -> {
            val m = o.meta
            MetaField(R.string.tool_meta_title, m.title) { o.meta = o.meta.copy(title = it) }
            MetaField(R.string.tool_meta_author, m.author) { o.meta = o.meta.copy(author = it) }
            MetaField(R.string.tool_meta_subject, m.subject) { o.meta = o.meta.copy(subject = it) }
            MetaField(R.string.tool_meta_keywords, m.keywords) { o.meta = o.meta.copy(keywords = it) }
            MetaField(R.string.tool_meta_creator, m.creator) { o.meta = o.meta.copy(creator = it) }
            MetaField(R.string.tool_meta_producer, m.producer) { o.meta = o.meta.copy(producer = it) }
            TextButton(onClick = { o.meta = PdfOps.Metadata() }) { Text(stringResource(R.string.tool_meta_clear)) }
        }
        else -> {}
    }
}

@Composable
private fun PasswordField(label: Int, value: String, isError: Boolean = false, onChange: (String) -> Unit) {
    OutlinedTextField(
        value, onChange,
        label = { Text(stringResource(label)) },
        singleLine = true,
        isError = isError,
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun MetaField(label: Int, value: String, onChange: (String) -> Unit) {
    OutlinedTextField(value, onChange, label = { Text(stringResource(label)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
}

@Composable
private fun OrganizeGrid(o: Options, thumbs: PageThumbs?, modifier: Modifier) {
    LazyVerticalGrid(
        columns = GridCells.Adaptive(104.dp),
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        contentPadding = PaddingValues(bottom = 8.dp),
    ) {
        itemsIndexed(o.organize, key = { _, p -> p.id }) { i, page ->
            val spec = page.spec
            fun move(to: Int) { o.organize.add(to, o.organize.removeAt(i)) }
            var menu by remember { mutableStateOf(false) }
            Column(Modifier.animateItem(), horizontalAlignment = Alignment.CenterHorizontally) {
                Box(
                    Modifier.fillMaxWidth().aspectRatio(0.72f).clip(RoundedCornerShape(6.dp)).background(MaterialTheme.colorScheme.surfaceVariant),
                    contentAlignment = Alignment.Center,
                ) {
                    if (spec.isBlank) Box(Modifier.fillMaxSize().padding(6.dp).background(Color.White)) else {
                        val picture by produceState<Bitmap?>(null, thumbs, spec.source) { value = thumbs?.of(spec.source) }
                        picture?.let { PageOnItsSide(it, spec.rotation) }
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        if (spec.isBlank) stringResource(R.string.tool_blank_page) else "${spec.source + 1}",
                        style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier.weight(1f).padding(start = 4.dp),
                        maxLines = 1,
                    )
                    Box {
                        IconButton(onClick = { menu = true }, modifier = Modifier.size(32.dp).testTag("tool_page_menu_$i")) { Icon(Icons.Default.MoreVert, stringResource(R.string.action_more)) }
                        DropdownMenu(menu, onDismissRequest = { menu = false }) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.tool_move_up)) },
                                leadingIcon = { Icon(Icons.AutoMirrored.Filled.ArrowBack, null) },
                                enabled = i > 0,
                                onClick = { menu = false; move(i - 1) },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.tool_move_down)) },
                                leadingIcon = { Icon(Icons.AutoMirrored.Filled.ArrowForward, null) },
                                enabled = i < o.organize.size - 1,
                                onClick = { menu = false; move(i + 1) },
                            )
                            if (!spec.isBlank) DropdownMenuItem(
                                text = { Text(stringResource(R.string.tool_rotate_right)) },
                                leadingIcon = { Icon(Icons.Outlined.RotateRight, null) },
                                onClick = { menu = false; o.organize[i] = PlacedPage(page.id, spec.copy(rotation = (spec.rotation + 90) % 360)) },
                            )
                            DropdownMenuItem(text = { Text(stringResource(R.string.tool_duplicate)) }, onClick = { menu = false; o.organize.add(i + 1, o.place(spec)) })
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.tool_insert_blank)) },
                                onClick = { menu = false; o.organize.add(i + 1, o.place(PdfOps.PageSpec(-1))) },
                            )
                            HorizontalDivider()
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.action_delete), color = MaterialTheme.colorScheme.error) },
                                enabled = o.organize.size > 1,
                                onClick = { menu = false; o.organize.removeAt(i) },
                            )
                        }
                    }
                }
            }
        }
    }
}

/** [picture] turned by [degrees], as large as fits. */
@Composable
private fun PageOnItsSide(picture: Bitmap, degrees: Int) {
    Image(
        picture.asImageBitmap(), null, contentScale = ContentScale.Fit,
        modifier = Modifier.fillMaxSize().padding(4.dp).graphicsLayer {
            rotationZ = degrees.toFloat()
            if (degrees % 180 != 0) {
                val upright = minOf(size.width / picture.width, size.height / picture.height)
                val turned = minOf(size.width / picture.height, size.height / picture.width)
                scaleX = turned / upright
                scaleY = turned / upright
            }
        },
    )
}

/** A line of a comparison, or a row of lines that are the same in both files and are only shown when asked for. */
private sealed interface DiffRow {
    class Line(val line: TextDiff.Line) : DiffRow
    class Same(val lines: List<TextDiff.Line>) : DiffRow
}

/** [lines] with only a few of those around each change; [isPage] tells the lines that name a page, which stay for the changes on it. */
private fun around(lines: List<TextDiff.Line>, isPage: (String) -> Boolean): List<DiffRow> {
    val out = ArrayList<DiffRow>()
    var i = 0
    while (i < lines.size) {
        val from = i
        while (i < lines.size && lines[i].kind == TextDiff.Kind.SAME) i++
        val same = lines.subList(from, i)
        val before = if (from == 0) 0 else 3
        val after = if (i == lines.size) 0 else 3
        if (same.size <= before + after + 2) same.mapTo(out) { DiffRow.Line(it) } else {
            val hidden = same.subList(before, same.size - after)
            same.take(before).mapTo(out) { DiffRow.Line(it) }
            out += DiffRow.Same(hidden)
            if (after > 0 && same.takeLast(after).none { isPage(it.text) }) hidden.lastOrNull { isPage(it.text) }?.let { out += DiffRow.Line(it) }
            same.takeLast(after).mapTo(out) { DiffRow.Line(it) }
        }
        while (i < lines.size && lines[i].kind != TextDiff.Kind.SAME) out += DiffRow.Line(lines[i++])
    }
    return out
}

@Composable
private fun DiffView(lines: List<TextDiff.Line>, modifier: Modifier) {
    val added = lines.count { it.kind == TextDiff.Kind.ADDED }
    val removed = lines.count { it.kind == TextDiff.Kind.REMOVED }
    val label = stringResource(R.string.tool_page_label, 0)
    val rows = remember(lines) {
        val at = label.indexOfFirst(Char::isDigit)
        val (start, end) = label.take(at) to label.drop(at + 1)
        fun isPage(t: String) = at >= 0 && t.length > start.length + end.length && t.startsWith(start) && t.endsWith(end) && t.substring(start.length, t.length - end.length).all(Char::isDigit)
        mutableStateListOf<DiffRow>().apply { addAll(around(lines, ::isPage)) }
    }
    Column(modifier.fillMaxSize()) {
        Text(
            if (added + removed == 0) stringResource(R.string.tool_compare_same) else stringResource(R.string.tool_compare_summary, added, removed),
            style = MaterialTheme.typography.titleSmall,
            modifier = Modifier.padding(16.dp).testTag("tool_result"),
        )
        HorizontalDivider()
        LazyColumn(Modifier.fillMaxSize().navigationBarsPadding(), contentPadding = PaddingValues(vertical = 4.dp)) {
            itemsIndexed(rows) { i, row ->
                when (row) {
                    is DiffRow.Same -> Text(
                        "\u22EF ${row.lines.size}",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth().clickable { rows.removeAt(i); rows.addAll(i, row.lines.map { DiffRow.Line(it) }) }.padding(12.dp).testTag("tool_same_lines"),
                    )
                    is DiffRow.Line -> {
                        val (bg, prefix) = when (row.line.kind) {
                            TextDiff.Kind.ADDED -> Color(0x332E7D32) to "+ "
                            TextDiff.Kind.REMOVED -> Color(0x33C62828) to "− "
                            TextDiff.Kind.SAME -> Color.Transparent to "  "
                        }
                        Text(
                            prefix + row.line.text,
                            fontFamily = FontFamily.Monospace,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.fillMaxWidth().background(bg).padding(horizontal = 12.dp, vertical = 2.dp),
                        )
                    }
                }
            }
        }
    }
}

/** [text] in pieces, which are laid out one by one: a whole book at once would stop the screen. */
internal fun pieces(text: String, most: Int = 2000): List<String> {
    val out = ArrayList<String>()
    val lines = ArrayList<String>()
    var size = 0
    fun close() { if (lines.isNotEmpty()) out += lines.joinToString("\n"); lines.clear(); size = 0 }
    for (line in text.split('\n')) {
        if (size > 0 && size + line.length > most) close()
        lines += line
        size += line.length + 1
    }
    close()
    return out
}

/** Recognised text, ready to be copied, shared or saved as a text or Word file. */
@Composable
private fun TextResult(text: String, modifier: Modifier, onSaveText: () -> Unit, onSaveWord: () -> Unit, onShareFile: () -> Unit, onAgain: () -> Unit) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    Column(modifier.fillMaxSize()) {
        Surface(
            Modifier.weight(1f).fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            shape = RoundedCornerShape(CardRadius),
            color = cardColor(),
            border = cardBorder(),
        ) {
            val parts = remember(text) { pieces(text) }
            SelectionContainer {
                LazyColumn(Modifier.fillMaxSize().testTag("ocr_text"), contentPadding = PaddingValues(16.dp)) {
                    items(parts) { Text(it, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.fillMaxWidth()) }
                }
            }
        }
        com.office.app.ui.design.FloatingBar(Modifier.navigationBarsPadding()) {
            Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        shape = ButtonShape,
                        onClick = {
                            // Android hands only so much from one app to another.
                            val copied = runCatching { clipboard.setText(AnnotatedString(text)) }.isSuccess
                            toast(context, context.getString(if (copied) R.string.copied else R.string.ocr_too_long))
                        },
                        modifier = Modifier.weight(1f).testTag("ocr_copy"),
                    ) {
                        Icon(Icons.Outlined.ContentCopy, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.ocr_copy))
                    }
                    OutlinedButton(
                        shape = ButtonShape,
                        onClick = {
                            if (text.length > 100_000) { onShareFile(); return@OutlinedButton }
                            val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
                            runCatching { context.startActivity(Intent.createChooser(send, context.getString(R.string.action_share))) }
                                .onFailure { toast(context, context.getString(R.string.error_no_app)) }
                        },
                        modifier = Modifier.weight(1f).testTag("ocr_share"),
                    ) {
                        Icon(Icons.Outlined.Share, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.action_share))
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(shape = ButtonShape, onClick = onSaveText, modifier = Modifier.weight(1f).testTag("ocr_save_text")) {
                        Text(stringResource(R.string.ocr_save_text), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    OutlinedButton(shape = ButtonShape, onClick = onSaveWord, modifier = Modifier.weight(1f).testTag("ocr_save_word")) {
                        Text(stringResource(R.string.ocr_save_word), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                TextButton(onClick = onAgain, modifier = Modifier.align(Alignment.CenterHorizontally)) { Text(stringResource(R.string.tool_again)) }
            }
        }
    }
}
