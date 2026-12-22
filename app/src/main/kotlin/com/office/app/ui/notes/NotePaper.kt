package com.office.app.ui.notes

import androidx.annotation.StringRes
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.office.app.AppContainer
import com.office.app.R
import com.office.app.data.NoteStore
import com.office.app.ui.common.toast
import com.office.app.ui.design.IconTile
import com.office.app.ui.design.ListRow
import com.office.app.ui.design.PrimaryPillButton
import com.office.app.ui.design.CardGroup
import com.office.app.ui.design.SegmentedPills
import com.office.app.ui.ink.ColorDot
import com.office.app.ui.ink.InkIcons
import com.office.app.ui.ink.InkPage
import com.office.app.ui.ink.InkPainter
import com.office.app.ui.ink.PageSize
import com.office.core.ink.Paper
import com.office.core.ink.PaperStyle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import kotlin.math.abs

@get:StringRes
internal val PaperStyle.label: Int get() = when (this) {
    PaperStyle.BLANK -> R.string.tool_blank_page
    PaperStyle.RULED -> R.string.paper_ruled
    PaperStyle.GRID -> R.string.paper_grid
    PaperStyle.DOTS -> R.string.paper_dots
    PaperStyle.CORNELL -> R.string.paper_cornell
    PaperStyle.TODO -> R.string.paper_todo
    PaperStyle.MUSIC -> R.string.paper_music
}

/** A corner of a sheet, large enough to see its pattern. */
@Composable
private fun PaperPreview(paper: Paper, modifier: Modifier = Modifier) {
    val painter = remember { InkPainter { null } }
    Canvas(modifier.aspectRatio(PREVIEW_WIDTH / PREVIEW_HEIGHT)) {
        drawIntoCanvas {
            val c = it.nativeCanvas
            c.save()
            c.scale(size.width / PREVIEW_WIDTH, size.width / PREVIEW_WIDTH)
            painter.paper(c, InkPage("", PREVIEW_WIDTH, PREVIEW_HEIGHT, paper))
            c.restore()
        }
    }
}

private const val PREVIEW_WIDTH = 130f
private const val PREVIEW_HEIGHT = 172f

/** Pattern, colour and line spacing of a sheet. */
@Composable
internal fun PaperPicker(paper: Paper, onChange: (Paper) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            PaperStyle.entries.forEach { s ->
                val on = s == paper.style
                val shape = RoundedCornerShape(10.dp)
                Column(
                    Modifier.width(72.dp).clip(shape).selectable(selected = on, role = Role.RadioButton) { onChange(paper.copy(style = s)) }.testTag("paper_${s.name.lowercase()}"),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    PaperPreview(paper.copy(style = s), Modifier.fillMaxWidth().clip(shape).border(if (on) 2.5.dp else 1.dp, if (on) scheme.primary else scheme.outline, shape))
                    Text(
                        stringResource(s.label), style = MaterialTheme.typography.labelSmall, color = if (on) scheme.primary else scheme.onSurfaceVariant,
                        maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center, modifier = Modifier.padding(vertical = 5.dp),
                    )
                }
            }
        }
        Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Paper.COLORS.forEach { c -> ColorDot(c, c == paper.color, 44.dp) { onChange(paper.copy(color = c)) } }
        }
        if (paper.style != PaperStyle.BLANK) {
            val spacings = listOf(Paper.NARROW, Paper.MEDIUM, Paper.WIDE)
            Labelled(R.string.paper_spacing) {
                SegmentedPills(
                    listOf(stringResource(R.string.paper_narrow), stringResource(R.string.pdf_mark_medium), stringResource(R.string.paper_wide)),
                    selected = spacings.indices.minBy { abs(spacings[it] - paper.spacing) },
                    onSelect = { onChange(paper.copy(spacing = spacings[it])) },
                )
            }
        }
    }
}

@Composable
private fun Labelled(@StringRes label: Int, content: @Composable () -> Unit) {
    Column(Modifier.padding(horizontal = 20.dp)) {
        Text(stringResource(label), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(bottom = 6.dp))
        content()
    }
}

