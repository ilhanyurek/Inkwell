package com.office.app.ui.sheet

import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.office.app.AppContainer
import com.office.app.R
import com.office.app.data.Draft
import com.office.app.data.DraftAutosaver
import com.office.app.data.DraftStore
import com.office.app.data.FileInfo
import com.office.app.export.PdfExporter
import com.office.app.export.SheetColors
import com.office.app.export.SheetPainter
import com.office.app.export.SheetScale
import com.office.app.ui.common.startLoading
import com.office.core.FileKind
import com.office.core.csv.Csv
import com.office.core.doc.EncryptedFileException
import com.office.core.formula.FormulaEngine
import com.office.core.formula.FormulaParser
import com.office.core.formula.FormulaRefs
import com.office.core.formula.FunctionNames
import com.office.core.formula.MAX_COLS
import com.office.core.formula.MAX_ROWS
import com.office.core.formula.SheetNames
import com.office.core.odf.Odf
import com.office.core.odf.OdsReader
import com.office.core.odf.OdsWriter
import com.office.core.odf.OfficeReaders
import com.office.core.sheet.CellArea
import com.office.core.sheet.CellInput
import com.office.core.sheet.CellRef
import com.office.core.sheet.CellStyle
import com.office.core.sheet.ChartRef
import com.office.core.sheet.ChartSpec
import com.office.core.sheet.NumberFormat
import com.office.core.sheet.Sheet
import com.office.core.sheet.StructureEdit
import com.office.core.sheet.Value
import com.office.core.sheet.Workbook
import com.office.core.text.TextFormat
import com.office.core.xlsx.XlsxReader
import com.office.core.xlsx.XlsxWriter
import com.office.core.zip.ZipPackage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Locale

/** The active cell [focus], where typing goes, and the cells that commands work on. */
data class Selection(val focus: CellRef, val area: CellArea, val whole: Whole? = null, private val single: Boolean = area.isCell) {

    enum class Whole { ROWS, COLUMNS }

    val top get() = area.top
    val bottom get() = area.bottom
    val left get() = area.left
    val right get() = area.right
    val isSingle get() = whole == null && single
    operator fun contains(ref: CellRef) = ref in area

    fun label() = when {
        whole == Whole.ROWS -> "${top + 1}:${bottom + 1}"
        whole == Whole.COLUMNS -> "${CellRef.columnName(left)}:${CellRef.columnName(right)}"
        isSingle -> focus.toString()
        else -> area.toString()
    }

    companion object {
        fun single(ref: CellRef) = Selection(ref, CellArea(ref.row, ref.col, ref.row, ref.col))
    }
}

/** Cells that were copied here, with their formulas and looks. Other files opened in Inkwell can take them too. */
private class CopiedCells(val workbook: Workbook, val sheet: Sheet, val area: CellArea, val cut: Boolean, /** What other apps get. */ val text: String)

