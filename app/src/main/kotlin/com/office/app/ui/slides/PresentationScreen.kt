package com.office.app.ui.slides

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.EditOff
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.Save
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.viewmodel.compose.viewModel
import com.office.app.AppContainer
import com.office.app.R
import com.office.app.data.FileInfo
import com.office.app.ui.common.DraftBanner
import com.office.app.ui.common.ErrorScreen
import com.office.app.ui.common.InfoBanner
import com.office.app.ui.common.LoadingScreen
import com.office.app.ui.common.UnsavedChangesDialog
import com.office.app.ui.common.openWithOtherApp
import com.office.app.ui.common.saveElsewhere
import com.office.app.ui.common.shareUri
import com.office.app.ui.common.toast
import com.office.app.ui.drive.DriveMenuItem
import com.office.app.ui.drive.saveToDrive
import com.office.core.pptx.PptxSlides
import com.office.core.pptx.Presentation
import com.office.core.pptx.Slide
import com.office.core.pptx.SlideShape
import com.office.core.zip.ZipPackage
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun PresentationScreen(container: AppContainer, uri: Uri, info: FileInfo, onClose: () -> Unit) {
    val vm: PresentationViewModel = viewModel(key = "pptx:$uri") { PresentationViewModel(container, uri, info.name) }
    com.office.app.ui.tabs.ReportTab(vm.fileName, vm.dirty, vm.uri)
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { vm.flushDraft() }
    val context = LocalContext.current
    val pres = vm.presentation
    vm.error?.let {
        ErrorScreen(stringResource(R.string.error_cannot_read_presentation), onBack = onClose, detail = it)
        return
    }
    if (pres == null) {
        LoadingScreen(onBack = onClose, title = vm.fileName)
        return
    }
    if (pres.slides.isEmpty()) {
        ErrorScreen(stringResource(R.string.presentation_empty), onBack = onClose)
        return
    }

    val pager = rememberPagerState { pres.slides.size }
    val thumbs = rememberLazyListState()
    val scope = rememberCoroutineScope()
    var presenting by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf(false) }
    var editBox by remember { mutableStateOf<Pair<Slide, SlideShape.TextBox>?>(null) }
    var slideMenu by remember { mutableStateOf<Int?>(null) }
    var showUnsaved by remember { mutableStateOf(false) }
    var closeAfterSave by remember { mutableStateOf(false) }
    val savedMsg = stringResource(R.string.saved)
    val failedMsg = stringResource(R.string.error_save_failed)
    fun afterSave(e: Throwable?) {
        toast(context, if (e == null) savedMsg else failedMsg)
        if (e == null && closeAfterSave) onClose()
        closeAfterSave = false
    }
    val saveAs = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(vm.mimeType)) { t ->
        if (t != null) vm.save(t) { e -> container.tidy(t, e); afterSave(e) } else { closeAfterSave = false }
    }
    val exportPdf = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { t ->
        if (t != null) vm.exportPdf(t) { e -> container.tidy(t, e); toast(context, context.getString(if (e == null) R.string.exported else R.string.error_save_failed)) }
    }
    fun requestSave() {
        if (vm.isLegacy || container.files.needsNewPlace(vm.uri)) { saveAs.launch(vm.suggestedName); return }
        vm.save { e -> if (e == null) afterSave(null) else saveElsewhere(context, failedMsg, saveAs, vm.suggestedName) { closeAfterSave = false } }
    }
    /** Gives the slides as they are on the screen to [to]: changes that are not saved yet go along as a copy. */
    fun handOver(to: (Uri) -> Unit) {
        menu = false
        scope.launch {
            runCatching { if (vm.dirty) Uri.fromFile(vm.copyToShare()) else container.files.toHandOver(vm.uri) }.onSuccess(to).onFailure { toast(context, failedMsg) }
        }
    }
    com.office.app.ui.tabs.TabCloseRequests { if (vm.dirty) showUnsaved = true else onClose() }
    BackHandler(enabled = vm.dirty && !com.office.app.ui.tabs.inWorkspace()) { showUnsaved = true }

    LaunchedEffect(pager.currentPage) { thumbs.animateScrollToItem((pager.currentPage - 1).coerceAtLeast(0)) }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = { com.office.app.ui.tabs.EditorBack { if (vm.dirty) showUnsaved = true else onClose() } },
                title = {
                    Column {
                        Text(vm.fileName, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                        Text(
                            stringResource(R.string.slide_of, pager.currentPage + 1, pres.slides.size),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                },
                actions = {
                    if (vm.canUndo) {
                        IconButton(onClick = vm::undoEdit) { Icon(Icons.AutoMirrored.Filled.Undo, stringResource(R.string.action_undo)) }
                    }
                    if (vm.dirty) {
                        IconButton(onClick = ::requestSave, enabled = !vm.busy) { Icon(Icons.Outlined.Save, stringResource(R.string.action_save)) }
                    }
                    if (!vm.readOnly) IconButton(onClick = { editing = !editing }) {
                        Icon(
                            if (editing) Icons.Default.EditOff else Icons.Default.Edit,
                            stringResource(if (editing) R.string.slide_edit_done else R.string.slide_edit),
                            tint = if (editing) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    IconButton(onClick = { presenting = true }) { Icon(Icons.Default.PlayArrow, stringResource(R.string.slide_present)) }
                    Box {
                        IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, stringResource(R.string.action_more)) }
                        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                            DropdownMenuItem(text = { Text(stringResource(R.string.action_save_as)) }, onClick = { menu = false; saveAs.launch(vm.suggestedName) })
                            DropdownMenuItem(text = { Text(stringResource(R.string.action_export_pdf)) }, onClick = {
                                menu = false
                                exportPdf.launch(vm.fileName.substringBeforeLast('.') + ".pdf")
                            })
                            DropdownMenuItem(text = { Text(stringResource(R.string.action_share)) }, onClick = {
                                handOver { shareUri(context, it, vm.mimeType, context.getString(R.string.action_share)) }
                            })
                            DriveMenuItem { handOver { saveToDrive(context, listOf(it), vm.mimeType) } }
                            DropdownMenuItem(text = { Text(stringResource(R.string.action_open_with)) }, onClick = {
                                handOver { openWithOtherApp(context, it, vm.mimeType) }
                            })
                        }
                    }
                    com.office.app.ui.tabs.OpenFilesButton()
                },
            )
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).background(MaterialTheme.colorScheme.surfaceVariant)) {
            vm.recoverableDraft?.let { d -> DraftBanner(d.savedAt, onRestore = vm::restoreDraft, onDiscard = vm::discardDraft) }
            if (vm.isLegacy) InfoBanner(stringResource(R.string.legacy_banner_slides))
            else if (info.converted && vm.uri == uri) InfoBanner(stringResource(R.string.drive_copy_banner))
            else if (container.files.isUnpacked(vm.uri)) InfoBanner(stringResource(R.string.archive_copy_banner))
            HorizontalPager(
                state = pager,
                modifier = Modifier.weight(1f).fillMaxWidth(),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 16.dp),
                pageSpacing = 16.dp,
                verticalAlignment = Alignment.CenterVertically,
            ) { page ->
                val zoom = remember { SlideZoom() }
                LaunchedEffect(pager.settledPage) { if (pager.settledPage != page) zoom.reset() }
                BoxWithConstraints(Modifier.fillMaxSize()) {
                    val room = maxHeight
                    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                        if (editing) {
                            Text(
                                stringResource(R.string.slide_edit_hint),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.padding(bottom = 8.dp),
                            )
                        }
                        SlideView(
                            vm.images, pres, pres.slides[page],
                            // On its side the phone is not high enough for a slide as wide as it is.
                            Modifier.widthIn(max = maxOf(room * pres.aspectRatio, 280.dp)).fillMaxWidth().border(0.5.dp, MaterialTheme.colorScheme.outlineVariant).testTag("slide_$page"),
                            zoom = zoom,
                            onTextBoxClick = if (editing) { box -> editBox = pres.slides[page] to box } else null,
                        )
                        val notes = pres.slides[page].notes
                        if (notes.isNotBlank()) {
                            Text(
                                stringResource(R.string.slide_notes),
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.fillMaxWidth().padding(top = 16.dp, bottom = 4.dp),
                            )
                            Text(notes, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.fillMaxWidth())
                        }
                    }
                }
            }
            com.office.app.ui.design.FloatingBar(Modifier.navigationBarsPadding()) {
                Column {
                    LazyRow(
                        state = thumbs,
                        contentPadding = PaddingValues(12.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        itemsIndexed(pres.slides) { i, slide ->
                            val selected = i == pager.currentPage
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Box {
                                    SlideView(
                                        vm.images, pres, slide,
                                        Modifier
                                            .width(96.dp)
                                            .alpha(if (slide.hidden) 0.4f else 1f)
                                            .border(
                                                if (selected) 2.dp else 0.5.dp,
                                                if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                                            )
                                            .combinedClickable(
                                                onClick = { scope.launch { pager.animateScrollToPage(i) } },
                                                onLongClick = { if (!vm.readOnly) slideMenu = i },
                                            )
                                            .testTag("slide_thumb_$i"),
                                        thumbnail = true,
                                    )
                                    DropdownMenu(expanded = slideMenu == i, onDismissRequest = { slideMenu = null }) {
                                        fun go(page: Int, op: (ZipPackage) -> ZipPackage) {
                                            slideMenu = null
                                            vm.changeSlides(op) { scope.launch { pager.scrollToPage(page) } }
                                        }
                                        DropdownMenuItem(
                                            text = { Text(stringResource(R.string.slide_add)) },
                                            onClick = { go(i + 1) { PptxSlides.addSlide(it, i) } },
                                            modifier = Modifier.testTag("slide_menu_add"),
                                        )
                                        DropdownMenuItem(
                                            text = { Text(stringResource(R.string.slide_duplicate)) },
                                            onClick = { go(i + 1) { PptxSlides.duplicate(it, i) } },
                                            modifier = Modifier.testTag("slide_duplicate"),
                                        )
                                        if (i > 0) DropdownMenuItem(text = { Text(stringResource(R.string.slide_move_left)) }, onClick = { go(i - 1) { PptxSlides.move(it, i, i - 1) } })
                                        if (i < pres.slides.lastIndex) {
                                            DropdownMenuItem(
                                                text = { Text(stringResource(R.string.slide_move_right)) },
                                                onClick = { go(i + 1) { PptxSlides.move(it, i, i + 1) } },
                                                modifier = Modifier.testTag("slide_move_right"),
                                            )
                                        }
                                        if (pres.slides.size > 1) {
                                            DropdownMenuItem(
                                                text = { Text(stringResource(R.string.slide_delete)) },
                                                onClick = { go((i - 1).coerceAtLeast(0)) { PptxSlides.delete(it, i) } },
                                                modifier = Modifier.testTag("slide_delete"),
                                            )
                                        }
                                    }
                                }
                                Text(
                                    (i + 1).toString(),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(top = 4.dp),
                                )
                            }
                        }
                        if (!vm.readOnly) item {
                            Box(
                                Modifier
                                    .width(96.dp)
                                    .aspectRatio(pres.aspectRatio)
                                    .border(0.5.dp, MaterialTheme.colorScheme.outlineVariant)
                                    .clickable {
                                        val at = pager.currentPage
                                        vm.changeSlides({ PptxSlides.addSlide(it, at) }) { scope.launch { pager.scrollToPage(at + 1) } }
                                    }
                                    .testTag("slide_add"),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(Icons.Default.Add, stringResource(R.string.slide_add), tint = MaterialTheme.colorScheme.primary)
                            }
                        }
                    }
                }
            }
        }
    }

    editBox?.let { (slide, box) ->
        var text by remember(box) { mutableStateOf(box.paragraphs.joinToString("\n") { it.text }) }
        AlertDialog(
            onDismissRequest = { editBox = null },
            title = { Text(stringResource(R.string.slide_edit_text)) },
            text = { OutlinedTextField(value = text, onValueChange = { text = it }, minLines = 3, modifier = Modifier.fillMaxWidth()) },
            confirmButton = {
                TextButton(onClick = { editBox = null; vm.editText(slide, box, text.split('\n')) }) { Text(stringResource(R.string.action_ok)) }
            },
            dismissButton = { TextButton(onClick = { editBox = null }) { Text(stringResource(R.string.action_cancel)) } },
        )
    }
    if (showUnsaved) {
        UnsavedChangesDialog(
            onSave = { showUnsaved = false; closeAfterSave = true; requestSave() },
            onDiscard = { showUnsaved = false; vm.discardDraft(); onClose() },
            onDismiss = { showUnsaved = false },
        )
    }
    if (presenting) {
        PresentMode(vm.images, pres, start = pager.currentPage, onExit = { last ->
            presenting = false
            scope.launch { pager.scrollToPage(last) }
        })
    }
}

