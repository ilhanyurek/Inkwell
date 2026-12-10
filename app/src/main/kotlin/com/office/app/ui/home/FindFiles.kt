package com.office.app.ui.home

import android.Manifest
import android.content.ActivityNotFoundException
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.ManageSearch
import androidx.compose.material.icons.outlined.ToggleOn
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.office.app.AppContainer
import com.office.app.R
import com.office.app.ui.design.ButtonShape
import com.office.app.ui.design.CardRadius
import com.office.app.ui.design.IconTile
import com.office.app.ui.design.cardBorder
import com.office.app.ui.design.cardColor
import kotlinx.coroutines.launch

/**
 * Starts Android's own step for "Find all documents": the All files access page on Android 11 and later,
 * the storage permission question before. The list is searched again when the user comes back.
 */
@Composable
fun rememberFindFilesRequest(container: AppContainer): () -> Unit {
    val scope = rememberCoroutineScope()
    val settingsPage = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        scope.launch { container.deviceDocs.refresh() }
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        scope.launch { container.deviceDocs.refresh() }
    }
    return remember(container) {
        {
            if (Build.VERSION.SDK_INT >= 30) {
                try {
                    settingsPage.launch(container.deviceDocs.settingsIntent())
                } catch (_: ActivityNotFoundException) {
                    runCatching { settingsPage.launch(container.deviceDocs.generalSettingsIntent()) }
                }
            } else {
                permission.launch(arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE))
            }
            Unit
        }
    }
}

/** Opens Android's page where "Find all documents" can be turned off again. */
@Composable
fun rememberFindFilesSettings(container: AppContainer): () -> Unit {
    val scope = rememberCoroutineScope()
    val page = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        scope.launch { container.deviceDocs.refresh() }
    }
    return remember(container) {
        {
            try {
                page.launch(container.deviceDocs.settingsIntent())
            } catch (_: ActivityNotFoundException) {
                runCatching { page.launch(container.deviceDocs.generalSettingsIntent()) }
            }
            Unit
        }
    }
}

/** Explains "Find all documents" before Android asks for the access. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FindFilesSheet(onContinue: () -> Unit, onDismiss: () -> Unit) {
    val state = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = state, containerColor = MaterialTheme.colorScheme.background) {
        Column(Modifier.navigationBarsPadding().padding(start = 20.dp, end = 20.dp, bottom = 16.dp).testTag("find_files_sheet")) {
            IconTile(Icons.Outlined.ManageSearch, size = 48.dp)
            Spacer(Modifier.height(14.dp))
            Text(stringResource(R.string.find_files_title), style = MaterialTheme.typography.headlineSmall)
            Spacer(Modifier.height(16.dp))
            Point(Icons.Outlined.ManageSearch, stringResource(R.string.find_files_point_list))
            Point(Icons.Outlined.CloudOff, stringResource(R.string.find_files_point_private))
            Point(
                Icons.Outlined.ToggleOn,
                stringResource(if (Build.VERSION.SDK_INT >= 30) R.string.find_files_point_settings else R.string.find_files_point_settings_legacy),
            )
            Spacer(Modifier.height(16.dp))
            Button(
                onClick = onContinue,
                shape = ButtonShape,
                modifier = Modifier.fillMaxWidth().height(50.dp).testTag("find_files_continue"),
            ) { Text(stringResource(R.string.action_continue)) }
            TextButton(onClick = onDismiss, modifier = Modifier.fillMaxWidth().testTag("find_files_sheet_not_now")) {
                Text(stringResource(R.string.action_not_now))
            }
        }
    }
}

@Composable
private fun Point(icon: ImageVector, text: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 7.dp), verticalAlignment = Alignment.Top) {
        Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 1.dp).size(20.dp))
        Spacer(Modifier.width(12.dp))
        Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
    }
}

/** The invitation at the top of the Files tab while "Find all documents" is off. */
@Composable
fun FindFilesCard(onTurnOn: () -> Unit, onNotNow: () -> Unit, modifier: Modifier = Modifier) {
    Surface(
        shape = RoundedCornerShape(CardRadius),
        color = cardColor(),
        border = cardBorder(),
        modifier = modifier.fillMaxWidth().testTag("find_files_card"),
    ) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconTile(Icons.Outlined.ManageSearch, selected = true)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.find_files_title), style = MaterialTheme.typography.titleMedium)
                    Text(
                        stringResource(R.string.find_files_card_body),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Button(onClick = onTurnOn, shape = ButtonShape, modifier = Modifier.testTag("find_files_turn_on")) {
                    Text(stringResource(R.string.find_files_turn_on))
                }
                TextButton(onClick = onNotNow, modifier = Modifier.testTag("find_files_not_now")) { Text(stringResource(R.string.action_not_now)) }
            }
        }
    }
}
