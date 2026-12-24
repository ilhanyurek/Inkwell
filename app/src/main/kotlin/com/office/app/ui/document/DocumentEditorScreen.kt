package com.office.app.ui.document

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.FormatAlignLeft
import androidx.compose.material.icons.automirrored.filled.FormatAlignRight
import androidx.compose.material.icons.automirrored.filled.FormatListBulleted
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FormatAlignCenter
import androidx.compose.material.icons.filled.FormatAlignJustify
import androidx.compose.material.icons.filled.FormatBold
import androidx.compose.material.icons.filled.FormatClear
import androidx.compose.material.icons.filled.FormatItalic
import androidx.compose.material.icons.filled.FormatListNumbered
import androidx.compose.material.icons.filled.FormatQuote
import androidx.compose.material.icons.filled.FormatSize
import androidx.compose.material.icons.filled.FormatStrikethrough
import androidx.compose.material.icons.filled.FormatUnderlined
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Save
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.office.app.AppContainer
import com.office.app.R
import com.office.app.data.FileInfo
import com.office.app.export.printPdf
import com.office.app.ui.common.DraftBanner
import com.office.app.ui.common.ErrorScreen
import com.office.app.ui.common.InfoBanner
import com.office.app.ui.common.LoadingScreen
import com.office.app.ui.common.UndoRedoButtons
import com.office.app.ui.common.UnsavedChangesDialog
import com.office.app.ui.common.saveElsewhere
import com.office.app.ui.common.shareUri
import com.office.app.ui.common.toast
import com.office.app.ui.drive.DriveMenuItem
import com.office.app.ui.drive.saveToDrive
import com.office.app.ui.theme.PaperColorScheme
import com.office.core.FileKind
import com.office.core.docx.DocxReader
import com.office.core.docx.DocxTable
import com.office.core.docx.LayoutItem
import com.office.core.text.Alignment as DocAlignment
import com.office.core.text.Embed
import com.office.core.text.EmbedKind
import com.office.core.text.InlineAttr
import com.office.core.text.ListType
import com.office.core.text.ParagraphStyle
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DocumentEditorScreen(
    container: AppContainer,
    uri: Uri?,
    info: FileInfo?,
    kind: FileKind,
    onClose: () -> Unit,
    @Suppress("UNUSED_PARAMETER") onOpenOther: (Uri) -> Unit,
    draftKey: String? = null,
) {
    val vm: DocumentEditorViewModel = viewModel(key = "doc:$uri:$kind:$draftKey") { DocumentEditorViewModel(container, uri, info, kind, draftKey) }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val settings by container.settings.settings.collectAsStateWithLifecycle(initialValue = container.settings.last)

    var showUnsaved by remember { mutableStateOf(false) }
    var closeAfterSave by remember { mutableStateOf(false) }
    var showFind by remember { mutableStateOf(false) }
    var showStats by remember { mutableStateOf(false) }
    var showLossyWarning by remember { mutableStateOf(false) }
    var menuOpen by remember { mutableStateOf(false) }
    var editingBlock by remember { mutableStateOf<Pair<Int, Int>?>(null) }
    var showInsertTable by remember { mutableStateOf(false) }
    var cellEdit by remember { mutableStateOf<CellEdit?>(null) }
    var cellGen by remember { androidx.compose.runtime.mutableIntStateOf(0) }
    var confirmDeleteTable by remember { mutableStateOf<Int?>(null) }

    fun tableRows(offset: Int): List<List<String>>? = vm.tableXml(offset)?.let { runCatching { DocxTable.rows(it) }.getOrNull() }

    /** Starts editing cell [tc] of row [row] of the table at [offset]. */
    fun startCell(offset: Int, row: Int, tc: Int) {
        val rows = tableRows(offset)?.takeIf { it.isNotEmpty() } ?: run { cellEdit = null; return }
        val r = row.coerceIn(0, rows.lastIndex)
        val c = tc.coerceIn(0, (rows[r].size - 1).coerceAtLeast(0))
        val text = rows[r].getOrElse(c) { "" }
        cellGen++
        cellEdit = CellEdit(offset, r, c, androidx.compose.ui.text.input.TextFieldValue(text, androidx.compose.ui.text.TextRange(text.length)), text, cellGen)
    }

    // What is typed into a cell reaches the table when the cell is left; until then the file has a change already.
    val dirty = vm.dirty || cellEdit?.let { it.text.text != it.original } == true
    com.office.app.ui.tabs.ReportTab(vm.fileName, dirty, vm.uri)

    /** Writes the typed text into the table, together with [reshape] (a change of its rows or columns), as one step. */
    fun commitCell(reshape: ((String) -> String)? = null) {
        val e = cellEdit ?: return
        val typed = e.text.text
        if (typed == e.original && reshape == null) return
        vm.tableChange(e.offset) { xml ->
            val withText = if (typed != e.original) DocxTable.setCellText(xml, e.row, e.tc, typed) else xml
            reshape?.invoke(withText) ?: withText
        }
    }

    fun finishCell() {
        commitCell()
        cellEdit = null
        cellGen++
    }

    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { finishCell(); vm.flushDraft() }
    // Also when the screen goes: to Home, to another open file, or because the phone is turned.
    val leave by rememberUpdatedState(::finishCell)
    DisposableEffect(Unit) { onDispose { leave() } }

    fun moveCell(delta: Int) {
        val e = cellEdit ?: return
        commitCell()
        val rows = tableRows(e.offset) ?: return finishCell()
        val cells = rows.flatMapIndexed { r, row -> row.indices.map { r to it } }
        if (cells.isEmpty()) return finishCell()
        val i = cells.indexOf(e.row to e.tc).coerceAtLeast(0)
        val (r, c) = cells[(i + delta).coerceIn(0, cells.lastIndex)]
        startCell(e.offset, r, c)
    }

    fun reshape(transform: (String) -> String, row: Int, tc: Int) {
        val e = cellEdit ?: return
        commitCell(transform)
        startCell(e.offset, row, tc)
    }

    val untitled = stringResource(R.string.untitled)
    val savedMsg = stringResource(R.string.saved)
    val saveFailedMsg = stringResource(R.string.error_save_failed)

    fun afterSave(error: Throwable?) {
        if (error == null) {
            toast(context, savedMsg)
            if (closeAfterSave) onClose()
        } else {
            toast(context, saveFailedMsg)
        }
        closeAfterSave = false
    }

    val saveAs = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(vm.mimeType)) { target ->
        if (target != null) vm.saveTo(target) { e -> container.tidy(target, e); afterSave(e) } else { closeAfterSave = false }
    }
    val exportPdf = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { target ->
        if (target != null) vm.exportPdf(target, vm.fileName ?: untitled) { e ->
            container.tidy(target, e)
            toast(context, context.getString(if (e == null) R.string.exported else R.string.error_save_failed))
        }
    }

    fun saveInPlace() = vm.save { e ->
        if (e == null) afterSave(null) else saveElsewhere(context, saveFailedMsg, saveAs, vm.suggestedName(untitled)) { closeAfterSave = false }
    }

    fun requestSave() {
        finishCell()
        when {
            vm.uri == null || vm.isLegacy || container.files.needsNewPlace(vm.uri!!) -> saveAs.launch(vm.suggestedName(untitled))
            vm.lossyImport -> showLossyWarning = true
            else -> saveInPlace()
        }
    }

    /** Gives the document as it is on the screen to [to]: changes that are not saved yet go along as a copy. */
    fun handOver(to: (Uri) -> Unit) {
        menuOpen = false
        val saved = vm.uri.takeIf { !vm.dirty }
        scope.launch {
            runCatching {
                if (saved != null) container.files.toHandOver(saved)
                else Uri.fromFile(vm.copyToShare(vm.fileName?.takeIf { !vm.isLegacy } ?: vm.suggestedName(untitled)))
            }.onSuccess(to).onFailure { toast(context, saveFailedMsg) }
        }
    }

    val pickImage = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { picked ->
        if (picked != null) vm.insertImage(picked) { e -> if (e != null) toast(context, context.getString(R.string.image_unsupported)) }
    }

    fun close() {
        finishCell()
        if (vm.dirty) showUnsaved = true else onClose()
    }
    com.office.app.ui.tabs.TabCloseRequests(::close)
    BackHandler(enabled = vm.dirty && !com.office.app.ui.tabs.inWorkspace()) { showUnsaved = true }
    // Back first ends the cell being edited (keeping what was typed).
    BackHandler(enabled = cellEdit != null) { finishCell() }

    when (val state = vm.loadState) {
        DocumentEditorViewModel.LoadState.Loading -> { LoadingScreen(onBack = onClose, title = vm.fileName.orEmpty()); return }
        is DocumentEditorViewModel.LoadState.Failed -> {
            ErrorScreen(stringResource(R.string.error_cannot_read_document), onBack = onClose, detail = state.message)
            return
        }
        DocumentEditorViewModel.LoadState.Ready -> {}
    }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = { com.office.app.ui.tabs.EditorBack(::close) },
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            vm.fileName ?: untitled,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.titleMedium,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        if (dirty) {
                            Spacer(Modifier.width(8.dp))
                            Box(Modifier.size(6.dp).background(MaterialTheme.colorScheme.primary, CircleShape))
                        }
                    }
                },
                actions = {
                    IconButton(onClick = ::requestSave, enabled = !vm.saving && (dirty || vm.uri == null || vm.isLegacy)) {
                        Icon(Icons.Outlined.Save, contentDescription = stringResource(R.string.action_save))
                    }
                    Box {
                        IconButton(onClick = { finishCell(); menuOpen = true }, modifier = Modifier.testTag("menu_more")) {
                            Icon(Icons.Default.MoreVert, contentDescription = stringResource(R.string.action_more))
                        }
                        DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                            DropdownMenuItem(text = { Text(stringResource(R.string.action_find_replace)) }, onClick = { menuOpen = false; showFind = true }, modifier = Modifier.testTag("menu_find"))
                            if (vm.supportsBlockEditing) {
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.insert_table)) },
                                    onClick = { menuOpen = false; showInsertTable = true },
                                    modifier = Modifier.testTag("menu_insert_table"),
                                )
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.insert_image)) },
                                    onClick = { menuOpen = false; pickImage.launch("image/*") },
                                )
                            }
                            DropdownMenuItem(text = { Text(stringResource(R.string.action_save_as)) }, onClick = { menuOpen = false; saveAs.launch(vm.suggestedName(untitled)) })
                            DropdownMenuItem(text = { Text(stringResource(R.string.action_export_pdf)) }, onClick = {
                                menuOpen = false
                                exportPdf.launch((vm.fileName ?: untitled).substringBeforeLast('.') + ".pdf")
                            })
                            DropdownMenuItem(text = { Text(stringResource(R.string.action_print)) }, onClick = {
                                menuOpen = false
                                scope.launch {
                                    val name = vm.fileName ?: untitled
                                    runCatching { printPdf(context, vm.exportPdfToCache(name), name) }
                                        .onFailure { toast(context, context.getString(R.string.error_print)) }
                                }
                            })
                            DropdownMenuItem(text = { Text(stringResource(R.string.action_share)) }, onClick = {
                                handOver { shareUri(context, it, vm.sharedType, context.getString(R.string.action_share)) }
                            })
                            DriveMenuItem { handOver { saveToDrive(context, listOf(it), vm.sharedType) } }
                            DropdownMenuItem(text = { Text(stringResource(R.string.action_document_info)) }, onClick = { menuOpen = false; showStats = true })
                        }
                    }
                    com.office.app.ui.tabs.OpenFilesButton()
                },
            )
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).imePadding()) {
            if (vm.saving) LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp))
            vm.recoverableDraft?.let { d -> DraftBanner(d.savedAt, onRestore = vm::restoreDraft, onDiscard = vm::discardDraft) }
            if (vm.isLegacy) InfoBanner(stringResource(R.string.legacy_banner))
            else if (info?.converted == true && vm.uri == uri) InfoBanner(stringResource(R.string.drive_copy_banner))
            else if (vm.uri?.let(container.files::isUnpacked) == true) InfoBanner(stringResource(R.string.archive_copy_banner))
            else if (vm.lossyImport) LossyBanner()
            if (showFind) FindBar(vm, onClose = { showFind = false })

            val baseSize = (16f * settings.editorTextScale).sp
            val labeler = embedLabeler()
            val density = LocalDensity.current
            BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
                val viewport = maxHeight
                val scroll = rememberScrollState()
                var textLayout by remember { mutableStateOf<TextLayoutResult?>(null) }
                var textTop by remember { mutableIntStateOf(0) }
                PaperTheme(enabled = settings.whitePaper && vm.supportsRichFormatting) {
                Column(
                    Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceContainerLowest).verticalScroll(scroll),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    BoxWithConstraints(Modifier.widthIn(max = 760.dp).fillMaxWidth()) {
                        val contentWidth = maxWidth - 44.dp
                        val contentPx = with(density) { contentWidth.toPx() }
                        val pageColor = MaterialTheme.colorScheme.surfaceContainerLowest
                        // Read inside the paper theme so list markers and chips suit the sheet they are drawn on.
                        val muted = MaterialTheme.colorScheme.onSurfaceVariant
                        val accent = MaterialTheme.colorScheme.primary
                        val chipBg = MaterialTheme.colorScheme.primaryContainer
                        val inkColor = MaterialTheme.colorScheme.onSurface
                        val measurer = rememberTextMeasurer()
                        val measure = remember(measurer, density, baseSize, pageColor, inkColor, vm.painter) {
                            LayoutMeasure(measurer, density, baseSize.value, inkColor, pageColor, inkColor.copy(alpha = 0.85f), vm.painter)
                        }
                        // Tables of Word documents, measured as laid out in the file.
                        val plainLayout = remember { com.office.core.docx.DocxLayout(null) }
                        // The cell being typed in is laid out with its new text, so its row grows as you type.
                        val typing = cellEdit?.takeIf { it.text.text != it.original }
                        val typingId = typing?.let { vm.model.styles.getOrNull(it.offset)?.embedId }
                        // Word tables without the file's styles (from .doc files or inserted here) use defaults.
                        val engine = vm.layout ?: plainLayout
                        fun tableOf(xml: String) = runCatching { engine.table(xml)?.let { measure.table(it, contentPx) } }.getOrNull()
                        val knownTables = remember(engine, contentPx, measure) { HashMap<String, MeasuredBlock?>() }
                        val measuredTables = remember(vm.embeds, knownTables, typingId, typing?.row, typing?.tc, typing?.text?.text) {
                            vm.embeds.filter { it.value.kind == EmbedKind.TABLE }.mapNotNull { (id, e) ->
                                val block = if (id == typingId && typing != null) runCatching { DocxTable.setCellText(e.xml, typing.row, typing.tc, typing.text.text) }.getOrNull()?.let(::tableOf)
                                else knownTables.getOrPut(e.xml) { tableOf(e.xml) }
                                block?.let { id to it }
                            }.toMap()
                        }
                        // Shapes and text boxes; a picture that is nothing else is shown as such.
                        val measuredDrawings = remember(vm.drawings, contentPx, measure) {
                            vm.drawings.filterValues { it.isNotEmpty() && !isPicture(it) }.mapValues { (_, items) -> measure.items(items, contentPx) }
                        }
                        val hidden = remember(vm.drawings) { vm.drawings.filterValues { it.isEmpty() }.keys.mapNotNull { vm.embeds[it] }.toSet() }
                        val label = remember(labeler, hidden) { { e: Embed -> if (e in hidden) "" else labeler(e) } }
                        val sizes = remember<Map<Int, androidx.compose.ui.unit.Dp>>(vm.embeds, contentWidth, vm.supportsRichFormatting, measuredTables) {
                            if (!vm.supportsRichFormatting) emptyMap() else {
                                val base = blockSizes(vm.embeds, contentWidth).toMutableMap()
                                measuredTables.forEach { (id, b) -> base[id] = with(density) { b.height.toDp() } + 6.dp }
                                vm.embeds.forEach { (id, e) -> if (isPageBreak(e)) base[id] = PAGE_BREAK_HEIGHT.dp }
                                vm.drawings.forEach { (id, items) ->
                                    val drawn = measuredDrawings[id]
                                    if (items.isEmpty()) base -= id
                                    else base[id] = (2 * PICTURE_GAP).dp + if (drawn != null) with(density) { drawn.height.toDp() } else imageSize(vm.embeds.getValue(id), contentWidth).second
                                }
                                base
                            }
                        }
                        val heights = remember(sizes, density) { with(density) { sizes.mapValues { it.value.toSp() } } }
                        val signs = remember(vm.drawings, contentPx, measure) {
                            val one = measurer.measure(RichTextTransformation.SIGN, TextStyle(fontSize = baseSize), softWrap = false).size.width
                            vm.drawings.filterValues { (it.singleOrNull() as? LayoutItem.Picture)?.betweenLetters == true }.mapValues { (_, items) ->
                                val p = items.single() as LayoutItem.Picture
                                RichTextTransformation.Sign(p.shownWidth * measure.ptPx / one.coerceAtLeast(1), p.shownHeight / 11f * baseSize.value)
                            }
                        }
                        val transformation = remember(vm.model, baseSize, muted, accent, vm.embeds, chipBg, heights, vm.formatting, pageColor, signs, label) {
                            RichTextTransformation(vm.model, baseSize, muted, accent, vm.embeds, label, chipBg, heights, vm.formatting, pageColor, signs)
                        }
                        LaunchedEffect(vm.reveals) {
                            if (vm.reveals == 0) return@LaunchedEffect
                            // The text may just have changed; its new layout is there with the next frame.
                            withFrameNanos {}
                            val l = textLayout ?: return@LaunchedEffect
                            val at = transformation.placeOf(vm.value.selection.min).coerceIn(0, l.layoutInput.text.length)
                            val line = l.getLineForOffset(at)
                            val room = with(density) { viewport.toPx() }
                            val top = textTop + with(density) { 18.dp.toPx() } + l.getLineTop(line)
                            val height = l.getLineBottom(line) - l.getLineTop(line)
                            if (top < scroll.value + height || top + 2 * height > scroll.value + room) scroll.animateScrollTo((top - room / 3).toInt().coerceAtLeast(0))
                        }
                        val (headerItems, footerItems) = vm.headerFooter
                        Column {
                            headerItems?.let { items ->
                                val block = remember(items, contentPx, measure) { measure.items(items, contentPx) }
                                HeaderFooterBlock(block, inkColor.copy(alpha = 0.25f), ruleBelow = true, modifier = Modifier.padding(start = 22.dp, end = 22.dp, top = 14.dp).testTag("doc_header"))
                            }
                            Box(Modifier.onPlaced { textTop = it.positionInParent().y.toInt() }) {
                                BasicTextField(
                                    value = vm.value,
                                    onValueChange = vm::onValueChange,
                                    visualTransformation = transformation,
                                    onTextLayout = { textLayout = it },
                                    textStyle = MaterialTheme.typography.bodyLarge.copy(
                                        color = MaterialTheme.colorScheme.onSurface,
                                        fontSize = baseSize,
                                    ),
                                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                                    modifier = Modifier.fillMaxWidth().heightIn(min = if (headerItems == null && footerItems == null) viewport else 0.dp).testTag("document_text"),
                                    decorationBox = { inner ->
                                        Box(Modifier.padding(horizontal = 22.dp, vertical = 18.dp)) {
                                            if (vm.value.text.isEmpty()) {
                                                Text(
                                                    stringResource(R.string.document_placeholder),
                                                    style = MaterialTheme.typography.bodyLarge.copy(fontSize = baseSize),
                                                    color = MaterialTheme.colorScheme.outline,
                                                )
                                            }
                                            Box(Modifier.drawBehind { textLayout?.let { drawFrames(it, transformation.framed, measure.ptPx, pageColor, inkColor) } }) { inner() }
                                        }
                                    },
                                )
                                val l = textLayout
                                if (l != null) {
                                    var tables = 0
                                    var images = 0
                                    transformation.blockAnchors.forEach { a ->
                                        if (a.transformedOffset > l.layoutInput.text.length) return@forEach
                                        val embed = vm.embeds[a.embedId] ?: return@forEach
                                        val line = l.getLineForOffset(a.transformedOffset)
                                        val top = with(density) { l.getLineTop(line).toDp() }
                                        val place = Modifier.offset(x = 22.dp, y = 18.dp + top)
                                        val drawing = vm.drawings[a.embedId]
                                        key(a.offset, a.embedId) {
                                            val measured = measuredTables[a.embedId]
                                            when {
                                                isPageBreak(embed) -> PageBreakBlock(contentWidth, inkColor.copy(alpha = 0.35f), place)
                                                embed.kind == EmbedKind.TABLE && measured != null -> {
                                                    val tableIndex = tables++
                                                    TableView(
                                                        block = measured,
                                                        index = tableIndex,
                                                        editable = vm.supportsBlockEditing,
                                                        edit = cellEdit?.takeIf { it.offset == a.offset },
                                                        page = pageColor,
                                                        onCell = { r, c ->
                                                            val current = cellEdit
                                                            if (current != null && current.offset == a.offset && current.row == r && current.tc == c) return@TableView
                                                            commitCell()
                                                            startCell(a.offset, r, c)
                                                        },
                                                        // Changes from the field of a cell no longer being edited are dropped.
                                                        onText = { g, v -> cellEdit?.takeIf { it.generation == g }?.let { cellEdit = it.copy(text = v) } },
                                                        onFocusLost = { g -> if (cellEdit?.generation == g) finishCell() },
                                                        modifier = place.padding(top = 3.dp).testTag("doc_table_$tableIndex"),
                                                    )
                                                }
                                                embed.kind == EmbedKind.TABLE -> TableBlock(embed, contentWidth, onClick = {}, modifier = place.testTag("doc_table_${tables++}"))
                                                a.inLine && drawing != null -> {
                                                    // It stands on the line that the letters stand on.
                                                    val p = drawing.single() as LayoutItem.Picture
                                                    val (w, h) = p.shownWidth * measure.ptPx to p.shownHeight * measure.ptPx
                                                    val box = l.getBoundingBox(a.transformedOffset)
                                                    val at = with(density) { Modifier.offset(x = 22.dp + minOf(box.left, box.right).toDp(), y = 18.dp + (l.getLineBaseline(line) - h).toDp()) }.testTag("doc_image_${images++}")
                                                    if (p.shapes.isEmpty()) ImageBlock(rememberEmbedBitmap(vm, a.embedId), with(density) { w.toDp() to h.toDp() }, onClick = { editingBlock = a.offset to a.embedId }, modifier = at)
                                                    else MeasuredBlockView(remember(p, measure) { measure.items(drawing, w) }, at, onClick = { editingBlock = a.offset to a.embedId })
                                                }
                                                measuredDrawings[a.embedId] != null -> MeasuredBlockView(
                                                    measuredDrawings.getValue(a.embedId),
                                                    place.padding(top = PICTURE_GAP.dp).testTag("doc_image_${images++}"),
                                                    onClick = { editingBlock = a.offset to a.embedId },
                                                )
                                                else -> {
                                                    val size = imageSize(embed, contentWidth)
                                                    val free = contentWidth - size.first
                                                    val left = when ((drawing?.singleOrNull() as? LayoutItem.Picture)?.alignment ?: a.alignment) {
                                                        com.office.core.text.Alignment.CENTER -> free / 2
                                                        com.office.core.text.Alignment.END -> free
                                                        else -> 0.dp
                                                    }
                                                    ImageBlock(
                                                        rememberEmbedBitmap(vm, a.embedId),
                                                        size,
                                                        onClick = { editingBlock = a.offset to a.embedId },
                                                        modifier = place.padding(start = left, top = PICTURE_GAP.dp).testTag("doc_image_${images++}"),
                                                        fallbackText = embed.label,
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                            footerItems?.let { items ->
                                val block = remember(items, contentPx, measure) { measure.items(items, contentPx) }
                                HeaderFooterBlock(block, inkColor.copy(alpha = 0.25f), ruleBelow = false, modifier = Modifier.padding(start = 22.dp, end = 22.dp, bottom = 24.dp).testTag("doc_footer"))
                            }
                            if (headerItems != null || footerItems != null) Spacer(Modifier.height(viewport / 3))
                        }
                    }
                }
                }
            }
            val edit = cellEdit
            if (edit != null) {
                val regular = remember(vm.embeds, edit.offset) { vm.tableXml(edit.offset)?.let(DocxTable::isRegular) ?: false }
                TableBar(
                    regular = regular,
                    onPrev = { moveCell(-1) },
                    onNext = { moveCell(1) },
                    onRowAbove = { reshape({ DocxTable.insertRow(it, edit.row, like = edit.row) }, edit.row, 0) },
                    onRowBelow = { reshape({ DocxTable.insertRow(it, edit.row + 1, like = edit.row) }, edit.row + 1, 0) },
                    onDeleteRow = {
                        val rows = tableRows(edit.offset)?.size ?: 0
                        if (rows <= 1) confirmDeleteTable = edit.offset
                        else reshape({ DocxTable.deleteRow(it, edit.row) }, minOf(edit.row, rows - 2), edit.tc)
                    },
                    onColLeft = { reshape({ DocxTable.insertColumn(it, edit.tc) }, edit.row, edit.tc) },
                    onColRight = { reshape({ DocxTable.insertColumn(it, edit.tc + 1) }, edit.row, edit.tc + 1) },
                    onDeleteCol = {
                        val cols = tableRows(edit.offset)?.maxOfOrNull { it.size } ?: 0
                        if (cols <= 1) confirmDeleteTable = edit.offset
                        else reshape({ DocxTable.deleteColumn(it, edit.tc) }, edit.row, minOf(edit.tc, cols - 2))
                    },
                    onDeleteTable = { confirmDeleteTable = edit.offset },
                    onDone = ::finishCell,
                )
            } else {
                EmbedBar(vm) { o, id ->
                    if (vm.embeds[id]?.kind == EmbedKind.TABLE) startCell(o, 0, 0) else editingBlock = o to id
                }
                FormattingToolbar(vm, showFormatting = vm.supportsRichFormatting || vm.supportsMarkdownFormatting)
            }
        }
    }

    editingBlock?.let { (offset, id) ->
        val embed = vm.embeds[id]
        if (embed == null || vm.model.styles.getOrNull(offset)?.embedId != id) {
            editingBlock = null
        } else if (embed.kind == EmbedKind.TABLE) {
            // Tables are edited in place; start in their first cell.
            editingBlock = null
            startCell(offset, 0, 0)
        } else {
            ImageDialog(
                rememberEmbedBitmap(vm, id),
                onDelete = { vm.removeEmbed(offset); editingBlock = null },
                onDismiss = { editingBlock = null },
                drawing = vm.drawings[id]?.takeIf { it.isNotEmpty() && !isPicture(it) }?.let { items -> { width -> DrawingView(items, width, vm.painter) } },
            )
        }
    }
    if (showInsertTable) {
        InsertTableDialog(
            onInsert = { r, c ->
                showInsertTable = false
                finishCell()
                val at = vm.insertTable(r, c)
                startCell(at, 0, 0)
            },
            onDismiss = { showInsertTable = false },
        )
    }
    confirmDeleteTable?.let { offset ->
        AlertDialog(
            onDismissRequest = { confirmDeleteTable = null },
            title = { Text(stringResource(R.string.table_delete)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmDeleteTable = null
                    cellEdit = null
                    cellGen++
                    vm.removeEmbed(offset)
                }, modifier = Modifier.testTag("table_delete_confirm")) { Text(stringResource(R.string.action_delete)) }
            },
            dismissButton = { TextButton(onClick = { confirmDeleteTable = null }) { Text(stringResource(R.string.action_cancel)) } },
        )
    }
    if (showUnsaved) {
        UnsavedChangesDialog(
            onSave = { showUnsaved = false; closeAfterSave = true; requestSave() },
            onDiscard = { showUnsaved = false; cellEdit = null; vm.discardDraft(); onClose() },
            onDismiss = { showUnsaved = false },
        )
    }
    if (showLossyWarning) {
        AlertDialog(
            onDismissRequest = { showLossyWarning = false; closeAfterSave = false },
            title = { Text(stringResource(R.string.lossy_save_title)) },
            text = { Text(stringResource(R.string.lossy_save_message)) },
            confirmButton = {
                TextButton(onClick = { showLossyWarning = false; saveAs.launch(vm.suggestedName(untitled)) }) {
                    Text(stringResource(R.string.action_save_copy))
                }
            },
            dismissButton = {
                TextButton(onClick = { showLossyWarning = false; saveInPlace() }) {
                    Text(stringResource(R.string.action_overwrite))
                }
            },
        )
    }
    if (showStats) {
        val (words, chars, paras) = vm.stats
        AlertDialog(
            onDismissRequest = { showStats = false },
            title = { Text(stringResource(R.string.action_document_info)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    StatRow(stringResource(R.string.stat_words), words)
                    StatRow(stringResource(R.string.stat_characters), chars)
                    StatRow(stringResource(R.string.stat_paragraphs), paras)
                }
            },
            confirmButton = { TextButton(onClick = { showStats = false }) { Text(stringResource(R.string.action_ok)) } },
        )
    }
}

@Composable
private fun StatRow(label: String, value: Int) {
    Row(Modifier.fillMaxWidth()) {
        Text(label, Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value.toString(), style = MaterialTheme.typography.bodyLarge)
    }
}

@Composable
private fun LossyBanner() {
    var visible by remember { mutableStateOf(true) }
    if (!visible) return
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shape = RoundedCornerShape(16.dp),
        border = com.office.app.ui.design.cardBorder(),
        modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Outlined.Info, contentDescription = null, modifier = Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.width(10.dp))
            Text(
                stringResource(R.string.lossy_banner),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            IconButton(onClick = { visible = false }) {
                Icon(Icons.Default.Close, contentDescription = stringResource(R.string.action_close), modifier = Modifier.size(18.dp))
            }
        }
    }
}

