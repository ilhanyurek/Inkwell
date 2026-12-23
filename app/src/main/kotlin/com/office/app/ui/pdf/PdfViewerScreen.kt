package com.office.app.ui.pdf

import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Pause
import androidx.compose.foundation.selection.selectable
import androidx.compose.ui.graphics.asComposeColorFilter
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.runtime.DisposableEffect
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collectLatest
import androidx.compose.material.icons.outlined.GridView
import androidx.compose.material.icons.outlined.BookmarkBorder
import androidx.compose.material.icons.filled.Bookmark
import com.office.app.ui.design.ButtonShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.layout.imePadding
import androidx.compose.material.icons.filled.FormatBold
import androidx.compose.material.icons.filled.FormatItalic
import androidx.compose.material.icons.filled.TextDecrease
import androidx.compose.material.icons.filled.TextIncrease
import androidx.compose.material3.LocalContentColor
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextIndent
import com.office.app.ui.design.PillChip
import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.outlined.Save
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.viewmodel.compose.viewModel
import com.office.app.AppContainer
import com.office.app.R
import com.office.app.ui.drive.saveToDrive
import com.office.app.ui.drive.DriveMenuItem
import com.office.app.data.FileInfo
import com.office.app.export.printPdf
import com.office.app.ui.common.BackButton
import com.office.app.ui.common.DraftBanner
import com.office.app.ui.common.ErrorScreen
import com.office.app.ui.common.LoadingScreen
import com.office.app.ui.common.UndoRedoButtons
import com.office.app.ui.common.UnsavedChangesDialog
import com.office.app.ui.common.openWithOtherApp
import com.office.app.ui.common.saveElsewhere
import com.office.app.ui.common.shareUri
import com.office.app.ui.common.toast
import kotlinx.coroutines.launch
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.runtime.key
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.positionChanged
import com.office.app.ui.ink.InkCanvasView
import com.office.app.ui.ink.InkPlace
import com.office.app.ui.ink.InkTool
import kotlin.math.max
import kotlin.math.roundToInt

private enum class Tool { VIEW, ANNOTATE, EDIT_TEXT, REDACT }

/**
 * A paragraph being edited on the page: its new text and look, and the page colour behind it. [origins] tells for each
 * letter which one of the page it was or looks like.
 */
private class BlockEdit(val block: PdfTextBlock, val text: TextFieldValue, val style: PdfTextStyle, val background: Int, val origins: IntArray = block.origins()) {
    val changed: Boolean get() = text.text != block.text || style != block.style

    fun typed(value: TextFieldValue) = BlockEdit(block, value, style, background, PdfTextBlock.follow(text.text, value.text, origins))
    fun styled(to: PdfTextStyle) = BlockEdit(block, text, to, background, origins)
}

/** Where a signature or [stamp] is about to be placed: page, centre and width as a fraction of the page width. */
private data class Placement(val page: Int, val center: PagePoint, val width: Float, val stamp: StampSpec? = null)

