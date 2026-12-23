package com.office.app.ui.privatefiles

import com.office.app.data.DraftStore
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.LinearProgressIndicator
import android.net.Uri
import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.office.app.AppContainer
import com.office.app.R
import com.office.app.ui.common.KindBadge
import com.office.app.ui.common.formatRelative
import com.office.app.ui.common.toast
import com.office.app.ui.design.CardDivider
import com.office.app.ui.design.CardGroup
import com.office.app.ui.design.IconTile
import com.office.app.ui.design.ListRow
import com.office.app.ui.design.PageScaffold
import com.office.app.ui.design.PrimaryPillButton
import com.office.app.ui.lock.PinDialog
import com.office.core.FileKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** Files kept only inside the app, behind the app lock. */
@Composable
fun PrivateFilesScreen(container: AppContainer, onBack: () -> Unit, onOpen: (Uri) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val store = container.privateFiles
    val lockVersion by container.lock.version.collectAsState()
    val lockOn = remember(lockVersion) { container.lock.enabled }
    val files by store.files.collectAsState()
    var picked by remember { mutableStateOf<List<Uri>?>(null) }
    var deleting by remember { mutableStateOf<File?>(null) }
    // Kept as a path: Android may end the app while the place for the copy is being chosen.
    var exporting by rememberSaveable { mutableStateOf<String?>(null) }
    val adding by store.adding.collectAsState()
    var createPin by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { withContext(Dispatchers.IO) { store.refresh() } }

    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { if (it.isNotEmpty()) picked = it }
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("*/*")) { target ->
        val file = exporting?.let { File(it) } ?: return@rememberLauncherForActivityResult
        exporting = null
        if (target != null) scope.launch {
            val ok = runCatching { container.files.writeNew(target, file) }.isSuccess
            toast(context, context.getString(if (ok) R.string.saved else R.string.error_save_failed))
        }
    }

    /** Goes on when this page is left, and says how it went. */
    fun bring(uris: List<Uri>, move: Boolean) {
        picked = null
        container.appScope.launch(Dispatchers.Main) {
            val done = store.add(uris, move)
            val message = when {
                done.failed > 0 -> R.string.private_add_failed
                done.stayed > 0 -> R.string.private_move_failed
                else -> R.string.private_added
            }
            toast(container.appContext, context.getString(message))
        }
    }

    PageScaffold(title = stringResource(R.string.private_files), onBack = onBack) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).navigationBarsPadding().padding(bottom = 24.dp),
        ) {
            Text(
                stringResource(R.string.private_intro),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
            )
            if (!lockOn) {
                CardGroup(Modifier.padding(top = 8.dp)) {
                    ListRow(
                        title = stringResource(R.string.private_needs_lock),
                        leading = { IconTile(Icons.Outlined.Lock) },
                        titleMaxLines = 3,
                    )
                }
                Spacer(Modifier.height(16.dp))
                PrimaryPillButton(
                    stringResource(R.string.private_turn_on_lock),
                    onClick = { createPin = true },
                    icon = Icons.Outlined.Lock,
                    modifier = Modifier.padding(horizontal = 20.dp).testTag("private_lock_on"),
                )
            } else {
                PrimaryPillButton(
                    stringResource(R.string.private_add),
                    onClick = { pick.launch(arrayOf("*/*")) },
                    icon = Icons.Outlined.Add,
                    enabled = !adding,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp).testTag("private_add"),
                )
                if (adding) LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp).testTag("private_adding"))
                if (files.isEmpty()) {
                    Text(
                        stringResource(R.string.private_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 16.dp).testTag("private_empty"),
                    )
                } else {
                    CardGroup(Modifier.padding(top = 8.dp).testTag("private_list")) {
                        files.forEachIndexed { i, file ->
                            if (i > 0) CardDivider()
                            PrivateRow(
                                file,
                                onOpen = {
                                    if (FileKind.detect(file.name, null) == null) toast(context, context.getString(R.string.archive_unsupported))
                                    else onOpen(Uri.fromFile(file))
                                },
                                onExport = { exporting = file.path; export.launch(file.name) },
                                onDelete = { deleting = file },
                            )
                        }
                    }
                }
            }
        }
    }

    picked?.let { uris ->
        AlertDialog(
            onDismissRequest = { picked = null },
            title = { Text(stringResource(R.string.private_add_title)) },
            text = { Text(stringResource(R.string.private_add_body)) },
            confirmButton = {
                TextButton(onClick = { bring(uris, move = true) }, Modifier.testTag("private_move")) { Text(stringResource(R.string.private_move)) }
            },
            dismissButton = {
                TextButton(onClick = { bring(uris, move = false) }, Modifier.testTag("private_copy")) { Text(stringResource(R.string.private_copy)) }
            },
        )
    }
    deleting?.let { file ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text(stringResource(R.string.private_delete_title)) },
            text = { Text(stringResource(R.string.private_delete_body)) },
            confirmButton = {
                TextButton(onClick = {
                    deleting = null
                    store.delete(file)
                    // Nothing of it stays behind either: not its open tab, not what was not saved in it.
                    val uri = Uri.fromFile(file)
                    container.tabs.deleted(uri)
                    container.drafts.delete(DraftStore.keyFor(uri))
                    container.reading.forget(uri)
                }, Modifier.testTag("private_delete_confirm")) { Text(stringResource(R.string.action_delete)) }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text(stringResource(R.string.action_cancel)) } },
        )
    }
    if (createPin) {
        PinDialog(verify = null, onDismiss = { createPin = false }) { pin ->
            container.lock.setPin(pin)
            createPin = false
        }
    }
}

@Composable
private fun PrivateRow(file: File, onOpen: () -> Unit, onExport: () -> Unit, onDelete: () -> Unit) {
    val context = LocalContext.current
    var menu by remember { mutableStateOf(false) }
    val kind = FileKind.detect(file.name, null)
    ListRow(
        title = file.name,
        subtitle = Formatter.formatShortFileSize(context, file.length()) + " · " + formatRelative(file.lastModified()),
        leading = { if (kind != null) KindBadge(kind) else IconTile(Icons.Outlined.Lock) },
        trailing = {
            Box {
                IconButton(onClick = { menu = true }, Modifier.testTag("private_menu_${file.name}")) {
                    Icon(Icons.Rounded.MoreVert, stringResource(R.string.action_more))
                }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(text = { Text(stringResource(R.string.action_save_copy)) }, onClick = { menu = false; onExport() })
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.action_delete)) },
                        onClick = { menu = false; onDelete() },
                        modifier = Modifier.testTag("private_delete"),
                    )
                }
            }
        },
        onClick = onOpen,
        modifier = Modifier.testTag("private_file_${file.name}"),
    )
}