@Composable
private fun FindBar(vm: DocumentEditorViewModel, onClose: () -> Unit) {
    val context = LocalContext.current
    var query by remember { mutableStateOf("") }
    var replacement by remember { mutableStateOf("") }
    var showReplace by remember { mutableStateOf(false) }
    var index by remember { mutableIntStateOf(0) }
    val hits = remember(query, vm.model) { vm.model.findAll(query) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }

    fun show(found: List<IntRange>, i: Int) {
        index = i
        found.getOrNull(i)?.let(vm::select)
    }

    fun go(delta: Int) {
        if (hits.isNotEmpty()) show(hits, (index.coerceAtMost(hits.lastIndex) + delta).mod(hits.size))
    }

    // The first place from the cursor on is shown as soon as something is typed.
    LaunchedEffect(query) {
        if (hits.isNotEmpty()) show(hits, hits.indexOfFirst { it.first >= vm.value.selection.min }.coerceAtLeast(0))
    }

    Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = { Text(stringResource(R.string.find_hint)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions { go(1) },
                    modifier = Modifier.weight(1f).focusRequester(focus).testTag("find_field"),
                    suffix = {
                        if (query.isNotEmpty()) {
                            Text(
                                if (hits.isEmpty()) "0" else "${index.coerceAtMost(hits.lastIndex) + 1}/${hits.size}",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    },
                )
                IconButton(onClick = { go(-1) }, enabled = hits.isNotEmpty()) { Icon(Icons.Default.KeyboardArrowUp, stringResource(R.string.action_previous)) }
                IconButton(onClick = { go(1) }, enabled = hits.isNotEmpty()) { Icon(Icons.Default.KeyboardArrowDown, stringResource(R.string.action_next)) }
                IconButton(onClick = onClose) { Icon(Icons.Default.Close, stringResource(R.string.action_close)) }
            }
            if (showReplace) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 6.dp)) {
                    OutlinedTextField(
                        value = replacement,
                        onValueChange = { replacement = it },
                        placeholder = { Text(stringResource(R.string.replace_hint)) },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(
                        onClick = {
                            val hit = hits[index.coerceAtMost(hits.lastIndex)]
                            vm.select(hit)
                            vm.replaceSelection(replacement)
                            val rest = vm.model.findAll(query)
                            show(rest, rest.indexOfFirst { it.first >= hit.first + replacement.length }.coerceAtLeast(0))
                        },
                        enabled = hits.isNotEmpty(),
                    ) { Text(stringResource(R.string.action_replace)) }
                    TextButton(
                        onClick = {
                            val n = vm.replaceAll(query, replacement)
                            toast(context, context.resources.getQuantityString(R.plurals.replaced_count, n, n))
                        },
                        enabled = hits.isNotEmpty(),
                    ) { Text(stringResource(R.string.action_replace_all)) }
                }
            } else {
                TextButton(onClick = { showReplace = true }) { Text(stringResource(R.string.action_replace)) }
            }
        }
    }
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
}

