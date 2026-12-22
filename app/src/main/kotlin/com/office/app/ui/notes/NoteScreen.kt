package com.office.app.ui.notes

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.office.app.AppContainer
import com.office.app.R
import com.office.app.data.LockedPdfException
import com.office.app.export.printPdf
import com.office.app.ui.common.ErrorScreen
import com.office.app.ui.common.LoadingScreen
import com.office.app.ui.common.shareUri
import com.office.app.ui.common.toast
import com.office.app.ui.design.BackChevron
import com.office.app.ui.ink.ChoiceLine
import com.office.app.ui.ink.InkCanvasView
import com.office.app.ui.ink.InkEditor
import com.office.app.ui.ink.InkIcons
import com.office.app.ui.ink.InkSettings
import com.office.app.ui.ink.InkSpot
import com.office.app.ui.ink.InkSurface
import com.office.app.ui.ink.InkTools
import com.office.app.ui.ink.PenButton
import com.office.app.ui.ink.palmSafe
import com.office.app.ui.ink.pasteHere
import com.office.app.ui.ink.sheetColor
import com.office.app.ui.pdf.MarkIcons
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import java.io.File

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

    val savePdf = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { uri ->
        if (uri != null) work {
            val f = outFile(".pdf")
            vm.writePdf(f)
            container.files.writeFile(uri, f)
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
                view.scrollToPage(vm.addPdfPages(at) { context.contentResolver.openInputStream(uri) })
            } catch (_: LockedPdfException) {
                toast(context, context.getString(R.string.note_pdf_locked))
            } catch (_: java.io.IOException) {
                toast(context, context.getString(R.string.error_cannot_read_pdf))
            }
        }
    }

    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceDim).testTag("note_screen")) {
        val sides = WindowInsets.systemBars.union(WindowInsets.displayCutout).only(WindowInsetsSides.Horizontal)
        Surface(color = MaterialTheme.colorScheme.surfaceContainer, contentColor = MaterialTheme.colorScheme.onSurface) {
            Column(Modifier.palmSafe { view.penDown }.windowInsetsPadding(WindowInsets.systemBars.union(WindowInsets.displayCutout).only(WindowInsetsSides.Top)).windowInsetsPadding(sides)) {
                Row(Modifier.fillMaxWidth().height(48.dp).padding(end = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                    BackChevron(onBack, Modifier.testTag("note_back"))
                    Text(
                        title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f).clip(RoundedCornerShape(8.dp)).clickable(onClickLabel = stringResource(R.string.action_rename)) { renaming = true }.padding(horizontal = 6.dp, vertical = 8.dp).testTag("note_title"),
                    )
                    PageButton(editor.currentPage + 1) { editor.endTyping(); editor.clearSelection(); pagesOpen = true }
                    if (!vm.reading) {
                        BarButton(Icons.AutoMirrored.Filled.Undo, stringResource(R.string.action_undo), "note_undo", enabled = doc.canUndo || editor.typing != null) { editor.undo()?.let(view::showPage) }
                        BarButton(Icons.AutoMirrored.Filled.Redo, stringResource(R.string.action_redo), "note_redo", enabled = doc.canRedo) { editor.redo()?.let(view::showPage) }
                    }
                    BarButton(if (vm.reading) MarkIcons.Pen else InkIcons.Read, stringResource(if (vm.reading) R.string.note_write else R.string.note_read), "note_reading") {
                        editor.endTyping()
                        editor.clearSelection()
                        vm.reading = !vm.reading
                    }
                    Box {
                        var menu by remember { mutableStateOf(false) }
                        BarButton(Icons.Rounded.MoreVert, stringResource(R.string.action_more), "note_menu") { menu = true }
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
                            entry(R.string.note_share_picture) { work { outFile("-${editor.currentPage + 1}.png").let { vm.writePicture(page, it); share(it, "image/png") } } }
                            entry(R.string.action_print) { work { outFile(".pdf").let { vm.writePdf(it); printPdf(context, it, title) } } }
                            HorizontalDivider()
                            entry(R.string.pen_settings, "note_menu_pen") { penOpen = true }
                        }
                    }
                }
            }
        }
        if (!vm.reading) Box(Modifier.background(MaterialTheme.colorScheme.surfaceContainer).windowInsetsPadding(sides)) {
            InkTools(
                editor, penDown = { view.penDown }, paper = page.sheetColor(),
                onPicture = ::picture, onPaste = view::pasteHere, onSelectAll = { editor.selectAll(page.id) }, onClearPage = { editor.clearPage(page.id) },
            )
        } else HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        InkSurface(view, Modifier.weight(1f).fillMaxWidth(), onLeave = { vm.save() }) {
            if (working) LinearProgressIndicator(Modifier.fillMaxWidth())
            PageChip(editor)
            Notices(vm, editor, page.id)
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

@Composable
private fun BarButton(icon: ImageVector, label: String, tag: String, enabled: Boolean = true, onClick: () -> Unit) {
    IconButton(onClick = onClick, enabled = enabled, modifier = Modifier.size(42.dp).testTag(tag)) { Icon(icon, contentDescription = label, modifier = Modifier.size(22.dp)) }
}

/** The number of the page in view, on a small sheet; opens all pages. */
@Composable
private fun PageButton(number: Int, onClick: () -> Unit) {
    val label = stringResource(R.string.pdf_pages)
    Box(
        Modifier.size(42.dp).clip(CircleShape).clickable(role = Role.Button, onClick = onClick).semantics { contentDescription = "$label, $number" }.testTag("note_pages_button"),
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.widthIn(min = 22.dp).height(24.dp).border(1.75.dp, MaterialTheme.colorScheme.onSurfaceVariant, RoundedCornerShape(6.dp)).padding(horizontal = 4.dp), contentAlignment = Alignment.Center) {
            Text("$number", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
        }
    }
}

/** Shows for a moment which page came into view. */
@Composable
private fun BoxScope.PageChip(editor: InkEditor) {
    var shown by remember { mutableStateOf(false) }
    LaunchedEffect(editor) {
        snapshotFlow { editor.currentPage }.drop(1).collectLatest { shown = true; delay(1300); shown = false }
    }
    AnimatedVisibility(shown, Modifier.align(Alignment.TopCenter).padding(top = 10.dp), enter = fadeIn(), exit = fadeOut()) {
        Surface(shape = CircleShape, color = MaterialTheme.colorScheme.inverseSurface.copy(alpha = 0.88f), contentColor = MaterialTheme.colorScheme.inverseOnSurface) {
            Text("${editor.currentPage + 1} / ${editor.doc.pages.size}", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp))
        }
    }
}

