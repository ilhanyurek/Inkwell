package com.office.app

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.MotionEvent
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.core.content.IntentCompat
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.runtime.mutableStateOf
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.office.app.ui.AppNavHost
import com.office.app.ui.common.toast
import com.office.app.ui.ink.PenWatch
import com.office.app.ui.ink.SPen
import com.office.app.ui.theme.OfficeTheme

class MainActivity : AppCompatActivity() {

    /** Files handed to us by another app ("Open with" / share), consumed by the nav host. */
    private val pendingFiles = mutableStateOf<List<Uri>>(emptyList())

    /** Text another app shared, which becomes a new document: its title and the text. */
    private val pendingText = mutableStateOf<Pair<String?, String>?>(null)

    /** A launcher shortcut ("new_document", "new_sheet", "scan", "tools"), consumed by the nav host. */
    private val pendingShortcut = mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) {
            take(intent)
        }
        val container = (application as OfficeApp).container
        setContent {
            val settings by container.settings.settings.collectAsStateWithLifecycle(initialValue = container.settings.last)
            // Also followed while the app is away, so it comes back covered.
            val locked by container.lock.locked.collectAsState()
            val lockVersion by container.lock.version.collectAsState()
            // With the lock on, the recent-apps preview does not show the open file.
            if (Build.VERSION.SDK_INT >= 33) LaunchedEffect(lockVersion) { setRecentsScreenshotEnabled(!container.lock.enabled) }
            OfficeTheme(themeMode = settings.theme, accent = settings.accent) {
                Box(Modifier.fillMaxSize()) {
                    // The app stays composed under the lock, so open files keep their state.
                    Box(if (locked) Modifier.fillMaxSize().clearAndSetSemantics {} else Modifier.fillMaxSize()) {
                        AppNavHost(
                            container = container,
                            incomingFiles = pendingFiles.value,
                            onIncomingConsumed = { pendingFiles.value = emptyList() },
                            incomingText = pendingText.value,
                            onTextConsumed = { pendingText.value = null },
                            incomingShortcut = pendingShortcut.value,
                            onShortcutConsumed = { pendingShortcut.value = null },
                        )
                    }
                    if (locked) com.office.app.ui.lock.LockScreen(container.lock)
                }
            }
        }
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        SPen.normal(ev)
        PenWatch.tell(ev)
        return super.dispatchTouchEvent(ev)
    }

    override fun dispatchGenericMotionEvent(ev: MotionEvent): Boolean {
        PenWatch.tell(ev)
        return super.dispatchGenericMotionEvent(ev)
    }

    /** Set while a picker or another app we opened is in front, so coming back does not lock at once. */
    private var awayForResult = false

    @Deprecated("Deprecated in Java")
    @Suppress("DEPRECATION")
    override fun startActivityForResult(intent: Intent, requestCode: Int, options: Bundle?) {
        awayForResult = true
        try {
            super.startActivityForResult(intent, requestCode, options)
        } catch (e: ActivityNotFoundException) {
            awayForResult = false
            // Without a request the caller deals with it.
            if (requestCode < 0) throw e
            // No file picker or camera on this phone: whoever asked hears that nothing was chosen.
            toast(this, getString(R.string.error_no_app))
            window.decorView.post { activityResultRegistry.dispatchResult(requestCode, RESULT_CANCELED, null) }
        }
    }

    @Deprecated("Deprecated in Java")
    @Suppress("DEPRECATION")
    override fun startIntentSenderForResult(
        intent: android.content.IntentSender, requestCode: Int, fillInIntent: Intent?, flagsMask: Int, flagsValues: Int, extraFlags: Int, options: Bundle?,
    ) {
        awayForResult = true
        super.startIntentSenderForResult(intent, requestCode, fillInIntent, flagsMask, flagsValues, extraFlags, options)
    }

    override fun startActivity(intent: Intent, options: Bundle?) {
        awayForResult = true
        super.startActivity(intent, options)
    }

    override fun onStart() {
        super.onStart()
        val container = (application as OfficeApp).container
        container.lock.onForeground()
        container.deviceDocs.visible = true
        awayForResult = false
    }

    override fun onStop() {
        super.onStop()
        if (isChangingConfigurations) return
        val container = (application as OfficeApp).container
        container.lock.onBackground(awayForResult)
        container.deviceDocs.visible = false
    }

    override fun onDestroy() {
        super.onDestroy()
        // Open files keep their editors while the window lives (Home and back, rotation); not beyond it.
        if (isFinishing && !isChangingConfigurations) (application as OfficeApp).container.tabs.releaseEditors()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        take(intent)
    }

    private fun take(intent: Intent?) {
        // Started again from the list of recent apps: what it was started for back then has been done.
        if (intent == null || intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return
        val files = extractFiles(intent)
        if (files.isNotEmpty()) pendingFiles.value = files
        else if (intent.action == Intent.ACTION_SEND) {
            val text = intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()
            if (!text.isNullOrBlank()) pendingText.value = intent.getStringExtra(Intent.EXTRA_SUBJECT) to text
        }
        extractShortcut(intent)?.let { pendingShortcut.value = it }
    }

    private fun extractShortcut(intent: Intent?): String? =
        if (intent?.action == SHORTCUT_ACTION) intent.getStringExtra("target") else null

    private fun extractFiles(intent: Intent): List<Uri> = runCatching {
        when (intent.action) {
            Intent.ACTION_VIEW, Intent.ACTION_EDIT -> listOfNotNull(intent.data)
            Intent.ACTION_SEND -> listOfNotNull(IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java))
            Intent.ACTION_SEND_MULTIPLE -> IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
            else -> emptyList()
        }
    }.getOrDefault(emptyList()).filter { it.scheme == "content" || it.scheme == "file" }.distinct().take(20)

    companion object {
        const val SHORTCUT_ACTION = "com.office.app.action.SHORTCUT"
    }
}