@Composable
private fun FormattingToolbar(vm: DocumentEditorViewModel, showFormatting: Boolean) {
    val style = vm.caretStyle
    val para = vm.caretParagraph
    val alignment = vm.caretAlignment
    val rich = vm.supportsRichFormatting
    com.office.app.ui.design.FloatingBar(Modifier.navigationBarsPadding()) {
        Column {
            Row(verticalAlignment = Alignment.CenterVertically) {
            // Undo/redo stay pinned at the start; the formatting tools scroll beside them.
            UndoRedoButtons(vm.canUndo, vm.canRedo, vm::undo, vm::redo, modifier = Modifier.padding(start = 4.dp))
            if (showFormatting) {
            Divider()
            Row(
                Modifier.weight(1f).horizontalScroll(rememberScrollState()).padding(end = 6.dp, top = 2.dp, bottom = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ParagraphStyleMenu(current = para?.style ?: ParagraphStyle.NORMAL, onPick = { vm.setParagraphStyle(it) }, rich = rich)
                Divider()
                ToggleTool(Icons.Default.FormatBold, R.string.format_bold, vm.shows(InlineAttr.BOLD)) { vm.toggleInline(InlineAttr.BOLD) }
                ToggleTool(Icons.Default.FormatItalic, R.string.format_italic, vm.shows(InlineAttr.ITALIC)) { vm.toggleInline(InlineAttr.ITALIC) }
                if (rich) ToggleTool(Icons.Default.FormatUnderlined, R.string.format_underline, vm.shows(InlineAttr.UNDERLINE)) { vm.toggleInline(InlineAttr.UNDERLINE) }
                ToggleTool(Icons.Default.FormatStrikethrough, R.string.format_strike, vm.shows(InlineAttr.STRIKE)) { vm.toggleInline(InlineAttr.STRIKE) }
                if (rich) FontSizeMenu(current = style.sizePt, onPick = vm::setFontSize)
                Divider()
                ToggleTool(Icons.AutoMirrored.Filled.FormatListBulleted, R.string.format_bullets, para?.list == ListType.BULLET) { vm.toggleList(ListType.BULLET) }
                ToggleTool(Icons.Default.FormatListNumbered, R.string.format_numbered, para?.list == ListType.NUMBERED) { vm.toggleList(ListType.NUMBERED) }
                ToggleTool(Icons.Default.FormatQuote, R.string.format_quote, para?.style == ParagraphStyle.QUOTE) { vm.setParagraphStyle(ParagraphStyle.QUOTE, toggle = true) }
                if (rich) {
                    Divider()
                    ToggleTool(Icons.AutoMirrored.Filled.FormatAlignLeft, R.string.align_left, alignment == DocAlignment.START) { vm.setAlignment(DocAlignment.START) }
                    ToggleTool(Icons.Default.FormatAlignCenter, R.string.align_center, alignment == DocAlignment.CENTER) { vm.setAlignment(DocAlignment.CENTER) }
                    ToggleTool(Icons.AutoMirrored.Filled.FormatAlignRight, R.string.align_right, alignment == DocAlignment.END) { vm.setAlignment(DocAlignment.END) }
                    ToggleTool(Icons.Default.FormatAlignJustify, R.string.align_justify, alignment == DocAlignment.JUSTIFY) { vm.setAlignment(DocAlignment.JUSTIFY) }
                }
                Divider()
                IconButton(onClick = vm::clearFormatting) {
                    Icon(Icons.Default.FormatClear, contentDescription = stringResource(R.string.format_clear))
                }
            }
            }
            }
        }
    }
}

@Composable
private fun Divider() {
    VerticalDivider(Modifier.height(24.dp).padding(horizontal = 4.dp), color = MaterialTheme.colorScheme.outlineVariant)
}

@Composable
private fun ToggleTool(icon: ImageVector, label: Int, checked: Boolean, onClick: () -> Unit) {
    IconToggleButton(checked = checked, onCheckedChange = { onClick() }) {
        Box(
            Modifier
                .size(36.dp)
                .background(
                    if (checked) MaterialTheme.colorScheme.primaryContainer else androidx.compose.ui.graphics.Color.Transparent,
                    MaterialTheme.shapes.small,
                ),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                icon,
                contentDescription = stringResource(label),
                tint = if (checked) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun ParagraphStyleMenu(current: ParagraphStyle, onPick: (ParagraphStyle) -> Unit, rich: Boolean) {
    var open by remember { mutableStateOf(false) }
    val options = buildList {
        add(ParagraphStyle.NORMAL to R.string.style_normal)
        if (rich) add(ParagraphStyle.TITLE to R.string.style_title)
        add(ParagraphStyle.HEADING1 to R.string.style_heading1)
        add(ParagraphStyle.HEADING2 to R.string.style_heading2)
        add(ParagraphStyle.HEADING3 to R.string.style_heading3)
    }
    val label = options.firstOrNull { it.first == current }?.second ?: R.string.style_normal
    Box {
        TextButton(onClick = { open = true }) {
            Text(stringResource(label), style = MaterialTheme.typography.labelLarge, modifier = Modifier.widthIn(min = 72.dp))
            Icon(Icons.Default.ArrowDropDown, contentDescription = null)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            options.forEach { (style, res) ->
                DropdownMenuItem(
                    text = {
                        Text(
                            stringResource(res),
                            style = when (style) {
                                ParagraphStyle.TITLE -> MaterialTheme.typography.headlineSmall
                                ParagraphStyle.HEADING1 -> MaterialTheme.typography.titleLarge
                                ParagraphStyle.HEADING2 -> MaterialTheme.typography.titleMedium
                                ParagraphStyle.HEADING3 -> MaterialTheme.typography.titleSmall
                                else -> MaterialTheme.typography.bodyLarge
                            },
                        )
                    },
                    onClick = {
                        open = false
                        onPick(style)
                    },
                )
            }
        }
    }
}

@Composable
private fun FontSizeMenu(current: Float?, onPick: (Float?) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }) {
            Icon(Icons.Default.FormatSize, contentDescription = stringResource(R.string.format_size))
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.format_size_default)) },
                onClick = { open = false; onPick(null) },
                trailingIcon = { if (current == null) Text("✓") },
            )
            listOf(9f, 10f, 11f, 12f, 14f, 16f, 18f, 20f, 24f, 28f, 36f).forEach { s ->
                DropdownMenuItem(
                    text = { Text("${s.toInt()} pt") },
                    onClick = { open = false; onPick(s) },
                    trailingIcon = { if (current == s) Text("✓") },
                )
            }
        }
    }
}

