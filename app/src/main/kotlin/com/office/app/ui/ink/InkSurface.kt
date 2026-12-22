package com.office.app.ui.ink

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LifecycleResumeEffect

/**
 * The pages with everything that floats over them: the text being typed, the bar over a selection, the offer to
 * paste, the card of a tool, the menu of the pen's button. When the app is left, what the pen is doing is finished
 * first and then [onLeave] is called.
 */
@Composable
fun InkSurface(
    view: InkCanvasView,
    modifier: Modifier = Modifier,
    onLeave: () -> Unit = {},
    /** Opens the settings of pen and touch from the menu of the pen's button. */
    onPenSettings: (() -> Unit)? = null,
    overlay: @Composable BoxScope.() -> Unit = {},
) {
    val editor = view.editor
    val density = LocalDensity.current
    val desk = MaterialTheme.colorScheme.surfaceDim.toArgb()
    val accent = MaterialTheme.colorScheme.primary.toArgb()
    val covered = maxOf(WindowInsets.navigationBars.getBottom(density), WindowInsets.ime.getBottom(density)).toFloat()
    val leave by rememberUpdatedState(onLeave)
    DisposableEffect(view) {
        // The touch that ends typing does not start another text.
        var ended = false
        view.onTouched = { ended = editor.endTyping() }
        view.onText = { page, item, x, y -> if (item != null || !ended) editor.startTyping(page, item, x, y) }
        onDispose { view.onTouched = {}; view.onText = { _, _, _, _ -> }; view.closeCards() }
    }
    SideEffect {
        view.deskColor = desk
        view.accentColor = accent
        view.bottomSpace = covered
    }
    LifecycleResumeEffect(view) {
        onPauseOrDispose {
            view.finishNow()
            editor.endTyping()
            leave()
        }
    }
    BackHandler(enabled = editor.typing != null || editor.selection != null) { if (!editor.endTyping()) editor.clearSelection() }
    BackHandler(enabled = view.card != null || view.quick != null) { view.closeCards() }
    val focus = remember { FocusRequester() }
    val typing = editor.typing != null
    LaunchedEffect(typing) { if (!typing) runCatching { focus.requestFocus() } }
    Box(modifier.clipToBounds().focusRequester(focus).focusable().onKeyEvent { shortcut(it, editor, view) }) {
        AndroidView(factory = { view }, modifier = Modifier.fillMaxSize().testTag("ink_canvas"))
        InkTypingField(editor, view)
        InkSelectionBar(editor, view)
        InkPasteBubble(editor, view)
        overlay()
        InkCardOverPage(view)
        InkQuickMenu(view, onPenSettings)
    }
}

/** Puts what was copied in the middle of what can be seen. */
fun InkCanvasView.pasteHere() { middle()?.let { editor.paste(it.page, it.x, it.y) } }

/** The usual shortcuts of a keyboard next to a tablet. */
private fun shortcut(e: KeyEvent, editor: InkEditor, view: InkCanvasView): Boolean {
    if (e.type != KeyEventType.KeyDown || editor.typing != null || view.readOnly || view.busy) return false
    if (e.isCtrlPressed || e.isMetaPressed) {
        when (e.key) {
            Key.Z -> (if (e.isShiftPressed) editor.redo() else editor.undo())?.let(view::showPage)
            Key.Y -> editor.redo()?.let(view::showPage)
            Key.C -> editor.copySelection()
            Key.X -> editor.cutSelection()
            Key.V -> view.pasteHere()
            Key.D -> editor.duplicateSelection()
            Key.A -> editor.doc.pages.getOrNull(editor.currentPage)?.let { editor.selectAll(it.id) }
            else -> return false
        }
        return true
    }
    if (e.key == Key.Escape && view.closeCards()) return true
    if (editor.selection == null) return false
    when (e.key) {
        Key.Delete, Key.Backspace -> editor.deleteSelection()
        Key.Escape -> editor.clearSelection()
        else -> return false
    }
    return true
}