/** A text box about to be written at [at], or the [existing] one being changed. */
private data class TextRequest(val page: Int, val at: PagePoint, val existing: AnnotationInfo? = null)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PdfViewerScreen(
    container: AppContainer,
    uri: Uri,
    info: FileInfo,
    onClose: () -> Unit,
    onOpenOther: (Uri) -> Unit,
    startTool: String? = null,
) {
    val vm: PdfViewerViewModel = viewModel(key = "pdf:$uri") { PdfViewerViewModel(container, uri, info) }
    com.office.app.ui.tabs.ReportTab(info.name, vm.dirty)
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()

    var tool by remember {
        mutableStateOf(
            when (startTool) {
                "sign" -> Tool.ANNOTATE
                "redact" -> Tool.REDACT
                else -> Tool.VIEW
            },
        )
    }
    var markTool by remember { mutableStateOf(if (startTool == "sign") MarkTool.SIGN else MarkTool.PEN) }
    var markOptions by remember { mutableStateOf(MarkOptions()) }
    var searching by remember { mutableStateOf(false) }
    var menuOpen by remember { mutableStateOf(false) }
    var showGoTo by remember { mutableStateOf(false) }
    var showExtract by remember { mutableStateOf(false) }
    var showUnsaved by remember { mutableStateOf(false) }
    var closeAfterSave by remember { mutableStateOf(false) }
    var textRequest by remember { mutableStateOf<TextRequest?>(null) }
    var showStampPicker by remember { mutableStateOf(false) }
    var drawHintShown by rememberSaveable { mutableStateOf(false) }
    var extractRange by remember { mutableStateOf(0 to 0) }
    var signature by remember { mutableStateOf<Bitmap?>(null) }
    var placement by remember { mutableStateOf<Placement?>(null) }
    var pickSignatureAt by remember { mutableStateOf<Pair<Int, PagePoint>?>(null) }
    var showForm by remember { mutableStateOf(false) }
    // The field the form is opened at, after a tap on it.
    var formAt by remember { mutableStateOf<String?>(null) }
    var openLink by remember { mutableStateOf<String?>(null) }
    // Opened from the Tools tab's "Fill form": show the form as soon as its fields are read.
    var formOffered by remember { mutableStateOf(startTool != "form") }
    LaunchedEffect(vm.formFields) {
        if (!formOffered && vm.formFields.isNotEmpty()) { formOffered = true; showForm = true }
    }
    var showAnnotations by remember { mutableStateOf(false) }
    val redactions = remember { androidx.compose.runtime.mutableStateMapOf<Int, List<Pair<PagePoint, PagePoint>>>() }
    var redactMode by remember { mutableStateOf(RedactMode.BLUR) }
    // The pens are out: the pages are shown by the canvas of the notes instead of the reader.
    var writing by rememberSaveable { mutableStateOf(startTool == "pen") }
    val reporter = com.office.app.ui.tabs.LocalTabReporter.current
    LaunchedEffect(startTool) {
        if (startTool == "pen") writing = true
        if (startTool != null) reporter?.toolTaken()
    }
    val density = LocalDensity.current
    val pagesView = remember { PagesView(listState, with(density) { 8.dp.toPx() }) { vm.pageSizes } }
    LaunchedEffect(pagesView) { pagesView.watch() }
    var confirmRedact by remember { mutableStateOf(false) }
    var deleteCandidate by remember { mutableStateOf<AnnotationInfo?>(null) }
    var selection by remember { mutableStateOf<TextSelection?>(null) }
    var showOutline by remember { mutableStateOf(false) }
    var showPages by remember { mutableStateOf(false) }
    var showPageColor by remember { mutableStateOf(false) }
    var pageColor by remember { mutableStateOf(runCatching { PageColor.valueOf(container.reading.pageColor) }.getOrDefault(PageColor.NORMAL)) }
    val readProblems = mapOf(
        ReadAloud.Problem.NO_ENGINE to stringResource(R.string.pdf_read_no_engine),
        ReadAloud.Problem.NO_TEXT to stringResource(R.string.pdf_read_no_text),
        ReadAloud.Problem.FINISHED to stringResource(R.string.pdf_read_finished),
    )
    val currentProblems by rememberUpdatedState(readProblems)
    val readAloud = remember {
        ReadAloud(
            context = context,
            scope = scope,
            sentencesOf = { p -> Sentences.of(p, vm.words(p)) },
            pageCount = { vm.pageSizes.size },
            onProblem = { toast(context, currentProblems.getValue(it)) },
        ).also { it.changeRate(container.reading.readingRate) }
    }
    DisposableEffect(Unit) { onDispose { readAloud.shutdown() } }
    // The screen stays on while the pages are read out, so that the eyes can follow.
    val screen = LocalView.current
    DisposableEffect(readAloud.speaking) {
        screen.keepScreenOn = readAloud.speaking
        onDispose { screen.keepScreenOn = false }
    }
    // Keep the sentence being read in view.
    LaunchedEffect(readAloud.current?.page) {
        val page = readAloud.current?.page ?: return@LaunchedEffect
        if (listState.layoutInfo.visibleItemsInfo.none { it.index == page }) listState.animateScrollToItem(page)
    }
    var resumed by rememberSaveable { mutableStateOf(false) }
    var editing by remember { mutableStateOf<BlockEdit?>(null) }
    val noTextMsg = stringResource(R.string.pdf_edit_text_none)
    val drawHint = stringResource(R.string.pdf_mark_two_fingers)
    val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
    val copiedMsg = stringResource(R.string.copied)
    val currentStamp = stampSpec(markOptions.stamp, markOptions.stampDate)

    val currentPage by remember { derivedStateOf { vm.pen?.takeIf { writing }?.editor?.currentPage ?: listState.firstVisibleItemIndex } }
    // Open where the reader left off, then keep track of the page they are on.
    val resumedMsg = stringResource(R.string.pdf_resumed, vm.startPage + 1)
    LaunchedEffect(vm.pageSizes.size) {
        if (resumed || vm.pageSizes.isEmpty()) return@LaunchedEffect
        if (vm.startPage in 1 until vm.pageSizes.size) {
            // Does not wait for the list, which is not there while the pens are out.
            listState.requestScrollToItem(vm.startPage)
            toast(context, resumedMsg)
        }
        resumed = true
    }
    LaunchedEffect(Unit) {
        androidx.compose.runtime.snapshotFlow { if (resumed) currentPage else -1 }.collectLatest { page ->
            if (page < 0) return@collectLatest
            kotlinx.coroutines.delay(600)
            vm.rememberPage(page)
        }
    }
    val savedMsg = stringResource(R.string.saved)
    val failedMsg = stringResource(R.string.error_save_failed)

    fun afterSave(e: Throwable?) {
        toast(context, if (e == null) savedMsg else failedMsg)
        if (e == null && closeAfterSave) onClose()
        closeAfterSave = false
    }

    val saveAs = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { target ->
        if (target != null) vm.save(target) { e ->
            container.tidy(target, e)
            val goOn = e == null && !closeAfterSave && target != uri
            // What was changed is in the new file now; it is not to be asked about again for the old one.
            if (e == null && target != uri) vm.discardDraft()
            afterSave(e)
            if (goOn) {
                container.reading.copy(uri, target)
                onOpenOther(target)
                onClose()
            }
        } else { closeAfterSave = false }
    }
    val extractTarget = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { target ->
        if (target != null) {
            val (from, to) = extractRange
            vm.extract(from, to, target) { e -> container.tidy(target, e); toast(context, context.getString(if (e == null) R.string.exported else R.string.error_save_failed)) }
        }
    }

    /** Writes the paragraph being edited into the page, if it changed. What could not be written is there again to go on with. */
    fun applyEdit() {
        val e = editing ?: return
        editing = null
        if (!e.changed) return
        vm.replaceBlock(e.block, e.text.text, e.origins, e.style, e.background) { toast(context, failedMsg); if (editing == null) editing = e }
    }
    // Also when the screen is turned or the app is left, which may be for good.
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { applyEdit(); vm.flushDraft() }

    fun requestSave() {
        applyEdit()
        if (!container.files.canWrite(uri)) { saveAs.launch(vm.fileName); return }
        vm.save { e -> if (e == null || e is InkNotWritten) afterSave(e) else saveElsewhere(context, failedMsg, saveAs, vm.fileName) { closeAfterSave = false } }
    }

    /** Gives the PDF as it is on the screen to [to]: changes that are not saved yet go along as a copy. */
    fun handOver(to: (Uri) -> Unit) {
        menuOpen = false
        val changed = vm.dirty || editing?.changed == true
        applyEdit()
        scope.launch {
            runCatching { if (changed) Uri.fromFile(container.files.exportFile(vm.fileName).also { vm.copyTo(it) }) else container.files.toHandOver(uri) }
                .onSuccess(to)
                .onFailure { toast(context, failedMsg) }
        }
    }

    fun print() {
        menuOpen = false
        applyEdit()
        scope.launch {
            runCatching { container.files.exportFile("print_" + vm.fileName).also { vm.copyForPrint(it) } }
                .onSuccess { printPdf(context, it, vm.fileName) }
                .onFailure { toast(context, failedMsg) }
        }
    }

    fun close() {
        if (vm.dirty || editing?.changed == true) showUnsaved = true else onClose()
    }

    fun chooseTool(t: Tool) {
        applyEdit()
        vm.commitInk()
        if (t != Tool.ANNOTATE) placement = null
        if (t == Tool.ANNOTATE && !drawHintShown) {
            drawHintShown = true
            toast(context, drawHint)
        }
        tool = t
    }

    fun chooseMarkTool(t: MarkTool) {
        vm.commitInk()
        if (t != markTool) placement = null
        markTool = t
    }

    // Writing with the pens

    val pen = vm.pen?.takeIf { writing }
    val penView = remember(pen) { pen?.let { p -> InkCanvasView(context, p.editor, p).apply { place = p.place } } }
    val pageColors = remember(pageColor) { pageColor.matrix() }
    penView?.pageColors = pageColors
    var lastPlace by remember { mutableStateOf<InkPlace?>(null) }
    DisposableEffect(penView) { onDispose { if (penView != null) penView.place.let { lastPlace = it; pen?.place = it } } }

    fun startWriting() {
        applyEdit()
        placement = null
        selection = null
        readAloud.stop()
        scope.launch {
            val p = vm.openPen() ?: return@launch
            p.place = pagesView.place
            tool = Tool.VIEW
            writing = true
        }
    }

    fun stopWriting() {
        writing = false
        val view = penView ?: return
        view.finishNow()
        view.editor.clearSelection()
        val place = view.place
        vm.commitInk()
        // The reader goes on at the same place.
        if (pagesView.room.width == 0) pagesView.room = androidx.compose.ui.unit.IntSize(view.width, view.height)
        pagesView.place = place
    }

    // Opened with the pens out, or the pages themselves changed while they were.
    val ready = vm.state == PdfViewerViewModel.State.Ready
    LaunchedEffect(writing, ready, vm.pen == null) {
        if (!writing || !ready || vm.pen != null) return@LaunchedEffect
        val p = vm.openPen()
        if (p == null) writing = false else p.place = lastPlace ?: InkPlace(if (resumed) listState.firstVisibleItemIndex else vm.startPage)
    }
    LaunchedEffect(pen) { if (pen != null && container.ink.prefs.tool !in PDF_PENS) container.ink.update { copy(tool = InkTool.PEN) } }

    fun goTo(page: Int) {
        if (penView != null) penView.scrollToPage(page) else scope.launch { listState.scrollToItem(page) }
    }

    com.office.app.ui.tabs.TabCloseRequests { close() }
    BackHandler(enabled = (vm.dirty && !com.office.app.ui.tabs.inWorkspace()) || searching || selection != null || tool != Tool.VIEW || editing != null || placement != null || pen != null) {
        when {
            pen != null -> stopWriting()
            editing != null -> applyEdit()
            placement != null -> placement = null
            searching -> { searching = false; vm.clearSearch() }
            selection != null -> selection = null
            tool != Tool.VIEW -> chooseTool(Tool.VIEW)
            else -> showUnsaved = true
        }
    }

    when (val st = vm.state) {
        PdfViewerViewModel.State.Loading -> { LoadingScreen(onBack = onClose, title = vm.fileName); return }
        is PdfViewerViewModel.State.Failed -> {
            ErrorScreen(stringResource(R.string.error_cannot_read_pdf), onBack = onClose, detail = st.message)
            return
        }
        PdfViewerViewModel.State.NeedsPassword -> { PasswordScreen(vm, onClose); return }
        PdfViewerViewModel.State.Ready -> {}
    }

    if (pen != null && penView != null) PenScreen(
        name = vm.fileName, pen = pen, view = penView, busy = vm.busy, dirty = vm.dirty,
        onDone = ::stopWriting, onSave = ::requestSave, onSaveAs = { saveAs.launch(vm.fileName) },
        onPages = { vm.commitInk(); showPages = true }, onGoTo = { showGoTo = true }, onLeave = vm::commitInk,
    ) else if (writing) LoadingScreen(onBack = onClose, title = vm.fileName)
    else Scaffold(
        topBar = {
            if (searching) {
                SearchTopBar(vm, onClose = { searching = false; vm.clearSearch() })
            } else {
                TopAppBar(
                    navigationIcon = { com.office.app.ui.tabs.EditorBack { close() } },
                    title = {
                        Column {
                            Text(vm.fileName, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            PageLine(currentPage + 1, vm.pageSizes.size, crowded = vm.dirty)
                        }
                    },
                    actions = {
                        if (vm.pageSizes.isNotEmpty()) {
                            val marked = currentPage in vm.bookmarks
                            IconButton(onClick = { vm.toggleBookmark(currentPage) }, modifier = Modifier.testTag("pdf_bookmark_toggle")) {
                                Icon(
                                    if (marked) Icons.Default.Bookmark else Icons.Outlined.BookmarkBorder,
                                    stringResource(if (marked) R.string.pdf_bookmark_remove else R.string.pdf_bookmark_add),
                                    tint = if (marked) MaterialTheme.colorScheme.primary else androidx.compose.material3.LocalContentColor.current,
                                )
                            }
                        }
                        IconButton(onClick = { searching = true }) { Icon(Icons.Default.Search, stringResource(R.string.action_search)) }
                        if (vm.dirty || editing?.changed == true) {
                            IconButton(onClick = ::requestSave, enabled = !vm.busy) { Icon(Icons.Outlined.Save, stringResource(R.string.action_save)) }
                        }
                        // Invisible markers that let UI tests wait for background work.
                        Box(Modifier.testTag("pdf_annotations_${vm.annotations.size}"))
                        Box(if (vm.formFields.isNotEmpty()) Modifier.testTag("pdf_form_ready") else Modifier) {
                            IconButton(onClick = { menuOpen = true }) { Icon(Icons.Default.MoreVert, stringResource(R.string.action_more)) }
                            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                                if (vm.outline.isNotEmpty()) {
                                    DropdownMenuItem(text = { Text(stringResource(R.string.pdf_contents)) }, onClick = { menuOpen = false; showOutline = true })
                                }
                                DropdownMenuItem(text = { Text(stringResource(R.string.pdf_go_to_page)) }, onClick = { menuOpen = false; showGoTo = true })
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.pdf_read_aloud)) },
                                    onClick = { menuOpen = false; chooseTool(Tool.VIEW); readAloud.start(currentPage) },
                                    modifier = Modifier.testTag("pdf_read_aloud"),
                                )
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.pdf_page_color)) },
                                    onClick = { menuOpen = false; showPageColor = true },
                                    modifier = Modifier.testTag("pdf_page_color"),
                                )
                                DropdownMenuItem(text = { Text(stringResource(R.string.pdf_rotate_page)) }, onClick = { menuOpen = false; applyEdit(); vm.rotate(currentPage, 90) })
                                if (vm.pageSizes.size > 1) {
                                    DropdownMenuItem(text = { Text(stringResource(R.string.pdf_delete_page)) }, onClick = { menuOpen = false; applyEdit(); vm.deletePage(currentPage) })
                                }
                                DropdownMenuItem(text = { Text(stringResource(R.string.pdf_extract_pages)) }, onClick = { menuOpen = false; applyEdit(); showExtract = true })
                                DropdownMenuItem(text = { Text(stringResource(R.string.pdf_tool_redact)) }, onClick = { menuOpen = false; chooseTool(Tool.REDACT) })
                                if (vm.annotations.isNotEmpty()) {
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.pdf_annotations_count, vm.annotations.size)) },
                                        onClick = { menuOpen = false; showAnnotations = true },
                                    )
                                }
                                if (vm.formFields.isNotEmpty()) {
                                    DropdownMenuItem(text = { Text(stringResource(R.string.pdf_fill_form)) }, onClick = { menuOpen = false; applyEdit(); formAt = null; showForm = true })
                                }
                                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                                DropdownMenuItem(text = { Text(stringResource(R.string.action_save_as)) }, onClick = { menuOpen = false; applyEdit(); saveAs.launch(vm.fileName) })
                                DropdownMenuItem(text = { Text(stringResource(R.string.action_print)) }, onClick = ::print)
                                DropdownMenuItem(text = { Text(stringResource(R.string.action_share)) }, onClick = {
                                    handOver { shareUri(context, it, "application/pdf", context.getString(R.string.action_share)) }
                                })
                                DriveMenuItem { handOver { saveToDrive(context, listOf(it), "application/pdf") } }
                                DropdownMenuItem(text = { Text(stringResource(R.string.action_open_with)) }, onClick = {
                                    handOver { openWithOtherApp(context, it, "application/pdf") }
                                })
                            }
                        }
                        com.office.app.ui.tabs.OpenFilesButton()
                    },
                )
            }
        },
        bottomBar = {
            val p = placement
            val sel = selection
            val edit = editing
            when {
                edit != null -> EditTextBar(
                    style = edit.style,
                    onStyle = { editing = edit.styled(it) },
                    onCancel = { editing = null },
                    onDone = ::applyEdit,
                )
                sel != null && tool == Tool.VIEW -> SelectionBar(
                    count = sel.selected.size,
                    onCopy = {
                        clipboard.setText(androidx.compose.ui.text.AnnotatedString(PdfTools.joinWords(sel.selected)))
                        toast(context, copiedMsg)
                        selection = null
                    },
                    onSelectAll = { selection = sel.copy(start = 0, end = sel.words.lastIndex) },
                    onClose = { selection = null },
                )
                p != null && (p.stamp != null || signature != null) -> PlacementBar(
                    stamp = p.stamp != null,
                    width = p.width,
                    onWidth = { placement = p.copy(width = it) },
                    onCancel = { placement = null },
                    onConfirm = {
                        val stamp = p.stamp
                        if (stamp != null) {
                            vm.addStamp(p.page, p.center, p.width, stamp)
                        } else {
                            val bmp = signature!!
                            val (pw, ph) = vm.pageSizes.getOrNull(p.page) ?: (612 to 792)
                            val h = p.width * bmp.height / bmp.width * pw / ph
                            vm.stampSignature(
                                p.page,
                                PagePoint(p.center.x - p.width / 2, p.center.y - h / 2),
                                PagePoint(p.center.x + p.width / 2, p.center.y + h / 2),
                                bmp,
                            )
                        }
                        placement = null
                    },
                )
                tool == Tool.REDACT -> RedactBar(
                    mode = redactMode,
                    onMode = { redactMode = it },
                    count = redactions.values.sumOf { it.size },
                    onClear = { redactions.clear() },
                    onCancel = { redactions.clear(); chooseTool(Tool.VIEW) },
                    onApply = { confirmRedact = true },
                )
                readAloud.active && tool == Tool.VIEW -> ReadAloudBar(
                    speaking = readAloud.speaking,
                    rate = readAloud.rate,
                    onPlay = { if (readAloud.speaking) readAloud.pause() else readAloud.resume() },
                    onPrevious = readAloud::previous,
                    onNext = readAloud::next,
                    onRate = { r -> readAloud.changeRate(r); container.reading.readingRate = r },
                    onStop = readAloud::stop,
                )
                tool == Tool.ANNOTATE -> MarkOptionsBar(
                    tool = markTool,
                    options = markOptions,
                    onOptions = { markOptions = it },
                    onPickStamp = { showStampPicker = true },
                    onDone = { chooseTool(Tool.VIEW) },
                )
                !searching -> ViewBar(
                    vm = vm,
                    tool = tool,
                    onWrite = ::startWriting,
                    onAnnotate = { chooseTool(Tool.ANNOTATE) },
                    onEditText = { chooseTool(if (tool == Tool.EDIT_TEXT) Tool.VIEW else Tool.EDIT_TEXT) },
                    onPages = { applyEdit(); vm.commitInk(); showPages = true },
                    view = pagesView,
                    onZoom = { scope.launch { pagesView.zoomTo(it) } },
                )
            }
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            if (vm.busy) LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp))
            vm.recoverableDraft?.let { d -> DraftBanner(d.savedAt, onRestore = vm::restoreDraft, onDiscard = vm::discardDraft) }
            vm.searchResults?.let { results ->
                SearchResults(results) { hit ->
                    scope.launch {
                        val box = vm.matches(hit.page).getOrNull(hit.nth)?.firstOrNull()
                        if (box != null) pagesView.show(hit.page, box) else listState.scrollToItem(hit.page)
                    }
                }
            }
            Row(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceVariant)) {
                // Drawing tools take one finger; the pages then scroll with two.
                val fingerDraws = tool == Tool.REDACT || tool == Tool.ANNOTATE && markTool.draws
                val fingerMoves by rememberUpdatedState(!fingerDraws && placement == null)
                Box(
                    Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .clipToBounds()
                        .onSizeChanged { pagesView.room = it }
                        .pointerInput(pagesView) { pagesView.gestures(this) { fingerMoves } },
                ) {
                    if (pagesView.room.width > 0) {
                        LazyColumn(
                            state = listState,
                            modifier = pagesView.wide().fillMaxHeight(),
                            contentPadding = PaddingValues(vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            userScrollEnabled = !fingerDraws,
                        ) {
                            items(vm.pageSizes.size, key = { "${vm.arrangement}:$it" }) { index ->
                                PdfPage(
                                    vm = vm,
                                    index = index,
                                    view = pagesView,
                                    tool = tool,
                                    marking = markTool.takeIf { tool == Tool.ANNOTATE },
                                    options = markOptions,
                                    onTextAt = { p, hit -> textRequest = TextRequest(index, p, hit) },
                                    onStampAt = { p ->
                                        val width = placement?.takeIf { it.stamp != null }?.width ?: if (currentStamp.kind.symbol) 0.08f else 0.3f
                                        placement = Placement(index, p, width, currentStamp)
                                    },
                                    placement = placement?.takeIf { it.page == index },
                                    signature = signature,
                                    onSignAt = { pt ->
                                        if (signature == null) pickSignatureAt = index to pt
                                        else placement = Placement(index, pt, placement?.takeIf { it.stamp == null }?.width ?: 0.3f)
                                    },
                                    onMovePlacement = { pt -> placement = placement?.copy(center = pt) },
                                    onTap = { pt ->
                                        val field = vm.fieldAt(index, pt)
                                        val link = vm.linkAt(index, pt)
                                        when {
                                            selection != null -> selection = null
                                            field != null -> if (!vm.press(field.first, field.second)) { formAt = field.first.name; showForm = true }
                                            link?.address != null -> openLink = link.address
                                            link != null -> scope.launch { pagesView.jump(link.toPage, link.toY) }
                                        }
                                    },
                                    onLongPress = { pt ->
                                        val hit = vm.annotations.lastOrNull { it.page == index && pt in it }
                                        if (hit != null) deleteCandidate = hit
                                        else scope.launch {
                                            val words = vm.words(index)
                                            val at = MarkHits.nearestWord(words, pt)
                                            selection = if (at >= 0) TextSelection(index, words, at, at) else null
                                        }
                                    },
                                    onSelectTo = { pt ->
                                        val sel = selection
                                        if (sel != null && sel.page == index) {
                                            val at = MarkHits.nearestWord(sel.words, pt)
                                            if (at >= 0) selection = sel.copy(end = at)
                                        }
                                    },
                                    selected = selection?.takeIf { it.page == index }?.selected.orEmpty(),
                                    redactions = redactions[index].orEmpty(),
                                    onRedact = { a, b -> redactions[index] = redactions[index].orEmpty() + (a to b) },
                                    onKeep = { box -> (redactions[index].orEmpty() - box).let { if (it.isEmpty()) redactions.remove(index) else redactions[index] = it } },
                                    editing = editing?.takeIf { it.block.page == index },
                                    onEditBlock = { block, background, cursor ->
                                        applyEdit()
                                        editing = BlockEdit(block, TextFieldValue(block.text, TextRange(cursor)), block.style, background)
                                    },
                                    onEditText = { v -> editing = editing?.typed(v) },
                                    onEditOutside = ::applyEdit,
                                    onNoText = { toast(context, noTextMsg) },
                                    onDoubleTap = { pt ->
                                        scope.launch {
                                            pagesView.positionOf(Spot(index, pt.x, pt.y))?.let { pagesView.zoomTo(if (pagesView.scale > 1.05f) 1f else 2f, it) }
                                        }
                                    },
                                    pageColor = pageColor,
                                    reading = readAloud.current?.takeIf { it.page == index }?.words.orEmpty(),
                                )
                            }
                        }
                    }
                }
                if (tool == Tool.ANNOTATE) {
                    ToolRail(
                        tool = markTool,
                        onTool = ::chooseMarkTool,
                        canUndo = vm.canUndo,
                        canRedo = vm.canRedo,
                        onUndo = vm::undo,
                        onRedo = vm::redo,
                        modifier = Modifier.padding(start = 2.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
                    )
                }
            }
        }
    }

    if (showUnsaved) {
        UnsavedChangesDialog(
            onSave = { showUnsaved = false; closeAfterSave = true; requestSave() },
            onDiscard = { showUnsaved = false; editing = null; vm.discardDraft(); onClose() },
            onDismiss = { showUnsaved = false },
        )
    }
    if (showOutline) {
        AlertDialog(
            onDismissRequest = { showOutline = false },
            title = { Text(stringResource(R.string.pdf_contents)) },
            text = {
                LazyColumn(Modifier.heightIn(max = 460.dp)) {
                    items(vm.outline.size) { i ->
                        val item = vm.outline[i]
                        Row(
                            Modifier.fillMaxWidth()
                                .clickable(enabled = item.page >= 0) {
                                    showOutline = false
                                    scope.launch { pagesView.jump(item.page, item.y) }
                                }
                                .padding(start = (item.level * 16).dp, top = 8.dp, bottom = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(item.title, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            if (item.page >= 0) Text("${item.page + 1}", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showOutline = false }) { Text(stringResource(R.string.action_close)) } },
        )
    }
    if (showGoTo) {
        PageNumberDialog(
            title = stringResource(R.string.pdf_go_to_page),
            max = vm.pageSizes.size,
            onDismiss = { showGoTo = false },
            onConfirm = { page -> showGoTo = false; goTo(page - 1) },
        )
    }
    if (showExtract) {
        ExtractDialog(
            max = vm.pageSizes.size,
            onDismiss = { showExtract = false },
            onConfirm = { from, to ->
                showExtract = false
                extractRange = (from - 1) to (to - 1)
                extractTarget.launch(vm.fileName.substringBeforeLast('.') + "_$from-$to.pdf")
            },
        )
    }
    pickSignatureAt?.let { (page, point) ->
        SignaturePicker(
            store = vm.signatures,
            onPick = { bmp -> signature = bmp; placement = Placement(page, point, 0.3f); pickSignatureAt = null },
            onDismiss = { pickSignatureAt = null },
        )
    }
    if (showPageColor) {
        PageColorDialog(
            selected = pageColor,
            onPick = { c -> pageColor = c; container.reading.pageColor = c.name; showPageColor = false },
            onDismiss = { showPageColor = false },
        )
    }
    if (showPages) {
        PageGrid(
            vm = vm,
            current = currentPage,
            onGoTo = { page -> showPages = false; goTo(page) },
            onDismiss = { showPages = false },
        )
    }
    if (showStampPicker) {
        StampPicker(
            selected = markOptions.stamp,
            withDate = markOptions.stampDate,
            onPick = { kind -> markOptions = markOptions.copy(stamp = kind); showStampPicker = false },
            onDismiss = { showStampPicker = false },
        )
    }
    textRequest?.let { req ->
        key(req) {
            TextBoxDialog(
                initial = req.existing?.text.orEmpty(),
                editing = req.existing != null,
                onDismiss = { textRequest = null },
                onDelete = {
                    textRequest = null
                    req.existing?.let { vm.deleteAnnotation(it) }
                },
                onConfirm = { text ->
                    textRequest = null
                    val old = req.existing
                    if (old != null) vm.replaceTextBox(old, text) { toast(context, failedMsg) }
                    else vm.addTextBox(req.page, req.at, text, markOptions.textSize, markOptions.textColor, markOptions.textBoxed) { toast(context, failedMsg) }
                },
            )
        }
    }
    if (confirmRedact) {
        AlertDialog(
            onDismissRequest = { confirmRedact = false },
            title = { Text(stringResource(R.string.pdf_redact_confirm_title)) },
            text = { Text(stringResource(R.string.pdf_redact_confirm_message, redactions.size)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmRedact = false
                    vm.redact(redactions.toMap(), redactMode) { toast(context, failedMsg) }
                    redactions.clear()
                    chooseTool(Tool.VIEW)
                }, modifier = Modifier.testTag("pdf_redact_confirm")) { Text(stringResource(R.string.pdf_tool_redact), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { confirmRedact = false }) { Text(stringResource(R.string.action_cancel)) } },
        )
    }
    if (showAnnotations) {
        AnnotationsDialog(
            vm.annotations,
            onGoTo = { a -> showAnnotations = false; scope.launch { listState.animateScrollToItem(a.page) } },
            onDelete = { a -> vm.deleteAnnotation(a) },
            onDismiss = { showAnnotations = false },
        )
    }
    deleteCandidate?.let { a ->
        AlertDialog(
            onDismissRequest = { deleteCandidate = null },
            title = { Text(stringResource(R.string.pdf_annotation_delete_title)) },
            text = { Text(annotationLabel(a)) },
            confirmButton = {
                TextButton(onClick = { deleteCandidate = null; vm.deleteAnnotation(a) }) {
                    Text(stringResource(R.string.action_delete), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = { deleteCandidate = null }) { Text(stringResource(R.string.action_cancel)) } },
        )
    }
    if (showForm) {
        FormDialog(vm.formFields, formAt, onDismiss = { showForm = false }, onApply = { values, flatten -> showForm = false; vm.fillForm(values, flatten) })
    }
    openLink?.let { LinkDialog(it, onDismiss = { openLink = null }) }
}

/** One finger draws; a second finger cancels the stroke and leaves the touch to zooming and scrolling. */
private suspend fun PointerInputScope.trackOneFinger(
    onStart: (Offset) -> Unit,
    onMove: (Offset) -> Unit,
    onEnd: () -> Unit,
    onCancel: () -> Unit,
) = awaitEachGesture {
    val down = awaitFirstDown(requireUnconsumed = false)
    onStart(down.position)
    while (true) {
        val event = awaitPointerEvent()
        if (event.changes.count { it.pressed } > 1) {
            onCancel()
            // Draw again only once every finger is up.
            while (awaitPointerEvent().changes.any { it.pressed }) Unit
            break
        }
        val change = event.changes.firstOrNull { it.id == down.id }
        if (change == null || !change.pressed) {
            onEnd()
            break
        }
        if (change.positionChanged()) {
            onMove(change.position)
            change.consume()
        }
    }
}

@Composable
private fun PdfPage(
    vm: PdfViewerViewModel,
    index: Int,
    view: PagesView,
    tool: Tool,
    marking: MarkTool?,
    options: MarkOptions,
    onTextAt: (PagePoint, AnnotationInfo?) -> Unit,
    onStampAt: (PagePoint) -> Unit,
    placement: Placement?,
    signature: Bitmap?,
    onSignAt: (PagePoint) -> Unit,
    onMovePlacement: (PagePoint) -> Unit,
    onTap: (PagePoint) -> Unit,
    onLongPress: (PagePoint) -> Unit,
    onSelectTo: (PagePoint) -> Unit,
    selected: List<PdfWord>,
    redactions: List<Pair<PagePoint, PagePoint>>,
    onRedact: (PagePoint, PagePoint) -> Unit,
    onKeep: (Pair<PagePoint, PagePoint>) -> Unit,
    editing: BlockEdit?,
    onEditBlock: (PdfTextBlock, Int, Int) -> Unit,
    onEditText: (TextFieldValue) -> Unit,
    onEditOutside: () -> Unit,
    onNoText: () -> Unit,
    onDoubleTap: (PagePoint) -> Unit,
    pageColor: PageColor = PageColor.NORMAL,
    reading: List<PdfWord> = emptyList(),
) {
    val (pw, ph) = vm.pageSizes.getOrNull(index) ?: (612 to 792)
    val blocks by produceState<List<PdfTextBlock>?>(null, index, vm.version, tool) {
        value = if (tool == Tool.EDIT_TEXT) vm.textBlocks(index) else null
    }
    // The marker marks the words under the finger; load them when it is in use.
    val markupKind = options.marker.markup.takeIf { marking == MarkTool.MARKER }
    val words by produceState<List<PdfWord>?>(null, index, vm.version, markupKind != null) {
        value = if (markupKind != null) vm.words(index) else null
    }
    val matches by produceState<List<List<PageBox>>>(emptyList(), index, vm.version, vm.searched) { value = vm.matches(index) }
    val density = LocalDensity.current
    // A picture of the whole page as wide as it is on the screen, in steps so that small changes of size reuse it. A
    // much enlarged page gets a sharp picture of the part that is seen on top.
    val fullWidth = view.pageWidth(view.restingScale).toInt()
    val targetPx = (fullWidth / 256 + 1) * 256
    val bitmap by produceState<Bitmap?>(null, index, targetPx, vm.version) { vm.render(index, targetPx)?.let { value = it } }
    val part by produceState<PagePart?>(null, index, vm.version, view.rests) {
        val whole = bitmap?.width ?: 0
        val seen = view.seen(index)
        value = if (seen == null || whole == 0 || fullWidth <= whole * 1.1f || view.restingScale != view.scale) null
        else vm.renderPart(index, fullWidth, seen.left, seen.top, seen.width, seen.height)?.let { PagePart(it, seen, fullWidth) }
    }
    var dragStart by remember { mutableStateOf<Offset?>(null) }
    var dragEnd by remember { mutableStateOf<Offset?>(null) }
    val live = remember { mutableStateListOf<Offset>() }
    var eraser by remember { mutableStateOf<Offset?>(null) }
    val currentOptions by rememberUpdatedState(options)
    val currentWords by rememberUpdatedState(words)
    val pageMarks = remember(vm.annotations, index) { vm.annotations.filter { it.page == index } }
    val eraserRadius = with(density) { 12.dp.toPx() }
    val redactColor = Color.Black

    /** The marks the marker would make from [a] to [b]: one box per line of text, or the rectangle where there is none. */
    fun markupBoxes(a: Offset, b: Offset, w: Float, h: Float): Pair<List<PageBox>, String> {
        val pa = PagePoint(a.x / w, a.y / h)
        val pb = PagePoint(b.x / w, b.y / h)
        val chosen = MarkHits.wordsBetween(currentWords.orEmpty(), pa, pb)
        if (chosen.isNotEmpty()) return MarkHits.lineBoxes(chosen) to PdfTools.joinWords(chosen)
        return listOfNotNull(MarkHits.boxOf(pa, pb)) to ""
    }

    fun eraseAlong(from: Offset?, to: Offset, w: Float, h: Float) {
        val k = w / pw
        val steps = if (from == null) 1 else max(1, ((to - from).getDistance() / (eraserRadius / 2)).toInt())
        val marks = vm.annotations.filter { it.page == index }
        val pending = vm.pendingInk.filter { it.page == index }
        val hits = ArrayList<Pair<AnnotationInfo, Set<StrokeKey>?>>()
        val strokes = HashSet<Long>()
        for (i in 1..steps) {
            val p = if (from == null) to else from + (to - from) * (i / steps.toFloat())
            hits += MarkHits.erase(marks, p, w, h, k, eraserRadius)
            pending.forEach { s -> if (MarkHits.strokeHit(s.points, p, w, h, s.style.widthPt * k / 2, eraserRadius)) strokes += s.id }
        }
        if (hits.isNotEmpty() || strokes.isNotEmpty()) vm.erase(hits, strokes)
    }

    val currentRedactions by rememberUpdatedState(redactions)
    Box(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp)
            .testTag("pdf_page_$index")
            .aspectRatio(pw.toFloat() / ph)
            .then(pageColor.matrix()?.let { m -> Modifier.recolored(m) } ?: Modifier)
            .background(Color.White)
            .border(0.5.dp, MaterialTheme.colorScheme.outlineVariant)
            .then(
                when (tool) {
                    // A drag hides what is under it; a tap on a hidden place shows it again.
                    Tool.REDACT -> Modifier.pointerInput(index, tool) {
                        fun point(o: Offset) = PagePoint((o.x / size.width).coerceIn(0f, 1f), (o.y / size.height).coerceIn(0f, 1f))
                        trackOneFinger(
                            onStart = { dragStart = it; dragEnd = it },
                            onMove = { dragEnd = it },
                            onEnd = {
                                val a = dragStart
                                val b = dragEnd
                                if (a != null && b != null) {
                                    val slop = viewConfiguration.touchSlop / 2
                                    if (kotlin.math.abs(a.x - b.x) > slop && kotlin.math.abs(a.y - b.y) > slop) {
                                        onRedact(point(a), point(b))
                                    } else {
                                        val p = point(a)
                                        currentRedactions.lastOrNull { (q, r) -> p.x in minOf(q.x, r.x)..maxOf(q.x, r.x) && p.y in minOf(q.y, r.y)..maxOf(q.y, r.y) }?.let(onKeep)
                                    }
                                }
                                dragStart = null; dragEnd = null
                            },
                            onCancel = { dragStart = null; dragEnd = null },
                        )
                    }
                    Tool.EDIT_TEXT -> Modifier.pointerInput(index, blocks, editing != null) {
                        detectTapGestures { p ->
                            val pt = PagePoint(p.x / size.width, p.y / size.height)
                            val list = blocks
                            val slack = 0.006f
                            // The smallest one, where one paragraph reaches into another.
                            val hit = list?.filter { b ->
                                pt.x in (b.left - slack)..(b.right + slack) && pt.y in (b.top - slack)..(b.bottom + slack)
                            }?.minByOrNull { (it.right - it.left) * (it.bottom - it.top) }
                            when {
                                hit != null -> onEditBlock(hit, pageColor(bitmap, hit), cursorAt(hit, pt, size, pw / size.width.toFloat()))
                                editing != null -> onEditOutside()
                                list != null && list.isEmpty() -> onNoText()
                            }
                        }
                    }
                    // Long-press selects a word (or offers to delete an annotation); keep dragging to extend.
                    Tool.VIEW -> Modifier
                        .pointerInput(index) {
                            detectDragGesturesAfterLongPress(
                                onDragStart = { p -> onLongPress(PagePoint(p.x / size.width, p.y / size.height)) },
                                onDrag = { change, _ ->
                                    change.consume()
                                    onSelectTo(PagePoint(change.position.x / size.width, change.position.y / size.height))
                                },
                            )
                        }
                        .pointerInput(index) {
                            detectTapGestures(
                                onTap = { p -> onTap(PagePoint(p.x / size.width, p.y / size.height)) },
                                onDoubleTap = { p -> onDoubleTap(PagePoint(p.x / size.width, p.y / size.height)) },
                            )
                        }
                    Tool.ANNOTATE -> when (marking) {
                        MarkTool.TEXT -> Modifier.pointerInput(index) {
                            detectTapGestures { p ->
                                val pt = PagePoint(p.x / size.width, p.y / size.height)
                                onTextAt(pt, vm.annotations.lastOrNull { it.page == index && it.subtype == "FreeText" && pt in it })
                            }
                        }
                        MarkTool.STAMP -> Modifier.pointerInput(index) {
                            detectTapGestures { p -> onStampAt(PagePoint(p.x / size.width, p.y / size.height)) }
                        }
                        MarkTool.SIGN -> Modifier.pointerInput(index) {
                            detectTapGestures { p -> onSignAt(PagePoint(p.x / size.width, p.y / size.height)) }
                        }
                        else -> Modifier.pointerInput(index, marking, markupKind) {
                            fun point(o: Offset) = PagePoint((o.x / size.width).coerceIn(0f, 1f), (o.y / size.height).coerceIn(0f, 1f))
                            trackOneFinger(
                                onStart = { p ->
                                    when {
                                        marking == MarkTool.ERASE -> { eraser = p; eraseAlong(null, p, size.width.toFloat(), size.height.toFloat()) }
                                        marking == MarkTool.PEN || markupKind == null && marking == MarkTool.MARKER -> { live.clear(); live.add(p) }
                                        else -> { dragStart = p; dragEnd = p }
                                    }
                                },
                                onMove = { p ->
                                    when {
                                        marking == MarkTool.ERASE -> { eraseAlong(eraser, p, size.width.toFloat(), size.height.toFloat()); eraser = p }
                                        live.isNotEmpty() -> if ((p - live.last()).getDistance() >= 1.5f) live.add(p)
                                        else -> dragEnd = p
                                    }
                                },
                                onEnd = {
                                    val o = currentOptions
                                    when {
                                        marking == MarkTool.ERASE -> { eraser = null; vm.commitErase() }
                                        live.isNotEmpty() -> {
                                            vm.addStroke(index, live.map(::point), if (marking == MarkTool.PEN) o.penStyle else o.markerStyle)
                                            live.clear()
                                        }
                                        else -> {
                                            val a = dragStart
                                            val b = dragEnd
                                            if (a != null && b != null) {
                                                if (marking == MarkTool.SHAPES) {
                                                    if ((b - a).getDistance() > 8f) vm.addShape(index, o.shape, point(a), point(b), o.shapeColor, o.shapeWidth)
                                                } else if (markupKind != null) {
                                                    val (boxes, text) = markupBoxes(a, b, size.width.toFloat(), size.height.toFloat())
                                                    vm.addMarkup(index, markupKind, boxes, o.markerColor, text)
                                                }
                                            }
                                            dragStart = null
                                            dragEnd = null
                                        }
                                    }
                                },
                                onCancel = {
                                    if (marking == MarkTool.ERASE) vm.cancelErase()
                                    eraser = null
                                    live.clear()
                                    dragStart = null
                                    dragEnd = null
                                },
                            )
                        }
                    }
                },
            ),
    ) {
        bitmap?.let {
            Image(it.asImageBitmap(), contentDescription = null, contentScale = ContentScale.FillBounds, modifier = Modifier.fillMaxSize())
        }
        part?.let { p ->
            Canvas(Modifier.fillMaxSize()) {
                val k = size.width / p.fullWidth
                val at = p.at
                drawImage(
                    p.image,
                    dstOffset = androidx.compose.ui.unit.IntOffset((at.left * k).roundToInt(), (at.top * k).roundToInt()),
                    dstSize = androidx.compose.ui.unit.IntSize((at.width * k).roundToInt(), (at.height * k).roundToInt()),
                )
            }
        }
        if (tool == Tool.VIEW) PageActions(vm, index)
        if (tool == Tool.EDIT_TEXT) {
            val outline = MaterialTheme.colorScheme.primary
            val list = blocks.orEmpty()
            Canvas(Modifier.fillMaxSize()) {
                list.forEach { b ->
                    if (editing?.block?.index == b.index) return@forEach
                    drawRect(
                        outline.copy(alpha = 0.55f),
                        Offset(b.left * size.width - 2f, b.top * size.height - 2f),
                        Size((b.right - b.left) * size.width + 4f, (b.bottom - b.top) * size.height + 4f),
                        style = Stroke(1.5f, pathEffect = androidx.compose.ui.graphics.PathEffect.dashPathEffect(floatArrayOf(8f, 6f))),
                    )
                }
            }
            // Invisible tap targets so tests (and accessibility) can reach each paragraph.
            BoxWithConstraints(Modifier.fillMaxSize()) {
                val wPx = constraints.maxWidth.toFloat()
                val hPx = constraints.maxHeight.toFloat()
                list.forEach { b ->
                    Box(
                        Modifier
                            .offset { androidx.compose.ui.unit.IntOffset((b.left * wPx).toInt(), (b.top * hPx).toInt()) }
                            .size(with(density) { ((b.right - b.left) * wPx).toDp() }, with(density) { ((b.bottom - b.top) * hPx).toDp() })
                            .testTag("pdf_block_${index}_${b.index}")
                            .semantics { contentDescription = b.text.take(80) },
                    )
                }
            }
        }
        if (editing != null) BlockEditor(editing, pageWidthPt = pw.toFloat(), onText = onEditText)
        // Android's PdfRenderer does not draw annotations, so draw them on top of the page.
        MarkLayer(index, pageMarks, pw.toFloat(), vm.hidden, vm.ghosts, vm.pendingInk, ink = vm.pen?.ahead?.get(index))
        if (marking != null) {
            val scheme = MaterialTheme.colorScheme
            Canvas(Modifier.fillMaxSize()) {
                val k = size.width / pw
                val o = currentOptions
                if (live.isNotEmpty()) {
                    val style = if (marking == MarkTool.PEN) o.penStyle else o.markerStyle
                    drawInk(listOf(live.toList()), rgbColor(style.rgb), style.widthPt * k, style.opacity)
                }
                val a = dragStart
                val b = dragEnd
                if (a != null && b != null) {
                    if (marking == MarkTool.SHAPES) {
                        drawShape(o.shape, a, b, rgbColor(o.shapeColor), o.shapeWidth * k, k)
                    } else if (markupKind != null) {
                        val (boxes, text) = markupBoxes(a, b, size.width, size.height)
                        if (boxes.isNotEmpty()) drawMark(MarkGhosts.markup(index, markupKind, boxes, o.markerColor, text), k)
                    }
                }
                eraser?.let { e ->
                    drawCircle(scheme.primary.copy(alpha = 0.18f), eraserRadius, e)
                    drawCircle(scheme.primary, eraserRadius, e, style = Stroke(1.5f * density.density))
                }
            }
        }
        if (matches.isNotEmpty()) {
            val hitColor = Color(0xFFFFB300).copy(alpha = 0.4f)
            Canvas(Modifier.fillMaxSize().testTag("pdf_matches_$index")) {
                matches.forEach { m -> m.forEach { b -> drawRect(hitColor, Offset(b.left * size.width, b.top * size.height), Size((b.right - b.left) * size.width, (b.bottom - b.top) * size.height)) } }
            }
        }
        if (reading.isNotEmpty()) {
            val readColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.22f)
            Canvas(Modifier.fillMaxSize().testTag("pdf_reading")) {
                MarkHits.lineBoxes(reading).forEach { b ->
                    drawRoundRect(
                        readColor,
                        Offset(b.left * size.width - 2f, b.top * size.height),
                        Size((b.right - b.left) * size.width + 4f, (b.bottom - b.top) * size.height),
                        androidx.compose.ui.geometry.CornerRadius(4f),
                    )
                }
            }
        }
        if (selected.isNotEmpty()) {
            val selColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.3f)
            Canvas(Modifier.fillMaxSize().testTag("pdf_selection")) {
                selected.forEach { w ->
                    drawRect(selColor, Offset(w.left * size.width, w.top * size.height), Size((w.right - w.left) * size.width, (w.bottom - w.top) * size.height))
                }
            }
        }
        if (placement != null && (placement.stamp != null || signature != null)) {
            BoxWithConstraints(Modifier.fillMaxSize()) {
                val pagePx = with(density) { maxWidth.toPx() }
                val pageHeightPx = with(density) { maxHeight.toPx() }
                val wPx = placement.width * pagePx
                val stamp = placement.stamp
                val hPx = if (stamp != null) stampHeight(stamp, wPx) else wPx * signature!!.height / signature.width
                // Kept in parts of the page, so it stays where it is on the page when that is enlarged.
                var center by remember(placement.page, placement.center) { mutableStateOf(placement.center) }
                val frame = Modifier
                    .offset { androidx.compose.ui.unit.IntOffset((center.x * pagePx - wPx / 2).toInt(), (center.y * pageHeightPx - hPx / 2).toInt()) }
                    .size(with(density) { wPx.toDp() }, with(density) { hPx.toDp() })
                    .border(1.dp, MaterialTheme.colorScheme.primary)
                    .testTag("pdf_placement")
                    .pointerInput(placement.page, pagePx, pageHeightPx) {
                        detectDragGestures(
                            onDrag = { change, drag ->
                                change.consume()
                                center = PagePoint((center.x + drag.x / pagePx).coerceIn(0f, 1f), (center.y + drag.y / pageHeightPx).coerceIn(0f, 1f))
                            },
                            onDragEnd = { onMovePlacement(center) },
                        )
                    }
                if (stamp != null) {
                    StampPreview(stamp, frame)
                } else {
                    Image(signature!!.asImageBitmap(), contentDescription = null, contentScale = ContentScale.FillBounds, modifier = frame)
                }
            }
        }
        if (redactions.isNotEmpty()) {
            Canvas(Modifier.fillMaxSize()) {
                redactions.forEach { (p1, p2) ->
                    val tl = Offset(minOf(p1.x, p2.x) * size.width, minOf(p1.y, p2.y) * size.height)
                    val sz = Size(kotlin.math.abs(p1.x - p2.x) * size.width, kotlin.math.abs(p1.y - p2.y) * size.height)
                    drawRect(Color.Black.copy(alpha = 0.55f), tl, sz)
                    drawRect(Color(0xFFB8432F), tl, sz, style = Stroke(2f))
                }
            }
        }
        if (tool == Tool.REDACT) {
            val a = dragStart
            val b = dragEnd
            if (a != null && b != null) {
                Canvas(Modifier.fillMaxSize()) {
                    val tl = Offset(minOf(a.x, b.x), minOf(a.y, b.y))
                    val sz = Size(kotlin.math.abs(a.x - b.x), kotlin.math.abs(a.y - b.y))
                    drawRect(redactColor.copy(alpha = 0.35f), tl, sz)
                    drawRect(redactColor, tl, sz, style = Stroke(1.5f))
                }
            }
        }
    }
}

/** A sharp picture of the part of a page that is seen, which lies at [at] when the page is [fullWidth] pixels wide. */
private class PagePart(bitmap: Bitmap, val at: androidx.compose.ui.unit.IntRect, val fullWidth: Int) {
    val image = bitmap.asImageBitmap()
}

/** Shows where a form can be filled in, and names its fields and the links of a page to those who do not see them. */
@Composable
private fun PageActions(vm: PdfViewerViewModel, index: Int) {
    val fields = remember(vm.formFields, index) { vm.formFields.filter { !it.readOnly }.flatMap { f -> f.places.filter { it.page == index }.map { f to it } } }
    if (fields.isEmpty()) return
    val tint = MaterialTheme.colorScheme.primary.copy(alpha = 0.10f)
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val w = constraints.maxWidth
        val h = constraints.maxHeight
        fields.forEach { (field, place) ->
            val b = place.box
            Box(
                Modifier
                    .offset { androidx.compose.ui.unit.IntOffset((b.left * w).toInt(), (b.top * h).toInt()) }
                    .size(with(LocalDensity.current) { ((b.right - b.left) * w).toDp() }, with(LocalDensity.current) { ((b.bottom - b.top) * h).toDp() })
                    .background(tint)
                    .testTag("pdf_field_${field.name}")
                    .semantics { contentDescription = field.label },
            )
        }
    }
}

