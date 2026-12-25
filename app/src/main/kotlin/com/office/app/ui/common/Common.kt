package com.office.app.ui.common

import com.office.app.ui.design.ButtonShape
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.text.format.DateUtils
import android.text.format.Formatter
import android.widget.Toast
import androidx.activity.result.ActivityResultLauncher
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.office.app.R
import com.office.app.ui.theme.LocalKindColors
import com.office.core.FileKind
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs

/**
 * A file could not be written where it is: some places promise it and then refuse, or are full. Says so and lets the
 * user pick another place, unless the screen was left in the meantime ([left]).
 */
fun saveElsewhere(context: Context, message: String, saveAs: ActivityResultLauncher<String>, name: String, left: () -> Unit) {
    toast(context, message)
    runCatching { saveAs.launch(name) }.onFailure { left() }
}

/**
 * Starts reading what a view model shows, but only once its constructor is done. [viewModelScope] alone begins on the
 * spot, and now and then a small file is read before the fields declared below the `init` block are there.
 */
fun ViewModel.startLoading(block: suspend CoroutineScope.() -> Unit): Job = viewModelScope.launch(Dispatchers.Main, block = block)

fun FileKind.badgeLabel(): String = when (this) {
    FileKind.DOCUMENT -> "DOC"
    FileKind.TEXT -> "TXT"
    FileKind.MARKDOWN -> "MD"
    FileKind.SPREADSHEET -> "XLS"
    FileKind.CSV -> "CSV"
    FileKind.PDF -> "PDF"
    FileKind.PRESENTATION -> "PPT"
    FileKind.EBOOK -> "EPUB"
    FileKind.ARCHIVE -> "ZIP"
}

/** A small tinted square with the format abbreviation; the only place file-type colour appears. */
@Composable
fun KindBadge(kind: FileKind, size: Dp = 40.dp) {
    val color = LocalKindColors.current.of(kind)
    Box(
        modifier = Modifier
            .size(size)
            .background(color.copy(alpha = 0.14f), RoundedCornerShape(size * 0.3f)),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            kind.badgeLabel(),
            color = color,
            fontSize = (size.value * 0.27f).sp,
            fontWeight = FontWeight.Bold,
            fontFamily = androidx.compose.ui.text.font.FontFamily.Default,
            letterSpacing = 0.3.sp,
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LoadingScreen(onBack: () -> Unit, title: String = "", note: String? = null) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(title, maxLines = 1) },
                navigationIcon = { BackButton(onBack) },
            )
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
            CircularProgressIndicator(strokeWidth = 3.dp, modifier = Modifier.size(32.dp))
            if (note != null) {
                Text(
                    note,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(start = 32.dp, end = 32.dp, top = 16.dp).widthIn(max = 360.dp),
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ErrorScreen(message: String, onBack: () -> Unit, detail: String? = null) {
    Scaffold(
        topBar = { TopAppBar(title = {}, navigationIcon = { BackButton(onBack) }) },
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).padding(32.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(message, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center, modifier = Modifier.widthIn(max = 360.dp))
            if (detail != null) {
                Text(
                    detail,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(top = 8.dp).widthIn(max = 360.dp),
                )
            }
            OutlinedButton(shape = ButtonShape, onClick = onBack, modifier = Modifier.padding(top = 24.dp)) {
                Text(stringResource(R.string.action_go_back))
            }
        }
    }
}

@Composable
fun BackButton(onBack: () -> Unit) {
    com.office.app.ui.design.BackChevron(onBack)
}

@Composable
fun UnsavedChangesDialog(onSave: () -> Unit, onDiscard: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.unsaved_title)) },
        text = { Text(stringResource(R.string.unsaved_message)) },
        confirmButton = {
            androidx.compose.material3.Button(shape = ButtonShape, onClick = onSave, modifier = Modifier.testTag("unsaved_save")) {
                Text(stringResource(R.string.action_save))
            }
        },
        dismissButton = {
            Row {
                TextButton(onClick = onDismiss, modifier = Modifier.testTag("unsaved_cancel")) { Text(stringResource(R.string.action_cancel)) }
                TextButton(onClick = onDiscard, modifier = Modifier.testTag("unsaved_discard")) {
                    Text(stringResource(R.string.action_discard), color = MaterialTheme.colorScheme.error)
                }
            }
        },
    )
}