/** What the user has to know now: how pen and fingers work, that a page cannot be read, that nothing could be saved. */
@Composable
private fun BoxScope.Notices(vm: NoteViewModel, editor: InkEditor, page: String) {
    val settings = editor.settings
    val prefs = settings.prefs
    // A pen came into use while the note was open: from now on fingers move the page.
    val seenBefore = remember { prefs.penSeen }
    var penTold by remember { mutableStateOf(seenBefore) }
    LaunchedEffect(prefs.penSeen) { if (prefs.penSeen && !penTold) { delay(5000); penTold = true } }
    Column(
        Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(16.dp).widthIn(max = 520.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp), horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (vm.saveFailed) Notice(stringResource(R.string.note_save_failed), error = true)
        if (editor.doc.isUnreadable(page)) Notice(stringResource(R.string.note_page_unreadable), error = true)
        if (!prefs.hintSeen) Notice(stringResource(R.string.pen_hint)) { settings.update { copy(hintSeen = true) } }
        else if (prefs.penSeen && !penTold && prefs.fingerDraws == null) Notice(stringResource(R.string.pen_seen)) { penTold = true }
    }
}

@Composable
private fun Notice(text: String, error: Boolean = false, onDone: (() -> Unit)? = null) {
    val scheme = MaterialTheme.colorScheme
    Surface(
        shape = RoundedCornerShape(16.dp), color = if (error) scheme.errorContainer else scheme.surfaceContainerHigh, contentColor = if (error) scheme.onErrorContainer else scheme.onSurface,
        border = BorderStroke(1.dp, if (error) Color.Transparent else scheme.outline), shadowElevation = 6.dp,
    ) {
        Row(Modifier.padding(start = 16.dp, end = if (onDone == null) 16.dp else 6.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f, fill = false).padding(vertical = 6.dp))
            if (onDone != null) TextButton(onClick = onDone, modifier = Modifier.testTag("note_notice_ok")) { Text(stringResource(R.string.action_ok)) }
        }
    }
}

/** What fingers and the button on the pen do. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PenAndTouch(settings: InkSettings, onDismiss: () -> Unit) {
    val prefs = settings.prefs
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = MaterialTheme.colorScheme.background) {
        Column(Modifier.verticalScroll(rememberScrollState()).navigationBarsPadding().padding(start = 20.dp, end = 20.dp, bottom = 16.dp).testTag("pen_sheet"), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(stringResource(R.string.pen_settings), style = MaterialTheme.typography.headlineSmall)
            Text(stringResource(R.string.pen_palm_note), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Heading(R.string.pen_finger)
            ChoiceLine(stringResource(R.string.pen_finger_auto), stringResource(R.string.pen_finger_auto_desc), prefs.fingerDraws == null, "pen_finger_auto") { settings.update { copy(fingerDraws = null) } }
            ChoiceLine(stringResource(R.string.pen_finger_always), stringResource(R.string.pen_finger_always_desc), prefs.fingerDraws == true, "pen_finger_always") { settings.update { copy(fingerDraws = true) } }
            ChoiceLine(stringResource(R.string.pen_finger_never), stringResource(R.string.pen_finger_never_desc), prefs.fingerDraws == false, "pen_finger_never") { settings.update { copy(fingerDraws = false) } }
            Heading(R.string.pen_button)
            ChoiceLine(stringResource(R.string.pdf_mark_erase), null, prefs.button == PenButton.ERASER, "pen_button_eraser") { settings.update { copy(button = PenButton.ERASER) } }
            ChoiceLine(stringResource(R.string.ink_select), null, prefs.button == PenButton.LASSO, "pen_button_select") { settings.update { copy(button = PenButton.LASSO) } }
            ChoiceLine(stringResource(R.string.pen_button_nothing), null, prefs.button == PenButton.NOTHING, "pen_button_nothing") { settings.update { copy(button = PenButton.NOTHING) } }
        }
    }
}

@Composable
private fun Heading(label: Int) {
    Text(stringResource(label), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 12.dp, bottom = 2.dp))
}

private val NOT_IN_NAMES = Regex("[/\\\\:*?\"<>|\\p{Cntrl}]")

/** A name every file system takes. */
internal fun noteFileName(title: String): String = title.replace(NOT_IN_NAMES, "_").trim().trimStart('.').take(80).ifBlank { "note" }