class SheetEditorViewModel(
    private val container: AppContainer,
    initialUri: Uri?,
    info: FileInfo?,
    val kind: FileKind,
    draftKey: String? = null,
) : ViewModel() {

    sealed interface LoadState {
        data object Loading : LoadState
        data object Ready : LoadState
        data class Failed(val message: String?) : LoadState
    }

    var loadState by mutableStateOf<LoadState>(if (initialUri == null) LoadState.Ready else LoadState.Loading)
        private set
    var uri by mutableStateOf(initialUri)
        private set
    var fileName by mutableStateOf(info?.name)
        private set

    val locale: Locale = Locale.getDefault()

    var workbook = Workbook.empty().also { it.asWritten = kind == FileKind.CSV }
        private set
    var engine = FormulaEngine(workbook, locale)
        private set

    /** How a CSV file was written; it is saved the same way. */
    private var layout = Csv.Layout(if (FunctionNames.decimalComma(locale)) ';' else ',')

    /** Bumped on every mutation so the grid recomposes (the workbook itself is mutable). */
    var revision by mutableIntStateOf(0)
        private set

    /** Bumped when rows, columns or sheets are others than before, or shown and hidden ones. */
    var structure by mutableIntStateOf(0)
        private set
    var activeSheetIndex by mutableIntStateOf(0)
        private set
    var selection by mutableStateOf(Selection.single(CellRef(0, 0)))
        private set
    var editText by mutableStateOf(TextFieldValue(""))
        private set
    var editing by mutableStateOf(false)
        private set
    var dirty by mutableStateOf(false)
        private set
    var saving by mutableStateOf(false)
        private set
    var canUndo by mutableStateOf(false)
        private set
    var canRedo by mutableStateOf(false)
        private set

    /** The workbook before a change; it shares whatever did not change with the ones after it. */
    private class Step(val workbook: Workbook, val selection: Selection, val cells: Int)

    private val undoStack = ArrayDeque<Step>()
    private val redoStack = ArrayDeque<Step>()

    val sheets: List<Sheet> get() = workbook.sheets
    val sheet: Sheet get() = workbook.sheets[activeSheetIndex.coerceIn(0, workbook.sheets.lastIndex)]
    val isCsv get() = kind == FileKind.CSV

    /** The sheet is a chart that takes a whole page and has no cells. */
    val isChartSheet: Boolean get() = sheet.source?.isGrid == false

    /** The file is an Excel 97-2003 (.xls) workbook. It is never overwritten: saving writes an .xlsx copy. */
    var isLegacy by mutableStateOf(info?.name?.substringAfterLast('.', "")?.lowercase() == "xls")
        private set

    /** The .xls file this editor was opened with, which saving must not overwrite. */
    private val initialLegacyUri: Uri? = initialUri

    /** The workbook is an OpenDocument spreadsheet (.ods); it is saved in the same format. */
    var isOdf by mutableStateOf(info?.name?.substringAfterLast('.', "")?.lowercase() == "ods")
        private set

    val autosaver = DraftAutosaver(
        scope = container.appScope,
        store = container.drafts,
        settings = container.settings,
        key = draftKey ?: initialUri?.let(DraftStore::keyFor) ?: DraftStore.newKey(),
        describe = { Triple(uri, fileName ?: "Untitled.${kind.primaryExtension}", kind) },
        writeDraft = { f -> f.writeBytes(serialize(kind)) },
        saveToFile = {
            val target = uri
            if (target == null || isLegacy || container.files.needsNewPlace(target)) false
            else {
                val version = withContext(Dispatchers.Main) { changes }
                container.files.writeBytes(target, serialize(kind))
                withContext(Dispatchers.Main) { if (version == changes) { dirty = false; true } else false }
            }
        },
    )

    var recoverableDraft by mutableStateOf<Draft?>(null)
        private set

    init {
        when {
            initialUri != null -> load(initialUri)
            draftKey != null && container.drafts.get(draftKey) != null -> restore(container.drafts.get(draftKey)!!)
            else -> loadEditTextForSelection()
        }
    }

    /** The package an XLSX or ODS file was read from; saving writes into it so charts and other parts survive. */
    private var originalPackage: ZipPackage? = null

    private class Opened(val workbook: Workbook, val pkg: ZipPackage?, val legacy: Boolean, val odf: Boolean, val layout: Csv.Layout?)

    private fun parse(bytes: ByteArray): Opened = when {
        kind == FileKind.CSV -> {
            val parsed = Csv.parse(bytes)
            Opened(Csv.toWorkbook(parsed, SheetNames.clean(fileName?.substringBeforeLast('.').orEmpty()).ifEmpty { "Sheet1" }), null, legacy = false, odf = false, parsed.layout)
        }
        OfficeReaders.isLegacy(bytes) -> Opened(OfficeReaders.workbook(bytes), null, legacy = true, odf = false, null)
        else -> {
            val pkg = ZipPackage.read(ByteArrayInputStream(bytes))
            val odf = Odf.isOdf(pkg)
            Opened(if (odf) OdsReader.read(pkg) else XlsxReader.read(pkg), pkg, legacy = false, odf, null)
        }
    }

    private fun apply(file: Opened) {
        workbook = file.workbook
        originalPackage = file.pkg
        file.layout?.let { layout = it }
        isOdf = file.odf
        isLegacy = file.legacy
        engine = FormulaEngine(workbook, locale)
        undoStack.clear(); redoStack.clear(); canUndo = false; canRedo = false
        filter = null
        activeSheetIndex = workbook.active.coerceIn(0, workbook.sheets.lastIndex)
        selection = Selection.single(CellRef(0, 0))
        loadEditTextForSelection()
        structure++
        revision++
    }

    private fun load(uri: Uri) {
        startLoading {
            runCatching {
                val bytes = container.files.readBytes(uri)
                withContext(Dispatchers.Default) { parse(bytes) }
            }.onSuccess {
                apply(it)
                recoverableDraft = container.drafts.get(autosaver.key)
                loadState = LoadState.Ready
            }.onFailure { loadState = LoadState.Failed(if (it is EncryptedFileException) container.appContext.getString(R.string.error_password_legacy) else it.message) }
        }
    }

    fun restoreDraft() {
        recoverableDraft?.let { restore(it) }
    }

    private fun restore(draft: Draft) {
        startLoading {
            loadState = LoadState.Loading
            // The draft of an .xls file is an .xlsx one, but the file itself still must not be written to.
            val legacy = isLegacy
            runCatching { withContext(Dispatchers.IO) { parse(draft.file.readBytes()) } }.onSuccess {
                apply(it)
                isLegacy = legacy
                dirty = true
                changes++
                // New sheets from a template keep the template's name.
                if (fileName == null) fileName = draft.name.takeIf { draft.uri != null || !it.startsWith("Untitled.") }
                recoverableDraft = null
                loadState = LoadState.Ready
            }.onFailure {
                // The draft stays where it is; a file that is open already stays open.
                loadState = if (uri == null) LoadState.Failed(it.message) else LoadState.Ready
            }
        }
    }

    fun discardDraft() {
        recoverableDraft = null
        autosaver.discard()
    }

    fun flushDraft() {
        container.appScope.launch { autosaver.flush() }
    }

    /** Counts changes, so that one made while the file is being written is not taken for a saved one. */
    private var changes = 0

    private fun markDirty() {
        changes++
        dirty = true
        autosaver.changed()
    }

    override fun onCleared() {
        flushDraft()
    }

    // --- reading ------------------------------------------------------------------------

    fun display(ref: CellRef): Value = engine.value(sheet, ref)

    /** The text shown in a cell: numbers go through the cell's number format. */
    fun displayText(ref: CellRef): String = engine.shown(sheet, ref)

    fun number(n: Double): String = NumberFormat.format(n, null, locale)

    /** What the formula bar shows: dates and percentages as typed rather than as raw numbers. */
    private fun editableRaw(ref: CellRef): String {
        val raw = sheet[ref]
        if (raw.isEmpty()) return ""
        if (isCsv && !(raw.length > 1 && raw[0] == '=')) return raw.removePrefix("'")
        return CellInput.show(raw, sheet.style(ref).numFmt, locale, workbook.dateOffset)
    }

    /** Style shared by the selection's focused cell, for the format panel. */
    val focusStyle: CellStyle get() = sheet.style(selection.focus)

    /** The selected cells without the endless empty rest of whole rows and columns. */
    private fun usedArea(): CellArea = selection.let { s ->
        when (s.whole) {
            Selection.Whole.ROWS -> CellArea(s.top, 0, s.bottom, maxOf(sheet.usedMaxCol, 0))
            Selection.Whole.COLUMNS -> CellArea(0, s.left, maxOf(sheet.usedMaxRow, 0), s.right)
            null -> s.area
        }
    }

    /** Applies [transform] to the style of every cell in the selection. */
    fun applyStyle(transform: (CellStyle) -> CellStyle) {
        val s = usedArea()
        val lastRow = if (s.rows > 2000) minOf(s.bottom, maxOf(sheet.usedMaxRow, s.top)) else s.bottom
        val lastCol = if (s.cols > 200) minOf(s.right, maxOf(sheet.usedMaxCol, s.left)) else s.right
        mutate { sheet ->
            val made = HashMap<CellStyle, CellStyle>()
            for (r in s.top..lastRow) for (c in s.left..lastCol) {
                val ref = CellRef(r, c)
                sheet.setStyle(ref, sheet.style(ref).let { old -> made.getOrPut(old) { transform(old) } })
            }
        }
    }

    fun raw(ref: CellRef): String = sheet[ref]

    data class Stats(val sum: Double, val count: Int, val numeric: Int) {
        val average get() = if (numeric == 0) 0.0 else sum / numeric
    }

    /** Sum and count of the selected cells; null when there is nothing to add up or far too much. */
    fun selectionStats(): Stats? {
        val s = selection
        if (s.isSingle || isChartSheet) return null
        val rows = s.top..minOf(s.bottom, sheet.maxRow)
        val cols = s.left..minOf(s.right, sheet.maxCol)
        if (rows.isEmpty() || cols.isEmpty() || rows.count().toLong() * cols.count() > 300_000) return null
        val hidden = hiddenByFilter()
        var sum = 0.0
        var count = 0
        var numeric = 0
        for (r in rows) if (r !in hidden) for (c in cols) {
            when (val v = display(CellRef(r, c))) {
                is Value.Num -> { sum += v.v; numeric++; count++ }
                Value.Empty -> {}
                else -> count++
            }
        }
        return if (count == 0) null else Stats(sum, count, numeric)
    }

    // --- selection & editing ---------------------------------------------------------------

    /** The reference that was put into the formula by tapping a cell; the next tap replaces it. */
    private var picked: IntRange? = null
    private var pickedFrom: CellRef? = null

    /** Whether a tap on a cell puts its address into the formula rather than ending the input. */
    private fun picksReference(): Boolean {
        val t = editText.text
        if (!editing || !t.startsWith("=")) return false
        val caret = editText.selection.min
        if (picked?.let { it.last + 1 == caret } == true) return true
        val before = t.substring(0, caret).trimEnd().lastOrNull() ?: return false
        return before in "=(+-*/^&<>,;:{"
    }

    private fun insertReference(ref: String) {
        val t = editText
        val old = picked?.takeIf { it.last + 1 == t.selection.min && it.last < t.text.length }
        val start = old?.first ?: t.selection.min
        val end = if (old != null) old.last + 1 else t.selection.max
        editText = TextFieldValue(t.text.substring(0, start) + ref + t.text.substring(end), TextRange(start + ref.length))
        picked = start until start + ref.length
    }

    /** The cells from [a] to [b], with every group of merged cells that is touched taken in whole. */
    private fun span(a: CellRef, b: CellRef): CellArea {
        var area = CellArea(minOf(a.row, b.row), minOf(a.col, b.col), maxOf(a.row, b.row), maxOf(a.col, b.col))
        val merged = sheet.merged
        if (merged.size > 5000) return area
        while (true) {
            val more = merged.firstOrNull { m -> m.overlaps(area) && (m.top < area.top || m.left < area.left || m.bottom > area.bottom || m.right > area.right) } ?: return area
            area = CellArea(minOf(area.top, more.top), minOf(area.left, more.left), maxOf(area.bottom, more.bottom), maxOf(area.right, more.right))
        }
    }

    private fun select(focus: CellRef, other: CellRef = focus) {
        val home = sheet.mergedAt(focus)?.let { CellRef(it.top, it.left) } ?: focus
        selection = Selection(home, span(focus, other), single = focus == other)
        loadEditTextForSelection()
    }

    fun tapCell(ref: CellRef) {
        if (isChartSheet) return
        if (picksReference()) {
            pickedFrom = ref
            insertReference(ref.toString())
            return
        }
        if (editing) commitEdit(move = false)
        select(ref)
    }

    /** Takes the cells between the active one and [ref] in; in a formula the reference becomes a range. */
    fun extendSelection(ref: CellRef) {
        if (isChartSheet) return
        val from = pickedFrom
        if (editing && picked != null && from != null) {
            insertReference(if (from == ref) ref.toString() else span(from, ref).toString())
            return
        }
        if (editing) commitEdit(move = false)
        when (selection.whole) {
            Selection.Whole.ROWS -> selection = Selection(selection.focus, CellArea(minOf(selection.focus.row, ref.row), 0, maxOf(selection.focus.row, ref.row), MAX_COLS - 1), Selection.Whole.ROWS)
            Selection.Whole.COLUMNS -> selection = Selection(selection.focus, CellArea(0, minOf(selection.focus.col, ref.col), MAX_ROWS - 1, maxOf(selection.focus.col, ref.col)), Selection.Whole.COLUMNS)
            null -> selection = Selection(selection.focus, span(selection.focus, ref), single = selection.focus == ref)
        }
    }

    fun selectColumn(col: Int) {
        if (picksReference()) { insertReference(CellRef.columnName(col).let { "$it:$it" }); pickedFrom = null; return }
        if (editing) commitEdit(move = false)
        selection = Selection(CellRef(0, col), CellArea(0, col, MAX_ROWS - 1, col), Selection.Whole.COLUMNS)
        loadEditTextForSelection()
    }

    fun selectRow(row: Int) {
        if (picksReference()) { insertReference("${row + 1}:${row + 1}"); pickedFrom = null; return }
        if (editing) commitEdit(move = false)
        selection = Selection(CellRef(row, 0), CellArea(row, 0, row, MAX_COLS - 1), Selection.Whole.ROWS)
        loadEditTextForSelection()
    }

    fun selectAll() {
        if (editing) commitEdit(move = false)
        selection = Selection(selection.focus, CellArea(0, 0, maxOf(sheet.maxRow, 0), maxOf(sheet.maxCol, 0)), single = false)
        loadEditTextForSelection()
    }

    fun insertFunction(name: String) {
        val t = editText
        val prefix = if (t.text.isEmpty() || !editing && !t.text.startsWith("=")) "=" else ""
        val base = if (prefix.isEmpty()) t else TextFieldValue("")
        val insert = "$prefix$name()"
        val start = base.selection.min
        val newText = base.text.substring(0, start) + insert + base.text.substring(base.selection.max)
        editText = TextFieldValue(newText, TextRange(start + insert.length - 1))
        picked = null
        editing = true
    }

    private fun loadEditTextForSelection() {
        val raw = editableRaw(selection.focus)
        editText = TextFieldValue(raw, TextRange(raw.length))
        picked = null
        pickedFrom = null
    }

    fun onEditChange(value: TextFieldValue) {
        if (value.text != editText.text) { picked = null; pickedFrom = null }
        editText = value
        editing = true
    }

    fun beginEditing() {
        if (!isChartSheet) editing = true
    }

    fun cancelEdit() {
        editing = false
        loadEditTextForSelection()
    }

    /** Puts what was typed into a cell. */
    private fun enter(sheet: Sheet, ref: CellRef, text: String) {
        if (isCsv && !(text.length > 1 && text.startsWith("="))) {
            sheet[ref] = Csv.cell(text, workbook.commaGroups)
            return
        }
        val typed = CellInput.read(text, sheet.style(ref).numFmt, locale, workbook.dateOffset)
        sheet[ref] = closed(typed.raw)
        // Typed dates, percentages and amounts become numbers with a matching format.
        if (typed.format != null && !isCsv) {
            val style = sheet.style(ref)
            if (style.numFmt == null || style.numFmt.equals("General", ignoreCase = true)) sheet.setStyle(ref, style.copy(numFmt = typed.format))
        }
    }

    /** Adds the brackets that were left out at the end of a formula. */
    private fun closed(raw: String): String {
        if (raw.length < 2 || raw[0] != '=' || FormulaParser.isValid(raw.substring(1))) return raw
        for (n in 1..5) (raw + ")".repeat(n)).let { if (FormulaParser.isValid(it.substring(1))) return it }
        return raw
    }

    /** Writes the formula bar into the focused cell; optionally moves down like Enter in Excel. */
    fun commitEdit(move: Boolean = true, across: Boolean = false) {
        val ref = selection.focus
        val text = editText.text.trimEnd('\n')
        editing = false
        if (text != editableRaw(ref)) mutate(ref) { enter(it, ref, text) }
        if (move) {
            val hidden = hiddenByFilter()
            val merged = sheet.mergedAt(ref)
            var row = ref.row
            var col = ref.col
            if (across) {
                col = (merged?.right ?: col) + 1
                while (col < MAX_COLS - 1 && sheet.isColumnHidden(col)) col++
            } else {
                row = (merged?.bottom ?: row) + 1
                while (row < MAX_ROWS - 1 && (row in hidden || sheet.isRowHidden(row))) row++
            }
            select(CellRef(row.coerceAtMost(MAX_ROWS - 1), col.coerceAtMost(MAX_COLS - 1)))
        } else loadEditTextForSelection()
    }

    // --- mutations -----------------------------------------------------------------------------

    /** Undo steps may take an eighth of the memory; a cell needs about 64 bytes. */
    private val undoCells = (Runtime.getRuntime().maxMemory() / 8 / 64).coerceAtMost(4_000_000).toInt()

    private fun remember() {
        undoStack.addLast(step())
        var cells = undoStack.sumOf { it.cells.toLong() }
        while (undoStack.size > 1 && (undoStack.size > 200 || cells > undoCells)) cells -= undoStack.removeFirst().cells
        redoStack.clear()
    }

    private fun step() = Step(workbook.snapshot(), selection, workbook.sheets.sumOf { it.ownCells() })

    /** Changes the open sheet. [entered] is the cell a formula was typed into. */
    private inline fun mutate(entered: CellRef? = null, block: (Sheet) -> Unit) {
        remember()
        val target = workbook.writable(activeSheetIndex)
        block(target)
        engine.invalidate()
        if (entered != null) engine.arrange(target, entered) else engine.arrange()
        changed()
    }

    private fun changed() {
        markDirty()
        canUndo = undoStack.isNotEmpty()
        canRedo = redoStack.isNotEmpty()
        revision++
        if (!editing) loadEditTextForSelection()
    }

    /** Changes rows, columns or sheets; formulas everywhere follow. */
    private inline fun restructure(block: () -> Unit) {
        if (editing) commitEdit(move = false)
        remember()
        block()
        engine = FormulaEngine(workbook, locale)
        engine.arrange()
        structure++
        changed()
    }

    private fun go(from: ArrayDeque<Step>, to: ArrayDeque<Step>) {
        if (editing) cancelEdit()
        val s = from.removeLastOrNull() ?: return
        to.addLast(step())
        workbook = s.workbook
        engine = FormulaEngine(workbook, locale)
        val old = filter
        if (old != null && workbook.sheets.none { it.id == old.sheet }) filter = null
        activeSheetIndex = workbook.active.coerceIn(0, workbook.sheets.lastIndex)
        selection = s.selection
        structure++
        changed()
    }

    fun undo() = go(undoStack, redoStack)

    fun redo() = go(redoStack, undoStack)

    fun clearSelection() {
        val area = usedArea()
        mutate { sheet -> clear(sheet, area) }
    }

    private fun clear(sheet: Sheet, area: CellArea) {
        for (ref in sheet.cells.inRows(area.top, area.bottom).map { it.key }.filter { it in area }.toList()) sheet[ref] = ""
    }

    private fun insert(rows: Boolean, before: Boolean) {
        val s = selection
        val at = if (rows) (if (before) s.top else s.bottom + 1) else if (before) s.left else s.right + 1
        val like = if (rows) (if (before) s.top else s.bottom) else if (before) s.left else s.right
        if (at >= (if (rows) MAX_ROWS else MAX_COLS)) return
        restructure {
            follow(StructureEdit(rows, at, 1))
            workbook.restructure(activeSheetIndex, rows, at, 1, like)
        }
        // The new cells are the selected ones.
        val new = if (rows) CellRef(at, s.focus.col) else CellRef(s.focus.row, at)
        when (s.whole) {
            Selection.Whole.ROWS -> if (rows) selectRow(at) else select(new)
            Selection.Whole.COLUMNS -> if (!rows) selectColumn(at) else select(new)
            null -> select(new)
        }
    }

    private fun delete(rows: Boolean) {
        val s = selection
        val from = if (rows) s.top else s.left
        val count = if (rows) minOf(s.bottom, maxOf(sheet.usedMaxRow, s.top)) - s.top + 1 else minOf(s.right, maxOf(sheet.usedMaxCol, s.left)) - s.left + 1
        restructure {
            follow(StructureEdit(rows, from, -count))
            workbook.restructure(activeSheetIndex, rows, from, -count)
        }
        when (s.whole) {
            Selection.Whole.ROWS -> if (rows) selectRow(from) else select(CellRef(s.focus.row, from))
            Selection.Whole.COLUMNS -> if (!rows) selectColumn(from) else select(CellRef(from, s.focus.col))
            null -> select(if (rows) CellRef(from, s.focus.col) else CellRef(s.focus.row, from))
        }
    }

    fun insertRow(above: Boolean) = insert(rows = true, before = above)

    fun deleteRows() = delete(rows = true)

    fun insertColumn(left: Boolean) = insert(rows = false, before = left)

    fun deleteColumns() = delete(rows = false)

    /** Whether something hidden lies in the selection, or next to it when nothing does. */
    fun hiddenInSelection(rows: Boolean): Boolean = hiddenNear(rows) != null

    private fun hiddenNear(rows: Boolean): IntRange? {
        val s = selection
        val from = maxOf(0, (if (rows) s.top else s.left) - 1)
        val to = if (rows) minOf(s.bottom + 1, sheet.lastRecordedRow) else minOf(s.right + 1, sheet.columnRecords.maxOfOrNull { it.last } ?: 0)
        fun hidden(i: Int) = if (rows) sheet.isRowHidden(i) else sheet.isColumnHidden(i)
        var first = -1
        var last = -1
        for (i in from..to) if (hidden(i)) { if (first < 0) first = i; last = i }
        if (first < 0) return null
        // The whole hidden block, also where it reaches beyond the neighbours.
        while (first > 0 && hidden(first - 1)) first--
        while (last < (if (rows) MAX_ROWS else MAX_COLS) - 1 && hidden(last + 1)) last++
        return first..last
    }

    fun hide(rows: Boolean) {
        val s = selection
        val area = usedArea()
        restructure {
            val sheet = workbook.writable(activeSheetIndex)
            if (rows) sheet.setHidden(true, s.top, minOf(s.bottom, maxOf(s.top, area.bottom)), hidden = true)
            else sheet.setHidden(false, s.left, minOf(s.right, maxOf(s.left, area.right)), hidden = true)
        }
    }

    fun unhide(rows: Boolean) {
        val range = hiddenNear(rows) ?: return
        restructure { workbook.writable(activeSheetIndex).setHidden(rows, range.first, range.last, hidden = false) }
    }

    // --- sorting ------------------------------------------------------------------------------

    /** The rows that sorting puts in order: the table around the active cell, or the rows that were selected. */
    private fun sortArea(): CellArea {
        val s = selection
        sheet.tables.firstOrNull { s.focus in it.area }?.let { t -> return CellArea(t.area.top + t.headerRows, t.area.left, t.area.bottom - t.totalsRows, t.area.right) }
        val region = sheet.region(s.focus)
        if (s.isSingle || s.whole != null || s.area.rows == 1) return region
        return CellArea(s.top, minOf(region.left, s.left), minOf(s.bottom, maxOf(sheet.maxRow, s.top)), maxOf(region.right, s.right))
    }

    /** Whether the column is part of a table that says itself which row is the header. */
    val sortsTable: Boolean get() = sheet.tables.any { selection.focus in it.area }

    /** A first row of words above numbers, or one that looks different, is a header. */
    fun guessHeader(): Boolean {
        val area = sortArea()
        if (area.rows < 2) return false
        val first = (area.left..area.right).map { CellRef(area.top, it) }
        if (first.any { display(it).let { v -> v is Value.Num || v is Value.Bool } }) return false
        return first.any { ref ->
            val below = CellRef(ref.row + 1, ref.col)
            val a = sheet.style(ref)
            val b = sheet.style(below)
            sheet[ref].isNotEmpty() && (display(below) is Value.Num || a.bold != b.bold || a.fill != b.fill)
        }
    }

    /** Rows with merged cells have no order of their own. */
    fun canSort(): Boolean = sortArea().let { area -> sheet.merged.none { it.overlaps(area) && (it.rows > 1 || it.left < area.left || it.right > area.right) } }

    /** Sorts by the focused column. When [hasHeader] the first row stays in place. */
    fun sort(ascending: Boolean, hasHeader: Boolean) {
        val area = sortArea()
        val from = if (hasHeader && !sortsTable) area.top + 1 else area.top
        if (from >= area.bottom) return
        val col = selection.focus.col
        // The order comes from the values before anything has moved.
        mutate { it.sortRows(CellArea(from, area.left, area.bottom, area.right), col, ascending, engine, locale) }
    }

    fun columnWidthChars(col: Int): Float = sheet.columnWidth(col) ?: DEFAULT_WIDTH

    fun adjustColumnWidth(delta: Float) = resizeColumns { columnWidthChars(it) + delta }

    /** Makes the selected columns as wide as what is in them. */
    fun fitColumns() {
        val painter = SheetPainter(workbook, sheet, engine, SheetScale.screen(10f), SheetColors.PAPER)
        resizeColumns(painter::fittingChars)
    }

    /** Makes the selected columns as wide as [width] says, in characters. */
    private fun resizeColumns(width: (Int) -> Float?) {
        val s = usedArea()
        val new = (s.left..minOf(s.right, s.left + 500)).mapNotNull { c -> width(c)?.let { c to it.coerceIn(2f, 80f) } }
        if (new.isEmpty()) return
        mutate { sheet -> for ((c, w) in new) sheet.columnWidths[c] = w }
        structure++
    }

    // --- clipboard ------------------------------------------------------------------------------

    /** Copies the selection: other apps get what the cells show as tab-separated text, Inkwell the cells themselves. */
    fun copyText(cut: Boolean = false): String {
        if (editing) commitEdit(move = false)
        val area = usedArea().let { a -> if (a.rows > 1000 || a.cols > 100) CellArea(a.top, a.left, minOf(a.bottom, maxOf(a.top, sheet.maxRow)), minOf(a.right, maxOf(a.left, sheet.maxCol))) else a }
        val hidden = hiddenByFilter()
        val rows = (area.top..area.bottom).filter { it !in hidden }
        val text = if (area.isCell) displayText(CellRef(area.top, area.left)) else {
            // Android passes no more than about a megabyte from one app to another.
            var room = MAX_CLIP
            Csv.write(
                rows.takeWhile { room > 0 }.map { r -> (area.left..area.right).map { c -> displayText(CellRef(r, c)).also { room -= it.length + 1 } } },
                '\t',
            )
        }
        copied = CopiedCells(workbook.snapshot(), sheet, area, cut, text)
        return text
    }

    fun cut(): String {
        val text = copyText(cut = true)
        clearSelection()
        return text
    }

    fun paste(text: String) {
        val cells = copied?.takeIf { it.text == text }
        if (cells == null && text.isEmpty() || isChartSheet) return
        if (editing) {
            // Into the text that is being typed.
            val t = editText
            val line = text.trimEnd('\n', '\r')
            onEditChange(TextFieldValue(t.text.substring(0, t.selection.min) + line + t.text.substring(t.selection.max), TextRange(t.selection.min + line.length)))
            return
        }
        val origin = CellRef(selection.top, selection.left)
        val last = if (cells != null) pasteCells(cells, origin) else pasteText(text, origin)
        select(origin, last)
        if (last != origin) loadEditTextForSelection()
    }

    /** Whether the selection is made of several blocks of [rows] × [cols] cells, which all get what was copied. */
    private fun blocks(rows: Int, cols: Int): Pair<Int, Int> {
        val s = selection
        if (s.whole != null) return 1 to 1
        return if (s.area.rows % rows == 0 && s.area.cols % cols == 0) s.area.rows / rows to s.area.cols / cols else 1 to 1
    }

    private fun pasteText(text: String, origin: CellRef): CellRef {
        val rows = if (text.contains('\t')) Csv.parse(text, '\t').rows else text.trimEnd('\n', '\r').split(Regex("\r\n|\r|\n")).map { listOf(it) }
        val wide = rows.maxOfOrNull { it.size } ?: 1
        val (down, across) = blocks(rows.size, wide)
        mutate { sheet ->
            for (dy in 0 until down) for (dx in 0 until across) rows.forEachIndexed { r, row ->
                row.forEachIndexed { c, v ->
                    val ref = CellRef(origin.row + dy * rows.size + r, origin.col + dx * wide + c)
                    if (ref.row < MAX_ROWS && ref.col < MAX_COLS) enter(sheet, ref, v)
                }
            }
        }
        return CellRef(minOf(MAX_ROWS, origin.row + down * rows.size) - 1, minOf(MAX_COLS, origin.col + across * wide) - 1)
    }

    private fun pasteCells(from: CopiedCells, origin: CellRef): CellRef {
        val area = from.area
        val source = from.sheet
        val same = workbook.sheets.any { it.id == source.id }
        val values = FormulaEngine(from.workbook, locale)
        val (down, across) = if (from.cut) 1 to 1 else blocks(area.rows, area.cols)
        val filled = source.cells.inRows(area.top, area.bottom).filter { it.key in area }.map { it.key to it.value }.toList()
        val styles = source.styles.inRows(area.top, area.bottom).filter { it.key in area }.map { it.key to it.value }.toList()
        val merged = source.merged.filter { it.top >= area.top && it.bottom <= area.bottom && it.left >= area.left && it.right <= area.right }
        mutate { sheet ->
            for (dy in 0 until down) for (dx in 0 until across) {
                val rows = origin.row + dy * area.rows - area.top
                val cols = origin.col + dx * area.cols - area.left
                val target = CellArea(area.top + rows, area.left + cols, minOf(area.bottom + rows, MAX_ROWS - 1), minOf(area.right + cols, MAX_COLS - 1))
                clear(sheet, target)
                for (ref in sheet.styles.inRows(target.top, target.bottom).map { it.key }.filter { it in target }.toList()) sheet.styles.remove(ref)
                fun moved(ref: CellRef) = CellRef(ref.row + rows, ref.col + cols).takeIf { it in target }
                for ((ref, raw) in filled) {
                    val to = moved(ref) ?: continue
                    sheet[to] = when {
                        raw.length < 2 || raw[0] != '=' -> raw
                        // In another file the sheets that a formula names are others.
                        isCsv || !same && raw.contains('!') -> typed(values.value(source, ref))
                        from.cut && same -> raw
                        else -> FormulaRefs.shift(raw, rows, cols)
                    }
                    source.richText[ref]?.let { if (raw[0] != '=') sheet.richText[to] = it }
                    source.formulaMeta[ref]?.takeIf { it.isArray && sheet[to].startsWith("=") }?.let { sheet.formulaMeta[to] = com.office.core.sheet.FormulaMeta.array(it.rows, it.cols) }
                }
                if (!isCsv) {
                    for ((ref, style) in styles) moved(ref)?.let { sheet.setStyle(it, if (same) style else style.copy(sourceXf = null)) }
                    if (merged.isNotEmpty() || sheet.merged.any { it.overlaps(target) }) {
                        sheet.merged = sheet.merged.filter { !it.overlaps(target) } + merged.map { CellArea(it.top + rows, it.left + cols, it.bottom + rows, it.right + cols) }
                    }
                }
            }
        }
        return CellRef(minOf(MAX_ROWS, origin.row + down * area.rows) - 1, minOf(MAX_COLS, origin.col + across * area.cols) - 1)
    }

    /** A value as the content of a cell. */
    private fun typed(v: Value): String = when (v) {
        is Value.Num -> Value.raw(v.v)
        is Value.Text -> FormulaEngine.quoted(v.v)
        else -> v.display()
    }

    /** Fills the selection downward from its first row (like Ctrl+D), shifting relative references. */
    fun fillDown() {
        if (editing) commitEdit(move = false)
        val s = usedArea()
        // A single row is filled from the one above it.
        val from = if (s.rows == 1) s.top - 1 else s.top
        if (from < 0) return
        mutate { sheet ->
            for (c in s.left..s.right) {
                val source = CellRef(from, c)
                val raw = sheet[source]
                val style = sheet.styles[source]
                for (r in from + 1..s.bottom) {
                    val ref = CellRef(r, c)
                    val new = if (raw.length > 1 && raw[0] == '=') FormulaRefs.shift(raw, r - from, 0) else raw
                    if (sheet[ref] != new) sheet[ref] = new
                    if (style != null) sheet.styles[ref] = style else sheet.styles.remove(ref)
                }
            }
        }
    }

    // --- frozen panes, filter, charts ------------------------------------------------------

    val isFrozen: Boolean get() = sheet.frozenRows > 0 || sheet.frozenCols > 0

    /** Freezes the rows above and the columns left of the selected cell (the top row from A1). */
    fun freezeAtSelection() {
        val f = selection
        freeze(rows = if (f.whole == Selection.Whole.COLUMNS) 0 else if (f.top == 0 && f.left == 0) 1 else f.top, cols = if (f.whole == Selection.Whole.ROWS) 0 else f.left)
    }

    fun unfreeze() = freeze(0, 0)

    private fun freeze(rows: Int, cols: Int) {
        mutate { it.frozenRows = rows; it.frozenCols = cols }
        structure++
    }

    /** A view-only filter: rows below [headerRow] whose value in [col] is one of [blocked] are hidden. */
    data class Filter(/** The id of the sheet. */ val sheet: Long, val col: Int, val headerRow: Int, val blocked: Set<String>)

    private var filter by mutableStateOf<Filter?>(null)

    /** The filter of the open sheet. */
    val activeFilter: Filter? get() = filter?.takeIf { it.sheet == sheet.id }

    /** Keeps the filter on its column when rows or columns are inserted or removed. */
    private fun follow(edit: StructureEdit) {
        val f = activeFilter ?: return
        filter = if (edit.rows) edit.map(f.headerRow)?.let { f.copy(headerRow = it) } else edit.map(f.col)?.let { f.copy(col = it) }
    }

    /** The header row and the distinct values below it in [col], for the filter dialog. */
    fun filterChoices(col: Int): Pair<Int, List<String>> {
        val table = sheet.tables.firstOrNull { it.headerRows > 0 && it.area.left <= col && col <= it.area.right && selection.focus in it.area }
        val header = table?.area?.top ?: (0..sheet.maxRow).firstOrNull { sheet[CellRef(it, col)].isNotEmpty() } ?: 0
        val last = table?.let { it.area.bottom - it.totalsRows } ?: sheet.maxRow
        val numbers = HashMap<String, Double>()
        val values = LinkedHashSet<String>()
        for (r in header + 1..last) {
            val ref = CellRef(r, col)
            val text = displayText(ref)
            if (values.add(text)) (display(ref) as? Value.Num)?.let { numbers[text] = it.v }
        }
        val words = java.text.Collator.getInstance(locale)
        return header to values.sortedWith { a, b ->
            val x = numbers[a]
            val y = numbers[b]
            when {
                a.isEmpty() || b.isEmpty() -> a.isEmpty().compareTo(b.isEmpty())
                x != null && y != null -> x.compareTo(y)
                x != null || y != null -> if (x != null) -1 else 1
                else -> words.compare(a, b)
            }
        }
    }

    fun setFilter(col: Int, headerRow: Int, blocked: Set<String>) {
        filter = if (blocked.isEmpty()) null else Filter(sheet.id, col, headerRow, blocked)
        structure++
    }

    fun clearFilter() {
        filter = null
        structure++
    }

    private var hiddenKey: Any? = null
    private var hiddenSet: Set<Int> = emptySet()

    /** The rows that the filter leaves out. */
    fun hiddenByFilter(): Set<Int> {
        val f = activeFilter ?: return emptySet()
        val key = Triple(f, sheet, revision)
        if (key != hiddenKey) {
            val bottom = sheet.tables.firstOrNull { it.headerRows > 0 && it.area.top == f.headerRow && f.col in it.area.left..it.area.right }?.let { it.area.bottom - it.totalsRows } ?: sheet.maxRow
            hiddenSet = (f.headerRow + 1..bottom).filterTo(HashSet()) { displayText(CellRef(it, f.col)) in f.blocked }
            hiddenKey = key
        }
        return hiddenSet
    }

    /** Category labels and series values of [chart], read live from the cells it points to. */
    data class ChartData(val categories: List<String>, val series: List<Pair<String, List<Double?>>>)

    fun chartData(chart: ChartSpec): ChartData {
        fun sheetFor(ref: ChartRef) = if (ref.sheet == null) sheet else workbook.sheet(ref.sheet!!)
        val categories = chart.categories?.let { ref -> sheetFor(ref)?.let { s -> ref.cells.map { engine.shown(s, it) } } } ?: chart.cachedCategories
        val series = chart.series.map { s ->
            val name = s.nameRef?.let { ref -> sheetFor(ref)?.let { engine.shown(it, ref.from) } }?.takeIf { it.isNotEmpty() } ?: s.name
            val values = s.values?.let { ref -> sheetFor(ref)?.let { target -> ref.cells.map { (engine.value(target, it) as? Value.Num)?.v } } } ?: s.cachedValues
            name to values
        }
        return ChartData(categories, series)
    }

    // --- sheets -------------------------------------------------------------------------------

    fun selectSheet(index: Int) {
        if (editing) commitEdit(move = false)
        position().selection = selection
        activeSheetIndex = index.coerceIn(0, workbook.sheets.lastIndex)
        workbook.active = activeSheetIndex
        selection = positions[sheet.id]?.selection ?: Selection.single(CellRef(0, 0))
        loadEditTextForSelection()
        structure++
        revision++
    }

    /** Where each sheet was scrolled to and what was selected in it. */
    private val positions = HashMap<Long, GridPosition>()

    fun position(): GridPosition = positions.getOrPut(sheet.id) { GridPosition() }

    fun addSheet(baseName: String) {
        var n = workbook.sheets.size + 1
        while (workbook.sheet("$baseName$n") != null) n++
        restructure { workbook.sheets.add(Sheet("$baseName$n")) }
        selectSheet(workbook.sheets.lastIndex)
    }

    /** Whether a sheet can be called [name]. */
    fun canName(index: Int, name: String): Boolean {
        val clean = SheetNames.clean(name)
        return clean.isNotEmpty() && workbook.sheets.withIndex().none { (i, s) -> i != index && s.name.equals(clean, true) }
    }

    fun renameSheet(index: Int, name: String) {
        if (!canName(index, name)) return
        restructure { workbook.rename(index, SheetNames.clean(name)) }
    }

    fun duplicateSheet(index: Int) {
        var new = index
        restructure { new = workbook.duplicate(index) }
        selectSheet(new)
    }

    fun deleteSheet(index: Int) {
        if (workbook.sheets.size <= 1) return
        restructure {
            workbook.removeSheet(index)
            // One sheet has to be visible.
            if (workbook.sheets.all { it.state != null }) workbook.writable(0).state = null
            activeSheetIndex = activeSheetIndex.let { if (it > index) it - 1 else it }.coerceIn(0, workbook.sheets.lastIndex)
            workbook.active = activeSheetIndex
        }
        selectSheet(activeSheetIndex)
    }

    /** Hidden sheets are listed too; this makes one an ordinary sheet again, or hides one. */
    fun showSheet(index: Int, visible: Boolean) {
        if (!visible && workbook.sheets.withIndex().none { (i, s) -> i != index && s.state == null }) return
        restructure { workbook.writable(index).state = if (visible) null else "hidden" }
    }

    // --- saving ---------------------------------------------------------------------------------

    val mimeType: String get() = if (isCsv) FileKind.mimeOf(fileName.orEmpty())?.takeIf { it in FileKind.CSV.mimeTypes } ?: kind.primaryMime
        else if (isOdf) Odf.ODS_MIME else MACRO_MIMES[keptExtension()] ?: kind.primaryMime

    /** The type of what is handed over: of the file itself as long as nothing is changed, then of the copy. */
    val sharedType: String get() = if (dirty || editing || uri == null) mimeType else FileKind.mimeOf(fileName.orEmpty()) ?: mimeType

    /** Workbooks with macros and templates stay what they are when they are saved under another name. */
    private fun keptExtension(): String? = fileName?.substringAfterLast('.', "")?.lowercase()?.takeIf { it in MACRO_MIMES && !isLegacy && !isOdf }

    fun suggestedName(base: String, targetKind: FileKind = kind): String {
        val extension = when {
            targetKind != FileKind.SPREADSHEET -> if (isCsv && targetKind == kind) fileName?.substringAfterLast('.', "")?.lowercase()?.takeIf { it == "tsv" || it == "tab" } ?: targetKind.primaryExtension else targetKind.primaryExtension
            isOdf && !isCsv -> "ods"
            else -> keptExtension().takeIf { !isCsv } ?: targetKind.primaryExtension
        }
        return (fileName?.substringBeforeLast('.') ?: base) + "." + extension
    }

    /** The file as bytes; works from a snapshot, so that typing can go on. */
    private suspend fun serialize(target: FileKind, extension: String? = null): ByteArray {
        val book = withContext(Dispatchers.Main.immediate) { workbook.snapshot() }
        val index = activeSheetIndex.coerceIn(0, book.sheets.lastIndex)
        val pkg = originalPackage
        val odf = isOdf
        val lines = layout
        return withContext(Dispatchers.Default) {
            when {
                target == FileKind.CSV && isCsv -> Csv.encode(Csv.fromSheet(book.sheets[0], lines), lines)
                // Other programs get what the cells show, separated the way Excel expects it in this language.
                target == FileKind.CSV -> {
                    val values = FormulaEngine(book, locale)
                    val s = book.sheets[index]
                    val out = Csv.Layout(if (FunctionNames.decimalComma(locale)) ';' else ',', TextFormat.WINDOWS)
                    Csv.encode(Csv.fromSheet(s) { values.shown(s, it) }, out)
                }
                else -> ByteArrayOutputStream().also {
                    if (odf) OdsWriter.write(book, it, pkg) else XlsxWriter.write(book, it, pkg, extension ?: fileName?.substringAfterLast('.', "")?.lowercase()?.takeIf { e -> e in EXCEL })
                }.toByteArray()
            }
        }
    }

    fun save(onDone: (Throwable?) -> Unit) {
        val target = uri ?: return onDone(IllegalStateException("No target"))
        saveTo(target, kind, onDone)
    }

    /** Saves to [target]. When the format differs from the current one, the file is exported, not re-targeted. */
    fun saveTo(target: Uri, format: FileKind, onDone: (Throwable?) -> Unit) {
        if (editing) commitEdit(move = false)
        viewModelScope.launch {
            saving = true
            val version = changes
            val result = runCatching {
                val name = if (target == uri) fileName else runCatching { container.files.info(target).name }.getOrNull()
                val extension = name?.substringAfterLast('.', "")?.lowercase()?.takeIf { it in EXCEL }
                container.files.writeBytes(target, serialize(format, extension ?: if (format == FileKind.SPREADSHEET) "xlsx" else null))
            }
            saving = false
            result.onSuccess {
                if (format == kind) {
                    if (uri != target) {
                        uri = target
                        container.files.takePersistablePermission(target)
                        runCatching { container.files.info(target) }.onSuccess { info ->
                            fileName = info.name
                            container.recents.record(info.copy(kind = kind))
                        }
                        autosaver.moveTo(DraftStore.keyFor(target))
                        if (version != changes) autosaver.changed()
                    }
                    if (isLegacy && target != initialLegacyUri) isLegacy = false
                    // What was changed while the file was being written is still to be saved.
                    if (version == changes) {
                        dirty = false
                        autosaver.discard()
                    }
                }
            }
            onDone(result.exceptionOrNull())
        }
    }

    /** Writes the open sheet as a PDF; rows that the filter hides are left out. */
    private suspend fun pdf(out: java.io.OutputStream) {
        if (editing) commitEdit(move = false)
        val book = workbook.snapshot()
        val index = activeSheetIndex
        val hidden = hiddenByFilter()
        withContext(Dispatchers.Default) { PdfExporter.sheets(book, listOf(book.sheets[index]), out, hidden) }
    }

    fun exportPdf(target: Uri, onDone: (Throwable?) -> Unit) {
        viewModelScope.launch {
            val result = runCatching {
                val file = exportPdfToCache(fileName ?: "sheet")
                container.files.writeFile(target, file)
            }
            onDone(result.exceptionOrNull())
        }
    }

    suspend fun exportPdfToCache(title: String): File {
        val file = container.files.exportFile(title, "pdf")
        withContext(Dispatchers.IO) { file.outputStream() }.use { pdf(it) }
        return file
    }

    /** What is on the screen as a file to share: also what has not been saved yet. */
    suspend fun copyToShare(name: String): File {
        if (editing) commitEdit(move = false)
        val file = container.files.exportFile(name)
        val bytes = serialize(kind)
        withContext(Dispatchers.IO) { file.writeBytes(bytes) }
        return file
    }

    companion object {
        const val DEFAULT_WIDTH = 10f

        /** Letters that fit into one copy; Android passes about a megabyte between apps. */
        private const val MAX_CLIP = 300_000

        private val EXCEL = setOf("xlsx", "xlsm", "xltx", "xltm")
        private val MACRO_MIMES = mapOf(
            "xlsm" to "application/vnd.ms-excel.sheet.macroEnabled.12",
            "xltm" to "application/vnd.ms-excel.template.macroEnabled.12",
            "xltx" to "application/vnd.openxmlformats-officedocument.spreadsheetml.template",
        )

        private var copied: CopiedCells? = null
    }
}