/** Shows where a link leads before it is followed. */
@Composable
private fun LinkDialog(address: String, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
    val copied = stringResource(R.string.copied)
    val noApp = stringResource(R.string.link_no_app)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.link_open_title)) },
        text = {
            androidx.compose.foundation.text.selection.SelectionContainer {
                Text(address, Modifier.heightIn(max = 240.dp).verticalScroll(rememberScrollState()).testTag("link_address"))
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    onDismiss()
                    val view = android.content.Intent(android.content.Intent.ACTION_VIEW, Uri.parse(address)).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                    runCatching { context.startActivity(view) }.onFailure { toast(context, noApp) }
                },
                modifier = Modifier.testTag("link_open"),
            ) { Text(stringResource(R.string.tool_open_result)) }
        },
        dismissButton = {
            TextButton(onClick = { clipboard.setText(androidx.compose.ui.text.AnnotatedString(address.removePrefix("mailto:").removePrefix("tel:"))); toast(context, copied); onDismiss() }) {
                Text(stringResource(R.string.sheet_copy))
            }
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) }
        },
    )
}

/** Undo and redo, the way into annotating and editing text, and zoom. */
@Composable
private fun ViewBar(
    vm: PdfViewerViewModel,
    tool: Tool,
    onWrite: () -> Unit,
    onAnnotate: () -> Unit,
    onEditText: () -> Unit,
    onPages: () -> Unit,
    view: PagesView,
    onZoom: (Float) -> Unit,
) {
    com.office.app.ui.design.FloatingBar(Modifier.navigationBarsPadding()) {
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(start = 4.dp, end = 12.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            UndoRedoButtons(vm.canUndo, vm.canRedo, vm::undo, vm::redo)
            PillChip(
                stringResource(R.string.note_write), false, onWrite,
                icon = MarkIcons.Pen,
                modifier = Modifier.testTag("pdf_write"),
            )
            PillChip(
                stringResource(R.string.pdf_annotate), false, onAnnotate,
                icon = MarkIcons.Marker,
                modifier = Modifier.testTag("pdf_annotate"),
            )
            PillChip(
                stringResource(R.string.pdf_pages), false, onPages,
                icon = Icons.Outlined.GridView,
                modifier = Modifier.testTag("pdf_pages"),
            )
            PillChip(
                stringResource(R.string.pdf_tool_edit_text), tool == Tool.EDIT_TEXT, onEditText,
                modifier = Modifier.testTag("pdf_tool_edit_text"),
            )
            Spacer(Modifier.width(4.dp))
            if (tool == Tool.EDIT_TEXT) {
                Text(
                    stringResource(R.string.pdf_edit_text_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                TextButton(onClick = { onZoom(view.scale / 1.25f) }, enabled = view.scale > 1f) { Text("−") }
                Text("${(view.scale * 100).roundToInt()}%", style = MaterialTheme.typography.labelMedium, modifier = Modifier.testTag("pdf_zoom"))
                TextButton(onClick = { onZoom(view.scale * 1.25f) }, enabled = view.canGrow) { Text("+") }
            }
        }
    }
}

/** "Page 1 / 3" on one line, or only the numbers where buttons leave no room for the word. */
@Composable
private fun PageLine(page: Int, count: Int, crowded: Boolean) {
    var short by remember(count, crowded, LocalConfiguration.current) { mutableStateOf(false) }
    Text(
        if (short) "$page / $count" else stringResource(R.string.pdf_page_of, page, count),
        style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, softWrap = false,
        onTextLayout = { if (it.hasVisualOverflow) short = true },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SearchTopBar(vm: PdfViewerViewModel, onClose: () -> Unit) {
    var query by remember { mutableStateOf("") }
    val focus = remember { FocusRequester() }
    val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    LaunchedEffect(Unit) { focus.requestFocus() }
    // The keyboard makes room for what is found.
    val search = { keyboard?.hide(); vm.search(query) }
    TopAppBar(
        navigationIcon = { IconButton(onClick = onClose) { Icon(Icons.Default.Close, stringResource(R.string.action_close)) } },
        title = {
            TextField(
                value = query,
                onValueChange = { query = it },
                placeholder = { Text(stringResource(R.string.pdf_search_hint)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { search() }),
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = Color.Transparent,
                    unfocusedContainerColor = Color.Transparent,
                    focusedIndicatorColor = Color.Transparent,
                    unfocusedIndicatorColor = Color.Transparent,
                ),
                modifier = Modifier.fillMaxWidth().focusRequester(focus).testTag("pdf_search_field"),
            )
        },
        actions = {
            IconButton(onClick = search, modifier = Modifier.testTag("pdf_search_go")) { Icon(Icons.Default.Search, stringResource(R.string.action_search)) }
        },
    )
}

@Composable
private fun SearchResults(results: List<SearchHit>, onPick: (SearchHit) -> Unit) {
    Surface(color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column(Modifier.fillMaxWidth().heightIn(max = 240.dp)) {
            Text(
                if (results.isEmpty()) stringResource(R.string.pdf_no_results)
                else LocalContext.current.resources.getQuantityString(R.plurals.pdf_results, results.size, results.size),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
            LazyColumn {
                items(results) { hit ->
                    Row(
                        Modifier.fillMaxWidth().clickable { onPick(hit) }.padding(horizontal = 16.dp, vertical = 8.dp),
                    ) {
                        Text(
                            stringResource(R.string.pdf_page_short, hit.page + 1),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.width(56.dp),
                        )
                        Text(hit.snippet, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PasswordScreen(vm: PdfViewerViewModel, onClose: () -> Unit) {
    var password by remember { mutableStateOf("") }
    Scaffold(topBar = { TopAppBar(title = { Text(vm.fileName, maxLines = 1) }, navigationIcon = { BackButton(onClose) }) }) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).padding(32.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(stringResource(R.string.pdf_password_title), style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(16.dp))
            OutlinedTextField(
                value = password,
                onValueChange = { password = it },
                singleLine = true,
                isError = vm.wrongPassword,
                supportingText = { if (vm.wrongPassword) Text(stringResource(R.string.pdf_password_wrong)) },
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { vm.unlock(password) }),
                label = { Text(stringResource(R.string.pdf_password_label)) },
                modifier = Modifier.testTag("pdf_password"),
            )
            Spacer(Modifier.height(12.dp))
            TextButton(onClick = { vm.unlock(password) }, enabled = password.isNotEmpty() && !vm.busy, modifier = Modifier.testTag("pdf_unlock")) {
                Text(stringResource(R.string.pdf_unlock))
            }
        }
    }
}

@Composable
private fun PageNumberDialog(title: String, max: Int, onDismiss: () -> Unit, onConfirm: (Int) -> Unit) {
    var text by remember { mutableStateOf("") }
    val value = text.toIntOrNull()?.takeIf { it in 1..max }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it.filter(Char::isDigit).take(6) },
                singleLine = true,
                label = { Text("1 – $max") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Go),
                keyboardActions = KeyboardActions(onGo = { value?.let(onConfirm) }),
                modifier = Modifier.focusRequester(focus),
            )
        },
        confirmButton = { TextButton(onClick = { value?.let(onConfirm) }, enabled = value != null) { Text(stringResource(R.string.action_ok)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}

@Composable
private fun ExtractDialog(max: Int, onDismiss: () -> Unit, onConfirm: (Int, Int) -> Unit) {
    var from by remember { mutableStateOf("1") }
    var to by remember { mutableStateOf(max.toString()) }
    val f = from.toIntOrNull()
    val t = to.toIntOrNull()
    val valid = f != null && t != null && f in 1..max && t in f..max
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.pdf_extract_pages)) },
        text = {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = from, onValueChange = { from = it.filter(Char::isDigit).take(6) }, singleLine = true,
                    label = { Text(stringResource(R.string.pdf_from_page)) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.weight(1f),
                )
                OutlinedTextField(
                    value = to, onValueChange = { to = it.filter(Char::isDigit).take(6) }, singleLine = true,
                    label = { Text(stringResource(R.string.pdf_to_page)) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.weight(1f),
                )
            }
        },
        confirmButton = { TextButton(onClick = { if (valid) onConfirm(f!!, t!!) }, enabled = valid) { Text(stringResource(R.string.action_ok)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}

/** Size, Cancel and Apply for a signature or stamp being placed. */
@Composable
private fun PlacementBar(stamp: Boolean, width: Float, onWidth: (Float) -> Unit, onCancel: () -> Unit, onConfirm: () -> Unit) {
    com.office.app.ui.design.FloatingBar(Modifier.navigationBarsPadding()) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
            Text(
                stringResource(if (stamp) R.string.pdf_stamp_place_hint else R.string.pdf_signature_place_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.pdf_signature_size), style = MaterialTheme.typography.labelLarge)
                androidx.compose.material3.Slider(
                    value = width,
                    onValueChange = onWidth,
                    valueRange = if (stamp) 0.04f..0.8f else 0.1f..0.8f,
                    modifier = Modifier.weight(1f).padding(horizontal = 12.dp),
                )
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = onCancel) { Text(stringResource(R.string.action_cancel)) }
                TextButton(onClick = onConfirm, modifier = Modifier.testTag("pdf_placement_apply")) {
                    Text(stringResource(if (stamp) R.string.pdf_stamp_apply else R.string.pdf_signature_apply))
                }
            }
        }
    }
}

@Composable
private fun annotationLabel(a: AnnotationInfo): String {
    val kind = when (a.subtype) {
        "Highlight" -> stringResource(R.string.pdf_tool_highlight)
        "Underline" -> stringResource(R.string.format_underline)
        "StrikeOut" -> stringResource(R.string.format_strike)
        "Squiggly" -> stringResource(R.string.pdf_mark_squiggly)
        "FreeText" -> stringResource(R.string.pdf_mark_text)
        "Ink" -> stringResource(R.string.pdf_mark_drawing)
        "Square", "Circle", "Line", "Polygon", "PolyLine" -> stringResource(R.string.pdf_mark_shape)
        "Stamp" -> stringResource(R.string.pdf_mark_stamp)
        "Text" -> stringResource(R.string.pdf_annotation_note)
        else -> a.subtype
    }
    return listOf(kind, a.text.take(60)).filter { it.isNotBlank() }.joinToString(": ")
}

@Composable
private fun AnnotationsDialog(list: List<AnnotationInfo>, onGoTo: (AnnotationInfo) -> Unit, onDelete: (AnnotationInfo) -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.pdf_annotations)) },
        text = {
            LazyColumn(Modifier.heightIn(max = 420.dp)) {
                items(list, key = { "${it.page}:${it.index}:${it.subtype}" }) { a ->
                    Row(Modifier.fillMaxWidth().clickable { onGoTo(a) }.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            stringResource(R.string.pdf_page_short, a.page + 1),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.width(52.dp),
                        )
                        Text(annotationLabel(a), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis)
                        TextButton(onClick = { onDelete(a) }) { Text(stringResource(R.string.action_delete), color = MaterialTheme.colorScheme.error) }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_ok)) } },
    )
}

