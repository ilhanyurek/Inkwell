package com.office.app.ui.scan

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Crop
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.DocumentScanner
import androidx.compose.material.icons.outlined.Fullscreen
import androidx.compose.material.icons.outlined.Contrast
import androidx.compose.material.icons.outlined.LightMode
import androidx.compose.material.icons.outlined.PhotoCamera
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.outlined.PictureAsPdf
import androidx.compose.material.icons.outlined.RotateRight
import androidx.compose.material.icons.outlined.StayCurrentPortrait
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.viewmodel.compose.viewModel
import com.office.app.AppContainer
import com.office.app.R
import com.office.app.flavor.Flavor
import com.office.app.scan.OcrUnavailableException
import com.office.app.scan.ScanImages
import com.office.app.scan.ScanPage
import com.office.app.scan.ScanSession
import com.office.app.scan.ScanViewModel
import com.office.app.ui.common.toast
import com.office.app.ui.design.CardGroup
import com.office.app.ui.design.FloatingBar
import com.office.app.ui.design.IconTile
import com.office.app.ui.design.PageScaffold
import com.office.app.ui.design.PillChip
import com.office.app.ui.design.PrimaryPillButton
import com.office.app.ui.design.SwitchRow
import com.office.app.ui.design.ButtonShape
import com.office.core.scan.Quad
import com.office.core.scan.ScanFilter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** The message for a text recognition that could not run. */
fun ocrErrorText(context: Context, e: OcrUnavailableException): String = context.getString(
    when (e.reason) {
        OcrUnavailableException.Reason.NO_PLAY_SERVICES -> R.string.ocr_error_no_play
        OcrUnavailableException.Reason.MODEL_DOWNLOADING -> R.string.ocr_error_downloading
        OcrUnavailableException.Reason.ENGINE -> R.string.ocr_error_engine
    },
)

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

/**
 * The document scanner. The Play build starts Google's scanner when the phone has it; otherwise (and always
 * in the open-source build) photos come from the camera app or the gallery, and Inkwell finds the page,
 * straightens it and cleans it up. The pages are then reviewed and saved as a PDF, optionally with text.
 */
