package com.office.app.ui.sheet

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.outlined.Save
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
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
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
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
import com.office.app.ui.common.toastCopied
import com.office.app.ui.drive.DriveMenuItem
import com.office.app.ui.drive.saveToDrive
import com.office.app.ui.theme.MonoStyle
import com.office.core.FileKind
import com.office.core.sheet.CellRef
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SheetEditorScreen(
    container: AppContainer,
    uri: Uri?,
    info: FileInfo?,
    kind: FileKind,
    onClose: () -> Unit,
    @Suppress("UNUSED_PARAMETER") onOpenOther: (Uri) -> Unit,
    draftKey: String? = null,
) {
    val vm: SheetEditorViewModel = viewModel(key = "sheet:$uri:$kind:$draftKey") { SheetEditorViewModel(container, uri, info, kind, draftKey) }
    com.office.app.ui.tabs.ReportTab(vm.fileName, vm.dirty, vm.uri)
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { vm.flushDraft() }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val untitled = stringResource(R.string.untitled)
    val savedMsg = stringResource(R.string.saved)
    val failedMsg = stringResource(R.string.error_save_failed)

    var showUnsaved by remember { mutableStateOf(false) }
    var closeAfterSave by remember { mutableStateOf(false) }
    var menuOpen by remember { mutableStateOf(false) }
    var showSort by remember { mutableStateOf(false) }
    var showFormat by remember { mutableStateOf(false) }
    var showFilter by remember { mutableStateOf(false) }
    var showCharts by remember { mutableStateOf(false) }
    var exportFormat by remember { mutableStateOf(kind) }

    fun afterSave(e: Throwable?) {
        toast(context, if (e == null) savedMsg else failedMsg)
        if (e == null && closeAfterSave) onClose()
        closeAfterSave = false
    }

    val saveAs = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(vm.mimeType)) { target ->
        if (target != null) vm.saveTo(target, kind) { e -> container.tidy(target, e); afterSave(e) } else { closeAfterSave = false }
    }
    val exportAs = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("*/*")) { target ->
        if (target != null) vm.saveTo(target, exportFormat) { e -> container.tidy(target, e); toast(context, context.getString(if (e == null) R.string.exported else R.string.error_save_failed)) }
    }
    val exportPdf = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { target ->
        if (target != null) vm.exportPdf(target) { e -> container.tidy(target, e); toast(context, context.getString(if (e == null) R.string.exported else R.string.error_save_failed)) }
    }

    fun requestSave() {
        val name = vm.suggestedName(untitled)
        if (vm.uri == null || vm.isLegacy || container.files.needsNewPlace(vm.uri!!)) { saveAs.launch(name); return }
        vm.save { e -> if (e == null) afterSave(null) else saveElsewhere(context, failedMsg, saveAs, name) { closeAfterSave = false } }
    }

    /** Gives the workbook as it is on the screen to [to]: changes that are not saved yet go along as a copy. */
    fun handOver(to: (Uri) -> Unit) {
        menuOpen = false
        val saved = vm.uri.takeIf { !vm.dirty && !vm.editing }
        scope.launch {
            runCatching {
                if (saved != null) container.files.toHandOver(saved)
                else Uri.fromFile(vm.copyToShare(vm.fileName?.takeIf { !vm.isLegacy } ?: vm.suggestedName(untitled)))
            }.onSuccess(to).onFailure { toast(context, failedMsg) }
        }
    }

    com.office.app.ui.tabs.TabCloseRequests { if (vm.dirty) showUnsaved = true else onClose() }
    BackHandler(enabled = (vm.dirty && !com.office.app.ui.tabs.inWorkspace()) || vm.editing) {
        // What was typed is kept; the cross next to it throws it away.
        if (vm.editing) vm.commitEdit(move = false) else showUnsaved = true
    }

    when (val st = vm.loadState) {
        SheetEditorViewModel.LoadState.Loading -> { LoadingScreen(onBack = onClose, title = vm.fileName.orEmpty()); return }
        is SheetEditorViewModel.LoadState.Failed -> {
            ErrorScreen(stringResource(R.string.error_cannot_read_sheet), onBack = onClose, detail = st.message)
            return
        }
        SheetEditorViewModel.LoadState.Ready -> {}
    }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = { com.office.app.ui.tabs.EditorBack { if (vm.dirty) showUnsaved = true else onClose() } },
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            vm.fileName ?: untitled,
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        if (vm.dirty) {
                            Spacer(Modifier.width(8.dp))
                            Box(Modifier.size(6.dp).background(MaterialTheme.colorScheme.primary, CircleShape))
                        }
                    }
                },
                actions = {
                    IconButton(onClick = ::requestSave, enabled = !vm.saving && (vm.dirty || vm.uri == null || vm.isLegacy)) {
                        Icon(Icons.Outlined.Save, stringResource(R.string.action_save))
                    }
                    Box {
                        IconButton(onClick = { menuOpen = true }) { Icon(Icons.Default.MoreVert, stringResource(R.string.action_more)) }
                        DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                            DropdownMenuItem(text = { Text(stringResource(R.string.action_save_as)) }, onClick = {
                                menuOpen = false; saveAs.launch(vm.suggestedName(untitled))
                            })
                            if (vm.sheet.charts.isNotEmpty()) {
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.sheet_charts)) },
                                    onClick = { menuOpen = false; showCharts = true },
                                    modifier = Modifier.testTag("menu_charts"),
                                )
                            }
                            if (!vm.isChartSheet) DropdownMenuItem(
                                text = { Text(stringResource(R.string.sheet_filter)) },
                                onClick = { menuOpen = false; if (vm.editing) vm.commitEdit(move = false); showFilter = true },
                                modifier = Modifier.testTag("menu_filter"),
                            )
                            if (!vm.isCsv && !vm.isChartSheet) {
                                DropdownMenuItem(
                                    text = { Text(stringResource(if (vm.isFrozen) R.string.sheet_unfreeze else R.string.sheet_freeze)) },
                                    onClick = {
                                        menuOpen = false
                                        if (vm.isFrozen) vm.unfreeze() else vm.freezeAtSelection()
                                    },
                                    modifier = Modifier.testTag("menu_freeze"),
                                )
                            }
                            val other = if (vm.isCsv) FileKind.SPREADSHEET else FileKind.CSV
                            DropdownMenuItem(
                                text = { Text(stringResource(if (other == FileKind.CSV) R.string.action_export_csv else R.string.action_export_xlsx)) },
                                onClick = {
                                    menuOpen = false
                                    exportFormat = other
                                    exportAs.launch(vm.suggestedName(untitled, other))
                                },
                            )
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
            if (vm.isLegacy) InfoBanner(stringResource(R.string.legacy_banner_sheet))
            else if (info?.converted == true && vm.uri == uri) InfoBanner(stringResource(R.string.drive_copy_banner))
            else if (vm.uri?.let(container.files::isUnpacked) == true) InfoBanner(stringResource(R.string.archive_copy_banner))
            if (vm.isChartSheet) {
                Charts(vm, Modifier.weight(1f).fillMaxWidth())
            } else {
                FormulaBar(vm)
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                FilterBar(vm)
                Box(Modifier.weight(1f).fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainerLowest)) {
                    SheetGrid(vm, Modifier.fillMaxSize())
                }
                SelectionStats(vm)
            }
            if (!vm.editing) {
                if (!vm.isChartSheet) {
                    val merged = stringResource(R.string.sheet_sort_merged)
                    ActionBar(vm, onSort = { if (vm.canSort()) showSort = true else toast(context, merged) }, onFormat = { showFormat = true })
                }
                SheetTabs(vm)
            }
        }
    }

    if (showUnsaved) {
        UnsavedChangesDialog(
            onSave = { showUnsaved = false; closeAfterSave = true; requestSave() },
            onDiscard = { showUnsaved = false; vm.discardDraft(); onClose() },
            onDismiss = { showUnsaved = false },
        )
    }
    if (showSort) SortDialog(vm, onDismiss = { showSort = false })
    if (showFormat) FormatSheet(vm, onDismiss = { showFormat = false })
    if (showFilter) FilterDialog(vm, onDismiss = { showFilter = false })
    if (showCharts) ChartsDialog(vm, onDismiss = { showCharts = false })
}

