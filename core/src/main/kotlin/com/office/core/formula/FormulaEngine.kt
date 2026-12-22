package com.office.core.formula

import com.office.core.sheet.CellArea
import com.office.core.sheet.CellRef
import com.office.core.sheet.Evaluator
import com.office.core.sheet.FormulaMeta
import com.office.core.sheet.NumberFormat
import com.office.core.sheet.Sheet
import com.office.core.sheet.Value
import com.office.core.sheet.Workbook
import java.text.Collator
import java.time.LocalDate
import java.time.LocalDateTime
import java.util.IdentityHashMap
import java.util.Locale
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/** Ends the evaluation of a formula with an error value. */
internal class Fault(val code: String) : Throwable(code, null, false, false)

/** The formula uses something this app does not know. */
internal class NotSupported(message: String) : Throwable(message, null, false, false)

/** Cells of a sheet that a formula points to. */
internal class AreaRef(val sheet: Sheet, val area: CellArea)

/** Several areas taken together. */
internal class AreaList(val areas: List<AreaRef>)

/** Values in rows and columns: an array constant, or what a calculation with areas gives. */
internal class Grid(val rows: Int, val cols: Int, private val values: Array<Value>) {
    /** A cell; a grid with a single row or column repeats it. */
    operator fun get(r: Int, c: Int): Value {
        val row = if (rows == 1) 0 else r
        val col = if (cols == 1) 0 else c
        return if (row < rows && col < cols) values[row * cols + col] else Value.Empty
    }

    val size get() = values.size
    fun at(i: Int): Value = values[i]
    fun list(): List<Value> = values.asList()

    companion object {
        inline fun of(rows: Int, cols: Int, value: (Int, Int) -> Value): Grid {
            if (rows.toLong() * cols > 4_000_000) throw NotSupported("Array too big")
            return Grid(rows, cols, Array(rows * cols) { value(it / cols, it % cols) })
        }
    }
}

/** Where a formula is, and whether it calculates with whole areas (an array formula) or cell by cell. */
internal class Ctx(val sheet: Sheet, val cell: CellRef?, val array: Boolean) {
    fun inArray() = if (array) this else Ctx(sheet, cell, true)
}

/**
 * Evaluates cells of a [Workbook]. Results are memoized until [invalidate] is called, which the editor does after
 * every change.
 *
 * A formula keeps the value the file came with until something it uses is changed, so opening a file shows the numbers
 * of the application that wrote it, even for functions this app does not know.
 */