@Composable
fun ScanScreen(container: AppContainer, onBack: () -> Unit, onOpen: (Uri) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val vm: ScanViewModel = viewModel(key = "scan") { ScanViewModel(context.applicationContext as Application) }
    val session = vm.session
    val scanner = remember { Flavor.systemScanner(context) }
    var ownFlow by rememberSaveable { mutableStateOf(scanner == null) }
    var askDiscard by remember { mutableStateOf(false) }
    var showSave by remember { mutableStateOf(false) }
    // The page that a new photo is being taken for.
    var retaking by rememberSaveable { mutableStateOf<Long?>(null) }
    val settings by remember { container.settings.settings }.collectAsState(initial = null)
    val working = stringResource(R.string.tool_working)

    // Own flow: the camera app writes the photo where the app's file provider can reach it.
    var cameraUri by rememberSaveable { mutableStateOf<Uri?>(null) }
    var cameraPath by rememberSaveable { mutableStateOf<String?>(null) }
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        val uri = cameraUri
        val path = cameraPath
        cameraUri = null
        cameraPath = null
        val old = session.page(retaking)
        retaking = null
        if (!ok || uri == null) {
            path?.let { File(it).delete() }
            return@rememberLauncherForActivityResult
        }
        vm.run(working) {
            val page = session.add(uri, detect = true, filter = old?.filter ?: ScanFilter.AUTO, replacing = old?.id)
            path?.let { File(it).delete() }
            if (page == null) toast(context, context.getString(R.string.scan_image_failed)) else session.editing = page.id
        }
    }

    fun takePhoto(insteadOf: Long? = null) {
        val f = File(container.files.exportsDir(), "scan_${System.currentTimeMillis()}.jpg")
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", f)
        cameraUri = uri
        cameraPath = f.path
        retaking = insteadOf
        runCatching { camera.launch(uri) }.onFailure {
            cameraUri = null
            cameraPath = null
            toast(context, context.getString(R.string.error_no_app))
        }
    }

    fun addAll(uris: List<Uri>, detect: Boolean, filter: ScanFilter) = vm.run(working) {
        val first = session.pages.size
        var failed = 0
        try {
            for ((i, u) in uris.withIndex()) {
                if (uris.size > 1) vm.busy = context.getString(R.string.scan_page_of, i + 1, uris.size)
                if (session.add(u, detect, filter) == null) failed++
            }
        } finally {
            if (session.pages.size > first) session.current = first
        }
        if (failed > 0) toast(context, context.getString(R.string.scan_image_failed))
    }

    val gallery = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia()) { uris ->
        if (uris.isNotEmpty()) addAll(uris, detect = true, filter = ScanFilter.AUTO)
    }

    fun importImages() {
        runCatching { gallery.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
            .onFailure { toast(context, context.getString(R.string.error_no_app)) }
    }

    // Google's scanner (Play build): it crops and cleans the pages itself.
    val system = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        val uris = if (result.resultCode == Activity.RESULT_OK) runCatching { scanner?.pages(result.data) }.getOrNull().orEmpty() else emptyList()
        if (uris.isEmpty()) {
            if (session.pages.isEmpty()) onBack()
            return@rememberLauncherForActivityResult
        }
        addAll(uris, detect = false, filter = ScanFilter.ORIGINAL)
    }

    fun startSystemScanner() {
        val activity = context.findActivity()
        if (scanner == null || activity == null) { ownFlow = true; return }
        scope.launch(Dispatchers.Main.immediate) {
            runCatching { scanner.startIntent(activity) }
                .mapCatching { system.launch(IntentSenderRequest.Builder(it).build()) }
                .onFailure { ownFlow = true }
        }
    }

    var autoStarted by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        if (!autoStarted && !ownFlow && session.pages.isEmpty()) {
            autoStarted = true
            startSystemScanner()
        }
    }

    fun save(target: Uri) = vm.run(context.getString(R.string.scan_saving)) {
        val tmp = File(container.files.exportsDir(), "scan-${System.currentTimeMillis()}.pdf")
        val recognizer = if (container.settings.settings.first().scanSearchable) Flavor.textRecognizer(context) else null
        try {
            val problem = try {
                session.writePdf(tmp, recognizer) { page, of ->
                    val text = if (recognizer != null) R.string.ocr_progress else R.string.scan_page_of
                    withContext(Dispatchers.Main.immediate) { vm.busy = context.getString(text, page, of) }
                }
            } finally {
                runCatching { recognizer?.close() }
            }
            // From here on it is quick, and a file that is half there is of no use.
            withContext(NonCancellable) {
                container.files.writeNew(target, tmp)
                problem?.let { toast(context, context.getString(R.string.scan_saved_without_text, ocrErrorText(context, it))) }
                session.clear()
                vm.saved = target
            }
        } catch (e: Throwable) {
            // The system has made a file for it already.
            container.files.dropEmpty(target)
            if (e is CancellationException) throw e
            toast(context, context.getString(R.string.error_save_failed))
        } finally {
            tmp.delete()
        }
    }
    LaunchedEffect(vm.saved) {
        vm.saved?.let { vm.saved = null; onOpen(it) }
    }

    val createPdf = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { target ->
        if (target != null) save(target)
    }

    fun requestSave() {
        showSave = false
        val stamp = SimpleDateFormat("yyyy-MM-dd HH.mm", Locale.US).format(Date())
        runCatching { createPdf.launch(context.getString(R.string.scan_file_name, stamp) + ".pdf") }
            .onFailure { toast(context, context.getString(R.string.error_no_app)) }
    }

    val editing = session.page(session.editing)
    BackHandler(enabled = editing != null || session.pages.isNotEmpty()) {
        if (editing != null) session.editing = null else askDiscard = true
    }

    when {
        editing != null -> CornerEditor(
            session = session,
            page = editing,
            canRetake = ownFlow,
            onCancel = { session.editing = null },
            onDone = { quad ->
                session.update(editing.copy(quad = quad, found = true))
                session.editing = null
                session.current = session.pages.indexOfFirst { it.id == editing.id }.coerceAtLeast(0)
            },
            onRetake = { takePhoto(insteadOf = editing.id) },
        )
        session.pages.isEmpty() -> ScanStart(
            ownFlow = ownFlow,
            onBack = onBack,
            onCamera = { if (ownFlow) takePhoto() else startSystemScanner() },
            onImport = ::importImages,
        )
        else -> ScanReview(
            session = session,
            ownFlow = ownFlow,
            onBack = { askDiscard = true },
            onSystemScanner = ::startSystemScanner,
            onCamera = { takePhoto() },
            onImport = ::importImages,
            onSave = { showSave = true },
        )
    }

    if (showSave) {
        SaveSheet(
            searchable = settings?.scanSearchable ?: true,
            onSearchable = { on -> scope.launch { container.settings.setScanSearchable(on) } },
            onSave = ::requestSave,
            onDismiss = { showSave = false },
        )
    }

    if (askDiscard) {
        AlertDialog(
            onDismissRequest = { askDiscard = false },
            modifier = Modifier.testTag("scan_discard_dialog"),
            title = { Text(stringResource(R.string.scan_discard_title)) },
            text = { Text(stringResource(R.string.scan_discard_message)) },
            confirmButton = {
                TextButton(
                    onClick = { askDiscard = false; session.clear(); onBack() },
                    modifier = Modifier.testTag("scan_discard"),
                ) { Text(stringResource(R.string.action_discard), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { askDiscard = false }) { Text(stringResource(R.string.scan_keep)) } },
        )
    }

    // A page that was deleted by mistake can be brought back for a moment.
    session.deleted?.let { gone ->
        LaunchedEffect(gone) { delay(6000); session.forget() }
        Box(Modifier.fillMaxSize().statusBarsPadding().padding(top = 64.dp, start = 16.dp, end = 16.dp), contentAlignment = Alignment.TopCenter) {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                contentColor = MaterialTheme.colorScheme.onSurface,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                shadowElevation = 6.dp,
            ) {
                Row(Modifier.padding(start = 16.dp, end = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.scan_page_deleted), style = MaterialTheme.typography.bodyMedium)
                    TextButton(onClick = session::restore, modifier = Modifier.testTag("scan_undo")) { Text(stringResource(R.string.action_undo)) }
                }
            }
        }
    }

    vm.busy?.let { BusyOverlay(it, vm::stop) }
}

