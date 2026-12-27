package com.office.app.ui.ink

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.office.app.R
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.drop

// What the screens around an InkSurface have in common: those of notes and of PDFs that are written on.

private val sides: WindowInsets @Composable get() = WindowInsets.systemBars.union(WindowInsets.displayCutout).only(WindowInsetsSides.Horizontal)

/** The bar over the writing tools. It is lower than others, as every line of the page counts. */
@Composable
internal fun InkTopBar(view: InkCanvasView, content: @Composable RowScope.() -> Unit) {
    Surface(color = MaterialTheme.colorScheme.surfaceContainer, contentColor = MaterialTheme.colorScheme.onSurface) {
        // Whatever is tapped here has nothing to do with the card of a tool.
        val closing = Modifier.pointerInput(view) { awaitEachGesture { awaitFirstDown(pass = PointerEventPass.Initial); view.closeCards() } }
        Column(Modifier.palmSafe { view.penDown }.then(closing).windowInsetsPadding(WindowInsets.systemBars.union(WindowInsets.displayCutout).only(WindowInsetsSides.Top)).windowInsetsPadding(sides)) {
            Row(Modifier.fillMaxWidth().height(48.dp).padding(end = 2.dp), verticalAlignment = Alignment.CenterVertically, content = content)
        }
    }
}

/** Puts the writing tools beside whatever covers the edges of the screen. */
@Composable
internal fun BesideCutout(content: @Composable () -> Unit) = Box(Modifier.background(MaterialTheme.colorScheme.surfaceContainer).windowInsetsPadding(sides)) { content() }

@Composable
internal fun InkBarButton(icon: ImageVector, label: String, tag: String, enabled: Boolean = true, tint: Color = Color.Unspecified, onClick: () -> Unit) {
    IconButton(onClick = onClick, enabled = enabled, modifier = Modifier.size(42.dp).testTag(tag)) {
        if (tint == Color.Unspecified) Icon(icon, contentDescription = label, modifier = Modifier.size(22.dp))
        else Icon(icon, contentDescription = label, tint = tint, modifier = Modifier.size(22.dp))
    }
}

@Composable
internal fun InkUndoRedo(editor: InkEditor, view: InkCanvasView) {
    InkBarButton(Icons.AutoMirrored.Filled.Undo, stringResource(R.string.action_undo), "note_undo", enabled = editor.doc.canUndo || editor.typing != null) { editor.undo()?.let(view::showPage) }
    InkBarButton(Icons.AutoMirrored.Filled.Redo, stringResource(R.string.action_redo), "note_redo", enabled = editor.doc.canRedo) { editor.redo()?.let(view::showPage) }
}

/** The number of the page in view, on a small sheet; opens all pages. */
@Composable
internal fun InkPageButton(editor: InkEditor, onClick: () -> Unit) {
    val label = stringResource(R.string.pdf_pages)
    val number = editor.currentPage + 1
    Box(
        Modifier.size(42.dp).clip(CircleShape).clickable(role = Role.Button) { editor.endTyping(); editor.clearSelection(); onClick() }.semantics { contentDescription = "$label, $number" }.testTag("note_pages_button"),
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.widthIn(min = 22.dp).height(24.dp).border(1.75.dp, MaterialTheme.colorScheme.onSurfaceVariant, RoundedCornerShape(6.dp)).padding(horizontal = 4.dp), contentAlignment = Alignment.Center) {
            Text("$number", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
        }
    }
}

/** Shows for a moment which page came into view. */
@Composable
internal fun BoxScope.InkPageChip(editor: InkEditor) {
    var shown by remember { mutableStateOf(false) }
    LaunchedEffect(editor) {
        snapshotFlow { editor.currentPage }.drop(1).collectLatest { shown = true; delay(1300); shown = false }
    }
    AnimatedVisibility(shown, Modifier.align(Alignment.TopCenter).padding(top = 10.dp), enter = fadeIn(), exit = fadeOut()) {
        Surface(shape = CircleShape, color = MaterialTheme.colorScheme.inverseSurface.copy(alpha = 0.88f), contentColor = MaterialTheme.colorScheme.inverseOnSurface) {
            Text("${editor.currentPage + 1} / ${editor.doc.pages.size}", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp))
        }
    }
}

