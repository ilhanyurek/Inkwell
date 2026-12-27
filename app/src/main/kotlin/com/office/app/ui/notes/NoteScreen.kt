package com.office.app.ui.notes

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.office.app.AppContainer
import com.office.app.R
import com.office.app.data.GoogleDrive
import com.office.app.data.LockedPdfException
import com.office.app.export.printPdf
import com.office.app.ui.common.ErrorScreen
import com.office.app.ui.common.LoadingScreen
import com.office.app.ui.common.shareUri
import com.office.app.ui.common.toast
import com.office.app.ui.design.BackChevron
import com.office.app.ui.drive.saveToDrive
import com.office.app.ui.ink.BesideCutout
import com.office.app.ui.ink.InkBarButton
import com.office.app.ui.ink.InkCanvasView
import com.office.app.ui.ink.InkEditor
import com.office.app.ui.ink.InkIcons
import com.office.app.ui.ink.InkNotices
import com.office.app.ui.ink.InkPageButton
import com.office.app.ui.ink.InkPageChip
import com.office.app.ui.ink.InkSpot
import com.office.app.ui.ink.InkSurface
import com.office.app.ui.ink.InkTools
import com.office.app.ui.ink.InkTopBar
import com.office.app.ui.ink.InkUndoRedo
import com.office.app.ui.ink.PenAndTouch
import com.office.app.ui.ink.StrayTouchGuard
import com.office.app.ui.ink.sheetColor
import com.office.app.ui.pdf.MarkIcons
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** A handwritten note: its pages, with the writing tools above them. */
@Composable
fun NoteScreen(container: AppContainer, id: String, onBack: () -> Unit) {
    val vm = viewModel(key = "note:$id") { NoteViewModel(container, id) }
    val editor = vm.editor
    when {
        vm.missing -> ErrorScreen(stringResource(R.string.note_missing), onBack)
        editor == null -> LoadingScreen(onBack)
        else -> NoteEditor(container, vm, editor, onBack)
    }
}