/** Shown while photos are read or the PDF is written; blocks touches and Back. */
@Composable
private fun BusyOverlay(text: String, onStop: () -> Unit) {
    BackHandler {}
    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.45f))
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {}
            .testTag("scan_busy"),
        contentAlignment = Alignment.Center,
    ) {
        Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh, contentColor = MaterialTheme.colorScheme.onSurface) {
            Column(Modifier.padding(start = 22.dp, end = 10.dp, top = 18.dp, bottom = 6.dp)) {
                Row(Modifier.padding(end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.5.dp)
                    Spacer(Modifier.size(16.dp))
                    Text(text, style = MaterialTheme.typography.bodyLarge)
                }
                TextButton(onClick = onStop, modifier = Modifier.align(Alignment.End).testTag("scan_stop")) { Text(stringResource(R.string.action_cancel)) }
            }
        }
    }
}

/** No pages yet: a few tips and the ways to start. */
@Composable
private fun ScanStart(ownFlow: Boolean, onBack: () -> Unit, onCamera: () -> Unit, onImport: () -> Unit) {
    PageScaffold(title = stringResource(R.string.quick_scan), onBack = onBack, modifier = Modifier.testTag("scan_start")) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            Column(
                Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Spacer(Modifier.height(24.dp))
                IconTile(Icons.Outlined.DocumentScanner, size = 88.dp)
                Spacer(Modifier.height(20.dp))
                Text(
                    stringResource(R.string.scan_start_title),
                    style = MaterialTheme.typography.headlineSmall,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(20.dp))
                CardGroup {
                    Tip(Icons.Outlined.Contrast, R.string.scan_tip_surface)
                    Tip(Icons.Outlined.LightMode, R.string.scan_tip_light)
                    Tip(Icons.Outlined.StayCurrentPortrait, R.string.scan_tip_straight)
                }
            }
            Column(
                Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 20.dp, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                PrimaryPillButton(
                    stringResource(if (ownFlow) R.string.tool_scan_add else R.string.quick_scan),
                    onClick = onCamera,
                    icon = if (ownFlow) Icons.Outlined.PhotoCamera else Icons.Outlined.DocumentScanner,
                    modifier = Modifier.fillMaxWidth().testTag("scan_take_photo"),
                )
                if (ownFlow) {
                    OutlinedButton(
                        onClick = onImport,
                        shape = ButtonShape,
                        modifier = Modifier.fillMaxWidth().height(50.dp).testTag("scan_import"),
                    ) {
                        Icon(Icons.Outlined.PhotoLibrary, null, Modifier.size(20.dp))
                        Spacer(Modifier.size(8.dp))
                        Text(stringResource(R.string.scan_import), style = MaterialTheme.typography.titleMedium)
                    }
                }
            }
        }
    }
}