@Composable
private fun FilterBar(vm: SheetEditorViewModel) {
    val f = vm.activeFilter ?: return
    val hidden = remember(vm.revision, f) { vm.hiddenByFilter().size }
    Surface(color = MaterialTheme.colorScheme.secondaryContainer) {
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.FilterList, null, Modifier.size(16.dp))
            Spacer(Modifier.width(8.dp))
            Text(
                "${CellRef.columnName(f.col)} · ${pluralStringResource(R.plurals.sheet_rows_hidden, hidden, hidden)}",
                style = MaterialTheme.typography.labelLarge,
                modifier = Modifier.weight(1f).testTag("filter_bar"),
            )
            TextButton(onClick = vm::clearFilter) { Text(stringResource(R.string.sheet_filter_clear)) }
        }
    }
}

@Composable
private fun FormulaBar(vm: SheetEditorViewModel) {
    val focus = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    var fnMenu by remember { mutableStateOf(false) }

    LaunchedEffect(vm.editing) {
        if (vm.editing) runCatching { focus.requestFocus() } else focusManager.clearFocus()
    }

    Row(
        Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainerLow).padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val label = vm.selection.label()
        Text(
            label,
            style = if (label.length > 8) MonoStyle.copy(fontSize = 10.sp) else MonoStyle,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.width(72.dp).padding(start = 4.dp),
            maxLines = 1,
        )
        val functions = stringResource(R.string.sheet_functions)
        TextButton(onClick = { fnMenu = true }, modifier = Modifier.semantics { contentDescription = functions }) {
            Text("fx", style = MonoStyle.copy(fontWeight = FontWeight.Bold), color = MaterialTheme.colorScheme.primary)
        }
        VerticalDivider(Modifier.height(22.dp), color = MaterialTheme.colorScheme.outlineVariant)
        BasicTextField(
            value = vm.editText,
            onValueChange = vm::onEditChange,
            maxLines = 4,
            textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface),
            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done, autoCorrectEnabled = false),
            keyboardActions = KeyboardActions(onDone = { vm.commitEdit(move = true) }),
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = 10.dp, vertical = 8.dp)
                .focusRequester(focus)
                .onFocusChanged { if (it.isFocused) vm.beginEditing() }
                .onPreviewKeyEvent { e ->
                    val done = e.type == KeyEventType.KeyDown && vm.editing && !e.isCtrlPressed && !e.isAltPressed
                    when {
                        done && (e.key == Key.Enter || e.key == Key.NumPadEnter) && !e.isShiftPressed -> { vm.commitEdit(move = true); true }
                        done && e.key == Key.Tab -> { vm.commitEdit(move = true, across = true); true }
                        done && e.key == Key.Escape -> { vm.cancelEdit(); true }
                        else -> false
                    }
                },
        )
        if (vm.editing) {
            IconButton(onClick = vm::cancelEdit) { Icon(Icons.Default.Close, stringResource(R.string.action_cancel)) }
            IconButton(onClick = { vm.commitEdit(move = false) }) {
                Icon(Icons.Default.Check, stringResource(R.string.action_confirm), tint = MaterialTheme.colorScheme.primary)
            }
        }
    }
    if (fnMenu) {
        FunctionSheet(vm.locale, onPick = { fnMenu = false; vm.insertFunction(it); runCatching { focus.requestFocus() } }, onDismiss = { fnMenu = false })
    }
}

