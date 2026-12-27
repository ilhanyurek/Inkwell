package com.office.app.ui.ink

import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.office.app.R
import com.office.app.ui.common.toast
import com.office.app.ui.lock.findActivity
import kotlinx.coroutines.delay

/** How long Back waits for the second time. */
internal const val BACK_AGAIN_MS = 3_000L

/**
 * Keeps the hand that rests on the screen from leaving the page while the pens are out. The navigation buttons are
 * hidden: the first swipe from the edge only shows them, for a moment, and the second one, or a tap, uses them.
 * Android has the same rule for its gestures. Back is asked for twice then.
 *
 * It has to come before everything else on the screen that Back closes, so that those go first.
 */
@Composable
internal fun StrayTouchGuard(canvas: InkCanvasView, on: Boolean) {
    SideEffect { canvas.guardEdges = on }
    val context = LocalContext.current
    val view = LocalView.current
    val window = remember(context) { context.findActivity()?.window }
    val bars = remember(window, view) { window?.let { WindowCompat.getInsetsController(it, view) } }
    DisposableEffect(on, bars) {
        if (!on || bars == null) return@DisposableEffect onDispose {}
        bars.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        bars.hide(WindowInsetsCompat.Type.navigationBars())
        onDispose {
            bars.show(WindowInsetsCompat.Type.navigationBars())
            bars.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_DEFAULT
        }
    }
    // Dialogs and menus have windows of their own, which bring the buttons back.
    val focused = LocalWindowInfo.current.isWindowFocused
    LaunchedEffect(on, focused, bars) { if (on && focused) bars?.hide(WindowInsetsCompat.Type.navigationBars()) }

    var asked by remember { mutableStateOf(false) }
    LaunchedEffect(asked) { if (asked) { delay(BACK_AGAIN_MS); asked = false } }
    val back = remember(context) {
        object : OnBackPressedCallback(false) {
            override fun handleOnBackPressed() {
                // At once: the second time may come before the screen is drawn again.
                isEnabled = false
                asked = true
                toast(context, context.getString(R.string.pen_back_again))
            }
        }
    }
    SideEffect { back.isEnabled = on && !asked }
    val dispatcher = LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher
    val owner = LocalLifecycleOwner.current
    DisposableEffect(dispatcher, owner, back) {
        dispatcher?.addCallback(owner, back)
        onDispose { back.remove() }
    }
}