fun formatSize(context: Context, size: Long?): String = size?.let { Formatter.formatShortFileSize(context, it) }.orEmpty()

/** "Just now", "5 min. ago", "Yesterday" or a date. */
@Composable
fun formatRelative(time: Long): String {
    val now = System.currentTimeMillis()
    // Android would say "0 min. ago".
    if (abs(now - time) < DateUtils.MINUTE_IN_MILLIS) return stringResource(R.string.time_just_now)
    return DateUtils.getRelativeTimeSpanString(time, now, DateUtils.MINUTE_IN_MILLIS, DateUtils.FORMAT_ABBREV_RELATIVE).toString()
}

/** Other apps cannot read file: addresses; files found on the phone are handed over through Inkwell's provider. */
fun shareableUri(context: Context, address: Uri): Uri {
    // Inkwell cannot pass on a file whose access has ended; it hands over the copy it kept.
    val uri = (context.applicationContext as? com.office.app.OfficeApp)?.container?.files?.shareable(address) ?: address
    return if (uri.scheme == "file") {
        runCatching { androidx.core.content.FileProvider.getUriForFile(context, "${context.packageName}.files", java.io.File(uri.path!!)) }.getOrDefault(uri)
    } else {
        uri
    }
}

fun shareUri(context: Context, uri: Uri, mime: String, chooserTitle: String) {
    val shared = shareableUri(context, uri)
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = mime
        putExtra(Intent.EXTRA_STREAM, shared)
        clipData = ClipData.newRawUri("", shared)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    runCatching { context.startActivity(Intent.createChooser(intent, chooserTitle)) }.onFailure { toast(context, context.getString(R.string.error_no_app)) }
}

fun openWithOtherApp(context: Context, uri: Uri, mime: String) {
    val intent = Intent(Intent.ACTION_VIEW).apply {
        setDataAndType(shareableUri(context, uri), mime)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    try {
        context.startActivity(Intent.createChooser(intent, null))
    } catch (_: RuntimeException) {
        // No app for it, or an address that Android does not let out.
        Toast.makeText(context, R.string.error_no_app, Toast.LENGTH_SHORT).show()
    }
}

/** Shows a short message; safe to call from any thread. */
fun toast(context: Context, message: String) {
    val show = { Toast.makeText(context, message, Toast.LENGTH_SHORT).show() }
    if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) show()
    else android.os.Handler(android.os.Looper.getMainLooper()).post(show)
}

/** Says that something was copied. Android 13 and newer show that themselves. */
fun toastCopied(context: Context) {
    if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.TIRAMISU) toast(context, context.getString(com.office.app.R.string.copied))
}

/** Divider colour used for hairlines throughout the app. */
@Composable
fun hairline(): Color = MaterialTheme.colorScheme.outlineVariant

/** Undo/redo pair placed in bottom toolbars where the thumb can reach them. */
@Composable
fun UndoRedoButtons(canUndo: Boolean, canRedo: Boolean, onUndo: () -> Unit, onRedo: () -> Unit, modifier: Modifier = Modifier) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onUndo, enabled = canUndo) {
            Icon(Icons.AutoMirrored.Filled.Undo, contentDescription = stringResource(R.string.action_undo))
        }
        IconButton(onClick = onRedo, enabled = canRedo) {
            Icon(Icons.AutoMirrored.Filled.Redo, contentDescription = stringResource(R.string.action_redo))
        }
    }
}

/** Offers to bring back unsaved changes found from an earlier session. */
@Composable
fun DraftBanner(savedAt: Long, onRestore: () -> Unit, onDiscard: () -> Unit) {
    androidx.compose.material3.Surface(
        color = MaterialTheme.colorScheme.primaryContainer,
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                stringResource(R.string.draft_found, formatRelative(savedAt)),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onPrimaryContainer,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = onDiscard) { Text(stringResource(R.string.draft_discard)) }
            TextButton(onClick = onRestore) { Text(stringResource(R.string.draft_restore)) }
        }
    }
}
