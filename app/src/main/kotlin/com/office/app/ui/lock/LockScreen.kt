package com.office.app.ui.lock

import android.content.Context
import android.content.ContextWrapper
import androidx.activity.compose.BackHandler
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Backspace
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Fingerprint
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.fragment.app.FragmentActivity
import com.office.app.R
import com.office.app.data.AppLock
import kotlinx.coroutines.delay

/** Shown over the whole app while it is locked. */
@Composable
fun LockScreen(lock: AppLock) {
    val context = LocalContext.current
    var error by remember { mutableStateOf<String?>(null) }
    var wait by remember { mutableLongStateOf(lock.waitMillis()) }
    val wrong = stringResource(R.string.pin_wrong)
    val canBiometric = lock.biometric && canUseBiometric(context)
    val promptTitle = stringResource(R.string.lock_title)
    val usePin = stringResource(R.string.lock_use_pin)
    fun biometric() = context.findActivity()?.let { promptBiometric(it, promptTitle, usePin) { lock.unlockWithBiometric() } }
    LaunchedEffect(Unit) { if (canBiometric) biometric() }
    LaunchedEffect(wait) { if (wait > 0) { delay(1000); wait = lock.waitMillis() } }
    BackHandler { context.findActivity()?.moveTaskToBack(true) }

    PinPad(
        title = stringResource(R.string.lock_title),
        message = if (wait > 0) stringResource(R.string.pin_wait, ((wait + 999) / 1000).toInt()) else error,
        enabled = wait == 0L,
        onSubmit = { pin ->
            if (!lock.unlockWithPin(pin)) {
                error = wrong
                wait = lock.waitMillis()
                false
            } else true
        },
        extra = if (canBiometric) { { TextButton(onClick = { biometric() }, Modifier.testTag("lock_biometric")) {
            Icon(Icons.Outlined.Fingerprint, null)
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.lock_use_biometric))
        } } } else null,
        modifier = Modifier.testTag("lock_screen"),
    )
}

/**
 * A full-screen PIN dialog: choose a new PIN (entered twice) when [verify] is null, otherwise
 * confirm the current one. [onDone] gets the new PIN, or the confirmed one.
 */
@Composable
fun PinDialog(verify: ((String) -> Boolean)?, onDismiss: () -> Unit, onDone: (String) -> Unit) {
    var first by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val mismatch = stringResource(R.string.pin_mismatch)
    val wrong = stringResource(R.string.pin_wrong)
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        PinPad(
            title = stringResource(
                when {
                    verify != null -> R.string.pin_current
                    first == null -> R.string.pin_create
                    else -> R.string.pin_confirm
                },
            ),
            message = error ?: if (verify == null && first == null) stringResource(R.string.pin_hint) else null,
            onSubmit = { pin ->
                when {
                    verify != null -> if (verify(pin)) { onDone(pin); true } else { error = wrong; false }
                    first == null -> { first = pin; error = null; false }
                    first == pin -> { onDone(pin); true }
                    else -> { first = null; error = mismatch; false }
                }
            },
            onCancel = onDismiss,
            modifier = Modifier.testTag("pin_dialog"),
        )
    }
}

/** Digits, a delete key and an OK key. [onSubmit] returns whether the entry is done; otherwise it clears. */
@Composable
fun PinPad(
    title: String,
    message: String?,
    onSubmit: (String) -> Boolean,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onCancel: (() -> Unit)? = null,
    extra: (@Composable () -> Unit)? = null,
) {
    var pin by remember { mutableStateOf("") }
    Surface(modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(
            Modifier.fillMaxSize().systemBarsPadding().padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Box(
                Modifier.size(64.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primaryContainer),
                contentAlignment = Alignment.Center,
            ) { Icon(Icons.Outlined.Lock, null, tint = MaterialTheme.colorScheme.onPrimaryContainer, modifier = Modifier.size(32.dp)) }
            Spacer(Modifier.height(20.dp))
            Text(title, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
            Spacer(Modifier.height(20.dp))
            Row(
                Modifier.height(16.dp).semantics { contentDescription = "${pin.length}" }.testTag("pin_dots"),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                repeat(maxOf(4, pin.length)) { i ->
                    Box(
                        Modifier.size(14.dp).clip(CircleShape).background(
                            if (i < pin.length) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant,
                        ),
                    )
                }
            }
            Spacer(Modifier.height(12.dp))
            Text(
                message.orEmpty(),
                Modifier.height(40.dp).testTag("pin_message"),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(8.dp))
            val rows = listOf(listOf("1", "2", "3"), listOf("4", "5", "6"), listOf("7", "8", "9"), listOf("<", "0", "ok"))
            for (row in rows) {
                Row(horizontalArrangement = Arrangement.spacedBy(20.dp), modifier = Modifier.padding(vertical = 8.dp)) {
                    for (key in row) {
                        val okEnabled = enabled && pin.length in AppLock.PIN_LENGTH
                        val keyEnabled = when (key) { "ok" -> okEnabled; "<" -> enabled && pin.isNotEmpty(); else -> enabled && pin.length < AppLock.PIN_LENGTH.last }
                        Box(
                            Modifier
                                .size(72.dp)
                                .clip(CircleShape)
                                .background(if (key == "ok" && okEnabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerHigh)
                                .clickable(enabled = keyEnabled) {
                                    when (key) {
                                        "<" -> pin = pin.dropLast(1)
                                        "ok" -> { onSubmit(pin); pin = "" }
                                        else -> pin += key
                                    }
                                }
                                .testTag("pin_key_$key"),
                            contentAlignment = Alignment.Center,
                        ) {
                            when (key) {
                                "<" -> Icon(Icons.AutoMirrored.Outlined.Backspace, stringResource(R.string.pin_delete))
                                "ok" -> Icon(
                                    Icons.Outlined.Check,
                                    stringResource(R.string.pin_ok),
                                    tint = if (okEnabled) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                else -> Text(key, style = MaterialTheme.typography.headlineSmall)
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
            extra?.invoke()
            onCancel?.let { TextButton(onClick = it, Modifier.testTag("pin_cancel")) { Text(stringResource(android.R.string.cancel)) } }
        }
    }
}

fun canUseBiometric(context: Context): Boolean =
    BiometricManager.from(context).canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_WEAK) == BiometricManager.BIOMETRIC_SUCCESS

fun promptBiometric(activity: FragmentActivity, title: String, negative: String, onSuccess: () -> Unit) {
    val prompt = BiometricPrompt(
        activity,
        androidx.core.content.ContextCompat.getMainExecutor(activity),
        object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) = onSuccess()
        },
    )
    runCatching {
        prompt.authenticate(
            BiometricPrompt.PromptInfo.Builder()
                .setTitle(title)
                .setNegativeButtonText(negative)
                .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_WEAK)
                .build(),
        )
    }
}

tailrec fun Context.findActivity(): FragmentActivity? = when (this) {
    is FragmentActivity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