/** Chooses other paper for the page in view, or for all pages. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PaperSheet(page: InkPage, onDismiss: () -> Unit, onApply: (paper: Paper, all: Boolean) -> Unit) {
    var paper by remember { mutableStateOf(page.paper) }
    var all by remember { mutableStateOf(false) }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = MaterialTheme.colorScheme.background) {
        Column(Modifier.verticalScroll(rememberScrollState()).navigationBarsPadding().padding(bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Text(stringResource(R.string.note_paper), style = MaterialTheme.typography.headlineSmall, modifier = Modifier.padding(horizontal = 20.dp))
            PaperPicker(paper) { paper = it }
            SegmentedPills(
                listOf(stringResource(R.string.note_paper_this_page), stringResource(R.string.pdf_pages_all)), if (all) 1 else 0, onSelect = { all = it == 1 },
                modifier = Modifier.padding(horizontal = 20.dp), testTags = listOf("paper_this", "paper_all"),
            )
            PrimaryPillButton(stringResource(R.string.action_done), onClick = { onApply(paper, all) }, modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp).testTag("paper_apply"))
        }
    }
}

/** Starts a note: on paper of the user's choice, or on the pages of a PDF. The choice is there again next time. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NewNoteSheet(container: AppContainer, folder: String?, onDismiss: () -> Unit, onCreated: (String) -> Unit, onPdf: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val settings = container.ink
    val prefs = settings.prefs
    // A small sheet fills a phone without zooming; tablets show a whole A4 page.
    val size = prefs.pageSize ?: if (LocalConfiguration.current.smallestScreenWidthDp >= 600) PageSize.A4 else PageSize.A5
    var creating by remember { mutableStateOf(false) }
    fun create() {
        if (creating) return
        creating = true
        scope.launch {
            val (w, h) = if (prefs.landscape) size.height to size.width else size.width to size.height
            try {
                val note = container.notes.create("", listOf(InkPage(NoteStore.newId(), w, h, prefs.paper)), folder)
                withContext(Dispatchers.Main) { onCreated(note.id) }
            } catch (_: IOException) {
                creating = false
                toast(context, context.getString(R.string.note_save_failed))
            }
        }
    }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = MaterialTheme.colorScheme.background) {
        Column(Modifier.verticalScroll(rememberScrollState()).navigationBarsPadding().padding(bottom = 16.dp).testTag("new_note_sheet"), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Text(stringResource(R.string.notes_new), style = MaterialTheme.typography.headlineSmall, modifier = Modifier.padding(horizontal = 20.dp))
            PaperPicker(prefs.paper) { p -> settings.update { copy(paper = p) } }
            Labelled(R.string.tool_page_size) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SegmentedPills(PageSize.entries.map { it.label }, size.ordinal, onSelect = { i -> settings.update { copy(pageSize = PageSize.entries[i]) } })
                    SegmentedPills(
                        listOf(stringResource(R.string.paper_portrait), stringResource(R.string.paper_landscape)), if (prefs.landscape) 1 else 0,
                        onSelect = { i -> settings.update { copy(landscape = i == 1) } },
                    )
                }
            }
            PrimaryPillButton(stringResource(R.string.paper_create), onClick = ::create, enabled = !creating, modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp).testTag("note_create"))
            CardGroup {
                ListRow(
                    stringResource(R.string.notes_on_pdf), subtitle = stringResource(R.string.notes_on_pdf_desc), leading = { IconTile(NoteIcons.OnPdf) }, onClick = onPdf,
                    modifier = Modifier.testTag("note_from_pdf"),
                )
            }
        }
    }
}

/** What the sizes are called on paper packs, in every language. */
private val PageSize.label: String get() = when (this) {
    PageSize.A4 -> "A4"
    PageSize.A5 -> "A5"
    PageSize.LETTER -> "Letter"
}

/** Asks for the name of a note or a folder. A note may go without one. */
@Composable
internal fun NoteNameDialog(title: String, initial: String, needed: Boolean, onDismiss: () -> Unit, onConfirm: (String) -> Unit) {
    var name by remember { mutableStateOf(TextFieldValue(initial, TextRange(0, initial.length))) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(
                name, onValueChange = { name = it.copy(text = it.text.replace('\n', ' ').take(120)) }, singleLine = true,
                placeholder = if (needed) null else { { Text(stringResource(R.string.untitled)) } },
                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                modifier = Modifier.focusRequester(focus).testTag("note_name_field"),
            )
        },
        confirmButton = { TextButton(onClick = { onConfirm(name.text.trim()) }, enabled = !needed || name.text.isNotBlank(), modifier = Modifier.testTag("note_name_ok")) { Text(stringResource(R.string.action_ok)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}