@Composable
private fun Tip(icon: androidx.compose.ui.graphics.vector.ImageVector, text: Int) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        IconTile(icon, size = 34.dp)
        Spacer(Modifier.size(14.dp))
        Text(stringResource(text), style = MaterialTheme.typography.bodyMedium)
    }
}

/** A page as it will be saved; keeps the last picture while a new one is made. */
@Composable
private fun PageImage(session: ScanSession, page: ScanPage, maxSide: Int, modifier: Modifier, shadow: Boolean = true) {
    val bmp by produceState<Bitmap?>(null, page, maxSide) { value = session.preview(page, maxSide) }
    Box(modifier, contentAlignment = Alignment.Center) {
        val b = bmp
        if (b == null) {
            CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
        } else {
            val image = remember(b) { b.asImageBitmap() }
            Image(
                image,
                contentDescription = null,
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .aspectRatio(b.width.toFloat() / b.height)
                    .then(if (shadow) Modifier.shadow(6.dp, RoundedCornerShape(3.dp)) else Modifier)
                    .clip(RoundedCornerShape(3.dp)),
            )
        }
    }
}

@Composable
private fun filterLabel(f: ScanFilter): String = stringResource(
    when (f) {
        ScanFilter.AUTO -> R.string.scan_filter_auto
        ScanFilter.ORIGINAL -> R.string.scan_filter_original
        ScanFilter.GREY -> R.string.scan_filter_grey
        ScanFilter.BLACK_WHITE -> R.string.scan_filter_bw
    },
)

/** The scanned pages: swipe through them, pick a filter, crop, turn or delete, and save. */
@Composable
private fun ScanReview(
    session: ScanSession,
    ownFlow: Boolean,
    onBack: () -> Unit,
    onSystemScanner: () -> Unit,
    onCamera: () -> Unit,
    onImport: () -> Unit,
    onSave: () -> Unit,
) {
    val pages = session.pages
    val pager = rememberPagerState(initialPage = session.current.coerceIn(0, (pages.size - 1).coerceAtLeast(0))) { pages.size }
    LaunchedEffect(pager) { snapshotFlow { pager.settledPage }.collect { if (it in pages.indices) session.current = it } }
    LaunchedEffect(session.current, pages.size) {
        val target = session.current.coerceIn(0, (pages.size - 1).coerceAtLeast(0))
        if (pager.currentPage != target) pager.animateScrollToPage(target)
    }
    val current = pages.getOrNull(session.current.coerceIn(0, (pages.size - 1).coerceAtLeast(0))) ?: return

    PageScaffold(
        title = stringResource(R.string.quick_scan),
        onBack = onBack,
        modifier = Modifier.testTag("scan_review"),
        actions = {
            Text(
                stringResource(R.string.scan_page_of, session.current + 1, pages.size),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(end = 12.dp).testTag("scan_page_of"),
            )
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            HorizontalPager(
                state = pager,
                modifier = Modifier.weight(1f).fillMaxWidth(),
                contentPadding = PaddingValues(horizontal = 28.dp),
                pageSpacing = 16.dp,
                key = { pages.getOrNull(it)?.id ?: it.toLong() },
            ) { i ->
                pages.getOrNull(i)?.let { PageImage(session, it, 1400, Modifier.fillMaxSize().padding(vertical = 10.dp).testTag("scan_page_$i")) }
            }
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                for (f in ScanFilter.entries) {
                    PillChip(
                        filterLabel(f),
                        selected = current.filter == f,
                        onClick = { session.update(current.copy(filter = f)) },
                        modifier = Modifier.testTag("scan_filter_${f.name}"),
                    )
                }
                if (pages.size > 1 && pages.any { it.filter != current.filter }) {
                    TextButton(
                        onClick = { pages.toList().forEach { session.update(it.copy(filter = current.filter)) } },
                        modifier = Modifier.testTag("scan_filter_all"),
                    ) { Text(stringResource(R.string.scan_apply_all)) }
                }
            }
            Thumbnails(session, ownFlow, onSystemScanner, onCamera, onImport)
            FloatingBar(Modifier.navigationBarsPadding()) {
                Row(
                    Modifier.fillMaxWidth().padding(start = 4.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = { session.editing = current.id }, modifier = Modifier.testTag("scan_crop")) {
                        Icon(Icons.Outlined.Crop, stringResource(R.string.scan_crop))
                    }
                    IconButton(
                        onClick = { session.update(current.copy(rotation = (current.rotation + 90) % 360)) },
                        modifier = Modifier.testTag("scan_rotate"),
                    ) { Icon(Icons.Outlined.RotateRight, stringResource(R.string.scan_rotate)) }
                    IconButton(onClick = { session.remove(current.id) }, modifier = Modifier.testTag("scan_delete")) {
                        Icon(Icons.Outlined.DeleteOutline, stringResource(R.string.scan_delete_page))
                    }
                    Spacer(Modifier.weight(1f))
                    PrimaryPillButton(
                        stringResource(R.string.scan_save_pdf),
                        onClick = onSave,
                        icon = Icons.Outlined.PictureAsPdf,
                        modifier = Modifier.testTag("scan_save"),
                    )
                }
            }
        }
    }
}