@Composable
private fun RedactBar(mode: RedactMode, onMode: (RedactMode) -> Unit, count: Int, onClear: () -> Unit, onCancel: () -> Unit, onApply: () -> Unit) {
    com.office.app.ui.design.FloatingBar(Modifier.navigationBarsPadding()) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp)) {
            Text(stringResource(R.string.pdf_redact_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = mode == RedactMode.BLUR, onClick = { onMode(RedactMode.BLUR) }, label = { Text(stringResource(R.string.pdf_redact_blur)) })
                FilterChip(selected = mode == RedactMode.BLACK, onClick = { onMode(RedactMode.BLACK) }, label = { Text(stringResource(R.string.pdf_redact_black)) })
                Spacer(Modifier.weight(1f))
                TextButton(onClick = if (count > 0) onClear else onCancel) {
                    Text(stringResource(if (count > 0) R.string.sheet_clear else R.string.action_cancel))
                }
                TextButton(onClick = onApply, enabled = count > 0, modifier = Modifier.testTag("pdf_redact_apply")) { Text(stringResource(R.string.pdf_redact_apply)) }
            }
        }
    }
}

/** Words picked by long-press and drag on one page; [start] and [end] may be in either order. */
private data class TextSelection(val page: Int, val words: List<PdfWord>, val start: Int, val end: Int) {
    val selected: List<PdfWord> get() = if (words.isEmpty()) emptyList() else words.subList(minOf(start, end), maxOf(start, end) + 1)
}