/** What the user has to know now: how pen and fingers work, that a page cannot be read, that nothing could be saved. */
@Composable
internal fun BoxScope.InkNotices(editor: InkEditor, saveFailed: Boolean) {
    val settings = editor.settings
    val prefs = settings.prefs
    val page = editor.doc.pages.getOrNull(editor.currentPage)?.id.orEmpty()
    // A pen came into use while the note was open: from now on fingers move the page.
    val seenBefore = remember { prefs.penSeen }
    var penTold by remember { mutableStateOf(seenBefore) }
    LaunchedEffect(prefs.penSeen) { if (prefs.penSeen && !penTold) { delay(5000); penTold = true } }
    Column(
        Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(16.dp).widthIn(max = 520.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp), horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (saveFailed) Notice(stringResource(R.string.note_save_failed), error = true)
        if (editor.doc.isUnreadable(page)) Notice(stringResource(R.string.note_page_unreadable), error = true)
        if (!prefs.hintSeen) Notice(stringResource(R.string.pen_hint)) { settings.update { copy(hintSeen = true) } }
        else if (prefs.penSeen && !penTold && prefs.fingerDraws == null) Notice(stringResource(R.string.pen_seen)) { penTold = true }
    }
}

@Composable
private fun Notice(text: String, error: Boolean = false, onDone: (() -> Unit)? = null) {
    val scheme = MaterialTheme.colorScheme
    Surface(
        shape = RoundedCornerShape(16.dp), color = if (error) scheme.errorContainer else scheme.surfaceContainerHigh, contentColor = if (error) scheme.onErrorContainer else scheme.onSurface,
        border = BorderStroke(1.dp, if (error) Color.Transparent else scheme.outline), shadowElevation = 6.dp,
    ) {
        Row(Modifier.padding(start = 16.dp, end = if (onDone == null) 16.dp else 6.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f, fill = false).padding(vertical = 6.dp))
            if (onDone != null) TextButton(onClick = onDone, modifier = Modifier.testTag("note_notice_ok")) { Text(stringResource(R.string.action_ok)) }
        }
    }
}

/** What fingers and the button on the pen do. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PenAndTouch(settings: InkSettings, onDismiss: () -> Unit) {
    val prefs = settings.prefs
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = MaterialTheme.colorScheme.background) {
        Column(Modifier.verticalScroll(rememberScrollState()).navigationBarsPadding().padding(start = 20.dp, end = 20.dp, bottom = 16.dp).testTag("pen_sheet"), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(stringResource(R.string.pen_settings), style = MaterialTheme.typography.headlineSmall)
            Text(stringResource(R.string.pen_palm_note), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            SwitchLine(stringResource(R.string.pen_guard), stringResource(R.string.pen_guard_desc), prefs.guardEdges, "pen_guard") { settings.update { copy(guardEdges = it) } }
            Heading(R.string.pen_finger)
            for (use in FingerUse.entries) {
                ChoiceLine(stringResource(use.title), stringResource(use.detail), prefs.fingerDraws == use.draws, "pen_finger_${use.name.lowercase()}") { settings.update { copy(fingerDraws = use.draws) } }
            }
            Heading(R.string.pen_button)
            SwitchLine(stringResource(R.string.pen_quick_menu), stringResource(R.string.pen_quick_menu_desc), prefs.quickMenu, "pen_quick_menu") { settings.update { copy(quickMenu = it) } }
            if (prefs.quickMenu) Text(stringResource(R.string.pen_quick_menu_note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(stringResource(R.string.pen_button_held), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 8.dp))
            for (does in PenButton.entries) {
                ChoiceLine(stringResource(does.title), null, prefs.button == does, "pen_button_${does.name.lowercase()}") { settings.update { copy(button = does) } }
            }
        }
    }
}

@Composable
private fun Heading(label: Int) {
    Text(stringResource(label), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 12.dp, bottom = 2.dp))
}
