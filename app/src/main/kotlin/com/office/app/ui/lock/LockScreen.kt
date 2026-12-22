package com.office.app.ui.lock

import android.content.Context
import android.content.ContextWrapper
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.fragment.app.FragmentActivity
import com.office.app.R
import com.office.app.data.AppLock
import kotlinx.coroutines.delay

/**
 * Shown over the whole app while it is locked. It has a window of its own, because dialogs and menus that were open when
 * the app was left have theirs and would stay in front; what is below it is covered as well, for the first frame.
 */
@Composable
fun LockScreen(lock: AppLock) {
    val context = LocalContext.current
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {}
    Dialog(
        onDismissRequest = { context.findActivity()?.moveTaskToBack(true) },
        properties = DialogProperties(dismissOnClickOutside = false, usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        (LocalView.current.parent as? DialogWindowProvider)?.window?.let { window -> SideEffect { window.setDimAmount(0f) } }
        LockPad(lock)
    }
}

@Composable
private fun LockPad(lock: AppLock) {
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
fun PinDialog(verify: AppLock?, onDismiss: () -> Unit, onDone: (String) -> Unit) {
    var first by remember { mutableStateOf<String?>(null) }
    var wait by remember { mutableLongStateOf(verify?.waitMillis() ?: 0) }
    LaunchedEffect(wait) { if (wait > 0) { delay(1000); wait = verify?.waitMillis() ?: 0 } }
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
            enabled = wait == 0L,
            message = if (wait > 0) stringResource(R.string.pin_wait, ((wait + 999) / 1000).toInt()) else error ?: if (verify == null && first == null) stringResource(R.string.pin_hint) else null,
            onSubmit = { pin ->
                when {
                    verify != null -> if (verify.check(pin)) { onDone(pin); true } else { error = wrong; wait = verify.waitMillis(); false }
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
    fun press(key: String) {
        when (key) {
            "<" -> if (enabled) pin = pin.dropLast(1)
            "ok" -> if (enabled && pin.length in AppLock.PIN_LENGTH) { onSubmit(pin); pin = "" }
            else -> if (enabled && pin.length < AppLock.PIN_LENGTH.last) pin += key
        }
    }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    Surface(
        modifier
            .fillMaxSize()
            // Keyboards of tablets and computers.
            .onKeyEvent { e ->
                val key = when (val k = e.key) {
                    Key.Backspace, Key.Delete -> "<"
                    Key.Enter, Key.NumPadEnter -> "ok"
                    else -> DIGITS.indexOf(k).let { if (it >= 0) "${it % 10}" else null }
                } ?: return@onKeyEvent false
                if (e.type == KeyEventType.KeyDown) press(key)
                true
            }
            .focusRequester(focus)
            .focusable(),
        color = MaterialTheme.colorScheme.background,
    ) {
        BoxWithConstraints(Modifier.fillMaxSize().systemBarsPadding().displayCutoutPadding()) {
            // On a low window (a phone on its side, a split screen) the keys stand beside the title and are smaller.
            val low = maxHeight < 620.dp
            val head: @Composable () -> Unit = { PinHead(title, message, pin.length, if (low) null else 64.dp) }
            val keySize = if (low) ((maxHeight - 48.dp) / 4 - 12.dp).coerceIn(40.dp, 72.dp) else 72.dp
            val foot: @Composable () -> Unit = {
                extra?.invoke()
                onCancel?.let { TextButton(onClick = it, Modifier.testTag("pin_cancel")) { Text(stringResource(android.R.string.cancel)) } }
            }
            if (low) {
                Row(Modifier.fillMaxSize().padding(horizontal = 24.dp), horizontalArrangement = Arrangement.spacedBy(24.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), horizontalAlignment = Alignment.CenterHorizontally) { head(); foot() }
                    PinKeys(pin.length, enabled, keySize, ::press)
                }
            } else {
                Column(
                    Modifier.fillMaxSize().verticalScroll(rememberScrollState()).heightIn(min = maxHeight).padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    head()
                    Spacer(Modifier.height(8.dp))
                    PinKeys(pin.length, enabled, keySize, ::press)
                    Spacer(Modifier.height(12.dp))
                    foot()
                }
            }
        }
    }
}

private val DIGITS = listOf(
    Key.Zero, Key.One, Key.Two, Key.Three, Key.Four, Key.Five, Key.Six, Key.Seven, Key.Eight, Key.Nine,
    Key.NumPad0, Key.NumPad1, Key.NumPad2, Key.NumPad3, Key.NumPad4, Key.NumPad5, Key.NumPad6, Key.NumPad7, Key.NumPad8, Key.NumPad9,
)

@Composable
private fun PinHead(title: String, message: String?, length: Int, icon: Dp?) {
    if (icon != null) {
        Box(
            Modifier.size(icon).clip(CircleShape).background(MaterialTheme.colorScheme.primaryContainer),
            contentAlignment = Alignment.Center,
        ) { Icon(Icons.Outlined.Lock, null, tint = MaterialTheme.colorScheme.onPrimaryContainer, modifier = Modifier.size(icon / 2)) }
        Spacer(Modifier.height(20.dp))
    }
    Text(title, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
    Spacer(Modifier.height(20.dp))
    Row(
        Modifier.height(16.dp).semantics { contentDescription = "$length" }.testTag("pin_dots"),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        repeat(maxOf(4, length)) { i ->
            Box(Modifier.size(14.dp).clip(CircleShape).background(if (i < length) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant))
        }
    }
    Spacer(Modifier.height(12.dp))
    Text(
        message.orEmpty(),
        Modifier.heightIn(min = 40.dp).widthIn(max = 420.dp).testTag("pin_message"),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
    )
}

/** The keys are in the same places in every language, also in those written from right to left. */
@Composable
private fun PinKeys(length: Int, enabled: Boolean, size: Dp, onKey: (String) -> Unit) {
    val gap = if (size < 72.dp) 6.dp else 8.dp
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Column {
            for (row in listOf(listOf("1", "2", "3"), listOf("4", "5", "6"), listOf("7", "8", "9"), listOf("<", "0", "ok"))) {
                Row(horizontalArrangement = Arrangement.spacedBy(20.dp), modifier = Modifier.padding(vertical = gap)) {
                    for (key in row) {
                        val okEnabled = enabled && length in AppLock.PIN_LENGTH
                        val keyEnabled = when (key) { "ok" -> okEnabled; "<" -> enabled && length > 0; else -> enabled && length < AppLock.PIN_LENGTH.last }
                        Box(
                            Modifier
                                .size(size)
                                .clip(CircleShape)
                                .background(if (key == "ok" && okEnabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerHigh)
                                .clickable(enabled = keyEnabled, role = Role.Button) { onKey(key) }
                                .testTag("pin_key_$key"),
                            contentAlignment = Alignment.Center,
                        ) {
                            when (key) {
                                "<" -> Icon(Icons.AutoMirrored.Outlined.Backspace, stringResource(R.string.pin_delete), tint = MaterialTheme.colorScheme.onSurface)
                                "ok" -> Icon(
                                    Icons.Outlined.Check,
                                    stringResource(R.string.pin_ok),
                                    tint = if (okEnabled) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                else -> Text(key, style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.onSurface)
                            }
                        }
                    }
                }
            }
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