@Composable
private fun SelectionBar(count: Int, onCopy: () -> Unit, onSelectAll: () -> Unit, onClose: () -> Unit) {
    com.office.app.ui.design.FloatingBar(Modifier.navigationBarsPadding()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                pluralStringResource(R.plurals.pdf_words_selected, count, count),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = onSelectAll) { Text(stringResource(R.string.pdf_select_page)) }
            TextButton(onClick = onCopy, modifier = Modifier.testTag("pdf_copy")) { Text(stringResource(R.string.sheet_copy)) }
            IconButton(onClick = onClose) { Icon(Icons.Default.Close, stringResource(R.string.action_close)) }
        }
    }
}

// --- editing text in place ---------------------------------------------------------------------------

/** The page colour around [block], read from the rendered page (white when unknown). */
private fun pageColor(bitmap: Bitmap?, block: PdfTextBlock): Int {
    val bmp = bitmap ?: return 0xFFFFFF
    val w = bmp.width
    val h = bmp.height
    val l = ((block.left * w).toInt() - 4).coerceIn(0, w - 1)
    val r = ((block.right * w).toInt() + 4).coerceIn(0, w - 1)
    val t = ((block.top * h).toInt() - 4).coerceIn(0, h - 1)
    val b = ((block.bottom * h).toInt() + 4).coerceIn(0, h - 1)
    val cx = (l + r) / 2
    val cy = (t + b) / 2
    val samples = listOf(l to t, r to t, l to b, r to b, cx to t, cx to b, l to cy, r to cy)
        .map { (x, y) -> bmp.getPixel(x, y) and 0xFFFFFF }
    fun median(shift: Int) = samples.map { (it shr shift) and 0xFF }.sorted()[samples.size / 2]
    return (median(16) shl 16) or (median(8) shl 8) or median(0)
}