@Composable
private fun Thumbnails(session: ScanSession, ownFlow: Boolean, onSystemScanner: () -> Unit, onCamera: () -> Unit, onImport: () -> Unit) {
    val shape = RoundedCornerShape(8.dp)
    LazyRow(
        Modifier.fillMaxWidth().height(92.dp),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        itemsIndexed(session.pages, key = { _, p -> p.id }) { i, p ->
            val selected = i == session.current
            Box(
                Modifier
                    .size(width = 62.dp, height = 80.dp)
                    .clip(shape)
                    .background(MaterialTheme.colorScheme.surfaceContainer)
                    .border(
                        if (selected) 2.dp else 1.dp,
                        if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                        shape,
                    )
                    .clickable { session.current = i }
                    .testTag("scan_thumb_$i"),
            ) {
                PageImage(session, p, 320, Modifier.fillMaxSize().padding(5.dp), shadow = false)
                Text(
                    "${i + 1}",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(3.dp)
                        .background(if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerHighest, RoundedCornerShape(4.dp))
                        .padding(horizontal = 4.dp),
                )
            }
        }
        item(key = "add") {
            var menu by remember { mutableStateOf(false) }
            Box {
                Box(
                    Modifier
                        .size(width = 62.dp, height = 80.dp)
                        .clip(shape)
                        .border(1.dp, MaterialTheme.colorScheme.outlineVariant, shape)
                        .clickable { if (ownFlow) menu = true else onSystemScanner() }
                        .testTag("scan_add"),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Outlined.Add, stringResource(R.string.scan_add_page), tint = MaterialTheme.colorScheme.primary)
                }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.tool_scan_add)) },
                        leadingIcon = { Icon(Icons.Outlined.PhotoCamera, null) },
                        onClick = { menu = false; onCamera() },
                        modifier = Modifier.testTag("scan_add_camera"),
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.scan_import)) },
                        leadingIcon = { Icon(Icons.Outlined.PhotoLibrary, null) },
                        onClick = { menu = false; onImport() },
                        modifier = Modifier.testTag("scan_add_import"),
                    )
                }
            }
        }
    }
}

