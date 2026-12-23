package com.office.app.ui.common

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import com.office.app.R

/** Shows where a link leads before it is followed. */
@Composable
fun LinkDialog(address: String, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val copied = stringResource(R.string.copied)
    val noApp = stringResource(R.string.link_no_app)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.link_open_title)) },
        text = {
            SelectionContainer {
                Text(address, Modifier.heightIn(max = 240.dp).verticalScroll(rememberScrollState()).testTag("link_address"))
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    onDismiss()
                    val view = Intent(Intent.ACTION_VIEW, Uri.parse(address)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    runCatching { context.startActivity(view) }.onFailure { toast(context, noApp) }
                },
                modifier = Modifier.testTag("link_open"),
            ) { Text(stringResource(R.string.tool_open_result)) }
        },
        dismissButton = {
            TextButton(onClick = { clipboard.setText(AnnotatedString(address.removePrefix("mailto:").removePrefix("tel:"))); toast(context, copied); onDismiss() }) {
                Text(stringResource(R.string.sheet_copy))
            }
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) }
        },
    )
}