@Composable
private fun NoteEditor(container: AppContainer, vm: NoteViewModel, editor: InkEditor, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val doc = editor.doc
    val settings = editor.settings
    val notes by container.notes.notes.collectAsStateWithLifecycle()
    val name = notes?.firstOrNull { it.id == vm.id }?.title.orEmpty()
    val title = name.ifBlank { stringResource(R.string.untitled) }
    val page = doc.pages.getOrNull(editor.currentPage) ?: doc.pages.first()
    val view = remember(editor) {
        InkCanvasView(context, editor, vm.files).apply {
            scrollToPage(editor.currentPage)
            onAddPage = { scrollToPage(vm.addPage(doc.pages.size), smooth = true) }
        }
    }
    view.readOnly = vm.reading
    StrayTouchGuard(view, on = settings.prefs.guardEdges && !vm.reading)

    var renaming by remember { mutableStateOf(false) }
    var pagesOpen by remember { mutableStateOf(false) }
    var paperOpen by remember { mutableStateOf(false) }
    var penOpen by remember { mutableStateOf(false) }

    // Work that takes a moment: only one thing at a time, with a bar that shows it.
    var working by remember { mutableStateOf(false) }
    fun work(job: suspend () -> Unit) {
        if (working) return
        working = true
        scope.launch {
            try {
                job()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                toast(context, context.getString(R.string.note_export_failed))
            } catch (_: OutOfMemoryError) {
                toast(context, context.getString(R.string.note_export_failed))
            } finally {
                working = false
            }
        }
    }
    fun outFile(suffix: String) = File(container.files.exportsDir(), noteFileName(title) + suffix)
    fun share(f: File, mime: String) = shareUri(context, Uri.fromFile(f), mime, context.getString(R.string.action_share))
    val drive = remember { GoogleDrive.installed(context) }

    val savePdf = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { uri ->
        if (uri != null) work {
            val f = outFile(".pdf")
            container.files.filling(uri) {
                vm.writePdf(f)
                container.files.writeFile(uri, f)
            }
            toast(context, context.getString(R.string.exported))
        }
    }

    // Pictures

    fun place(uri: Uri, done: () -> Unit = {}) = work {
        val spot = view.middle() ?: InkSpot(page.id, page.width / 2, page.height / 2)
        if (!vm.addPicture(context, uri, spot)) toast(context, context.getString(R.string.scan_image_failed))
        done()
    }
    var photo by rememberSaveable { mutableStateOf<String?>(null) }
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        val f = photo?.let(::File)
        photo = null
        if (f != null) { if (ok) place(Uri.fromFile(f)) { f.delete() } else f.delete() }
    }
    val gallery = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri -> if (uri != null) place(uri) }
    fun picture(fromCamera: Boolean) = runCatching {
        if (fromCamera) {
            val f = File(container.files.exportsDir(), "note_${System.currentTimeMillis()}.jpg")
            photo = f.path
            camera.launch(FileProvider.getUriForFile(context, "${context.packageName}.files", f))
        } else {
            gallery.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
        }
    }.onFailure { toast(context, context.getString(R.string.error_no_app)) }

    // Pages of a PDF

    var pdfAt by rememberSaveable { mutableIntStateOf(-1) }
    val pdf = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val at = pdfAt
        pdfAt = -1
        if (uri != null && at >= 0) work {
            try {
                view.scrollToPage(vm.addPdfPages(at) { container.files.openInput(uri) })
            } catch (_: LockedPdfException) {
                toast(context, context.getString(R.string.note_pdf_locked))
            } catch (_: java.io.IOException) {
                toast(context, context.getString(R.string.error_cannot_read_pdf))
            }
        }
    }

    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceDim).testTag("note_screen")) {
        InkTopBar(view) {
            BackChevron(onBack, Modifier.testTag("note_back"))
            Text(
                title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).clip(RoundedCornerShape(8.dp)).clickable(onClickLabel = stringResource(R.string.action_rename)) { renaming = true }.padding(horizontal = 6.dp, vertical = 8.dp).testTag("note_title"),
            )
            InkPageButton(editor) { pagesOpen = true }
            if (!vm.reading) InkUndoRedo(editor, view)
            InkBarButton(if (vm.reading) MarkIcons.Pen else InkIcons.Read, stringResource(if (vm.reading) R.string.note_write else R.string.note_read), "note_reading") {
                editor.endTyping()
                editor.clearSelection()
                vm.reading = !vm.reading
            }
            Box {
                var menu by remember { mutableStateOf(false) }
                InkBarButton(Icons.Rounded.MoreVert, stringResource(R.string.action_more), "note_menu") { menu = true }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    @Composable
                    fun entry(label: Int, tag: String = "", action: () -> Unit) =
                        DropdownMenuItem(text = { Text(stringResource(label)) }, onClick = { menu = false; editor.endTyping(); action() }, modifier = Modifier.testTag(tag))
                    entry(R.string.action_rename) { renaming = true }
                    if (page.pdf == null) entry(R.string.note_paper, "note_menu_paper") { paperOpen = true }
                    entry(R.string.scan_add_page, "note_menu_add_page") { view.scrollToPage(vm.addPage(editor.currentPage + 1), smooth = true) }
                    entry(if (page.bookmarked) R.string.pdf_bookmark_remove else R.string.pdf_bookmark_add) { vm.toggleBookmark(page.id) }
                    HorizontalDivider()
                    entry(R.string.action_export_pdf, "note_menu_export") { savePdf.launch(noteFileName(title) + ".pdf") }
                    entry(R.string.note_share_pdf, "note_menu_share") { work { outFile(".pdf").let { vm.writePdf(it); share(it, "application/pdf") } } }
                    if (drive) entry(R.string.drive_save, "note_menu_drive") { work { outFile(".pdf").let { vm.writePdf(it); saveToDrive(context, listOf(Uri.fromFile(it)), "application/pdf") } } }
                    entry(R.string.note_share_picture) { work { outFile("-${editor.currentPage + 1}.png").let { vm.writePicture(page, it); share(it, "image/png") } } }
                    entry(R.string.action_print) { work { outFile(".pdf").let { vm.writePdf(it); printPdf(context, it, title) } } }
                    HorizontalDivider()
                    entry(R.string.pen_settings, "note_menu_pen") { penOpen = true }
                }
            }
        }
        if (!vm.reading) BesideCutout {
            InkTools(view, paper = page.sheetColor(), onPicture = ::picture)
        } else HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        InkSurface(view, Modifier.weight(1f).fillMaxWidth(), onLeave = { vm.save() }, onPenSettings = { penOpen = true }) {
            if (working) LinearProgressIndicator(Modifier.fillMaxWidth())
            InkPageChip(editor)
            InkNotices(editor, vm.saveFailed)
        }
    }

    if (renaming) NoteNameDialog(stringResource(R.string.action_rename), name, needed = false, onDismiss = { renaming = false }) { new ->
        renaming = false
        container.appScope.launch { runCatching { container.notes.rename(vm.id, new) } }
    }
    if (pagesOpen) NotePages(
        vm, editor, onGoTo = { pagesOpen = false; view.scrollToPage(it) }, onDismiss = { pagesOpen = false },
        onAddPdf = { at -> pagesOpen = false; pdfAt = at; runCatching { pdf.launch(arrayOf("application/pdf")) }.onFailure { toast(context, context.getString(R.string.error_no_app)) } },
    )
    if (paperOpen) PaperSheet(page, onDismiss = { paperOpen = false }) { paper, all ->
        paperOpen = false
        scope.launch { vm.setPaper(if (all) doc.pages.map { it.id } else listOf(page.id), paper) }
    }
    if (penOpen) PenAndTouch(settings) { penOpen = false }
}

private val NOT_IN_NAMES = Regex("[/\\\\:*?\"<>|\\p{Cntrl}]")

/** A name every file system takes. */
internal fun noteFileName(title: String): String = title.replace(NOT_IN_NAMES, "_").trim().trimStart('.').take(80).ifBlank { "note" }