/** Builds the visible text for an embed chip. */
@Composable
private fun embedLabeler(): (Embed) -> String {
    val image = stringResource(R.string.embed_image)
    val table = stringResource(R.string.embed_table)
    val equation = stringResource(R.string.embed_equation)
    val obj = stringResource(R.string.embed_object)
    return remember(image, table, equation, obj) {
        { e ->
            when {
                e.label == DocxReader.MARKER_LABEL -> ""
                e.kind == EmbedKind.LINK -> e.label.ifEmpty { "\u2197" }
                e.kind == EmbedKind.IMAGE -> "\u2009\u25A3 $image\u2009"
                e.kind == EmbedKind.TABLE -> "\u2009\u25A6 $table ${e.label}\u2009"
                e.kind == EmbedKind.EQUATION -> "\u2009\u2211 ${e.label.take(24).ifEmpty { equation }}\u2009"
                e.kind == EmbedKind.FIELD -> e.label.ifEmpty { "\u22EF" }
                else -> "\u2009\u25C7 ${e.label.take(24).ifEmpty { obj }}\u2009"
            }
        }
    }
}

/** When the caret sits next to a table that is not drawn in place, offers to edit it. */
@Composable
private fun EmbedBar(vm: DocumentEditorViewModel, onEdit: (offset: Int, id: Int) -> Unit) {
    if (!vm.supportsBlockEditing) return
    val sel = vm.value.selection
    val hit = listOf(sel.start - 1, sel.start)
        .firstOrNull { o -> vm.model.styles.getOrNull(o)?.embedId?.let { vm.embeds[it]?.kind == EmbedKind.TABLE } == true } ?: return
    val id = vm.model.styles[hit].embedId ?: return
    val table = vm.embeds[id] ?: return
    Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                "${stringResource(R.string.embed_table)} ${table.label}",
                style = MaterialTheme.typography.labelLarge,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = { onEdit(hit, id) }) { Text(stringResource(R.string.table_edit)) }
        }
    }
}

/** A run that only holds a page break, drawn as a dashed line. */
internal fun isPageBreak(e: Embed): Boolean =
    e.kind == EmbedKind.FIELD && e.wrapper == null && e.xml.startsWith("<w:r") && e.label.isEmpty() &&
        Regex("""<w:br\b[^>]*w:type="page"""").containsMatchIn(e.xml)

/** Draws [content] as a white sheet with the light colours, whatever the app theme. */
@Composable
private fun PaperTheme(enabled: Boolean, content: @Composable () -> Unit) {
    if (!enabled) return content()
    MaterialTheme(colorScheme = PaperColorScheme.copy(surface = androidx.compose.ui.graphics.Color.White), typography = MaterialTheme.typography, shapes = MaterialTheme.shapes) {
        androidx.compose.runtime.CompositionLocalProvider(androidx.compose.material3.LocalContentColor provides MaterialTheme.colorScheme.onSurface) {
            content()
        }
    }
}