/** Where in [block]'s text a tap at [pt] landed, on a page of [size] pixels with [points] to the pixel. */
private fun cursorAt(block: PdfTextBlock, pt: PagePoint, size: androidx.compose.ui.unit.IntSize, points: Float): Int {
    val x = (pt.x - block.corner.x) * size.width * points
    val y = (pt.y - block.corner.y) * size.height * points
    return when (block.turn) {
        90 -> block.cursorAt(y, -x)
        180 -> block.cursorAt(-x, -y)
        270 -> block.cursorAt(-y, x)
        else -> block.cursorAt(x, y)
    }
}

private fun pdfFamily(family: Int) = when (family) {
    1 -> FontFamily.Serif
    2 -> FontFamily.Monospace
    else -> FontFamily.SansSerif
}

/** The text field laid over the paragraph being edited, at the same place, size and look as on the page. */
@Composable
private fun BlockEditor(edit: BlockEdit, pageWidthPt: Float, onText: (TextFieldValue) -> Unit) {
    val density = LocalDensity.current
    val focus = remember { FocusRequester() }
    LaunchedEffect(edit.block) { runCatching { focus.requestFocus() } }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val wPx = constraints.maxWidth.toFloat()
        val hPx = constraints.maxHeight.toFloat()
        val pxPerPt = wPx / pageWidthPt
        val b = edit.block
        val style = edit.style
        val spacingPt = if (b.lineCount > 1) b.lineSpacing * style.sizePt / b.style.sizePt else style.sizePt * 1.2f
        val bg = Color(0xFF000000 or edit.background.toLong())
        val ink = Color(0xFF000000 or style.rgb.toLong())
        // A single line may grow away from the side it is aligned to, as it will in the file.
        val start = when (style.align) { 1 -> (b.x1 - b.x0 - b.room) / 2; 2 -> b.x1 - b.x0 - b.room; else -> 0f }
        // What is bold or coloured in the paragraph is seen so while the rest is changed.
        val looks = VisualTransformation { typed ->
            val shown = buildAnnotatedString {
                append(typed)
                var from = 0
                val all = b.looks(edit.origins, style)
                for (i in 1..all.size) if (i == all.size || all[i] != all[from]) {
                    val look = all[from]
                    if (look != style && i <= typed.length) addStyle(
                        SpanStyle(
                            color = Color(0xFF000000 or look.rgb.toLong()),
                            fontSize = with(density) { (look.sizePt * pxPerPt).toSp() },
                            fontFamily = pdfFamily(look.family),
                            fontWeight = if (look.bold) FontWeight.Bold else FontWeight.Normal,
                            fontStyle = if (look.italic) FontStyle.Italic else FontStyle.Normal,
                        ),
                        from, i,
                    )
                    from = i
                }
            }
            TransformedText(shown, OffsetMapping.Identity)
        }
        BasicTextField(
            value = edit.text,
            onValueChange = onText,
            textStyle = TextStyle(
                color = ink,
                fontSize = with(density) { (style.sizePt * pxPerPt).toSp() },
                lineHeight = with(density) { (spacingPt * pxPerPt).toSp() },
                fontFamily = pdfFamily(style.family),
                fontWeight = if (style.bold) FontWeight.Bold else FontWeight.Normal,
                fontStyle = if (style.italic) FontStyle.Italic else FontStyle.Normal,
                textAlign = when (style.align) { 1 -> TextAlign.Center; 2 -> TextAlign.Right; 3 -> TextAlign.Justify; else -> TextAlign.Left },
                textIndent = with(density) { TextIndent((max(b.indent, 0f) * pxPerPt).toSp(), (max(-b.indent, 0f) * pxPerPt).toSp()) },
            ),
            visualTransformation = looks,
            cursorBrush = androidx.compose.ui.graphics.SolidColor(MaterialTheme.colorScheme.primary),
            modifier = Modifier
                // Text that runs another way than the page may be longer than the page is wide.
                .wrapContentSize(Alignment.TopStart, unbounded = true)
                .graphicsLayer {
                    transformOrigin = TransformOrigin(0f, 0f)
                    rotationZ = b.turn.toFloat()
                    translationX = b.corner.x * wPx
                    translationY = b.corner.y * hPx
                }
                .offset { androidx.compose.ui.unit.IntOffset((start * pxPerPt).toInt() - 3, -3) }
                .width(with(density) { (b.room * pxPerPt + 6).toDp() })
                .background(bg)
                .border(1.5.dp, MaterialTheme.colorScheme.primary)
                .padding(1.5.dp)
                .focusRequester(focus)
                .testTag("pdf_block_editor"),
        )
    }
}

