package com.office.app.ui.drive

import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.outlined.AddToDrive
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.UploadFile
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.office.app.AppContainer
import com.office.app.R
import com.office.app.data.GoogleDrive
import com.office.app.ui.common.shareableUri
import com.office.app.ui.common.toast
import com.office.app.ui.design.IconTile
import com.office.app.ui.design.PageScaffold
import com.office.app.ui.design.PrimaryPillButton
import com.office.app.ui.design.SectionHeader
import com.office.app.ui.home.DenseFileRow
import com.office.core.FileKind

/** The user's files in Google Drive: open one, or put files from the phone there. */
@Composable
fun DriveScreen(container: AppContainer, onBack: () -> Unit, onOpen: (Uri) -> Unit) {
    val context = LocalContext.current
    val recents by container.recents.files.collectAsStateWithLifecycle(initialValue = null)
    val files = remember(recents) { recents?.filter { GoogleDrive.isFrom(it.uri) }?.sortedByDescending { it.lastOpened } }
    // Whoever comes back from the store finds the page ready.
    var installed by remember { mutableStateOf(GoogleDrive.installed(context)) }
    LifecycleResumeEffect(Unit) {
        installed = GoogleDrive.installed(context)
        onPauseOrDispose { }
    }
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { if (it != null) onOpen(it) }
    val put = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { if (it.isNotEmpty()) saveToDrive(context, it) }

    PageScaffold(
        title = GoogleDrive.NAME,
        onBack = onBack,
        actions = {
            if (installed) IconButton(onClick = { if (!GoogleDrive.launch(context)) toast(context, context.getString(R.string.error_no_app)) }, modifier = Modifier.testTag("drive_launch")) {
                Icon(Icons.AutoMirrored.Rounded.OpenInNew, contentDescription = stringResource(R.string.drive_launch))
            }
        },
    ) { padding ->
        LazyColumn(
            Modifier.fillMaxSize().padding(padding).testTag("drive_screen"),
            contentPadding = PaddingValues(bottom = 32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            if (!installed) {
                item(key = "missing") { Missing { if (!GoogleDrive.showInStore(context)) toast(context, context.getString(R.string.error_no_app)) } }
            } else {
                item(key = "actions") {
                    Column(Modifier.widthIn(max = 560.dp).fillMaxWidth().padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Note(stringResource(R.string.drive_intro))
                        Spacer(Modifier.height(2.dp))
                        PrimaryPillButton(
                            stringResource(R.string.drive_open),
                            onClick = { open.launch(FileKind.openableMimeTypes + "*/*") },
                            icon = Icons.Outlined.FolderOpen,
                            modifier = Modifier.fillMaxWidth().testTag("drive_open"),
                        )
                        OutlinedButton(
                            onClick = { put.launch(arrayOf("*/*")) },
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.fillMaxWidth().heightIn(min = 50.dp).testTag("drive_put"),
                        ) {
                            Icon(Icons.Outlined.UploadFile, contentDescription = null, modifier = Modifier.size(20.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(stringResource(R.string.drive_put))
                        }
                        Note(stringResource(R.string.drive_pick_hint))
                    }
                }
            }
            if (files == null) return@LazyColumn
            if (files.isNotEmpty() || installed) {
                item(key = "header") { SectionHeader(stringResource(R.string.home_recent), Modifier.padding(top = 8.dp)) }
                items(files, key = { it.uri.toString() }) { DenseFileRow(container, it, onOpen) }
                item(key = "about") {
                    Column(Modifier.widthIn(max = 560.dp).fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Note(stringResource(R.string.drive_saved_back))
                        Note(stringResource(R.string.drive_google_files))
                    }
                }
            }
        }
    }
}

@Composable
private fun Note(text: String) = Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)

@Composable
private fun Missing(onGet: () -> Unit) {
    Column(
        Modifier.widthIn(max = 440.dp).fillMaxWidth().padding(horizontal = 32.dp, vertical = 40.dp).navigationBarsPadding().testTag("drive_missing"),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        IconTile(Icons.Outlined.AddToDrive, selected = true, size = 64.dp)
        Spacer(Modifier.height(20.dp))
        Text(stringResource(R.string.drive_missing_title), style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
        Text(
            stringResource(R.string.drive_missing_body),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 10.dp, bottom = 24.dp),
        )
        PrimaryPillButton(stringResource(R.string.drive_get), onClick = onGet, icon = Icons.Outlined.AddToDrive, modifier = Modifier.testTag("drive_get"))
    }
}

/** "Save to Google Drive" in a menu. Phones without the Drive app do not show it. */
@Composable
fun DriveMenuItem(onClick: () -> Unit) {
    val context = LocalContext.current
    if (remember { GoogleDrive.installed(context) }) {
        DropdownMenuItem(text = { Text(stringResource(R.string.drive_save)) }, onClick = onClick, modifier = Modifier.testTag("menu_drive"))
    }
}

/** Opens Drive's page that stores [files]. Without [mime] their names say what they are. */
fun saveToDrive(context: Context, files: List<Uri>, mime: String? = null) {
    val types = if (mime != null) setOf(mime) else files.mapTo(HashSet()) { uri ->
        runCatching { context.contentResolver.getType(uri) }.getOrNull() ?: FileKind.mimeOf(uri.lastPathSegment.orEmpty()) ?: "*/*"
    }
    if (!GoogleDrive.save(context, files.map { shareableUri(context, it) }, types.singleOrNull() ?: "*/*")) toast(context, context.getString(R.string.error_no_app))
}
