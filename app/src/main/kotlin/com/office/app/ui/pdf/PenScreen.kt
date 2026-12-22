package com.office.app.ui.pdf

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Save
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.office.app.R
import com.office.app.ui.ink.BesideCutout
import com.office.app.ui.ink.InkBarButton
import com.office.app.ui.ink.InkCanvasView
import com.office.app.ui.ink.InkNotices
import com.office.app.ui.ink.InkPageButton
import com.office.app.ui.ink.InkPageChip
import com.office.app.ui.ink.InkSurface
import com.office.app.ui.ink.InkTool
import com.office.app.ui.ink.InkTools
import com.office.app.ui.ink.InkTopBar
import com.office.app.ui.ink.InkUndoRedo
import com.office.app.ui.ink.PenAndTouch
import com.office.app.ui.ink.pasteHere
import com.office.core.ink.Paper

/** The tools for writing on a PDF. Text has a tool of its own among the annotations. */
internal val PDF_PENS = InkTool.entries - InkTool.TEXT

/** The pages of a PDF with the pens over them, instead of the reader. */
@Composable
internal fun PenScreen(
    name: String,
    pen: PdfPen,
    view: InkCanvasView,
    busy: Boolean,
    /** There is something to save. */
    dirty: Boolean,
    onDone: () -> Unit,
    onSave: () -> Unit,
    onSaveAs: () -> Unit,
    onPages: () -> Unit,
    onGoTo: () -> Unit,
    /** The screen is left, or the app. */
    onLeave: () -> Unit,
) {
    val editor = pen.editor
    val page = editor.doc.pages.getOrNull(editor.currentPage)?.id.orEmpty()
    var penOpen by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceDim).testTag("pdf_pen_screen")) {
        InkTopBar(view) {
            IconButton(onClick = onDone, modifier = Modifier.padding(start = 4.dp).size(44.dp).testTag("pdf_pen_done")) {
                Icon(Icons.Rounded.Check, stringResource(R.string.action_done), tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(26.dp))
            }
            Text(name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).padding(horizontal = 6.dp))
            InkPageButton(editor, onPages)
            InkUndoRedo(editor, view)
            if (dirty) InkBarButton(Icons.Outlined.Save, stringResource(R.string.action_save), "pdf_pen_save", enabled = !busy, onClick = onSave)
            Box {
                var menu by remember { mutableStateOf(false) }
                InkBarButton(Icons.Rounded.MoreVert, stringResource(R.string.action_more), "pdf_pen_menu") { menu = true }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(text = { Text(stringResource(R.string.pdf_go_to_page)) }, onClick = { menu = false; onGoTo() })
                    DropdownMenuItem(text = { Text(stringResource(R.string.action_save_as)) }, onClick = { menu = false; onSaveAs() })
                    HorizontalDivider()
                    DropdownMenuItem(text = { Text(stringResource(R.string.pen_settings)) }, onClick = { menu = false; penOpen = true }, modifier = Modifier.testTag("note_menu_pen"))
                }
            }
        }
        BesideCutout {
            InkTools(
                editor, penDown = { view.penDown }, paper = Paper.WHITE, tools = PDF_PENS,
                onPaste = view::pasteHere, onSelectAll = { editor.selectAll(page) }, onClearPage = { editor.clearPage(page) },
            )
        }
        InkSurface(view, Modifier.weight(1f).fillMaxWidth(), onLeave = onLeave) {
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            InkPageChip(editor)
            InkNotices(editor, pen.failed)
        }
    }
    if (penOpen) PenAndTouch(editor.settings) { penOpen = false }
}