private val EditColors = listOf(0x000000, 0x444444, 0x1D2B5E, 0x2F56B8, 0xC0392B, 0x1E7F4F)

/** Size, weight, slant and colour of the paragraph being edited, plus Cancel and Done. */
@Composable
private fun EditTextBar(style: PdfTextStyle, onStyle: (PdfTextStyle) -> Unit, onCancel: () -> Unit, onDone: () -> Unit) {
    com.office.app.ui.design.FloatingBar(Modifier.navigationBarsPadding().imePadding()) {
        // Cancel and Done stay in view; the formatting buttons between them scroll on narrow screens.
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onCancel, modifier = Modifier.testTag("pdf_block_cancel")) { Icon(Icons.Default.Close, stringResource(R.string.action_cancel)) }
            Row(
                Modifier.weight(1f).horizontalScroll(rememberScrollState()),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                IconButton(onClick = { onStyle(style.copy(sizePt = (style.sizePt - 1f).coerceAtLeast(4f))) }) {
                    Icon(Icons.Default.TextDecrease, stringResource(R.string.pdf_edit_smaller))
                }
                Text("${java.text.NumberFormat.getInstance().apply { maximumFractionDigits = 1 }.format(style.sizePt)} pt", style = MaterialTheme.typography.labelLarge)
                IconButton(onClick = { onStyle(style.copy(sizePt = (style.sizePt + 1f).coerceAtMost(96f))) }) {
                    Icon(Icons.Default.TextIncrease, stringResource(R.string.pdf_edit_larger))
                }
                androidx.compose.material3.IconToggleButton(checked = style.bold, onCheckedChange = { onStyle(style.copy(bold = it)) }) {
                    Icon(Icons.Default.FormatBold, stringResource(R.string.format_bold), tint = if (style.bold) MaterialTheme.colorScheme.primary else LocalContentColor.current)
                }
                androidx.compose.material3.IconToggleButton(checked = style.italic, onCheckedChange = { onStyle(style.copy(italic = it)) }) {
                    Icon(Icons.Default.FormatItalic, stringResource(R.string.format_italic), tint = if (style.italic) MaterialTheme.colorScheme.primary else LocalContentColor.current)
                }
                (listOf(style.rgb) + EditColors).distinct().take(7).forEach { c ->
                    Box(
                        Modifier
                            .padding(horizontal = 3.dp)
                            .size(22.dp)
                            .background(Color(0xFF000000 or c.toLong()), CircleShape)
                            .then(if (c == style.rgb) Modifier.border(2.dp, MaterialTheme.colorScheme.primary, CircleShape) else Modifier)
                            .clickable { onStyle(style.copy(rgb = c)) },
                    )
                }
            }
            Spacer(Modifier.width(4.dp))
            androidx.compose.material3.Button(onClick = onDone, shape = ButtonShape, modifier = Modifier.testTag("pdf_block_done")) {
                Text(stringResource(R.string.pdf_edit_done))
            }
        }
    }
}