class FormulaEngine(
    internal val workbook: Workbook,
    internal val locale: Locale = Locale.getDefault(),
    /** Current time for TODAY()/NOW(); replaceable in tests. */
    internal val clock: () -> LocalDateTime = { LocalDateTime.now() },
) : Evaluator {

    private class Result(val value: Value, /** The value may be another one than in the file. */ val fresh: Boolean)

    /** A chain of formulas got too long for the stack; [ref] has to be worked out first. */
    private class TooDeep(val sheet: Sheet, val ref: CellRef) : Throwable(null, null, false, false)

    private val cache = IdentityHashMap<Sheet, HashMap<CellRef, Result>>()
    private val running = IdentityHashMap<Sheet, HashSet<CellRef>>()
    private val parsed = HashMap<String, Expr?>()
    private val grids = HashMap<AreaKey, Grid>()
    private val changed = HashMap<AreaKey, Boolean>()
    private val indexes = HashMap<AreaKey, HashMap<Any, Int>>()
    private var gridCells = 0L
    private var depth = 0
    /** Array formulas that fill more than one cell, by row; and what they give when that may be something new. */
    private val fills = IdentityHashMap<Sheet, Map<Int, List<Filled>>>()
    private val arrays = HashMap<Filled, Pair<Grid?, Unit>>()
    /** Whether any value may differ from the file: null until asked for. */
    private var anyChange: Boolean? = null
    private var now: LocalDateTime? = null
    private var reduced = false

    private data class AreaKey(val sheet: Long, val area: CellArea)

    /** An array formula in [origin] whose values go to all of [area]. */
    private class Filled(val origin: CellRef, val area: CellArea, val meta: FormulaMeta)

    fun invalidate() {
        cache.clear()
        grids.clear()
        gridCells = 0
        changed.clear()
        indexes.clear()
        fills.clear()
        arrays.clear()
        anyChange = null
        now = null
    }

    internal fun time(): LocalDateTime = now ?: clock().also { now = it }

    // --- cells ---------------------------------------------------------------------------

    override fun value(sheet: Sheet, ref: CellRef): Value {
        cache[sheet]?.get(ref)?.let { return it.value }
        if (depth > 0) return result(sheet, ref).value
        settle(sheet, ref)
        return cache[sheet]!![ref]!!.value
    }

    fun display(sheet: Sheet, ref: CellRef): String = value(sheet, ref).display()

    /** What a cell shows: its value in its number format, with numbers and dates the way the language writes them. */
    fun shown(sheet: Sheet, ref: CellRef, value: Value = value(sheet, ref)): String {
        if (workbook.asWritten) sheet[ref].let { if (it.isNotEmpty() && !(it.length > 1 && it[0] == '=')) return it.removePrefix("'") }
        return NumberFormat.text(value, if (value == Value.Empty) null else sheet.style(ref).numFmt, locale, workbook.dateOffset)
    }

    /** Works out a cell, and first the cells it needs when they are too many for the stack. */
    private fun settle(sheet: Sheet, ref: CellRef) {
        val waiting = ArrayList<Pair<Sheet, CellRef>>()
        val known = HashSet<Pair<Long, CellRef>>()
        waiting += sheet to ref
        known += sheet.id to ref
        while (waiting.isNotEmpty()) {
            val (s, r) = waiting.last()
            try {
                result(s, r)
                waiting.removeAt(waiting.lastIndex)
                known -= s.id to r
            } catch (t: TooDeep) {
                if (known.add(t.sheet.id to t.ref)) waiting += t.sheet to t.ref
                else store(t.sheet, t.ref, inCircle(t.sheet, t.ref))
            }
        }
    }

    private fun store(sheet: Sheet, ref: CellRef, result: Result) = result.also { cache.getOrPut(sheet) { HashMap() }[ref] = it }

    private fun inCircle(sheet: Sheet, ref: CellRef): Result =
        sheet.cachedValues[ref]?.let { Result(it, false) } ?: Result(Value.Err(CYCLE), true)

    private fun result(sheet: Sheet, ref: CellRef): Result {
        cache[sheet]?.get(ref)?.let { return it }
        val raw = sheet.cells[ref]
        var fill: Filled? = null
        if (raw == null || raw.length < 2 || raw[0] != '=') {
            fill = filled(sheet, ref)
            if (fill == null) return store(sheet, ref, Result(if (raw == null) Value.Empty else literal(raw, workbook.commaGroups), sheet.touched.containsKey(ref)))
        }
        val visiting = running.getOrPut(sheet) { HashSet() }
        if (ref in visiting) return inCircle(sheet, ref)
        if (depth >= MAX_DEPTH) throw TooDeep(sheet, ref)
        visiting += ref
        depth++
        try {
            return store(sheet, ref, if (fill != null) part(sheet, ref, raw, fill) else compute(sheet, ref, raw!!.substring(1)))
        } finally {
            depth--
            visiting -= ref
        }
    }

    private fun compute(sheet: Sheet, ref: CellRef, formula: String): Result {
        val stored = sheet.cachedValues[ref]
        val expr = parse(formula) ?: return if (stored != null) Result(stored, false) else Result(Value.Err(ERROR), true)
        val meta = sheet.formulaMeta[ref]
        val ctx = Ctx(sheet, ref, meta?.isArray == true)
        if (stored != null && !mayChange(ctx, ref, expr)) return Result(stored, false)
        val area = meta?.filled(ref)
        if (area != null && isBlocked(sheet, ref, area, meta)) return Result(Value.Err(SPILL), true)
        val value = run(ctx, expr)
        if (stored != null && (value == null || value == UNKNOWN_NAME || value == CIRCLE)) return Result(stored, false)
        val result = value ?: UNKNOWN_NAME
        return if (stored != null && same(stored, result)) Result(stored, false) else Result(result, true)
    }

    /** Whether a formula with a stored value has to be worked out again. */
    private fun mayChange(ctx: Ctx, ref: CellRef, expr: Expr): Boolean {
        if (isVolatile(expr) || ctx.sheet.touched.containsKey(ref)) return true
        if (!anyChange()) return false
        return try { usesChanges(ctx, expr) } catch (_: NotSupported) { false } catch (_: Fault) { true }
    }

    // --- arrays that fill several cells ----------------------------------------------------

    private fun fills(sheet: Sheet): Map<Int, List<Filled>> = fills.getOrPut(sheet) {
        val out = HashMap<Int, ArrayList<Filled>>()
        for ((ref, meta) in sheet.formulaMeta.entries) {
            val area = meta.filled(ref) ?: continue
            val f = Filled(ref, area, meta)
            for (r in area.top..min(area.bottom, area.top + 200_000)) out.getOrPut(r) { ArrayList(1) } += f
        }
        out
    }

    /** The array formula that gives [ref] its value; null when the cell has its own content. */
    private fun filled(sheet: Sheet, ref: CellRef): Filled? {
        if (sheet.formulaMeta.isEmpty()) return null
        val f = fills(sheet)[ref.row]?.firstOrNull { ref in it.area && ref != it.origin } ?: return null
        return if (isOwn(sheet, ref, f.meta)) null else f
    }

    /** Whether a cell in the area of an array has content that did not come from the array. */
    private fun isOwn(sheet: Sheet, ref: CellRef, meta: FormulaMeta) =
        sheet.cells.containsKey(ref) && (meta.isNew || sheet.touched.containsKey(ref))

    private fun isBlocked(sheet: Sheet, origin: CellRef, area: CellArea, meta: FormulaMeta): Boolean =
        sheet.cells.inRows(area.top, min(area.bottom, sheet.maxRow)).any { (r, _) -> r in area && r != origin && isOwn(sheet, r, meta) }

    /** What an array formula gives; null while the values of the file hold. */
    private fun array(sheet: Sheet, f: Filled): Grid? = arrays.getOrPut(f) {
        val formula = sheet.cells[f.origin]?.takeIf { it.length > 1 && it[0] == '=' } ?: return@getOrPut null to Unit
        val expr = parse(formula.substring(1)) ?: return@getOrPut null to Unit
        val ctx = Ctx(sheet, f.origin, true)
        if (sheet.cachedValues[f.origin] != null && !mayChange(ctx, f.origin, expr)) return@getOrPut null to Unit
        if (isBlocked(sheet, f.origin, f.area, f.meta)) return@getOrPut Grid(1, 1, arrayOf(Value.Err(SPILL))) to Unit
        guarded({ Grid(1, 1, arrayOf(Value.Err(it))) }, null) { grid(ctx, operand(ctx, expr)) } to Unit
    }.first

    /** The value that the array [f] puts into [ref]; [raw] is the one from the file. */
    private fun part(sheet: Sheet, ref: CellRef, raw: String?, f: Filled): Result {
        val stored = if (raw == null) Value.Empty else literal(raw, workbook.commaGroups)
        val g = array(sheet, f) ?: return Result(stored, false)
        val r = ref.row - f.origin.row
        val c = ref.col - f.origin.col
        val value = when {
            f.meta.isDynamic -> if (r < g.rows && c < g.cols) g[r, c].let { if (it == Value.Empty) Value.Num(0.0) else it } else Value.Empty
            (g.rows == 1 || r < g.rows) && (g.cols == 1 || c < g.cols) -> g[r, c].let { if (it == Value.Empty) Value.Num(0.0) else it }
            else -> Value.Err(NA)
        }
        return if (same(stored, value)) Result(stored, false) else Result(value, true)
    }

    /**
     * Gives the formula in [ref], which was just entered, the cells it needs for all its values, and keeps other
     * formulas like it as big as what they give now.
     */
    fun arrange(sheet: Sheet? = null, ref: CellRef? = null) {
        if (sheet != null && ref != null) {
            val raw = sheet[ref]
            if (raw.length > 1 && raw[0] == '=' && sheet.formulaMeta[ref] == null && needsArray(sheet, ref, raw.substring(1))) {
                sheet.formulaMeta[ref] = FormulaMeta.array()
                invalidate()
            }
        }
        repeat(3) {
            var changed = false
            for (i in workbook.sheets.indices) {
                var s = workbook.sheets[i]
                var own = s === sheet
                for ((at, meta) in s.formulaMeta.entries.map { it.key to it.value }) {
                    if (!meta.isDynamic) continue
                    val (rows, cols) = size(s, at, meta) ?: continue
                    if (rows == meta.rows && cols == meta.cols) continue
                    // Undo steps and files that are being written keep the sheet as it was.
                    if (!own) { s = workbook.writable(i); own = true }
                    meta.filled(at)?.let { s.empty(it, except = at) }
                    s.formulaMeta[at] = FormulaMeta(meta.attrs, rows, cols, meta.cellAttrs, meta.isNew)
                    s.touched[at] = true
                    changed = true
                }
            }
            if (!changed) return
            invalidate()
        }
    }

    /** How many cells the array formula in [ref] needs; null when that is not known. */
    private fun size(sheet: Sheet, ref: CellRef, meta: FormulaMeta): Pair<Int, Int>? {
        val expr = sheet.cells[ref]?.takeIf { it.length > 1 && it[0] == '=' }?.let { parse(it.substring(1)) } ?: return null
        val ctx = Ctx(sheet, ref, true)
        repeat(1000) {
            try {
                if (sheet.cachedValues[ref] != null && !mayChange(ctx, ref, expr)) return null
                val g = guarded({ Grid(1, 1, arrayOf(Value.Err(it))) }, null) { grid(ctx, operand(ctx, expr)) } ?: return null
                if (g.size > 100_000 || ref.row + g.rows > MAX_ROWS || ref.col + g.cols > MAX_COLS) return if (meta.isNew) 1 to 1 else null
                return g.rows to g.cols
            } catch (t: TooDeep) {
                settle(t.sheet, t.ref)
            }
        }
        return null
    }

    /** Writes the values of array formulas into the cells they fill, as files have them. */
    internal fun storeArrays() {
        for (i in workbook.sheets.indices) {
            val sheet = workbook.sheets[i]
            val values = ArrayList<Pair<CellRef, Value>>()
            for ((ref, meta) in sheet.formulaMeta.entries) {
                val area = meta.filled(ref) ?: continue
                for (r in area.top..area.bottom) for (c in area.left..area.right) {
                    val at = CellRef(r, c)
                    if (at != ref && !isOwn(sheet, at, meta)) values += at to value(sheet, at)
                }
            }
            if (values.isEmpty()) continue
            val target = workbook.writable(i)
            for ((at, v) in values) target.load(
                at,
                when (v) {
                    is Value.Num -> Value.raw(v.v)
                    is Value.Bool -> if (v.v) "TRUE" else "FALSE"
                    is Value.Text -> quoted(v.v)
                    is Value.Err -> if (isError(v.code)) v.code else quoted(v.code)
                    Value.Empty -> ""
                },
            )
        }
    }

    private inline fun <T> guarded(error: (String) -> T, unknown: T, block: () -> T): T = try {
        block()
    } catch (f: Fault) {
        error(f.code)
    } catch (_: NotSupported) {
        unknown
    } catch (_: StackOverflowError) {
        error(NUM)
    } catch (_: ArithmeticException) {
        error(NUM)
    } catch (_: NumberFormatException) {
        error(VALUE)
    } catch (_: java.time.DateTimeException) {
        error(NUM)
    } catch (_: IndexOutOfBoundsException) {
        error(VALUE)
    } catch (_: IllegalArgumentException) {
        error(VALUE)
    }

    /** Null when the formula needs something this app does not know. */
    private fun run(ctx: Ctx, expr: Expr): Value? = guarded({ Value.Err(it) }, null) {
        val v = reduce(ctx, operand(ctx, expr))
        if (v is Value.Num && (v.v.isNaN() || v.v.isInfinite())) Value.Err(NUM) else if (v == Value.Empty) Value.Num(0.0) else v
    }

    private fun same(a: Value, b: Value): Boolean =
        if (a is Value.Num && b is Value.Num) a.v == b.v || abs(a.v - b.v) <= abs(a.v) * 1e-13
        else a == b || (a == Value.Empty && b == Value.Text("")) || (a == Value.Text("") && b == Value.Empty)

    private fun parse(formula: String): Expr? {
        if (parsed.containsKey(formula)) return parsed[formula]
        val e = try {
            FormulaParser.parse(formula)
        } catch (_: FormulaSyntaxException) {
            null
        } catch (_: StackOverflowError) {
            null
        }
        if (parsed.size < 50_000) parsed[formula] = e
        return e
    }

    /** Evaluates an arbitrary formula (without `=`) in the context of [sheet]. */
    fun evaluateFormula(sheet: Sheet, formula: String): Value {
        val expr = parse(formula) ?: return Value.Err(ERROR)
        while (true) {
            try {
                return run(Ctx(sheet, null, false), expr) ?: UNKNOWN_NAME
            } catch (t: TooDeep) {
                settle(t.sheet, t.ref)
            }
        }
    }

    /**
     * Whether [formula] only gives what one expects when it is calculated as an array formula, as with
     * `SUM(A1:A3*B1:B3)`.
     */
    fun needsArray(sheet: Sheet, ref: CellRef, formula: String): Boolean {
        val expr = parse(formula) ?: return false
        reduced = false
        repeat(1000) {
            try {
                run(Ctx(sheet, ref, false), expr)
                return reduced
            } catch (t: TooDeep) {
                settle(t.sheet, t.ref)
            }
        }
        return false
    }

    // --- what has changed since the file was read -------------------------------------------

    private fun anyChange(): Boolean = anyChange ?: workbook.sheets.any { s ->
        s.touched.isNotEmpty() || s.cells.entries.any { (ref, raw) ->
            raw.length > 1 && raw[0] == '=' && (s.cachedValues[ref] == null || VOLATILE_WORD.containsMatchIn(raw))
        }
    }.also { anyChange = it }

    private fun isVolatile(e: Expr): Boolean = when (e) {
        is Expr.Call -> e.name in VOLATILE || ALIASES[key(e.name)] in VOLATILE || e.args.any(::isVolatile)
        is Expr.Binary -> isVolatile(e.left) || isVolatile(e.right)
        is Expr.Unary -> isVolatile(e.expr)
        is Expr.Percent -> isVolatile(e.expr)
        is Expr.Single -> isVolatile(e.expr)
        is Expr.Join -> isVolatile(e.left) || isVolatile(e.right)
        is Expr.Cross -> isVolatile(e.left) || isVolatile(e.right)
        is Expr.Union -> e.items.any(::isVolatile)
        else -> false
    }

    /** Whether a cell that [e] reads has changed, directly or through other formulas. */
    private fun usesChanges(ctx: Ctx, e: Expr): Boolean = when (e) {
        is Expr.Area, is Expr.Span, is Expr.Column -> areas(operand(ctx, e)).any(::changed)
        is Expr.Name -> name(ctx, e).let { (c, expr) -> isVolatile(expr) || usesChanges(c, expr) }
        is Expr.Call -> e.args.any { usesChanges(ctx, it) }
        is Expr.Binary -> usesChanges(ctx, e.left) || usesChanges(ctx, e.right)
        is Expr.Unary -> usesChanges(ctx, e.expr)
        is Expr.Percent -> usesChanges(ctx, e.expr)
        is Expr.Single -> usesChanges(ctx, e.expr)
        // What lies between the two ends is only known once they are worked out.
        is Expr.Join -> areas(operand(ctx, e)).any(::changed) || usesChanges(ctx, e.left) || usesChanges(ctx, e.right)
        is Expr.Cross -> usesChanges(ctx, e.left) || usesChanges(ctx, e.right)
        is Expr.Union -> e.items.any { usesChanges(ctx, it) }
        else -> false
    }

    private fun changed(a: AreaRef): Boolean {
        if (a.area.isCell) return result(a.sheet, CellRef(a.area.top, a.area.left)).fresh
        val key = AreaKey(a.sheet.id, a.area)
        changed[key]?.let { return it }
        val touched = a.sheet.touched
        var found = if (touched.size < 64) touched.keys.any { it in a.area } else touched.inRows(a.area.top, min(a.area.bottom, touched.maxRow)).any { it.key in a.area }
        if (!found) {
            // Only formulas can have changed without being touched.
            val formulas = a.sheet.cells.inRows(a.area.top, min(a.area.bottom, a.sheet.maxRow))
                .filter { it.key in a.area && it.value.length > 1 && it.value[0] == '=' }.map { it.key }.sorted()
            found = formulas.any { result(a.sheet, it).fresh }
        }
        // Or cells that an array formula fills.
        if (!found && !a.sheet.formulaMeta.isEmpty()) {
            found = fills(a.sheet).values.asSequence().flatten().distinct().any { it.area.overlaps(a.area) && array(a.sheet, it) != null }
        }
        changed[key] = found
        return found
    }

    // --- evaluation -----------------------------------------------------------------

    private fun sheetNamed(ctx: Ctx, name: String?): Sheet =
        if (name == null) ctx.sheet else workbook.sheet(name) ?: throw Fault(REF)

    /** The formula behind a defined name, and where it is to be worked out. */
    private fun name(ctx: Ctx, e: Expr.Name): Pair<Ctx, Expr> {
        val home = sheetNamed(ctx, e.sheet)
        val found = workbook.names.filter { it.name.equals(e.name, ignoreCase = true) }
        val name = found.firstOrNull { it.scope == home.id } ?: found.firstOrNull { it.scope == null }
        if (name == null) {
            // A table's name alone means its data.
            if (workbook.sheets.any { s -> s.tables.any { it.name.equals(e.name, ignoreCase = true) } }) return ctx to Expr.Column(e.name, emptySet(), null, null)
            throw Fault(NAME)
        }
        val expr = parse(name.formula.removePrefix("=")) ?: throw NotSupported(e.name)
        if (++names > 50) { names = 0; throw Fault(NAME) }
        return Ctx(home, ctx.cell, ctx.array) to expr
    }
    private var names = 0

    /** An [AreaRef], an [AreaList], a [Grid] or a single [Value]. */
    internal fun operand(ctx: Ctx, e: Expr): Any = when (e) {
        is Expr.Num -> Value.Num(e.v)
        is Expr.Str -> Value.Text(e.v)
        is Expr.Bool -> Value.Bool(e.v)
        is Expr.Error -> Value.Err(e.code)
        is Expr.Missing -> Value.Empty
        is Expr.Area -> AreaRef(sheetNamed(ctx, e.sheet), e.area)
        is Expr.Span -> {
            val from = workbook.sheets.indexOfFirst { it.name.equals(e.first, ignoreCase = true) }
            val to = workbook.sheets.indexOfFirst { it.name.equals(e.last, ignoreCase = true) }
            if (from < 0 || to < 0) throw Fault(REF)
            AreaList((min(from, to)..max(from, to)).map { AreaRef(workbook.sheets[it], e.area) })
        }
        is Expr.Name -> name(ctx, e).let { (c, expr) -> operand(c, expr).also { names = 0 } }
        is Expr.Column -> column(ctx, e)
        is Expr.Table -> Grid.of(e.rows.size, e.rows[0].size) { r, c -> operand(ctx, e.rows[r][c]) as Value }
        is Expr.Union -> AreaList(e.items.flatMap { areas(operand(ctx, it)) })
        is Expr.Join -> {
            val all = areas(operand(ctx, e.left)) + areas(operand(ctx, e.right))
            if (all.isEmpty() || all.any { it.sheet !== all[0].sheet }) throw Fault(VALUE)
            AreaRef(all[0].sheet, CellArea(all.minOf { it.area.top }, all.minOf { it.area.left }, all.maxOf { it.area.bottom }, all.maxOf { it.area.right }))
        }
        is Expr.Cross -> {
            val a = areas(operand(ctx, e.left)).singleOrNull() ?: throw Fault(VALUE)
            val b = areas(operand(ctx, e.right)).singleOrNull() ?: throw Fault(VALUE)
            if (a.sheet !== b.sheet || !a.area.overlaps(b.area)) throw Fault("#NULL!")
            AreaRef(a.sheet, CellArea(max(a.area.top, b.area.top), max(a.area.left, b.area.left), min(a.area.bottom, b.area.bottom), min(a.area.right, b.area.right)))
        }
        is Expr.Single -> intersect(ctx, operand(ctx, e.expr))
        is Expr.Unary -> each(ctx, operand(ctx, e.expr)) { v ->
            if (e.op == '-') num(v).let { if (it is Value.Num) Value.Num(if (it.v == 0.0) 0.0 else -it.v) else it } else v
        }
        is Expr.Percent -> each(ctx, operand(ctx, e.expr)) { v -> num(v).let { if (it is Value.Num) Value.Num(it.v / 100) else it } }
        is Expr.Binary -> binary(ctx, e)
        is Expr.Call -> call(ctx, e)
        is Expr.Unknown -> throw NotSupported(e.text)
    }

    internal fun areas(o: Any): List<AreaRef> = when (o) {
        is AreaRef -> listOf(o)
        is AreaList -> o.areas
        is Value.Err -> throw Fault(o.code)
        else -> throw Fault(VALUE)
    }

    private fun column(ctx: Ctx, e: Expr.Column): AreaRef {
        val at = ctx.cell
        val (sheet, table) = workbook.sheets.firstNotNullOfOrNull { s ->
            s.tables.firstOrNull { t -> if (e.table != null) t.name.equals(e.table, ignoreCase = true) else s === ctx.sheet && at != null && at in t.area }?.let { s to it }
        } ?: throw NotSupported("Table ${e.table}")
        fun index(name: String) = table.columns.indexOfFirst { it.equals(name, ignoreCase = true) }.also { if (it < 0) throw Fault(REF) }
        val first = e.from?.let(::index) ?: 0
        val last = e.to?.let(::index) ?: if (e.from != null) first else table.columns.lastIndex
        val a = table.area
        val dataTop = a.top + table.headerRows
        val dataBottom = a.bottom - table.totalsRows
        val rows = when {
            Expr.Part.THIS_ROW in e.parts -> (at ?: throw Fault(VALUE)).row.let { if (it !in dataTop..dataBottom) throw Fault(VALUE) else it..it }
            Expr.Part.ALL in e.parts -> a.top..a.bottom
            e.parts.isEmpty() -> dataTop..dataBottom
            else -> {
                val top = if (Expr.Part.HEADERS in e.parts) a.top else if (Expr.Part.DATA in e.parts) dataTop else dataBottom + 1
                val bottom = if (Expr.Part.TOTALS in e.parts) a.bottom else if (Expr.Part.DATA in e.parts) dataBottom else dataTop - 1
                if (top > bottom) throw Fault(REF)
                top..bottom
            }
        }
        return AreaRef(sheet, CellArea(rows.first, a.left + min(first, last), rows.last, a.left + max(first, last)))
    }

    /** The values of an area. Big areas end where the sheet has nothing more. */
    internal fun grid(a: AreaRef): Grid {
        val area = a.area
        if (area.isCell) return Grid(1, 1, arrayOf(value(a.sheet, CellRef(area.top, area.left))))
        val rows = if (area.rows <= 1000) area.rows else (min(area.bottom, a.sheet.maxRow) - area.top + 1).coerceAtLeast(1)
        val cols = if (area.cols <= 100) area.cols else (min(area.right, a.sheet.maxCol) - area.left + 1).coerceAtLeast(1)
        val key = AreaKey(a.sheet.id, area)
        grids[key]?.let { return it }
        val g = Grid.of(rows, cols) { r, c -> value(a.sheet, CellRef(area.top + r, area.left + c)) }
        if (gridCells + g.size < 1_000_000) { gridCells += g.size; grids[key] = g }
        return g
    }

    internal fun grid(ctx: Ctx, o: Any): Grid = when (o) {
        is Grid -> o
        is AreaRef -> grid(o)
        is AreaList -> if (o.areas.size == 1) grid(o.areas[0]) else throw Fault(VALUE)
        is Value -> Grid(1, 1, arrayOf(o))
        else -> throw Fault(VALUE)
    }

    /** Row number (from 0) of each key in the single row or column [a], for fast exact lookups. */
    internal fun index(a: AreaRef): HashMap<Any, Int> = indexes.getOrPut(AreaKey(a.sheet.id, a.area)) {
        val g = grid(a)
        HashMap<Any, Int>().also { map -> for (i in 0 until g.size) lookupKey(g.at(i))?.let { k -> if (k !in map) map[k] = i } }
    }

    /** Values that count as equal have the same key; null for empty cells and errors. */
    internal fun lookupKey(v: Value): Any? = when (v) {
        is Value.Num -> java.math.BigDecimal(v.v).round(java.math.MathContext(14)).toDouble().let { if (it == 0.0) 0.0 else it }
        is Value.Text -> fold(v.v)
        is Value.Bool -> v.v
        else -> null
    }

    /** One value of what [o] stands for. */
    internal fun reduce(ctx: Ctx, o: Any): Value = when (o) {
        is Value -> o
        is Grid -> { if (o.size > 1) reduced = true; o.at(0) }
        is AreaRef -> if (ctx.array && !o.area.isCell) grid(o).at(0) else intersect(ctx, o)
        is AreaList -> if (o.areas.size == 1) reduce(ctx, o.areas[0]) else Value.Err(VALUE)
        else -> Value.Err(VALUE)
    }

    /** The cell of an area that is in the row or the column of the formula. */
    private fun intersect(ctx: Ctx, o: Any): Value {
        if (o !is AreaRef) return if (o is Grid) o.at(0) else o as? Value ?: Value.Err(VALUE)
        val a = o.area
        if (a.isCell) return value(o.sheet, CellRef(a.top, a.left))
        reduced = true
        val at = ctx.cell ?: return Value.Err(VALUE)
        return when {
            a.left == a.right && at.row in a.top..a.bottom -> value(o.sheet, CellRef(at.row, a.left))
            a.top == a.bottom && at.col in a.left..a.right -> value(o.sheet, CellRef(a.top, at.col))
            else -> Value.Err(VALUE)
        }
    }

    internal fun scalar(ctx: Ctx, e: Expr): Value = reduce(ctx, operand(ctx, e))

    private fun isMany(o: Any) = (o is AreaRef && !o.area.isCell) || (o is Grid && o.size > 1)

    private inline fun each(ctx: Ctx, o: Any, f: (Value) -> Value): Any {
        if (!isMany(o) || (!ctx.array && o !is Grid)) return f(reduce(ctx, o))
        val g = grid(ctx, o)
        return Grid.of(g.rows, g.cols) { r, c -> f(g[r, c]) }
    }

    private fun binary(ctx: Ctx, e: Expr.Binary): Any {
        // A long sum is a deep tree that leans to the left; walking down it in a loop spares the stack.
        var left: Expr = e
        val steps = ArrayList<Expr.Binary>()
        while (left is Expr.Binary) { steps += left; left = left.left }
        var acc = operand(ctx, left)
        for (i in steps.indices.reversed()) {
            val right = operand(ctx, steps[i].right)
            acc = combine(ctx, steps[i].op, acc, right)
        }
        return acc
    }

    private fun combine(ctx: Ctx, op: String, l: Any, r: Any): Any {
        val arrays = (isMany(l) || isMany(r)) && (ctx.array || l is Grid || r is Grid)
        if (!arrays) return binary(op, reduce(ctx, l), reduce(ctx, r))
        val a = grid(ctx, if (l is AreaRef || l is Grid) l else reduce(ctx, l))
        val b = grid(ctx, if (r is AreaRef || r is Grid) r else reduce(ctx, r))
        return Grid.of(max(a.rows, b.rows), max(a.cols, b.cols)) { row, col -> binary(op, a[row, col], b[row, col]) }
    }

    internal fun binary(op: String, l: Value, r: Value): Value {
        if (l is Value.Err) return l
        if (r is Value.Err) return r
        return when (op) {
            "&" -> Value.Text(text(l) + text(r))
            "=", "<>", "<", ">", "<=", ">=" -> {
                val c = compare(l, r)
                Value.Bool(
                    when (op) {
                        "=" -> c == 0
                        "<>" -> c != 0
                        "<" -> c < 0
                        ">" -> c > 0
                        "<=" -> c <= 0
                        else -> c >= 0
                    },
                )
            }
            else -> {
                val a = num(l) as? Value.Num ?: return num(l)
                val b = num(r) as? Value.Num ?: return num(r)
                val x = a.v
                val y = b.v
                when (op) {
                    "+" -> Value.Num(settled(x + y, x, y))
                    "-" -> Value.Num(settled(x - y, x, y))
                    "*" -> Value.Num(x * y)
                    "/" -> if (y == 0.0) Value.Err(DIV0) else Value.Num(x / y)
                    "^" -> if (x == 0.0 && y == 0.0) Value.Err(NUM) else if (x == 0.0 && y < 0) Value.Err(DIV0) else x.pow(y).let { if (it.isNaN() || it.isInfinite()) Value.Err(NUM) else Value.Num(it) }
                    else -> Value.Err(VALUE)
                }
            }
        }
    }

    /** What is left of two numbers that only differ by rounding is nothing: `0.1+0.2-0.3` is 0. */
    private fun settled(result: Double, x: Double, y: Double): Double =
        if (result != 0.0 && abs(result) < max(abs(x), abs(y)) * 3e-16) 0.0 else result

    private val collator = Collator.getInstance(locale).apply { strength = Collator.SECONDARY }

    /** Text without the difference between small and capital letters. */
    internal fun fold(s: String): String = buildString(s.length) { for (c in s) append(c.uppercaseChar().lowercaseChar()) }

    internal fun sameText(a: String, b: String): Boolean = a.equals(b, ignoreCase = true)

    internal fun compare(a: Value, b: Value): Int {
        fun rank(v: Value) = when (v) {
            is Value.Num, Value.Empty -> 0
            is Value.Text -> 1
            is Value.Bool -> 2
            is Value.Err -> 3
        }
        // Empty is equal to 0, to "" and to FALSE.
        if (a == Value.Empty && b is Value.Text) return if (b.v.isEmpty()) 0 else -1
        if (b == Value.Empty && a is Value.Text) return if (a.v.isEmpty()) 0 else 1
        if (a == Value.Empty && b is Value.Bool) return if (b.v) -1 else 0
        if (b == Value.Empty && a is Value.Bool) return if (a.v) 1 else 0
        val ra = rank(a)
        val rb = rank(b)
        if (ra != rb) return ra.compareTo(rb)
        return when (a) {
            is Value.Num, Value.Empty -> {
                val x = (a as? Value.Num)?.v ?: 0.0
                val y = (b as? Value.Num)?.v ?: 0.0
                if (x == y || abs(x - y) <= max(abs(x), abs(y)) * 5e-16) 0 else x.compareTo(y)
            }
            is Value.Text -> {
                val y = (b as Value.Text).v
                if (sameText(a.v, y)) 0 else collator.compare(a.v, y).let { if (it != 0) it else a.v.compareTo(y, ignoreCase = true) }
            }
            is Value.Bool -> a.v.compareTo((b as Value.Bool).v)
            else -> 0
        }
    }

    private fun call(ctx: Ctx, e: Expr.Call): Any {
        val name = ALIASES[key(e.name)] ?: e.name
        val fn = Functions.all[name] ?: throw NotSupported(name)
        if (e.args.size < fn.min || e.args.size > fn.max) throw Fault(VALUE)
        if (!fn.scalar) return fn.run(Args(this, ctx, e.args, null))
        // A function of single values is worked out for each value of an area when the formula calculates with arrays.
        val given = e.args.map { if (it is Expr.Missing) Value.Empty else operand(ctx, it) }
        val many = given.any { isMany(it) && (ctx.array || it is Grid) }
        if (!many) return fn.run(Args(this, ctx, e.args, given.map { reduce(ctx, it) }))
        val grids = given.map { grid(ctx, it) }
        return Grid.of(grids.maxOf { it.rows }, grids.maxOf { it.cols }) { r, c ->
            try {
                reduce(ctx, fn.run(Args(this, ctx, e.args, grids.map { it[r, c] })))
            } catch (f: Fault) {
                Value.Err(f.code)
            }
        }
    }

    // --- coercion -------------------------------------------------------------------

    internal fun num(v: Value): Value = when (v) {
        is Value.Num -> v
        is Value.Bool -> Value.Num(if (v.v) 1.0 else 0.0)
        Value.Empty -> Value.Num(0.0)
        is Value.Text -> number(v.v)?.let { Value.Num(it) } ?: Value.Err(VALUE)
        is Value.Err -> v
    }

    /** A number, date, time or percentage written as text. */
    internal fun number(text: String): Double? =
        parseNumber(text) ?: NumberFormat.parseInput(text, locale)?.let { (n, format) -> if (NumberFormat.isDate(format) && n >= 1) n - workbook.dateOffset else n }

    internal fun truthy(v: Value): Value = when (v) {
        is Value.Bool -> v
        is Value.Num -> Value.Bool(v.v != 0.0)
        Value.Empty -> Value.Bool(false)
        is Value.Text -> when (v.v.uppercase(Locale.ROOT)) {
            "TRUE", "DOĞRU" -> Value.Bool(true)
            "FALSE", "YANLIŞ" -> Value.Bool(false)
            else -> Value.Err(VALUE)
        }
        is Value.Err -> v
    }

    internal fun text(v: Value): String = if (v is Value.Num) Value.plain(v.v) else v.display()

    /** The day a stored number stands for. */
    internal fun date(serial: Double): LocalDate {
        val days = floor(serial + 1e-9).toLong() + workbook.dateOffset
        if (days < 0 || days > 2_958_465) throw Fault(NUM)
        // Excel counts a 29 February 1900 that never was, so the days before it are one off.
        return EPOCH.plusDays(if (days in 1..59) days + 1 else days)
    }

    internal fun serial(date: LocalDate): Double {
        val days = date.toEpochDay() - EPOCH.toEpochDay()
        return ((if (days in 1..60) days - 1 else days) - workbook.dateOffset).toDouble()
    }

    companion object {
        const val DIV0 = "#DIV/0!"
        const val VALUE = "#VALUE!"
        const val REF = "#REF!"
        const val NAME = "#NAME?"
        const val NUM = "#NUM!"
        const val CYCLE = "#CYCLE!"
        const val NA = "#N/A"
        const val SPILL = "#SPILL!"
        const val CALC = "#CALC!"
        /** The formula cannot be read at all. */
        const val ERROR = "#ERROR!"

        private const val MAX_DEPTH = 48
        private val UNKNOWN_NAME = Value.Err(NAME)
        private val CIRCLE = Value.Err(CYCLE)
        private val EPOCH = LocalDate.of(1899, 12, 30)

        /** Their result depends on more than the cells they mention. */
        private val VOLATILE = setOf(
            "TODAY", "NOW", "RAND", "RANDBETWEEN", "OFFSET", "INDIRECT", "ROW", "COLUMN", "ROWS", "COLUMNS", "FORMULATEXT", "ISFORMULA",
        )
        private val VOLATILE_WORD = Regex("(?i)\\b(TODAY|NOW|RAND|RANDBETWEEN|OFFSET|INDIRECT|BUGÜN|ŞİMDİ)\\(")

        internal fun key(name: String) = name.replace('İ', 'I')

        /** Turkish Excel function names mapped to their English equivalents. */
        val ALIASES: Map<String, String> = FunctionNames.TURKISH.entries.associate { (english, turkish) -> key(turkish) to english } +
            FunctionNames.OLD_TURKISH.mapKeys { key(it.key) }

        /** Functions offered in the editor's menu. */
        val FUNCTIONS = listOf(
            "SUM", "AVERAGE", "MIN", "MAX", "PRODUCT", "COUNT", "COUNTA", "COUNTBLANK", "IF", "IFERROR",
            "AND", "OR", "NOT", "ROUND", "ROUNDUP", "ROUNDDOWN", "ABS", "INT", "SQRT", "POWER", "MOD", "PI",
            "CONCAT", "TEXTJOIN", "LEN", "UPPER", "LOWER", "PROPER", "TRIM", "LEFT", "RIGHT", "MID", "FIND", "SUBSTITUTE",
            "SUMIF", "COUNTIF", "AVERAGEIF", "SUMIFS", "COUNTIFS", "AVERAGEIFS", "SUMPRODUCT", "IFS", "SWITCH",
            "VLOOKUP", "HLOOKUP", "INDEX", "MATCH", "XLOOKUP", "TODAY", "NOW", "DATE", "YEAR", "MONTH", "DAY",
            "WEEKDAY", "DATEDIF", "EDATE", "EOMONTH", "NETWORKDAYS", "TEXT", "VALUE", "MEDIAN", "STDEV", "LARGE", "SMALL", "RANK", "PMT",
        )

        private val decimalComma = Regex("^[+-]?\\d+,\\d+$")
        private val groupedComma = Regex("^[+-]?\\d{1,3}(\\.\\d{3})+,\\d+$")
        private val groupedDot = Regex("^[+-]?\\d{1,3}(,\\d{3})+\\.\\d+$")
        private val severalCommas = Regex("^[+-]?\\d{1,3}(,\\d{3}){2,}$")
        private val severalDots = Regex("^[+-]?\\d{1,3}(\\.\\d{3}){2,}$")
        private val oneComma = Regex("^[+-]?\\d{1,3},\\d{3}$")
        private val decimalPoint = Regex("^[+-]?(\\d+\\.?\\d*|\\.\\d+)([eE][+-]?\\d+)?$")

        /**
         * Parses user-typed numbers: `12`, `-3.5`, `3,5` (Turkish decimal comma), `1.250,50` and `1,250.50`
         * (thousands and decimals, as in CSV files), `1e3`, `45%`. With [commaGroups], `1,250` is a thousand.
         */
        fun parseNumber(s: String, commaGroups: Boolean = false): Double? {
            val t = s.trim()
            if (t.isEmpty() || t.length > 400) return null
            val c = t[t.length - 1]
            if (c == '%') return parseNumber(t.dropLast(1), commaGroups)?.div(100)
            if (c !in '0'..'9' && c != '.') return null
            val plain = when {
                decimalPoint.matches(t) -> t
                commaGroups && oneComma.matches(t) -> t.replace(",", "")
                decimalComma.matches(t) -> t.replace(',', '.')
                groupedComma.matches(t) -> t.replace(".", "").replace(',', '.')
                groupedDot.matches(t) || severalCommas.matches(t) -> t.replace(",", "")
                severalDots.matches(t) -> t.replace(".", "")
                else -> return null
            }
            return plain.toDoubleOrNull()?.takeIf { !it.isNaN() && !it.isInfinite() }
        }

        private val ERRORS = setOf(
            "#NULL!", DIV0, VALUE, REF, NAME, NUM, NA, "#GETTING_DATA", SPILL, CALC, "#FIELD!", "#BLOCKED!", "#CONNECT!",
            "#UNKNOWN!", "#BUSY!", "#PYTHON!", "#EXTERNAL!", "#TIMEOUT!",
        )

        fun isError(text: String) = text in ERRORS

        fun literal(raw: String, commaGroups: Boolean = false): Value {
            if (raw.startsWith("'")) return Value.Text(raw.substring(1))
            parseNumber(raw, commaGroups)?.let { return Value.Num(it) }
            return when {
                raw.equals("TRUE", ignoreCase = true) -> Value.Bool(true)
                raw.equals("FALSE", ignoreCase = true) -> Value.Bool(false)
                raw.startsWith("#") && raw in ERRORS -> Value.Err(raw)
                else -> Value.Text(raw)
            }
        }

        /** [text] as cell content that is read back as text, with an apostrophe where it would be taken for something else. */
        fun quoted(text: String): String =
            if (text.startsWith("=") || text.startsWith("'") || literal(text) !is Value.Text) "'$text" else text
    }
}