@Composable
private fun SelectionStats(vm: SheetEditorViewModel) {
    @Suppress("UNUSED_VARIABLE") val rev = vm.revision
    val stats = remember(vm.selection, vm.revision) { vm.selectionStats() } ?: return
    Surface(color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            if (stats.numeric > 0) {
                StatText(stringResource(R.string.stat_sum), vm.number(stats.sum))
                StatText(stringResource(R.string.stat_average), vm.number(Math.round(stats.average * 1e6) / 1e6))
            }
            StatText(stringResource(R.string.stat_count), vm.number(stats.count.toDouble()))
        }
    }
}

@Composable
private fun StatText(label: String, value: String) {
    Row {
        Text("$label ", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold))
    }
}

@Composable
private fun ActionBar(vm: SheetEditorViewModel, onSort: () -> Unit, onFormat: () -> Unit) {
    val context = LocalContext.current
    val clipboard = remember { context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager }
    val hiddenRows = remember(vm.selection, vm.structure) { vm.hiddenInSelection(rows = true) }
    val hiddenCols = remember(vm.selection, vm.structure) { vm.hiddenInSelection(rows = false) }
    com.office.app.ui.design.FloatingBar {
        Column {
            Row(verticalAlignment = Alignment.CenterVertically) {
            UndoRedoButtons(vm.canUndo, vm.canRedo, vm::undo, vm::redo, modifier = Modifier.padding(start = 4.dp))
            Sep()
            Row(
                Modifier.weight(1f).horizontalScroll(rememberScrollState()).padding(end = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (!vm.isCsv) {
                    Action(R.string.sheet_format) { onFormat() }
                    Sep()
                }
                Action(R.string.sheet_copy) {
                    // Without room in Android's clipboard the cells can still be pasted here.
                    runCatching { clipboard.setPrimaryClip(ClipData.newPlainText("cells", vm.copyText())) }.onSuccess { toastCopied(context) }
                }
                Action(R.string.sheet_cut) { runCatching { clipboard.setPrimaryClip(ClipData.newPlainText("cells", vm.cut())) } }
                Action(R.string.sheet_paste) {
                    val text = clipboard.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString()
                    if (text != null) vm.paste(text)
                }
                Action(R.string.sheet_clear) { vm.clearSelection() }
                Action(R.string.sheet_fill_down) { vm.fillDown() }
                Sep()
                Action(R.string.sheet_insert_row_above) { vm.insertRow(above = true) }
                Action(R.string.sheet_insert_row_below) { vm.insertRow(above = false) }
                Action(R.string.sheet_delete_rows) { vm.deleteRows() }
                Sep()
                Action(R.string.sheet_insert_col_left) { vm.insertColumn(left = true) }
                Action(R.string.sheet_insert_col_right) { vm.insertColumn(left = false) }
                Action(R.string.sheet_delete_cols) { vm.deleteColumns() }
                Sep()
                if (!vm.isCsv) {
                    Action(R.string.sheet_hide_rows) { vm.hide(rows = true) }
                    if (hiddenRows) Action(R.string.sheet_show_rows) { vm.unhide(rows = true) }
                    Action(R.string.sheet_hide_cols) { vm.hide(rows = false) }
                    if (hiddenCols) Action(R.string.sheet_show_cols) { vm.unhide(rows = false) }
                    Sep()
                }
                Action(R.string.sheet_sort) { onSort() }
                Action(R.string.sheet_fit) { vm.fitColumns() }
                Action(R.string.sheet_narrower) { vm.adjustColumnWidth(-2f) }
                Action(R.string.sheet_wider) { vm.adjustColumnWidth(2f) }
            }
            }
        }
    }
}

@Composable
private fun Action(label: Int, onClick: () -> Unit) {
    TextButton(onClick = onClick) {
        Text(stringResource(label), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurface)
    }
}

@Composable
private fun Sep() {
    VerticalDivider(Modifier.height(20.dp).padding(horizontal = 2.dp), color = MaterialTheme.colorScheme.outlineVariant)
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun SheetTabs(vm: SheetEditorViewModel) {
    @Suppress("UNUSED_VARIABLE") val rev = vm.revision
    var menuFor by remember { mutableStateOf<Int?>(null) }
    var renaming by remember { mutableStateOf<Int?>(null) }
    val baseName = stringResource(R.string.sheet_default_name)
    Surface(color = MaterialTheme.colorScheme.background, modifier = Modifier.navigationBarsPadding()) {
        Row(Modifier.fillMaxWidth().height(44.dp), verticalAlignment = Alignment.CenterVertically) {
            val tabs = rememberLazyListState(vm.activeSheetIndex)
            LaunchedEffect(vm.activeSheetIndex, vm.sheets.size) {
                if (tabs.layoutInfo.visibleItemsInfo.none { it.index == vm.activeSheetIndex && it.offset >= 0 && it.offset + it.size <= tabs.layoutInfo.viewportEndOffset }) {
                    tabs.animateScrollToItem(vm.activeSheetIndex)
                }
            }
            LazyRow(Modifier.weight(1f), state = tabs) {
                itemsIndexed(vm.sheets) { i, s ->
                    val selected = i == vm.activeSheetIndex
                    val hidden = s.state != null
                    Box {
                        Column(
                            Modifier
                                .fillMaxHeight()
                                .combinedClickable(onClick = { if (selected && !vm.isCsv) menuFor = i else vm.selectSheet(i) }, onLongClick = { if (!vm.isCsv) menuFor = i })
                                .padding(horizontal = 16.dp),
                            verticalArrangement = Arrangement.Center,
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Text(
                                s.name,
                                style = MaterialTheme.typography.labelLarge,
                                color = (if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant).copy(alpha = if (hidden) 0.5f else 1f),
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                fontStyle = if (hidden) FontStyle.Italic else null,
                                maxLines = 1,
                            )
                            Spacer(Modifier.height(4.dp))
                            Box(
                                Modifier.height(2.dp).width(24.dp)
                                    .background(if (selected) MaterialTheme.colorScheme.primary else Color.Transparent),
                            )
                        }
                        DropdownMenu(expanded = menuFor == i, onDismissRequest = { menuFor = null }) {
                            DropdownMenuItem(text = { Text(stringResource(R.string.sheet_rename)) }, onClick = { menuFor = null; renaming = i })
                            if (s.source?.isGrid != false) {
                                DropdownMenuItem(text = { Text(stringResource(R.string.tool_duplicate)) }, onClick = { menuFor = null; vm.duplicateSheet(i) })
                            }
                            if (hidden || vm.sheets.count { it.state == null } > 1) {
                                DropdownMenuItem(
                                    text = { Text(stringResource(if (hidden) R.string.sheet_show else R.string.sheet_hide)) },
                                    onClick = { menuFor = null; vm.showSheet(i, visible = hidden) },
                                )
                            }
                            if (vm.sheets.size > 1) {
                                DropdownMenuItem(text = { Text(stringResource(R.string.sheet_delete)) }, onClick = { menuFor = null; vm.deleteSheet(i) })
                            }
                        }
                    }
                }
            }
            if (!vm.isCsv) {
                IconButton(onClick = { vm.addSheet(baseName) }) {
                    Icon(Icons.Default.Add, stringResource(R.string.sheet_add))
                }
            }
        }
    }
    renaming?.let { index ->
        var name by remember(index) { mutableStateOf(vm.sheets.getOrNull(index)?.name.orEmpty()) }
        val taken = name.isNotBlank() && !vm.canName(index, name)
        AlertDialog(
            onDismissRequest = { renaming = null },
            title = { Text(stringResource(R.string.sheet_rename)) },
            text = {
                OutlinedTextField(
                    value = name, onValueChange = { name = it.take(31) }, singleLine = true, isError = taken,
                    supportingText = if (taken) { { Text(stringResource(R.string.sheet_name_taken)) } } else null,
                )
            },
            confirmButton = {
                TextButton(enabled = vm.canName(index, name), onClick = { vm.renameSheet(index, name); renaming = null }) { Text(stringResource(R.string.action_ok)) }
            },
            dismissButton = { TextButton(onClick = { renaming = null }) { Text(stringResource(R.string.action_cancel)) } },
        )
    }
}

@Composable
private fun SortDialog(vm: SheetEditorViewModel, onDismiss: () -> Unit) {
    var header by remember { mutableStateOf(vm.guessHeader()) }
    val column = CellRef.columnName(vm.selection.focus.col)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.sheet_sort_title, column)) },
        text = {
            // A table knows which of its rows is the header.
            if (!vm.sortsTable) Row(Modifier.fillMaxWidth().clickable { header = !header }, verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = header, onCheckedChange = { header = it })
                Text(stringResource(R.string.sheet_sort_has_header))
            }
        },
        confirmButton = {
            Row {
                TextButton(onClick = { vm.sort(ascending = false, hasHeader = header); onDismiss() }) { Text(stringResource(R.string.sheet_sort_desc)) }
                TextButton(onClick = { vm.sort(ascending = true, hasHeader = header); onDismiss() }) { Text(stringResource(R.string.sheet_sort_asc)) }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}