/** Draws the content through [matrix], so the page and the marks on it change colour together. */
private fun Modifier.recolored(matrix: android.graphics.ColorMatrix): Modifier = drawWithContent {
    val paint = androidx.compose.ui.graphics.Paint().apply {
        colorFilter = android.graphics.ColorMatrixColorFilter(matrix).asComposeColorFilter()
    }
    drawIntoCanvas { it.saveLayer(androidx.compose.ui.geometry.Rect(Offset.Zero, size), paint) }
    drawContent()
    drawIntoCanvas { it.restore() }
}

@Composable
private fun PageColorDialog(selected: PageColor, onPick: (PageColor) -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.pdf_page_color)) },
        text = {
            Column {
                PageColor.entries.forEach { c ->
                    val label = stringResource(
                        when (c) {
                            PageColor.NORMAL -> R.string.pdf_page_color_normal
                            PageColor.NIGHT -> R.string.pdf_page_color_night
                            PageColor.SEPIA -> R.string.pdf_page_color_sepia
                        },
                    )
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .selectable(selected = c == selected, role = androidx.compose.ui.semantics.Role.RadioButton) { onPick(c) }
                            .padding(vertical = 10.dp)
                            .testTag("pdf_page_color_" + c.name.lowercase()),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        androidx.compose.material3.RadioButton(selected = c == selected, onClick = null)
                        Spacer(Modifier.width(12.dp))
                        Box(
                            Modifier
                                .size(28.dp, 36.dp)
                                .then(c.matrix()?.let { Modifier.recolored(it) } ?: Modifier)
                                .background(Color.White)
                                .border(0.5.dp, MaterialTheme.colorScheme.outlineVariant),
                            contentAlignment = Alignment.Center,
                        ) { Text("Aa", color = Color.Black, style = MaterialTheme.typography.labelMedium) }
                        Spacer(Modifier.width(12.dp))
                        Text(label, style = MaterialTheme.typography.bodyLarge)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_close)) } },
    )
}

private val ReadRates = listOf(0.75f, 1f, 1.25f, 1.5f, 2f)

@Composable
private fun ReadAloudBar(
    speaking: Boolean,
    rate: Float,
    onPlay: () -> Unit,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onRate: (Float) -> Unit,
    onStop: () -> Unit,
) {
    com.office.app.ui.design.FloatingBar(Modifier.navigationBarsPadding().testTag("pdf_read_bar")) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onPrevious) { Icon(Icons.Default.SkipPrevious, stringResource(R.string.pdf_read_previous)) }
            androidx.compose.material3.FilledIconButton(onClick = onPlay, modifier = Modifier.testTag("pdf_read_play")) {
                Icon(
                    if (speaking) Icons.Default.Pause else Icons.Default.PlayArrow,
                    stringResource(if (speaking) R.string.pdf_read_pause else R.string.pdf_read_aloud),
                )
            }
            IconButton(onClick = onNext) { Icon(Icons.Default.SkipNext, stringResource(R.string.pdf_read_next)) }
            Spacer(Modifier.weight(1f))
            val speed = stringResource(R.string.pdf_read_speed)
            TextButton(
                onClick = { onRate(ReadRates[(ReadRates.indexOfFirst { it >= rate - 0.01f }.coerceAtLeast(0) + 1) % ReadRates.size]) },
                modifier = Modifier.semantics { contentDescription = speed },
            ) { Text("${"%.2f".format(java.util.Locale.ROOT, rate).trimEnd('0').trimEnd('.')}×") }
            IconButton(onClick = onStop) { Icon(Icons.Default.Close, stringResource(R.string.pdf_read_stop)) }
        }
    }
}