/** Moving the corners of the page over the photo. */
@Composable
private fun CornerEditor(
    session: ScanSession,
    page: ScanPage,
    canRetake: Boolean,
    onCancel: () -> Unit,
    onDone: (Quad) -> Unit,
    onRetake: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var quad by remember(page.id) { mutableStateOf(page.quad) }
    var found by remember(page.id) { mutableStateOf(page.found) }
    val photo by produceState<Bitmap?>(null, page.id) { value = session.source(page, 1600) }
    val whole = Quad.full(page.width, page.height)
    PageScaffold(
        title = stringResource(R.string.scan_corners_title),
        onBack = onCancel,
        modifier = Modifier.testTag("scan_corners"),
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                val bmp = photo
                if (bmp == null) {
                    CircularProgressIndicator()
                } else {
                    CornerCanvas(bmp, page.width, page.height, quad, onChange = { quad = it })
                }
            }
            Text(
                stringResource(
                    when {
                        !quad.isConvex -> R.string.scan_corners_invalid
                        !found -> R.string.scan_corners_not_found
                        else -> R.string.scan_corners_hint
                    },
                ),
                style = MaterialTheme.typography.bodyMedium,
                color = if (quad.isConvex) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 4.dp).testTag("scan_corners_hint"),
            )
            FloatingBar(Modifier.navigationBarsPadding()) {
                Row(
                    Modifier.fillMaxWidth().padding(start = 4.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (canRetake) {
                        TextButton(onClick = onRetake, modifier = Modifier.testTag("scan_retake")) {
                            Icon(Icons.Outlined.PhotoCamera, null, Modifier.size(18.dp))
                            Spacer(Modifier.size(6.dp))
                            Text(stringResource(R.string.scan_retake))
                        }
                    }
                    if (quad == whole) {
                        TextButton(
                            onClick = {
                                scope.launch {
                                    val bmp = session.source(page, 1600) ?: return@launch
                                    val q = withContext(Dispatchers.Default) { ScanImages.detect(bmp) }
                                    if (q == null) {
                                        found = false
                                        toast(context, context.getString(R.string.scan_corners_not_found))
                                    } else {
                                        found = true
                                        quad = q.scaled(page.width.toFloat() / bmp.width)
                                    }
                                }
                            },
                            modifier = Modifier.testTag("scan_find_page"),
                        ) {
                            Icon(Icons.Outlined.DocumentScanner, null, Modifier.size(18.dp))
                            Spacer(Modifier.size(6.dp))
                            Text(stringResource(R.string.scan_find_page))
                        }
                    } else {
                        TextButton(onClick = { quad = whole }, modifier = Modifier.testTag("scan_whole")) {
                            Icon(Icons.Outlined.Fullscreen, null, Modifier.size(18.dp))
                            Spacer(Modifier.size(6.dp))
                            Text(stringResource(R.string.scan_whole_photo))
                        }
                    }
                    Spacer(Modifier.weight(1f))
                    PrimaryPillButton(
                        stringResource(R.string.action_done),
                        onClick = { onDone(quad) },
                        enabled = quad.isConvex,
                        icon = Icons.Filled.Check,
                        modifier = Modifier.widthIn(min = 96.dp).testTag("scan_corners_done"),
                    )
                }
            }
        }
    }
}

/** The save options: the PDF can get the recognised text as a hidden layer. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SaveSheet(searchable: Boolean, onSearchable: (Boolean) -> Unit, onSave: () -> Unit, onDismiss: () -> Unit) {
    val state = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = state, containerColor = MaterialTheme.colorScheme.background) {
        Column(
            Modifier.fillMaxWidth().navigationBarsPadding().padding(start = 20.dp, end = 20.dp, bottom = 20.dp).testTag("scan_save_sheet"),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text(stringResource(R.string.scan_save_title), style = MaterialTheme.typography.titleLarge)
            CardGroup {
                SwitchRow(
                    title = stringResource(R.string.scan_searchable),
                    subtitle = stringResource(R.string.scan_searchable_note),
                    checked = searchable,
                    onChange = onSearchable,
                    icon = Icons.Outlined.DocumentScanner,
                    modifier = Modifier.testTag("scan_searchable"),
                )
            }
            PrimaryPillButton(
                stringResource(R.string.action_save),
                onClick = onSave,
                icon = Icons.Outlined.PictureAsPdf,
                modifier = Modifier.fillMaxWidth().testTag("scan_save_confirm"),
            )
        }
    }
}
