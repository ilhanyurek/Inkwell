package com.office.app

import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.TouchInjectionScope
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.office.app.data.FileInfo
import com.office.app.data.ThemeMode
import com.office.app.export.PdfExporter
import com.office.app.ui.sheet.SheetEditorViewModel
import com.office.app.ui.sheet.SheetGrid
import com.office.app.ui.theme.OfficeTheme
import com.office.core.FileKind
import com.office.core.csv.Csv
import com.office.core.sheet.CellArea
import com.office.core.sheet.CellRef
import com.office.core.sheet.Sheet
import com.office.core.sheet.Workbook
import com.office.core.xlsx.XlsxReader
import com.office.core.xlsx.XlsxWriter
import com.office.core.zip.ZipPackage
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.util.Locale

/** What the spreadsheet editor does with taps, typing, copies and rows that are inserted, sorted, hidden and filtered. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w400dp-h860dp-xxhdpi")
class SheetEditorTest {

    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val app get() = ApplicationProvider.getApplicationContext<OfficeApp>()
    private val locale = Locale.getDefault()

    @Before fun english() = Locale.setDefault(Locale.US)

    @After fun back() = Locale.setDefault(locale)

    private fun until(what: String, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + 10_000
        while (!condition()) {
            assertTrue("$what took too long", System.currentTimeMillis() < end)
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }
    }

    private fun open(file: File): SheetEditorViewModel {
        val uri = Uri.fromFile(file)
        val kind = FileKind.detect(file.name, null)!!
        return SheetEditorViewModel(app.container, uri, FileInfo(uri, file.name, file.length(), null, kind), kind).also { vm ->
            until("opening") { vm.loadState != SheetEditorViewModel.LoadState.Loading }
            assertEquals(SheetEditorViewModel.LoadState.Ready, vm.loadState)
        }
    }

    private fun workbook(name: String = "book.xlsx", fill: (Workbook) -> Unit): SheetEditorViewModel {
        val book = Workbook.empty().also(fill)
        return open(File(app.cacheDir, name).also { f -> f.outputStream().use { XlsxWriter.write(book, it) } })
    }

    private fun csv(text: String, name: String = "list.csv") = open(File(app.cacheDir, name).also { it.writeText(text) })

    private fun ref(name: String) = CellRef.parse(name)!!

    private fun SheetEditorViewModel.type(text: String) {
        onEditChange(TextFieldValue(text, TextRange(text.length)))
    }

    private fun SheetEditorViewModel.put(cell: String, text: String) {
        tapCell(ref(cell))
        type(text)
        commitEdit(move = false)
    }

    private fun SheetEditorViewModel.select(from: String, to: String) {
        tapCell(ref(from))
        extendSelection(ref(to))
    }

    private fun SheetEditorViewModel.shows(cell: String) = displayText(ref(cell))

    private fun Sheet.fill(vararg rows: List<String>) = rows.forEachIndexed { r, row -> row.forEachIndexed { c, v -> if (v.isNotEmpty()) this[CellRef(r, c)] = v } }

    // --- typing -------------------------------------------------------------------------------

    @Test
    fun tapsPutReferencesOnlyWhereOneIsExpected() {
        val vm = workbook { it.sheets[0].fill(listOf("1", "2", "3"), listOf("4", "5", "6")) }
        vm.tapCell(ref("D1"))
        vm.type("=")
        vm.tapCell(ref("A1"))
        assertEquals("=A1", vm.editText.text)
        // Another tap means another cell.
        vm.tapCell(ref("B1"))
        assertEquals("=B1", vm.editText.text)
        vm.type("=B1+")
        vm.tapCell(ref("A2"))
        assertEquals("=B1+A2", vm.editText.text)
        vm.type("=SUM(")
        vm.tapCell(ref("A1"))
        vm.extendSelection(ref("C2"))
        assertEquals("=SUM(A1:C2", vm.editText.text)
        vm.type("=SUM(A1:C2)")
        // The formula is finished: a tap leaves the cell.
        vm.tapCell(ref("D2"))
        assertFalse(vm.editing)
        assertEquals("21", vm.shows("D1"))
        assertEquals("D2", vm.selection.label())
        // A missing bracket at the end is added.
        vm.type("=MAX(A1:C2")
        vm.commitEdit()
        assertEquals("6", vm.shows("D2"))
        assertEquals("=MAX(A1:C2)", vm.raw(ref("D2")))
        assertEquals("D3", vm.selection.label())
        vm.commitEdit(move = true, across = true)
        assertEquals("E3", vm.selection.label())
    }

    @Test
    fun typedValuesGetTheirFormat() {
        val vm = workbook { }
        vm.put("A1", "12.5%")
        vm.put("A2", "=A1*200")
        vm.put("A3", "2026-01-31")
        vm.put("A4", "=A3+1")
        assertEquals("12.50%", vm.shows("A1"))
        assertEquals("25", vm.shows("A2"))
        assertTrue(vm.shows("A3"), "2026" in vm.shows("A3") || "26" in vm.shows("A3"))
        assertEquals("the day after is a day too", 46054.0, (vm.display(ref("A4")) as com.office.core.sheet.Value.Num).v, 0.0)
        // Looking at a cell does not change it.
        vm.undo()
        val before = vm.revision
        vm.tapCell(ref("A3")); vm.commitEdit()
        assertEquals(before, vm.revision)
    }

    @Test
    fun undoAndRedoGoThroughEveryChange() {
        val vm = workbook { it.sheets[0].fill(listOf("1"), listOf("2"), listOf("=A1+A2")) }
        assertFalse(vm.canUndo)
        vm.put("A1", "10")
        assertEquals("12", vm.shows("A3"))
        vm.tapCell(ref("A1")); vm.insertRow(above = true)
        assertEquals("=A2+A3", vm.raw(ref("A4")))
        vm.addSheet("Sheet")
        assertEquals(1, vm.activeSheetIndex)
        vm.put("A1", "=Sheet1!A4")
        assertEquals("12", vm.shows("A1"))
        repeat(4) { assertTrue(vm.canUndo); vm.undo() }
        assertFalse(vm.canUndo)
        assertEquals(1, vm.sheets.size)
        assertEquals("3", vm.shows("A3"))
        repeat(4) { assertTrue(vm.canRedo); vm.redo() }
        assertFalse(vm.canRedo)
        vm.selectSheet(1)
        assertEquals("12", vm.shows("A1"))
    }

    // --- merged and hidden cells ---------------------------------------------------------------------

    @Test
    fun mergedCellsAreOneCell() {
        val vm = workbook { b ->
            b.sheets[0].fill(listOf("title", "", "", "x"), listOf("", "", "", "y"), listOf("a", "b", "c", "d"))
            b.sheets[0].merged = listOf(CellArea(0, 0, 1, 2))
        }
        vm.tapCell(ref("B2"))
        assertEquals("A1", vm.selection.label())
        assertEquals(CellArea(0, 0, 1, 2), vm.selection.area)
        assertEquals("title", vm.editText.text)
        vm.select("D3", "C2")
        assertEquals("a selection takes merged cells whole", CellArea(0, 0, 2, 3), vm.selection.area)
        vm.tapCell(ref("A1"))
        vm.commitEdit()
        assertEquals("Enter goes below the merged cells", "A3", vm.selection.label())
        vm.tapCell(ref("A3"))
        assertFalse("rows with merged cells are not sorted", vm.canSort())
    }

    @Test
    fun rowsAndColumnsCanBeHiddenAndShown() {
        val vm = workbook { it.sheets[0].fill(listOf("1", "2", "3"), listOf("4", "5", "6"), listOf("7", "8", "9"), listOf("10", "11", "12")) }
        vm.select("A2", "A3")
        vm.hide(rows = true)
        assertEquals(listOf(1, 2), vm.sheet.hiddenRows.sorted())
        vm.tapCell(ref("A1"))
        vm.commitEdit()
        assertEquals("Enter jumps over hidden rows", "A4", vm.selection.label())
        assertTrue(vm.hiddenInSelection(rows = true))
        vm.unhide(rows = true)
        assertEquals(emptyList<Int>(), vm.sheet.hiddenRows)
        vm.selectColumn(1)
        vm.hide(rows = false)
        assertTrue(vm.sheet.isColumnHidden(1))
        vm.undo()
        assertFalse(vm.sheet.isColumnHidden(1))
    }

    // --- clipboard ---------------------------------------------------------------------------------

    @Test
    fun copiesKeepFormulasAndLooks() {
        val vm = workbook { b ->
            b.sheets[0].fill(listOf("1", "2", "=A1+B1"), listOf("3", "4"))
            b.sheets[0].setStyle(ref("C1"), b.sheets[0].style(ref("C1")).copy(bold = true, numFmt = "0.00"))
        }
        vm.tapCell(ref("C1"))
        val text = vm.copyText()
        assertEquals("other apps get what is shown", "3.00", text)
        vm.tapCell(ref("C2"))
        vm.paste(text)
        assertEquals("=A2+B2", vm.raw(ref("C2")))
        assertTrue(vm.sheet.style(ref("C2")).bold)
        assertEquals("7.00", vm.shows("C2"))
        // One cell fills all that are selected.
        vm.select("E1", "E3")
        vm.paste(text)
        assertEquals("=C3+D3", vm.raw(ref("E3")))
        // What was cut keeps pointing to the same cells.
        vm.tapCell(ref("C1"))
        val cut = vm.cut()
        assertEquals("", vm.raw(ref("C1")))
        vm.tapCell(ref("G9"))
        vm.paste(cut)
        assertEquals("=A1+B1", vm.raw(ref("G9")))
    }

    @Test
    fun textFromOtherApps() {
        val vm = workbook { }
        vm.tapCell(ref("A1"))
        vm.paste("Istanbul, Turkey")
        assertEquals("a comma does not split what is pasted", "Istanbul, Turkey", vm.shows("A1"))
        vm.tapCell(ref("A2"))
        vm.paste("a\tb\r\n\"two\nlines\"\t5%\r\n")
        assertEquals("b", vm.shows("B2"))
        assertEquals("two\nlines", vm.shows("A3"))
        assertEquals("5%", vm.shows("B3"))
        assertEquals("A2:B3", vm.selection.label())
        vm.tapCell(ref("D1"))
        vm.paste("one\ntwo\n")
        assertEquals("two", vm.shows("D2"))
        assertEquals("", vm.shows("D3"))
    }

    @Test
    fun fillDownFollowsReferences() {
        val vm = workbook { it.sheets[0].fill(listOf("1", "=A1*2"), listOf("2"), listOf("3")) }
        vm.select("B1", "B3")
        vm.fillDown()
        assertEquals("6", vm.shows("B3"))
    }

    // --- sorting and filtering --------------------------------------------------------------------------

    private fun people() = workbook {
        it.sheets[0].fill(listOf("Name", "Age", "Next"), listOf("Çetin", "30", "=B2+1"), listOf("Ali", "9", "=B3+1"), listOf("Zeki", "100", "=B4+1"), listOf(), listOf("Total", "=SUM(B2:B4)"))
    }

    @Test
    fun sortingMovesRowsWithTheirFormulas() {
        val vm = people()
        vm.tapCell(ref("B3"))
        assertTrue(vm.guessHeader())
        assertTrue(vm.canSort())
        vm.sort(ascending = true, hasHeader = true)
        assertEquals(listOf("Name", "Ali", "Çetin", "Zeki", "", "Total"), (1..6).map { vm.shows("A$it") })
        assertEquals(listOf("10", "31", "101"), (2..4).map { vm.shows("C$it") })
        assertEquals("139", vm.shows("B6"))
        vm.undo()
        assertEquals("Çetin", vm.shows("A2"))
    }

    @Test
    fun theFilterStaysWithItsColumn() {
        val vm = people()
        vm.tapCell(ref("A2"))
        val (header, values) = vm.filterChoices(0)
        assertEquals(0, header)
        assertTrue("Ali" in values)
        vm.setFilter(0, header, setOf("Ali"))
        assertEquals(setOf(2), vm.hiddenByFilter())
        vm.tapCell(ref("A1"))
        vm.insertColumn(left = true)
        assertEquals(1, vm.activeFilter!!.col)
        assertEquals(setOf(2), vm.hiddenByFilter())
        // A row that is added later is not hidden.
        vm.put("B5", "New")
        assertEquals(setOf(2), vm.hiddenByFilter())
        vm.clearFilter()
        assertEquals(emptySet<Int>(), vm.hiddenByFilter())
    }

    // --- saving ----------------------------------------------------------------------------------------

    @Test
    fun savingKeepsWhatWasTypedMeanwhile() {
        val vm = workbook("saved.xlsx") { it.sheets[0].fill(listOf("1")) }
        vm.put("A1", "2")
        var done = false
        vm.save { assertNull(it); done = true }
        vm.put("A2", "later")
        until("saving") { done }
        assertTrue("the second change is not in the file", vm.dirty)
        done = false
        vm.save { assertNull(it); done = true }
        until("saving") { done }
        assertFalse(vm.dirty)
        val again = XlsxReader.read(ZipPackage.read(File(vm.uri!!.path!!).inputStream()))
        assertEquals("later", again.sheets[0][ref("A2")])
    }

    @Test
    fun csvStaysAsItIs() {
        val text = "id;name;price\r\n007;\"Ali; Veli\";1,50\r\n008;Ayşe;2,75\r\n"
        val vm = csv(text)
        assertEquals("007", vm.shows("A2"))
        assertEquals("1,50", vm.shows("C2"))
        vm.put("B3", "Fatma")
        var done = false
        vm.save { assertNull(it); done = true }
        until("saving") { done }
        assertEquals(text.replace("Ayşe", "Fatma"), File(vm.uri!!.path!!).readText())
        assertEquals(listOf("007", "Ali; Veli", "1,50"), Csv.parse(File(vm.uri!!.path!!).readBytes()).rows[1])
    }

    // --- paper ------------------------------------------------------------------------------------------

    @Test
    fun pagesOfASheet() {
        val book = Workbook.empty()
        fun pages(hidden: Set<Int> = emptySet()): List<Pair<Int, Int>> = ArrayList<Pair<Int, Int>>().also { list ->
            PdfExporter.drawSheets(book, book.sheets, hidden) { w, h, draw ->
                list += w to h
                draw(Canvas(Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)))
            }
        }
        assertEquals("nothing to print", emptyList<Pair<Int, Int>>(), pages())
        val sheet = book.sheets[0]
        for (r in 0 until 100) sheet[CellRef(r, 0)] = "row $r"
        assertEquals(listOf(595 to 842, 595 to 842, 595 to 842), pages())
        assertEquals("hidden rows need no room", 1, pages((10 until 90).toSet()).size)
        // A wide sheet goes across, one that would become too small is divided.
        for (c in 0 until 14) sheet[CellRef(0, c)] = "column $c"
        assertEquals(842 to 595, pages().first())
        for (c in 0 until 60) sheet[CellRef(0, c)] = "column $c"
        assertEquals("three times across and three down", 9, pages().size)
    }

    // --- the grid --------------------------------------------------------------------------------------

    private fun show(vm: SheetEditorViewModel, theme: ThemeMode = ThemeMode.LIGHT) {
        rule.setContent { OfficeTheme(theme) { SheetGrid(vm) } }
        rule.waitForIdle()
    }

    private fun onGrid(block: TouchInjectionScope.() -> Unit) {
        rule.onNodeWithTag("sheet_grid").performTouchInput(block)
        rule.waitForIdle()
    }

    private fun center(text: String): Offset = rule.onNodeWithText(text).fetchSemanticsNode().boundsInRoot.center

    @Test
    fun fingersSelectEditAndScroll() {
        val vm = workbook { b -> b.sheets[0].fill(*Array(60) { r -> List(12) { c -> "r${r + 1}c${c + 1}" } }) }
        show(vm)
        onGrid { click(center("r3c2")) }
        assertEquals("B3", vm.selection.label())
        assertFalse(vm.editing)
        // The second tap on the same cell starts typing.
        onGrid { click(center("r3c2")) }
        assertTrue(vm.editing)
        vm.cancelEdit()
        // A long press takes the cells between in, and dragging goes on from there.
        onGrid { down(center("r6c3")); advanceEventTime(800); move(); moveTo(center("r7c3")); up() }
        assertEquals("B3:C7", vm.selection.label())
        onGrid { click(center("r1c1")) }
        assertEquals("A1", vm.selection.label())
        // The corner of the selection can be pulled.
        val corner = rule.onNodeWithText("r1c1").fetchSemanticsNode().boundsInRoot.bottomRight
        val to = center("r4c2")
        onGrid { down(corner); moveTo(corner + Offset(0f, 60f)); moveTo(to); up() }
        assertEquals("A1:B4", vm.selection.label())
        // Column letters and row numbers select all of a column or row.
        onGrid { click(center("C")) }
        assertEquals("C:C", vm.selection.label())
        onGrid { swipeLeftBy(900f) }
        rule.onAllNodes(hasText("r1c1")).assertCountEquals(0)
        rule.onAllNodes(hasText("r1c5")).assertCountEquals(1)
        onGrid { click(center("r2c5")) }
        assertEquals("a tap finds the right column after scrolling", "E2", vm.selection.label())
        // The next cell is brought into view.
        repeat(30) { vm.commitEdit() }
        rule.waitForIdle()
        assertEquals("E32", vm.selection.label())
        rule.waitUntil(5_000) { rule.waitForIdle(); rule.onAllNodes(hasText("r32c5")).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun TouchInjectionScope.swipeLeftBy(px: Float) {
        down(Offset(1000f, 900f))
        repeat(20) { moveBy(Offset(-px / 20, 0f)) }
        advanceEventTime(300)
        move()
        up()
    }

    @Test
    fun hiddenAndFilteredRowsAreLeftOut() {
        val vm = people()
        vm.select("A2", "A2")
        vm.hide(rows = true)
        vm.setFilter(0, 0, setOf("Zeki"))
        show(vm)
        rule.onAllNodes(hasText("Çetin")).assertCountEquals(0)
        rule.onAllNodes(hasText("Zeki")).assertCountEquals(0)
        rule.onAllNodes(hasText("Ali")).assertCountEquals(1)
        onGrid { click(center("Ali")) }
        assertEquals("A3", vm.selection.label())
    }

    @Test
    fun pinnedRowsAndColumnsStay() {
        val vm = workbook { b ->
            b.sheets[0].fill(*Array(60) { r -> List(12) { c -> "r${r + 1}c${c + 1}" } })
            b.sheets[0].frozenRows = 1
            b.sheets[0].frozenCols = 1
        }
        show(vm)
        onGrid { swipeLeftBy(900f) }
        onGrid { down(Offset(600f, 1500f)); repeat(20) { moveBy(Offset(0f, -60f)) }; advanceEventTime(300); move(); up() }
        rule.onAllNodes(hasText("r1c1")).assertCountEquals(1)
        rule.onAllNodes(hasText("r1c6")).assertCountEquals(1)
        rule.onAllNodes(hasText("r2c1")).assertCountEquals(0)
        onGrid { click(center("r1c6")) }
        assertEquals("F1", vm.selection.label())
        onGrid { click(center("r15c1")) }
        assertEquals("A15", vm.selection.label())
    }

    @Test
    fun sheetsWithEveryColumn() {
        // Columns to the last one, wider together than layouts can be.
        val vm = workbook { b -> b.sheets[0][CellRef(0, 16_383)] = "end"; b.sheets[0][CellRef(0, 0)] = "start"; b.sheets[0][CellRef(1_048_575, 0)] = "bottom" }
        show(vm)
        rule.onAllNodes(hasText("start")).assertCountEquals(1)
        vm.tapCell(CellRef(0, 16_383))
        rule.waitUntil(5_000) { rule.waitForIdle(); rule.onAllNodes(hasText("end")).fetchSemanticsNodes().isNotEmpty() }
        vm.tapCell(CellRef(1_048_575, 0))
        rule.waitUntil(5_000) { rule.waitForIdle(); rule.onAllNodes(hasText("bottom")).fetchSemanticsNodes().isNotEmpty() }
    }
}