/** The slides one after the other on the whole screen, without those that are hidden. */
@Composable
internal fun PresentMode(images: SlideImages, pres: Presentation, start: Int, onExit: (Int) -> Unit) {
    val shown = remember(pres) { pres.slides.indices.filter { !pres.slides[it].hidden || it == start } }
    val pager = rememberPagerState(initialPage = shown.indexOf(start).coerceAtLeast(0)) { shown.size }
    val scope = rememberCoroutineScope()
    fun leave() = onExit(shown.getOrElse(pager.currentPage) { start })
    Dialog(
        onDismissRequest = ::leave,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        val view = LocalView.current
        DisposableEffect(view) {
            view.keepScreenOn = true
            (view.parent as? DialogWindowProvider)?.window?.let { window ->
                WindowCompat.getInsetsController(window, view).apply {
                    systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                    hide(WindowInsetsCompat.Type.systemBars())
                }
            }
            onDispose { view.keepScreenOn = false }
        }
        Box(
            Modifier
                .fillMaxSize()
                .background(Color.Black)
                .testTag("slide_show")
                .pointerInput(Unit) {
                    detectTapGestures { p ->
                        scope.launch {
                            if (p.x > size.width / 2) {
                                if (pager.currentPage < shown.lastIndex) pager.animateScrollToPage(pager.currentPage + 1) else leave()
                            } else if (pager.currentPage > 0) {
                                pager.animateScrollToPage(pager.currentPage - 1)
                            }
                        }
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            HorizontalPager(state = pager, modifier = Modifier.fillMaxSize(), beyondViewportPageCount = 1, verticalAlignment = Alignment.CenterVertically) { page ->
                BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    val byWidth = maxWidth / pres.aspectRatio <= maxHeight
                    val mod = if (byWidth) Modifier.fillMaxWidth() else Modifier.size(maxHeight * pres.aspectRatio, maxHeight)
                    SlideView(images, pres, pres.slides[shown[page]], mod)
                }
            }
            Text(
                "${shown[pager.currentPage.coerceAtMost(shown.lastIndex)] + 1} / ${pres.slides.size}",
                color = Color.White.copy(alpha = 0.5f),
                style = MaterialTheme.typography.labelMedium,
                modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp),
            )
        }
    }
}
