package com.office.app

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
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.runtime.mutableStateOf
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.office.app.data.Settings
import com.office.app.ui.AppNavHost
import com.office.app.ui.ink.PenWatch
import com.office.app.ui.ink.SPen
import com.office.app.ui.theme.OfficeTheme

class MainActivity : AppCompatActivity() {

    /** A file handed to us by another app ("Open with" / share), consumed by the nav host. */
    private val pendingUri = mutableStateOf<Uri?>(null)

    /** A launcher shortcut ("new_document", "new_sheet", "scan", "tools"), consumed by the nav host. */
    private val pendingShortcut = mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) {
            pendingUri.value = extractUri(intent)
            pendingShortcut.value = extractShortcut(intent)
        }
        val container = (application as OfficeApp).container
        setContent {
            val settings by container.settings.settings.collectAsStateWithLifecycle(initialValue = Settings())
            val locked by container.lock.locked.collectAsStateWithLifecycle()
            OfficeTheme(themeMode = settings.theme, accent = settings.accent) {
                Box(Modifier.fillMaxSize()) {
                    // The app stays composed under the lock, so open files keep their state.
                    Box(if (locked) Modifier.fillMaxSize().clearAndSetSemantics {} else Modifier.fillMaxSize()) {
                        AppNavHost(
                            container = container,
                            incomingUri = pendingUri.value,
                            onIncomingConsumed = { pendingUri.value = null },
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
        super.startActivityForResult(intent, requestCode, options)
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
        val lock = (application as OfficeApp).container.lock
        lock.onForeground()
        awayForResult = false
        // With the lock on, the recent-apps preview does not show the open file.
        if (Build.VERSION.SDK_INT >= 33) setRecentsScreenshotEnabled(!lock.enabled)
    }

    override fun onStop() {
        super.onStop()
        if (!isChangingConfigurations) (application as OfficeApp).container.lock.onBackground(awayForResult)
    }

    override fun onDestroy() {
        super.onDestroy()
        // Open files keep their editors while the window lives (Home and back, rotation); not beyond it.
        if (isFinishing && !isChangingConfigurations) (application as OfficeApp).container.tabs.releaseEditors()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        extractUri(intent)?.let { pendingUri.value = it }
        extractShortcut(intent)?.let { pendingShortcut.value = it }
    }

    private fun extractShortcut(intent: Intent?): String? =
        if (intent?.action == SHORTCUT_ACTION) intent.getStringExtra("target") else null

    private fun extractUri(intent: Intent?): Uri? = when (intent?.action) {
        Intent.ACTION_VIEW, Intent.ACTION_EDIT -> intent.data
        Intent.ACTION_SEND -> if (Build.VERSION.SDK_INT >= 33) {
            intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(Intent.EXTRA_STREAM)
        }
        else -> null
    }

    companion object {
        const val SHORTCUT_ACTION = "com.office.app.action.SHORTCUT"
    }
}
