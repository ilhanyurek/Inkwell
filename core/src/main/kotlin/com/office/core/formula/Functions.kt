package com.office.core.formula

import com.office.core.sheet.CellArea
import com.office.core.sheet.CellRef
import com.office.core.sheet.NumberFormat
import com.office.core.sheet.Value
import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.temporal.ChronoUnit
import java.time.temporal.IsoFields
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sign
import kotlin.math.sqrt
import kotlin.math.truncate

/** The arguments of a function call. For functions of single values they are [given], worked out already. */
internal class Args(val engine: FormulaEngine, val ctx: Ctx, val exprs: List<Expr>, private val given: List<Value>?) {
    val size get() = exprs.size

    fun has(i: Int) = i < size && exprs[i] !is Expr.Missing

    /** The value as it is, errors too. */
    fun raw(i: Int): Value = if (i >= size) Value.Empty else given?.get(i) ?: engine.scalar(ctx, exprs[i])

    fun value(i: Int): Value = raw(i).also { if (it is Value.Err) throw Fault(it.code) }

    fun num(i: Int): Double = number(value(i))
    fun num(i: Int, default: Double): Double = if (has(i)) num(i) else default
    fun int(i: Int): Int = whole(num(i))
    fun int(i: Int, default: Int): Int = if (has(i)) int(i) else default
    fun text(i: Int): String = engine.text(value(i))
    fun flag(i: Int): Boolean = truth(value(i))
    fun flag(i: Int, default: Boolean): Boolean = if (i < size) (if (exprs[i] is Expr.Missing) false else flag(i)) else default
    fun date(i: Int): LocalDate = engine.date(num(i))

    fun number(v: Value): Double = when (val n = engine.num(v)) {
        is Value.Num -> n.v
        is Value.Err -> throw Fault(n.code)
        else -> throw Fault(FormulaEngine.VALUE)
    }

    fun truth(v: Value): Boolean = when (val t = engine.truthy(v)) {
        is Value.Bool -> t.v
        is Value.Err -> throw Fault(t.code)
        else -> throw Fault(FormulaEngine.VALUE)
    }

    fun whole(d: Double): Int = truncate(d).let { if (abs(it) > Int.MAX_VALUE) throw Fault(FormulaEngine.NUM) else it.toInt() }

    /** What argument [i] stands for: an area, a grid or a value. Functions over arrays calculate cell by cell inside. */
    fun operand(i: Int, array: Boolean = false): Any = given?.get(i) ?: engine.operand(if (array) ctx.inArray() else ctx, exprs[i])

    fun grid(i: Int): Grid = engine.grid(ctx, operand(i, array = true))

    fun area(i: Int): AreaRef {
        if (i >= size) throw Fault(FormulaEngine.VALUE)
        return engine.areas(operand(i)).singleOrNull() ?: throw Fault(FormulaEngine.VALUE)
    }

    /** Every value of the arguments from [from] on, areas cell by cell; the flag tells that it was written as an argument itself. */
    inline fun each(from: Int = 0, until: Int = size, f: (Value, Boolean) -> Unit) {
        for (i in from until until) {
            if (exprs[i] is Expr.Missing) { f(Value.Num(0.0), true); continue }
            when (val o = operand(i)) {
                is Value -> f(o, true)
                is Grid -> for (k in 0 until o.size) f(o.at(k), false)
                else -> for (a in engine.areas(o)) engine.grid(a).let { g -> for (k in 0 until g.size) f(g.at(k), false) }
            }
        }
    }

    /** The numbers among the arguments: text and blanks in areas are skipped, an error ends the calculation. */
    fun numbers(from: Int = 0, until: Int = size): DoubleArray {
        var out = DoubleArray(16)
        var n = 0
        each(from, until) { v, direct ->
            val d = when {
                v is Value.Num -> v.v
                v is Value.Err -> throw Fault(v.code)
                direct -> number(v)
                else -> null
            }
            if (d != null) {
                if (n == out.size) out = out.copyOf(n * 2)
                out[n++] = d
            }
        }
        return out.copyOf(n)
    }

    fun fail(code: String): Nothing = throw Fault(code)
}

internal class Fn(val min: Int, val max: Int, val scalar: Boolean, val run: Args.() -> Any)

internal object Functions {

    val all = HashMap<String, Fn>(400)

    private const val MANY = 255

    /** A function of single values; [run] is called for each of them when the formula calculates with arrays. */
    private fun one(name: String, min: Int, max: Int = min, run: Args.() -> Any) { all[name] = Fn(min, max, true, run) }

    /** A function that looks at its arguments itself. */
    private fun fn(name: String, min: Int, max: Int = min, run: Args.() -> Any) { all[name] = Fn(min, max, false, run) }

    private fun same(name: String, vararg others: String) { for (o in others) all[o] = all.getValue(name) }

    private fun n(d: Double): Value = if (d.isNaN() || d.isInfinite()) Value.Err(FormulaEngine.NUM) else Value.Num(d)
    private fun n(i: Int): Value = Value.Num(i.toDouble())
    private fun t(s: String): Value = if (s.length > 32_767) throw Fault(FormulaEngine.VALUE) else Value.Text(s)
    private fun b(v: Boolean): Value = Value.Bool(v)

    private fun math(name: String, f: (Double) -> Double) = one(name, 1) { n(f(num(0))) }
    private fun stat(name: String, f: Args.(DoubleArray) -> Double) = fn(name, 1, MANY) { n(f(numbers())) }

    init {
        numbers()
        statistics()
        logic()
        texts()
        lookups()
        arrays()
        dates()
        questions()
        money()
    }

    // --- numbers -------------------------------------------------------------------------

    /** [x] with [digits] decimals, counted on its decimal digits as people do: 2.675 is rounded to 2.68. */
    private fun round(x: Double, digits: Int, mode: RoundingMode): Double {
        if (x == 0.0 || digits > 15 && abs(x) >= 1 || digits > 300) return x
        if (digits < -308) return 0.0
        return BigDecimal(x).round(MathContext(15)).setScale(digits, mode).toDouble()
    }

    /** [x] / [step] without the last bit of noise, so that 0.3 / 0.1 counts as 3. */
    private fun quotient(x: Double, step: Double): Double = BigDecimal(x / step).round(MathContext(14)).toDouble()

    private fun ceiling(x: Double, step: Double) = if (step == 0.0) 0.0 else round(ceil(quotient(x, step)) * step, 14, RoundingMode.HALF_UP)
    private fun floorTo(x: Double, step: Double) = if (step == 0.0) 0.0 else round(floor(quotient(x, step)) * step, 14, RoundingMode.HALF_UP)

    private fun gcd(a: Double, b: Double): Double { var x = a; var y = b; while (y != 0.0) { val r = x % y; x = y; y = r }; return x }

    private fun factorial(v: Double): Double {
        val k = floor(v).toInt()
        if (v < 0 || k > 170) throw Fault(FormulaEngine.NUM)
        var r = 1.0
        for (i in 2..k) r *= i
        return r
    }

    private fun numbers() {
        stat("SUM") { it.sum() }
        stat("PRODUCT") { if (it.isEmpty()) 0.0 else it.fold(1.0) { a, x -> a * x } }
        stat("SUMSQ") { it.sumOf { x -> x * x } }
        math("ABS") { abs(it) }
        math("INT") { floor(quotient(it, 1.0)).let { f -> if (abs(it) >= 1e14) floor(it) else f } }
        math("SIGN") { sign(it) }
        math("SQRT") { sqrt(it) }
        math("EXP") { exp(it) }
        math("LN") { if (it <= 0) Double.NaN else ln(it) }
        math("LOG10") { if (it <= 0) Double.NaN else kotlin.math.log10(it) }
        one("LOG", 1, 2) {
            val x = num(0)
            val base = num(1, 10.0)
            if (x <= 0 || base <= 0) fail(FormulaEngine.NUM)
            if (base == 1.0) fail(FormulaEngine.DIV0)
            n(if (base == 10.0) kotlin.math.log10(x) else ln(x) / ln(base))
        }
        math("SIN") { kotlin.math.sin(it) }
        math("COS") { kotlin.math.cos(it) }
        math("TAN") { kotlin.math.tan(it) }
        math("ASIN") { kotlin.math.asin(it) }
        math("ACOS") { kotlin.math.acos(it) }
        math("ATAN") { kotlin.math.atan(it) }
        math("SINH") { kotlin.math.sinh(it) }
        math("COSH") { kotlin.math.cosh(it) }
        math("TANH") { kotlin.math.tanh(it) }
        one("ATAN2", 2) { if (num(0) == 0.0 && num(1) == 0.0) fail(FormulaEngine.DIV0) else n(kotlin.math.atan2(num(1), num(0))) }
        math("RADIANS") { Math.toRadians(it) }
        math("DEGREES") { Math.toDegrees(it) }
        fn("PI", 0) { n(Math.PI) }
        one("POWER", 2) { engine.binary("^", Value.Num(num(0)), Value.Num(num(1))) }
        one("MOD", 2) {
            val a = num(0)
            val d = num(1)
            if (d == 0.0) fail(FormulaEngine.DIV0)
            val r = a - d * floor(quotient(a, d))
            n(if (abs(r) < abs(d) * 1e-14) 0.0 else r)
        }
        one("QUOTIENT", 2) { if (num(1) == 0.0) fail(FormulaEngine.DIV0) else n(truncate(quotient(num(0), num(1)))) }
        one("ROUND", 1, 2) { n(round(num(0), int(1, 0), RoundingMode.HALF_UP)) }
        one("ROUNDUP", 1, 2) { n(round(num(0), int(1, 0), RoundingMode.UP)) }
        one("ROUNDDOWN", 1, 2) { n(round(num(0), int(1, 0), RoundingMode.DOWN)) }
        same("ROUNDDOWN", "TRUNC")
        one("MROUND", 2) {
            val x = num(0)
            val step = num(1)
            if (step == 0.0 || x == 0.0) n(0.0)
            else if (x * step < 0) fail(FormulaEngine.NUM)
            else n(round(round(quotient(x, step), 0, RoundingMode.HALF_UP) * step, 14, RoundingMode.HALF_UP))
        }
        one("CEILING", 2) { if (num(0) > 0 && num(1) < 0) fail(FormulaEngine.NUM) else n(ceiling(num(0), num(1))) }
        one("FLOOR", 2) {
            if (num(0) > 0 && num(1) < 0) fail(FormulaEngine.NUM)
            if (num(1) == 0.0 && num(0) != 0.0) fail(FormulaEngine.DIV0)
            n(floorTo(num(0), num(1)))
        }
        one("CEILING.MATH", 1, 3) {
            val x = num(0)
            val step = abs(num(1, 1.0))
            n(if (x < 0 && num(2, 0.0) != 0.0) floorTo(x, step) else ceiling(x, step))
        }
        one("FLOOR.MATH", 1, 3) {
            val x = num(0)
            val step = abs(num(1, 1.0))
            n(if (x < 0 && num(2, 0.0) != 0.0) ceiling(x, step) else floorTo(x, step))
        }
        one("CEILING.PRECISE", 1, 2) { n(ceiling(num(0), abs(num(1, 1.0)))) }
        one("FLOOR.PRECISE", 1, 2) { n(floorTo(num(0), abs(num(1, 1.0)))) }
        same("CEILING.PRECISE", "ISO.CEILING")
        math("EVEN") { sign(it) * ceil(abs(it) / 2) * 2 }
        math("ODD") { if (it == 0.0) 1.0 else sign(it) * (ceil((abs(it) - 1) / 2).coerceAtLeast(0.0) * 2 + 1) }
        math("FACT") { factorial(it) }
        one("COMBIN", 2) {
            val a = floor(num(0))
            val k = floor(num(1))
            if (k < 0 || a < k) fail(FormulaEngine.NUM)
            var r = 1.0
            for (i in 1..min(k, a - k).coerceAtMost(1e6).toInt()) r = r * (a - min(k, a - k) + i) / i
            n(if (r < 1e15) Math.rint(r) else r)
        }
        one("PERMUT", 2) {
            val a = floor(num(0))
            val k = floor(num(1))
            if (k < 0 || a < k) fail(FormulaEngine.NUM)
            var r = 1.0
            var i = 0
            while (i < k && !r.isInfinite()) { r *= a - i; i++ }
            n(r)
        }
        stat("GCD") { l -> l.fold(0.0) { a, x -> if (x < 0) Double.NaN else gcd(a, floor(x)) } }
        stat("LCM") { l -> l.fold(1.0) { a, x -> if (x < 0) Double.NaN else if (x == 0.0) 0.0 else a / gcd(a, floor(x)) * floor(x) } }
        fn("RAND", 0) { n(Math.random()) }
        one("RANDBETWEEN", 2) {
            val from = ceil(num(0))
            val to = floor(num(1))
            if (to < from) fail(FormulaEngine.NUM) else n(from + floor(Math.random() * (to - from + 1)))
        }
        fn("SUMPRODUCT", 1, MANY) {
            val grids = exprs.indices.map { grid(it) }
            val rows = grids.maxOf { it.rows }
            val cols = grids.maxOf { it.cols }
            // Areas of whole columns end at different rows; anything else has to match.
            val sizes = exprs.indices.map { i -> (operand(i, array = true) as? AreaRef)?.area?.let { it.rows to it.cols } ?: (grids[i].rows to grids[i].cols) }
            if (sizes.distinct().size > 1) fail(FormulaEngine.VALUE)
            var sum = 0.0
            for (r in 0 until rows) for (c in 0 until cols) {
                var p = 1.0
                for (g in grids) {
                    val v = if (r < g.rows && c < g.cols) g[r, c] else Value.Empty
                    if (v is Value.Err) fail(v.code)
                    p *= if (v is Value.Num) v.v else 0.0
                }
                sum += p
            }
            n(sum)
        }
        fn("SUBTOTAL", 2, MANY) {
            // Results of other subtotals and rows that are hidden (codes from 101 on) are left out.
            val code = int(0)
            aggregate(code % 100, code > 100, false, 1)
        }
        fn("AGGREGATE", 3, MANY) {
            val code = int(0)
            val option = int(1)
            if (code > 13) {
                val values = kept(2, 3, hidden = option in setOf(1, 3, 5, 7), errors = option in setOf(2, 3, 6, 7), subtotals = option in 0..3)
                val k = num(3)
                n(when (code) {
                    14 -> nth(values, values.size - int(3))
                    15 -> nth(values, int(3) - 1)
                    16 -> percentile(values, k)
                    17 -> percentile(values, floor(k) / 4)
                    else -> throw NotSupported("AGGREGATE $code")
                })
            } else {
                aggregate(code, option in setOf(1, 3, 5, 7), option in setOf(2, 3, 6, 7), 2, subtotals = option in 0..3)
            }
        }
    }

    private fun Args.kept(from: Int, until: Int, hidden: Boolean, errors: Boolean, subtotals: Boolean): DoubleArray {
        val out = ArrayList<Double>()
        for (i in from until until) {
            val o = operand(i)
            if (o is Value || o is Grid) { each(i, i + 1) { v, _ -> if (v is Value.Num) out += v.v else if (v is Value.Err && !errors) fail(v.code) }; continue }
            for (a in engine.areas(o)) {
                val g = engine.grid(a)
                for (r in 0 until g.rows) {
                    if (hidden && a.sheet.isRowHidden(a.area.top + r)) continue
                    for (c in 0 until g.cols) {
                        val v = g[r, c]
                        if (v is Value.Empty || v is Value.Text) continue
                        if (subtotals && SUBTOTALS.containsMatchIn(a.sheet[CellRef(a.area.top + r, a.area.left + c)])) continue
                        if (v is Value.Err && !errors) fail(v.code)
                        if (v is Value.Num) out += v.v
                    }
                }
            }
        }
        return out.toDoubleArray()
    }

    private val SUBTOTALS = Regex("^=.*\\b(SUBTOTAL|AGGREGATE)\\(", RegexOption.IGNORE_CASE)

    private fun Args.aggregate(code: Int, hidden: Boolean, errors: Boolean, from: Int, subtotals: Boolean = true): Value {
        if (code == 3) {
            var count = 0
            for (i in from until size) for (a in engine.areas(operand(i))) {
                val g = engine.grid(a)
                for (r in 0 until g.rows) {
                    if (hidden && a.sheet.isRowHidden(a.area.top + r)) continue
                    for (c in 0 until g.cols) if (g[r, c] != Value.Empty && !SUBTOTALS.containsMatchIn(a.sheet[CellRef(a.area.top + r, a.area.left + c)])) count++
                }
            }
            return n(count)
        }
        val l = kept(from, size, hidden, errors, subtotals)
        return when (code) {
            1 -> if (l.isEmpty()) Value.Err(FormulaEngine.DIV0) else n(l.average())
            2 -> n(l.size)
            4 -> n(l.maxOrNull() ?: 0.0)
            5 -> n(l.minOrNull() ?: 0.0)
            6 -> n(l.fold(1.0) { a, x -> a * x })
            7 -> n(sqrt(variance(l, 1)))
            8 -> n(sqrt(variance(l, 0)))
            9 -> n(l.sum())
            10 -> n(variance(l, 1))
            11 -> n(variance(l, 0))
            12 -> n(median(l))
            13 -> n(mode(l))
            else -> fail(FormulaEngine.VALUE)
        }
    }

    // --- statistics ------------------------------------------------------------------------

    private fun variance(l: DoubleArray, less: Int): Double {
        if (l.size - less < 1) throw Fault(FormulaEngine.DIV0)
        val m = l.average()
        return l.sumOf { (it - m) * (it - m) } / (l.size - less)
    }

    private fun median(l: DoubleArray): Double {
        if (l.isEmpty()) throw Fault(FormulaEngine.NUM)
        val s = l.sortedArray()
        return if (s.size % 2 == 1) s[s.size / 2] else (s[s.size / 2 - 1] + s[s.size / 2]) / 2
    }

    private fun mode(l: DoubleArray): Double {
        val counts = LinkedHashMap<Double, Int>()
        for (x in l) counts[x] = (counts[x] ?: 0) + 1
        val best = counts.values.maxOrNull() ?: 0
        if (best < 2) throw Fault(FormulaEngine.NA)
        return counts.entries.first { it.value == best }.key
    }

    private fun nth(l: DoubleArray, index: Int): Double = if (index !in l.indices) throw Fault(FormulaEngine.NUM) else l.sortedArray()[index]

    private fun percentile(l: DoubleArray, k: Double): Double {
        if (l.isEmpty() || k < 0 || k > 1) throw Fault(FormulaEngine.NUM)
        val s = l.sortedArray()
        val at = k * (s.size - 1)
        val low = floor(at).toInt()
        return if (low + 1 >= s.size) s[low] else s[low] + (at - low) * (s[low + 1] - s[low])
    }

    /** The pairs of numbers in two areas of the same size. */
    private fun Args.pairs(y: Int, x: Int): Pair<DoubleArray, DoubleArray> {
        val a = grid(y)
        val c = grid(x)
        if (a.size != c.size) fail(FormulaEngine.NA)
        val ys = ArrayList<Double>()
        val xs = ArrayList<Double>()
        for (i in 0 until a.size) {
            val p = a.at(i)
            val q = c.at(i)
            if (p is Value.Err) fail(p.code)
            if (q is Value.Err) fail(q.code)
            if (p is Value.Num && q is Value.Num) { ys += p.v; xs += q.v }
        }
        if (xs.isEmpty()) fail(FormulaEngine.DIV0)
        return ys.toDoubleArray() to xs.toDoubleArray()
    }

    private fun slope(ys: DoubleArray, xs: DoubleArray): Double {
        val mx = xs.average()
        val my = ys.average()
        val below = xs.sumOf { (it - mx) * (it - mx) }
        if (below == 0.0) throw Fault(FormulaEngine.DIV0)
        return xs.indices.sumOf { (xs[it] - mx) * (ys[it] - my) } / below
    }

    private fun correlation(ys: DoubleArray, xs: DoubleArray): Double {
        val mx = xs.average()
        val my = ys.average()
        val below = sqrt(xs.sumOf { (it - mx) * (it - mx) } * ys.sumOf { (it - my) * (it - my) })
        if (below == 0.0) throw Fault(FormulaEngine.DIV0)
        return xs.indices.sumOf { (xs[it] - mx) * (ys[it] - my) } / below
    }

    private fun statistics() {
        stat("AVERAGE") { if (it.isEmpty()) fail(FormulaEngine.DIV0) else it.average() }
        stat("MIN") { it.minOrNull() ?: 0.0 }
        stat("MAX") { it.maxOrNull() ?: 0.0 }
        fn("COUNT", 1, MANY) {
            var count = 0
            each { v, direct -> if (v is Value.Num || direct && v !is Value.Err && v != Value.Empty && engine.num(v) is Value.Num) count++ }
            n(count)
        }
        fn("COUNTA", 1, MANY) { var count = 0; each { v, _ -> if (v != Value.Empty) count++ }; n(count) }
        fn("COUNTBLANK", 1) {
            var blank = 0L
            for (a in engine.areas(operand(0))) {
                val g = engine.grid(a)
                blank += a.area.rows.toLong() * a.area.cols
                for (i in 0 until g.size) g.at(i).let { v -> if (v != Value.Empty && !(v is Value.Text && v.v.isEmpty())) blank-- }
            }
            n(blank.toDouble())
        }
        fun loose(args: Args): DoubleArray {
            val out = ArrayList<Double>()
            args.each { v, _ -> when (v) {
                is Value.Num -> out += v.v
                is Value.Bool -> out += if (v.v) 1.0 else 0.0
                is Value.Text -> out += 0.0
                is Value.Err -> args.fail(v.code)
                Value.Empty -> {}
            } }
            return out.toDoubleArray()
        }
        fn("AVERAGEA", 1, MANY) { loose(this).let { if (it.isEmpty()) fail(FormulaEngine.DIV0) else n(it.average()) } }
        fn("MINA", 1, MANY) { n(loose(this).minOrNull() ?: 0.0) }
        fn("MAXA", 1, MANY) { n(loose(this).maxOrNull() ?: 0.0) }
        stat("MEDIAN") { median(it) }
        stat("MODE") { mode(it) }
        same("MODE", "MODE.SNGL")
        stat("STDEV") { sqrt(variance(it, 1)) }
        same("STDEV", "STDEV.S")
        stat("STDEVP") { sqrt(variance(it, 0)) }
        same("STDEVP", "STDEV.P")
        stat("VAR") { variance(it, 1) }
        same("VAR", "VAR.S")
        stat("VARP") { variance(it, 0) }
        same("VARP", "VAR.P")
        stat("AVEDEV") { l -> if (l.isEmpty()) fail(FormulaEngine.NUM) else l.average().let { m -> l.sumOf { abs(it - m) } / l.size } }
        stat("DEVSQ") { l -> l.average().let { m -> l.sumOf { (it - m) * (it - m) } } }
        stat("GEOMEAN") { l -> if (l.isEmpty() || l.any { it <= 0 }) fail(FormulaEngine.NUM) else exp(l.sumOf { ln(it) } / l.size) }
        stat("HARMEAN") { l -> if (l.isEmpty() || l.any { it <= 0 }) fail(FormulaEngine.NUM) else l.size / l.sumOf { 1 / it } }
        fn("LARGE", 2) { numbers(0, 1).let { n(nth(it, it.size - int(1))) } }
        fn("SMALL", 2) { n(nth(numbers(0, 1), int(1) - 1)) }
        fn("PERCENTILE", 2) { n(percentile(numbers(0, 1), num(1))) }
        same("PERCENTILE", "PERCENTILE.INC")
        fn("QUARTILE", 2) { n(percentile(numbers(0, 1), floor(num(1)) / 4)) }
        same("QUARTILE", "QUARTILE.INC")
        fn("RANK", 2, 3) {
            val x = num(0)
            val l = numbers(1, 2)
            if (l.none { it == x }) fail(FormulaEngine.NA)
            n(1 + if (num(2, 0.0) != 0.0) l.count { it < x } else l.count { it > x })
        }
        same("RANK", "RANK.EQ")
        fn("RANK.AVG", 2, 3) {
            val x = num(0)
            val l = numbers(1, 2)
            val equal = l.count { it == x }
            if (equal == 0) fail(FormulaEngine.NA)
            n((if (num(2, 0.0) != 0.0) l.count { it < x } else l.count { it > x }) + (equal + 1) / 2.0)
        }
        fn("CORREL", 2) { pairs(0, 1).let { (y, x) -> n(correlation(y, x)) } }
        same("CORREL", "PEARSON")
        fn("RSQ", 2) { pairs(0, 1).let { (y, x) -> n(correlation(y, x).pow(2)) } }
        fn("SLOPE", 2) { pairs(0, 1).let { (y, x) -> n(slope(y, x)) } }
        fn("INTERCEPT", 2) { pairs(0, 1).let { (y, x) -> n(y.average() - slope(y, x) * x.average()) } }
        fn("FORECAST", 3) { pairs(1, 2).let { (y, x) -> n(y.average() + slope(y, x) * (num(0) - x.average())) } }
        same("FORECAST", "FORECAST.LINEAR")

        fn("COUNTIF", 2) {
            val a = area(0)
            n(count(listOf(a to criterion(raw(1)))).toDouble())
        }
        fn("SUMIF", 2, 3) { n(matching(listOf(area(0) to criterion(raw(1))), if (has(2)) area(2) else area(0)).sum()) }
        fn("AVERAGEIF", 2, 3) { matching(listOf(area(0) to criterion(raw(1))), if (has(2)) area(2) else area(0)).let { if (it.isEmpty()) fail(FormulaEngine.DIV0) else n(it.average()) } }
        fn("COUNTIFS", 2, MANY) { n(count(conditions(0)).toDouble()) }
        fn("SUMIFS", 3, MANY) { n(matching(conditions(1), area(0)).sum()) }
        fn("AVERAGEIFS", 3, MANY) { matching(conditions(1), area(0)).let { if (it.isEmpty()) fail(FormulaEngine.DIV0) else n(it.average()) } }
        fn("MINIFS", 3, MANY) { n(matching(conditions(1), area(0)).minOrNull() ?: 0.0) }
        fn("MAXIFS", 3, MANY) { n(matching(conditions(1), area(0)).maxOrNull() ?: 0.0) }
    }

    /** A condition as in COUNTIF: a value, or text like `>=10`, `<>`, `A*`. */
    internal fun Args.criterion(c: Value): (Value) -> Boolean {
        val given = if (c == Value.Empty) Value.Num(0.0) else c
        if (given is Value.Num) return { v -> v is Value.Num && engine.compare(v, given) == 0 || v is Value.Text && engine.number(v.v)?.let { it == given.v } == true }
        if (given is Value.Bool) return { v -> v is Value.Bool && v.v == given.v }
        if (given is Value.Err) return { v -> v == given }
        val s = (given as Value.Text).v
        val op = listOf("<=", ">=", "<>", "<", ">", "=").firstOrNull { s.startsWith(it) }
        val operand = s.substring(op?.length ?: 0)
        val number = engine.number(operand)
        val truth = when { operand.equals("TRUE", true) -> true; operand.equals("FALSE", true) -> false; else -> null }
        if (op == null || op == "=" || op == "<>") {
            val equal: (Value) -> Boolean = when {
                operand.isEmpty() && op != null -> { v -> v == Value.Empty }
                operand.isEmpty() -> { v -> v == Value.Empty || v is Value.Text && v.v.isEmpty() }
                number != null -> { v -> v is Value.Num && engine.compare(v, Value.Num(number)) == 0 || v is Value.Text && engine.number(v.v) == number }
                truth != null -> { v -> v is Value.Bool && v.v == truth }
                FormulaEngine.isError(operand) -> { v -> v is Value.Err && v.code == operand }
                else -> pattern(operand).let { p -> { v -> v is Value.Text && p(v.v) } }
            }
            return if (op == "<>") { v -> !equal(v) } else equal
        }
        val limit: Value = if (number != null) Value.Num(number) else Value.Text(operand)
        return { v ->
            if (v::class != limit::class) false else {
                val order = engine.compare(v, limit)
                when (op) { "<" -> order < 0; ">" -> order > 0; "<=" -> order <= 0; else -> order >= 0 }
            }
        }
    }

    /** Text with the wildcards `*` and `?`; `~` in front takes them literally. */
    internal fun Args.pattern(text: String): (String) -> Boolean {
        if (text.none { it == '*' || it == '?' || it == '~' }) return { engine.sameText(it, text) }
        val regex = StringBuilder()
        var i = 0
        while (i < text.length) {
            val c = text[i]
            when {
                c == '~' && i + 1 < text.length && text[i + 1] in "*?~" -> { regex.append(Regex.escape(text[i + 1].toString())); i++ }
                c == '*' -> regex.append(".*")
                c == '?' -> regex.append('.')
                else -> regex.append(Regex.escape(c.toString()))
            }
            i++
        }
        val r = Regex(regex.toString(), setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
        return { r.matches(it) }
    }

    private fun Args.conditions(from: Int): List<Pair<AreaRef, (Value) -> Boolean>> {
        if ((size - from) % 2 != 0) fail(FormulaEngine.VALUE)
        val out = (from until size step 2).map { area(it) to criterion(raw(it + 1)) }
        if (out.any { it.first.area.rows != out[0].first.area.rows || it.first.area.cols != out[0].first.area.cols }) fail(FormulaEngine.VALUE)
        return out
    }

    /** Calls [f] with the row and column (from the start of the areas) of every place where all conditions hold. */
    private inline fun Args.places(conditions: List<Pair<AreaRef, (Value) -> Boolean>>, f: (Int, Int) -> Unit) {
        val grids = conditions.map { engine.grid(it.first) }
        for (r in 0 until grids.maxOf { it.rows }) for (c in 0 until grids.maxOf { it.cols }) {
            var all = true
            for (i in conditions.indices) {
                val g = grids[i]
                if (!conditions[i].second(if (r < g.rows && c < g.cols) g[r, c] else Value.Empty)) { all = false; break }
            }
            if (all) f(r, c)
        }
    }

    private fun Args.count(conditions: List<Pair<AreaRef, (Value) -> Boolean>>): Long {
        var count = 0L
        places(conditions) { _, _ -> count++ }
        // Below the last used row everything is empty.
        if (conditions.all { it.second(Value.Empty) }) {
            val grids = conditions.map { engine.grid(it.first) }
            count += conditions[0].first.area.let { it.rows.toLong() * it.cols } - grids.maxOf { it.rows }.toLong() * grids.maxOf { it.cols }
        }
        return count
    }

    private fun Args.matching(conditions: List<Pair<AreaRef, (Value) -> Boolean>>, target: AreaRef): DoubleArray {
        val out = ArrayList<Double>()
        places(conditions) { r, c ->
            val ref = CellRef(target.area.top + r, target.area.left + c)
            if (ref.row <= target.sheet.maxRow) {
                val v = engine.value(target.sheet, ref)
                if (v is Value.Num) out += v.v else if (v is Value.Err) fail(v.code)
            }
        }
        return out.toDoubleArray()
    }

    // --- logic -------------------------------------------------------------------------------

    private fun logic() {
        fn("IF", 1, 3) {
            val test = operand(0)
            if (ctx.array && (test is Grid || test is AreaRef && !test.area.isCell)) {
                val g = engine.grid(ctx, test)
                val yes = if (has(1)) grid(1) else Grid(1, 1, arrayOf(if (size > 1) Value.Num(0.0) else Value.Bool(true)))
                val no = if (has(2)) grid(2) else Grid(1, 1, arrayOf(if (size > 2) Value.Num(0.0) else Value.Bool(false)))
                Grid.of(max(g.rows, max(yes.rows, no.rows)), max(g.cols, max(yes.cols, no.cols))) { r, c ->
                    when (val v = engine.truthy(g[r, c])) {
                        is Value.Bool -> if (v.v) yes[r, c] else no[r, c]
                        else -> v
                    }
                }
            } else if (truth(engine.reduce(ctx, test).also { if (it is Value.Err) fail(it.code) })) {
                if (has(1)) operand(1) else if (size > 1) n(0) else b(true)
            } else {
                if (has(2)) operand(2) else if (size > 2) n(0) else b(false)
            }
        }
        fn("IFERROR", 2) { ifError { true } }
        fn("IFNA", 2) { ifError { it == FormulaEngine.NA } }
        fn("IFS", 2, MANY) {
            for (i in 0 until size - 1 step 2) if (flag(i)) return@fn operand(i + 1)
            fail(FormulaEngine.NA)
        }
        fn("SWITCH", 3, MANY) {
            val v = value(0)
            var i = 1
            while (i + 1 < size) {
                if (engine.compare(v, value(i)) == 0) return@fn operand(i + 1)
                i += 2
            }
            if (i < size) operand(i) else fail(FormulaEngine.NA)
        }
        fn("CHOOSE", 2, MANY) { int(0).let { if (it !in 1 until size) fail(FormulaEngine.VALUE) else operand(it) } }
        fun truths(a: Args): List<Boolean> {
            val out = ArrayList<Boolean>()
            a.each { v, direct ->
                when {
                    v is Value.Err -> a.fail(v.code)
                    v is Value.Bool -> out += v.v
                    v is Value.Num -> out += v.v != 0.0
                    direct && v is Value.Text -> out += a.truth(v)
                }
            }
            if (out.isEmpty()) a.fail(FormulaEngine.VALUE)
            return out
        }
        fn("AND", 1, MANY) { b(truths(this).all { it }) }
        fn("OR", 1, MANY) { b(truths(this).any { it }) }
        fn("XOR", 1, MANY) { b(truths(this).count { it } % 2 == 1) }
        one("NOT", 1) { b(!flag(0)) }
        fn("TRUE", 0) { b(true) }
        fn("FALSE", 0) { b(false) }
    }

    private inline fun Args.ifError(which: (String) -> Boolean): Any {
        val o = try {
            operand(0)
        } catch (f: Fault) {
            Value.Err(f.code)
        }
        if (o is Grid || o is AreaRef && !o.area.isCell && ctx.array) {
            val g = engine.grid(ctx, o)
            return Grid.of(g.rows, g.cols) { r, c -> g[r, c].let { if (it is Value.Err && which(it.code)) raw(1) else it } }
        }
        val v = engine.reduce(ctx, o)
        return if (v is Value.Err && which(v.code)) (if (has(1)) operand(1) else Value.Text("")) else v
    }

    // --- text ----------------------------------------------------------------------------------

    private fun texts() {
        fn("CONCAT", 1, MANY) {
            val sb = StringBuilder()
            each { v, _ -> if (v is Value.Err) fail(v.code); sb.append(engine.text(v)) }
            t(sb.toString())
        }
        same("CONCAT", "CONCATENATE")
        fn("TEXTJOIN", 3, MANY) {
            val between = ArrayList<String>()
            each(0, 1) { v, _ -> between += engine.text(v) }
            val skip = flag(1)
            val parts = ArrayList<String>()
            each(2) { v, _ -> if (v is Value.Err) fail(v.code); engine.text(v).let { if (it.isNotEmpty() || !skip) parts += it } }
            t(buildString { parts.forEachIndexed { i, p -> if (i > 0) append(between[(i - 1) % between.size]); append(p) } })
        }
        one("LEN", 1) { n(text(0).length) }
        one("UPPER", 1) { t(text(0).uppercase(engine.locale)) }
        one("LOWER", 1) { t(text(0).lowercase(engine.locale)) }
        one("PROPER", 1) {
            var inside = false
            t(buildString { for (c in text(0)) { append(if (inside) c.toString().lowercase(engine.locale) else c.toString().uppercase(engine.locale)); inside = c.isLetter() } })
        }
        one("TRIM", 1) { t(text(0).trim(' ').replace(Regex(" {2,}"), " ")) }
        one("CLEAN", 1) { t(text(0).filter { it >= ' ' }) }
        one("LEFT", 1, 2) { int(1, 1).let { k -> if (k < 0) fail(FormulaEngine.VALUE) else t(text(0).take(k)) } }
        one("RIGHT", 1, 2) { int(1, 1).let { k -> if (k < 0) fail(FormulaEngine.VALUE) else t(text(0).takeLast(k)) } }
        one("MID", 3) {
            val s = text(0)
            val from = int(1)
            val count = int(2)
            if (from < 1 || count < 0) fail(FormulaEngine.VALUE)
            t(if (from > s.length) "" else s.substring(from - 1, min(s.length.toLong(), from - 1L + count).toInt()))
        }
        one("FIND", 2, 3) {
            val from = int(2, 1)
            if (from < 1 || from > text(1).length + 1) fail(FormulaEngine.VALUE)
            text(1).indexOf(text(0), from - 1).let { if (it < 0) fail(FormulaEngine.VALUE) else n(it + 1) }
        }
        one("SEARCH", 2, 3) {
            val what = text(0)
            val s = text(1)
            val from = int(2, 1)
            if (from < 1 || from > s.length + 1) fail(FormulaEngine.VALUE)
            val at = if (what.none { it in "*?~" }) engine.fold(s).indexOf(engine.fold(what), from - 1) else {
                val starts = pattern("$what*")
                (from - 1..s.length).firstOrNull { starts(s.substring(it)) } ?: -1
            }
            if (at < 0) fail(FormulaEngine.VALUE) else n(at + 1)
        }
        one("SUBSTITUTE", 3, 4) {
            val s = text(0)
            val old = text(1)
            val new = text(2)
            if (old.isEmpty()) return@one t(s)
            if (!has(3)) return@one t(s.replace(old, new))
            val which = int(3)
            if (which < 1) fail(FormulaEngine.VALUE)
            var at = -1
            repeat(which) { at = s.indexOf(old, if (at < 0) 0 else at + old.length).also { if (it < 0) return@one t(s) } }
            t(s.substring(0, at) + new + s.substring(at + old.length))
        }
        one("REPLACE", 4) {
            val s = text(0)
            val from = int(1)
            val count = int(2)
            if (from < 1 || count < 0) fail(FormulaEngine.VALUE)
            t(s.take(from - 1) + text(3) + s.drop(min(from - 1L + count, s.length.toLong()).toInt()))
        }
        one("REPT", 2) { int(1).let { k -> if (k < 0 || k.toLong() * text(0).length > 32_767) fail(FormulaEngine.VALUE) else t(text(0).repeat(k)) } }
        one("EXACT", 2) { b(text(0) == text(1)) }
        one("TEXT", 2) {
            val v = value(0)
            val number = engine.num(v)
            val code = NumberFormat.canonical(text(1), engine.locale)
            if (number is Value.Num && v !is Value.Bool) t(NumberFormat.format(number.v + if (NumberFormat.isDate(code)) engine.workbook.dateOffset else 0, code, engine.locale))
            else t(NumberFormat.formatText(engine.text(v), code))
        }
        one("VALUE", 1) { value(0).let { v -> if (v is Value.Bool) fail(FormulaEngine.VALUE) else n(number(v)) } }
        one("NUMBERVALUE", 1, 3) {
            val decimal = if (has(1)) text(1).take(1) else java.text.DecimalFormatSymbols.getInstance(engine.locale).decimalSeparator.toString()
            val group = if (has(2)) text(2).take(1) else java.text.DecimalFormatSymbols.getInstance(engine.locale).groupingSeparator.toString()
            var s = text(0).filter { !it.isWhitespace() }
            if (s.isEmpty()) return@one n(0)
            val percent = s.takeLastWhile { it == '%' }.length
            s = s.dropLast(percent)
            val at = if (decimal.isEmpty()) -1 else s.indexOf(decimal)
            val whole = (if (at < 0) s else s.substring(0, at)).let { if (group.isEmpty()) it else it.replace(group, "") }
            val number = (whole + if (at < 0) "" else "." + s.substring(at + 1)).toDoubleOrNull() ?: fail(FormulaEngine.VALUE)
            n(number / 100.0.pow(percent))
        }
        one("FIXED", 1, 3) {
            val digits = int(1, 2)
            val x = round(num(0), digits, RoundingMode.HALF_UP)
            val pattern = (if (flag(2, false)) "0" else "#,##0") + if (digits > 0) "." + "0".repeat(min(digits, 100)) else ""
            t(NumberFormat.format(x, pattern, engine.locale))
        }
        one("CHAR", 1) { int(0).let { if (it !in 1..255) fail(FormulaEngine.VALUE) else t(it.toChar().toString()) } }
        one("CODE", 1) { text(0).let { if (it.isEmpty()) fail(FormulaEngine.VALUE) else n(it[0].code) } }
        one("UNICHAR", 1) { int(0).let { if (it < 1 || !Character.isValidCodePoint(it) || it in 0xD800..0xDFFF) fail(FormulaEngine.VALUE) else t(String(Character.toChars(it))) } }
        one("UNICODE", 1) { text(0).let { if (it.isEmpty()) fail(FormulaEngine.VALUE) else n(it.codePointAt(0)) } }
        one("T", 1) { value(0).let { if (it is Value.Text) it else Value.Text("") } }
        one("N", 1) { value(0).let { if (it is Value.Num) it else if (it is Value.Bool) n(if (it.v) 1 else 0) else n(0) } }
    }

    // --- lookups ---------------------------------------------------------------------------------

    /** Position (from 0) of [target] in a single row or column; -1 when it is not there. */
    private fun Args.exact(target: Value, o: Any, g: Grid): Int {
        if (target is Value.Text && target.v.any { it == '*' || it == '?' || it == '~' }) {
            val p = pattern(target.v)
            for (i in 0 until g.size) g.at(i).let { if (it is Value.Text && p(it.v)) return i }
            return -1
        }
        val key = engine.lookupKey(if (target == Value.Empty) Value.Num(0.0) else target) ?: return -1
        if (o is AreaRef && g.size > 20) return engine.index(o)[key] ?: -1
        for (i in 0 until g.size) if (engine.lookupKey(g.at(i)) == key) return i
        return -1
    }

    private fun sameKind(a: Value, b: Value) = a::class == b::class

    /** Position of the last value that is not above [target] in a sorted row or column (not below it when [descending]). */
    private fun Args.nearest(target: Value, g: Grid, descending: Boolean = false): Int {
        val wanted = if (target == Value.Empty) Value.Num(0.0) else target
        var found = -1
        for (i in 0 until g.size) {
            val v = g.at(i)
            // Headings above numbers and gaps are skipped, as Excel does.
            if (!sameKind(v, wanted)) continue
            val order = engine.compare(v, wanted)
            if (if (descending) order >= 0 else order <= 0) found = i else break
        }
        return found
    }

    private fun line(a: AreaRef, index: Int, vertical: Boolean): AreaRef = AreaRef(
        a.sheet,
        if (vertical) CellArea(a.area.top, a.area.left + index, a.area.bottom, a.area.left + index)
        else CellArea(a.area.top + index, a.area.left, a.area.top + index, a.area.right),
    )

    private fun Args.lookup(vertical: Boolean): Any {
        val target = value(0)
        val index = int(2)
        val approximate = flag(3, true)
        val o = operand(1, array = true)
        if (o is AreaRef) {
            if (index < 1) fail(FormulaEngine.VALUE)
            if (index > if (vertical) o.area.cols else o.area.rows) fail(FormulaEngine.REF)
            val keys = line(o, 0, vertical)
            val at = if (approximate) nearest(target, engine.grid(keys)) else exact(target, keys, engine.grid(keys))
            if (at < 0) fail(FormulaEngine.NA)
            return engine.value(o.sheet, if (vertical) CellRef(o.area.top + at, o.area.left + index - 1) else CellRef(o.area.top + index - 1, o.area.left + at))
        }
        val g = engine.grid(ctx, o)
        if (index !in 1..(if (vertical) g.cols else g.rows)) fail(FormulaEngine.REF)
        val keys = if (vertical) Grid.of(g.rows, 1) { r, _ -> g[r, 0] } else Grid.of(1, g.cols) { _, c -> g[0, c] }
        val at = if (approximate) nearest(target, keys) else exact(target, keys, keys)
        if (at < 0) fail(FormulaEngine.NA)
        return if (vertical) g[at, index - 1] else g[index - 1, at]
    }

    /** Looks up each value when the formula calculates with arrays and is given several. */
    private inline fun Args.eachTarget(run: Args.() -> Any): Any {
        val o = operand(0)
        if (!ctx.array || !(o is Grid && o.size > 1 || o is AreaRef && !o.area.isCell)) return run()
        val g = engine.grid(ctx, o)
        return Grid.of(g.rows, g.cols) { r, c ->
            val v = g[r, c]
            val single = when (v) {
                is Value.Num -> Expr.Num(v.v)
                is Value.Text -> Expr.Str(v.v)
                is Value.Bool -> Expr.Bool(v.v)
                is Value.Err -> Expr.Error(v.code)
                Value.Empty -> Expr.Missing
            }
            try {
                engine.reduce(ctx, Args(engine, ctx, listOf(single) + exprs.drop(1), null).run())
            } catch (f: Fault) {
                Value.Err(f.code)
            }
        }
    }

    private fun lookups() {
        fn("VLOOKUP", 3, 4) { eachTarget { lookup(vertical = true) } }
        fn("HLOOKUP", 3, 4) { eachTarget { lookup(vertical = false) } }
        fn("LOOKUP", 2, 3) {
            val target = value(0)
            val where = grid(1)
            // With one table, the first row or column is searched and the last one gives the result.
            val vertical = where.rows >= where.cols
            val keys = if (has(2)) where else if (vertical) Grid.of(where.rows, 1) { r, _ -> where[r, 0] } else Grid.of(1, where.cols) { _, c -> where[0, c] }
            val at = nearest(target, keys)
            if (at < 0) fail(FormulaEngine.NA)
            if (has(2)) grid(2).let { if (at < it.size) it.at(at) else fail(FormulaEngine.NA) }
            else if (vertical) where[at, where.cols - 1] else where[where.rows - 1, at]
        }
        fn("MATCH", 2, 3) {
            eachTarget {
                val target = value(0)
                val o = operand(1, array = true)
                val g = engine.grid(ctx, o)
                if (g.rows > 1 && g.cols > 1) fail(FormulaEngine.NA)
                val type = num(2, 1.0)
                val at = if (type == 0.0) exact(target, o, g) else nearest(target, g, descending = type < 0)
                if (at < 0) fail(FormulaEngine.NA) else n(at + 1)
            }
        }
        fn("XMATCH", 2, 4) { eachTarget { n(crossMatch(value(0), 1, int(2, 0), int(3, 1)).also { if (it < 0) fail(FormulaEngine.NA) } + 1) } }
        fn("XLOOKUP", 3, 6) {
            eachTarget {
                val at = crossMatch(value(0), 1, int(4, 0), int(5, 1))
                if (at < 0) return@eachTarget if (has(3)) operand(3) else fail(FormulaEngine.NA)
                val look = grid(1)
                val o = operand(2, array = true)
                val vertical = look.cols == 1 && (look.rows > 1 || engine.grid(ctx, o).cols == 1)
                if (o is AreaRef) {
                    if (at >= if (vertical) o.area.rows else o.area.cols) fail(FormulaEngine.VALUE)
                    line(o, at, vertical = !vertical).let { if (it.area.isCell) engine.value(it.sheet, CellRef(it.area.top, it.area.left)) else it }
                } else {
                    val g = engine.grid(ctx, o)
                    if (vertical) Grid.of(1, g.cols) { _, c -> g[at, c] } else Grid.of(g.rows, 1) { r, _ -> g[r, at] }
                }
            }
        }
        fn("INDEX", 2, 4) {
            val o = operand(0, array = true).let { if (it is AreaList) it.areas.getOrNull(int(3, 1) - 1) ?: fail(FormulaEngine.REF) else it }
            val (rows, cols) = if (o is AreaRef) o.area.rows to o.area.cols else engine.grid(ctx, o).let { it.rows to it.cols }
            var r = int(1, 0)
            var c = int(2, 0)
            // In a single row the first number counts the columns.
            if (rows == 1 && size == 2) { c = r; r = 1 } else if (cols == 1 && !has(2)) c = 1
            if (r < 0 || c < 0) fail(FormulaEngine.VALUE)
            if (r > rows || c > cols) fail(FormulaEngine.REF)
            if (o is AreaRef) {
                val a = o.area
                AreaRef(o.sheet, CellArea(
                    top = if (r == 0) a.top else a.top + r - 1, left = if (c == 0) a.left else a.left + c - 1,
                    bottom = if (r == 0) a.bottom else a.top + r - 1, right = if (c == 0) a.right else a.left + c - 1,
                ))
            } else {
                val g = engine.grid(ctx, o)
                if (r > 0 && c > 0) g[r - 1, c - 1]
                else Grid.of(if (r == 0) rows else 1, if (c == 0) cols else 1) { y, x -> g[if (r == 0) y else r - 1, if (c == 0) x else c - 1] }
            }
        }
        fn("OFFSET", 3, 5) {
            val a = area(0)
            val top = a.area.top.toLong() + int(1)
            val left = a.area.left.toLong() + int(2)
            val rows = if (has(3)) int(3) else a.area.rows
            val cols = if (has(4)) int(4) else a.area.cols
            if (rows == 0 || cols == 0) fail(FormulaEngine.REF)
            val y = listOf(top, top + rows + if (rows > 0) -1 else 1)
            val x = listOf(left, left + cols + if (cols > 0) -1 else 1)
            if (y.any { it !in 0 until MAX_ROWS } || x.any { it !in 0 until MAX_COLS }) fail(FormulaEngine.REF)
            AreaRef(a.sheet, CellArea(y.min().toInt(), x.min().toInt(), y.max().toInt(), x.max().toInt()))
        }
        fn("INDIRECT", 1, 2) {
            if (!flag(1, true)) throw NotSupported("R1C1")
            val e = try { FormulaParser.parse(text(0)) } catch (_: FormulaSyntaxException) { fail(FormulaEngine.REF) }
            if (e !is Expr.Area && e !is Expr.Name && e !is Expr.Column) fail(FormulaEngine.REF)
            engine.operand(ctx, e)
        }
        fn("ROW", 0, 1) {
            if (size == 0) n((ctx.cell ?: fail(FormulaEngine.VALUE)).row + 1)
            else area(0).area.let { a -> if (ctx.array && a.rows > 1) Grid.of(min(a.rows, 100_000), 1) { r, _ -> n(a.top + r + 1) } else n(a.top + 1) }
        }
        fn("COLUMN", 0, 1) {
            if (size == 0) n((ctx.cell ?: fail(FormulaEngine.VALUE)).col + 1)
            else area(0).area.let { a -> if (ctx.array && a.cols > 1) Grid.of(1, a.cols) { _, c -> n(a.left + c + 1) } else n(a.left + 1) }
        }
        fn("ROWS", 1) { operand(0).let { n(if (it is AreaRef) it.area.rows else engine.grid(ctx, it).rows) } }
        fn("COLUMNS", 1) { operand(0).let { n(if (it is AreaRef) it.area.cols else engine.grid(ctx, it).cols) } }
        one("ADDRESS", 2, 5) {
            if (!flag(3, true)) throw NotSupported("R1C1")
            val row = int(0)
            val col = int(1)
            if (row !in 1..MAX_ROWS || col !in 1..MAX_COLS) fail(FormulaEngine.VALUE)
            val kind = int(2, 1)
            val at = RefPart(col - 1, row - 1, colAbs = kind == 1 || kind == 3, rowAbs = kind == 1 || kind == 2).toString()
            t((if (has(4)) SheetNames.prefix(text(4)) else "") + at)
        }
        fn("TRANSPOSE", 1) { grid(0).let { g -> Grid.of(g.cols, g.rows) { r, c -> g[c, r] } } }
        fn("HYPERLINK", 1, 2) { if (has(1)) value(1) else value(0) }
    }

    // --- functions that give several values --------------------------------------------------

    private fun cut(g: Grid, rows: IntArray, cols: IntArray): Grid {
        if (rows.isEmpty() || cols.isEmpty()) throw Fault(FormulaEngine.CALC)
        return Grid.of(rows.size, cols.size) { r, c -> g[rows[r], cols[c]] }
    }

    /** The first [n] of [size] places, or the last ones for a negative number. */
    private fun kept(size: Int, n: Int): IntArray = if (n >= 0) IntArray(min(n, size)) { it } else IntArray(min(-n, size)) { size - min(-n, size) + it }
    private fun without(size: Int, n: Int): IntArray = if (n >= 0) IntArray((size - n).coerceAtLeast(0)) { it + n } else IntArray((size + n).coerceAtLeast(0)) { it }

    private fun Args.list(i: Int): List<Value> = grid(i).list().onEach { if (it is Value.Err) fail(it.code) }

    private fun arrays() {
        fn("SORT", 1, 4) {
            val g = grid(0)
            val across = flag(3, false)
            val by = if (has(1)) list(1).map { whole(number(it)) } else listOf(1)
            val orders = if (has(2)) list(2).map { whole(number(it)) } else listOf(1)
            if (by.any { it !in 1..(if (across) g.rows else g.cols) } || orders.any { it != 1 && it != -1 } || orders.size != 1 && orders.size != by.size) fail(FormulaEngine.VALUE)
            val keys = by.mapIndexed { k, at -> List(if (across) g.cols else g.rows) { if (across) g[at - 1, it] else g[it, at - 1] } to (orders.getOrNull(k) ?: orders[0]) }
            sorted(g, keys, across)
        }
        fn("SORTBY", 2, MANY) {
            val g = grid(0)
            var across = false
            val keys = (1 until size step 2).map { i ->
                val by = grid(i)
                across = by.rows == 1 && by.cols == g.cols && g.cols > 1
                if (by.size != (if (across) g.cols else g.rows) || by.rows > 1 && by.cols > 1) fail(FormulaEngine.VALUE)
                by.list() to int(i + 1, 1).also { if (it != 1 && it != -1) fail(FormulaEngine.VALUE) }
            }
            sorted(g, keys, across)
        }
        fn("UNIQUE", 1, 3) {
            val g = grid(0)
            val across = flag(1, false)
            val once = flag(2, false)
            val lines = (0 until if (across) g.cols else g.rows).groupBy { i -> List(if (across) g.rows else g.cols) { k -> (if (across) g[k, i] else g[i, k]).let { engine.lookupKey(it) ?: it } } }
            val places = lines.values.filter { !once || it.size == 1 }.map { it[0] }.toIntArray()
            if (across) cut(g, IntArray(g.rows) { it }, places) else cut(g, places, IntArray(g.cols) { it })
        }
        fn("FILTER", 2, 3) {
            val g = grid(0)
            val by = grid(1)
            val rows = by.cols == 1 && by.rows == g.rows
            if (!rows && !(by.rows == 1 && by.cols == g.cols)) fail(FormulaEngine.VALUE)
            val places = (0 until by.size).filter { truth(by.at(it)) }.toIntArray()
            if (places.isEmpty()) return@fn if (has(2)) operand(2) else fail(FormulaEngine.CALC)
            if (rows) cut(g, places, IntArray(g.cols) { it }) else cut(g, IntArray(g.rows) { it }, places)
        }
        fn("SEQUENCE", 1, 4) {
            val rows = int(0, 1)
            val cols = int(1, 1)
            if (rows < 0 || cols < 0) fail(FormulaEngine.VALUE)
            if (rows == 0 || cols == 0) fail(FormulaEngine.CALC)
            val start = num(2, 1.0)
            val step = num(3, 1.0)
            Grid.of(rows, cols) { r, c -> n(start + step * (r.toDouble() * cols + c)) }
        }
        fn("TAKE", 2, 3) { grid(0).let { g -> cut(g, if (has(1)) kept(g.rows, int(1)) else IntArray(g.rows) { it }, if (has(2)) kept(g.cols, int(2)) else IntArray(g.cols) { it }) } }
        fn("DROP", 2, 3) { grid(0).let { g -> cut(g, without(g.rows, int(1, 0)), without(g.cols, int(2, 0))) } }
        fn("CHOOSEROWS", 2, MANY) { grid(0).let { g -> cut(g, chosen(g.rows), IntArray(g.cols) { it }) } }
        fn("CHOOSECOLS", 2, MANY) { grid(0).let { g -> cut(g, IntArray(g.rows) { it }, chosen(g.cols)) } }
        fn("VSTACK", 1, MANY) {
            val all = (0 until size).map { grid(it) }
            val lines = all.flatMap { g -> (0 until g.rows).map { g to it } }
            Grid.of(lines.size, all.maxOf { it.cols }) { r, c -> lines[r].let { (g, row) -> if (c < g.cols) g[row, c] else Value.Err(FormulaEngine.NA) } }
        }
        fn("HSTACK", 1, MANY) {
            val all = (0 until size).map { grid(it) }
            val lines = all.flatMap { g -> (0 until g.cols).map { g to it } }
            Grid.of(all.maxOf { it.rows }, lines.size) { r, c -> lines[c].let { (g, col) -> if (r < g.rows) g[r, col] else Value.Err(FormulaEngine.NA) } }
        }
        fn("TOCOL", 1, 3) { line().let { l -> Grid.of(l.size, 1) { r, _ -> l[r] } } }
        fn("TOROW", 1, 3) { line().let { l -> Grid.of(1, l.size) { _, c -> l[c] } } }
        for (rows in listOf(true, false)) fn(if (rows) "WRAPROWS" else "WRAPCOLS", 2, 3) {
            val l = grid(0).also { if (it.rows > 1 && it.cols > 1) fail(FormulaEngine.VALUE) }.list()
            val n = int(1).also { if (it < 1) fail(FormulaEngine.NUM) }
            val pad = if (has(2)) raw(2) else Value.Err(FormulaEngine.NA)
            val lines = (l.size + n - 1) / n
            val width = if (lines == 1) l.size else n
            if (rows) Grid.of(lines, width) { r, c -> l.getOrElse(r * n + c) { pad } } else Grid.of(width, lines) { r, c -> l.getOrElse(c * n + r) { pad } }
        }
        fn("EXPAND", 2, 4) {
            val g = grid(0)
            val rows = int(1, g.rows)
            val cols = int(2, g.cols)
            if (rows < g.rows || cols < g.cols) fail(FormulaEngine.VALUE)
            val pad = if (has(3)) raw(3) else Value.Err(FormulaEngine.NA)
            Grid.of(rows, cols) { r, c -> if (r < g.rows && c < g.cols) g[r, c] else pad }
        }
        fn("TEXTSPLIT", 2, 6) {
            val anyCase = int(4, 0) == 1
            val skip = flag(3, false)
            fun split(text: String, at: Int): List<String> {
                if (!has(at)) return listOf(text)
                val marks = list(at).map { engine.text(it) }.filter { it.isNotEmpty() }
                if (marks.isEmpty()) fail(FormulaEngine.VALUE)
                return text.split(*marks.sortedByDescending { it.length }.toTypedArray(), ignoreCase = anyCase).filter { !skip || it.isNotEmpty() }
            }
            val lines = split(text(0), 2).map { split(it, 1) }
            if (lines.isEmpty() || lines.all { it.isEmpty() }) fail(FormulaEngine.CALC)
            val pad = if (has(5)) raw(5) else Value.Err(FormulaEngine.NA)
            Grid.of(lines.size, lines.maxOf { it.size }) { r, c -> lines[r].getOrNull(c)?.let(::t) ?: pad }
        }
        fn("FREQUENCY", 2) {
            val data = numbers(0, 1)
            val bins = numbers(1, 2)
            val order = bins.sortedArray()
            val counts = IntArray(bins.size + 1)
            for (d in data) counts[order.indexOfFirst { d <= it }.let { if (it < 0) bins.size else it }]++
            val places = bins.map { v -> order.indexOfFirst { it == v } }
            Grid.of(counts.size, 1) { r, _ -> n(if (r == bins.size) counts[r] else if (places.indexOf(places[r]) == r) counts[places[r]] else 0) }
        }
        fn("MMULT", 2) {
            val a = grid(0)
            val b = grid(1)
            if (a.cols != b.rows) fail(FormulaEngine.VALUE)
            fun of(g: Grid) = DoubleArray(g.size) { i -> (g.at(i) as? Value.Num)?.v ?: fail((g.at(i) as? Value.Err)?.code ?: FormulaEngine.VALUE) }
            val x = of(a)
            val y = of(b)
            Grid.of(a.rows, b.cols) { r, c -> var sum = 0.0; for (k in 0 until a.cols) sum += x[r * a.cols + k] * y[k * b.cols + c]; n(sum) }
        }
    }

    private fun Args.chosen(of: Int): IntArray = (1 until size).flatMap { list(it) }.map { v ->
        whole(number(v)).let { if (it in 1..of) it - 1 else if (it in -of..-1) of + it else fail(FormulaEngine.VALUE) }
    }.toIntArray()

    /** The values of the first argument one after another, for TOCOL and TOROW. */
    private fun Args.line(): List<Value> {
        val g = grid(0)
        val skip = int(1, 0).also { if (it !in 0..3) fail(FormulaEngine.VALUE) }
        val down = flag(2, false)
        val all = if (down) (0 until g.cols).flatMap { c -> (0 until g.rows).map { r -> g[r, c] } } else g.list()
        return all.filter { !(skip and 1 != 0 && it == Value.Empty) && !(skip and 2 != 0 && it is Value.Err) }.ifEmpty { fail(FormulaEngine.CALC) }
    }

    /** The rows of [g], or its columns when [across], in the order of [keys]. */
    private fun Args.sorted(g: Grid, keys: List<Pair<List<Value>, Int>>, across: Boolean): Grid {
        val order = com.office.core.sheet.CellOrder(engine.locale)
        val all = keys.map { (values, direction) -> values.map(order::key) to direction }
        val places = (0 until if (across) g.cols else g.rows).sortedWith { a, b ->
            var d = 0
            for ((k, direction) in all) {
                val x = k[a]
                val y = k[b]
                // Empty cells are last in both directions.
                d = if (x.empty != y.empty) (if (x.empty) 1 else -1) else x.compareTo(y) * direction
                if (d != 0) break
            }
            d
        }.toIntArray()
        return if (across) cut(g, IntArray(g.rows) { it }, places) else cut(g, places, IntArray(g.cols) { it })
    }

    /** XMATCH's search: exact (0), or the next smaller (-1) or larger (1) value, or with wildcards (2); from the end when [direction] is -1. */
    private fun Args.crossMatch(target: Value, where: Int, mode: Int, direction: Int): Int {
        val o = operand(where, array = true)
        val g = engine.grid(ctx, o)
        if (g.rows > 1 && g.cols > 1) fail(FormulaEngine.VALUE)
        val backwards = direction == -1
        if (mode == 0 && !backwards) {
            // Unlike MATCH, wildcards only count when they are asked for.
            val key = engine.lookupKey(target) ?: return -1
            if (o is AreaRef && g.size > 20) return engine.index(o)[key] ?: -1
            for (i in 0 until g.size) if (engine.lookupKey(g.at(i)) == key) return i
            return -1
        }
        val order = if (backwards) (g.size - 1 downTo 0) else (0 until g.size)
        if (mode == 2 && target is Value.Text) {
            val p = pattern(target.v)
            return order.firstOrNull { i -> g.at(i).let { it is Value.Text && p(it.v) } } ?: -1
        }
        var best = -1
        for (i in order) {
            val v = g.at(i)
            if (!sameKind(v, target)) continue
            val c = engine.compare(v, target)
            if (c == 0) return i
            if (mode == -1 && c < 0 && (best < 0 || engine.compare(v, g.at(best)) > 0)) best = i
            if (mode == 1 && c > 0 && (best < 0 || engine.compare(v, g.at(best)) < 0)) best = i
        }
        return best
    }

    // --- dates -------------------------------------------------------------------------------------

    private fun Args.day(d: LocalDate): Value = if (d.year !in 1899..9999) fail(FormulaEngine.NUM) else n(engine.serial(d))

    private fun Args.months(from: LocalDate, count: Int): LocalDate = if (abs(count) > 120_000) fail(FormulaEngine.NUM) else from.plusMonths(count.toLong())

    private fun Args.seconds(i: Int): Long = num(i).let { x -> if (x < 0) fail(FormulaEngine.NUM) else Math.round((x - floor(x)) * 86400) % 86400 }

    private fun Args.holidays(i: Int): Set<LocalDate> {
        val out = HashSet<LocalDate>()
        if (has(i)) each(i, i + 1) { v, direct -> if (v is Value.Num) out += engine.date(v.v) else if (v is Value.Err) fail(v.code) else if (direct && v is Value.Text) out += engine.date(number(v)) }
        return out
    }

    private fun isWorkday(d: LocalDate, off: Set<DayOfWeek>, holidays: Set<LocalDate>) = d.dayOfWeek !in off && d !in holidays

    private val WEEKEND = setOf(DayOfWeek.SATURDAY, DayOfWeek.SUNDAY)

    /** The free days of NETWORKDAYS.INTL and WORKDAY.INTL: a number, or seven digits from Monday on. */
    private fun Args.weekend(i: Int): Set<DayOfWeek> {
        if (!has(i)) return WEEKEND
        val v = value(i)
        if (v is Value.Text) {
            if (v.v.length != 7 || v.v.any { it != '0' && it != '1' } || v.v == "1111111") fail(FormulaEngine.VALUE)
            return v.v.indices.filter { v.v[it] == '1' }.map { DayOfWeek.of(it + 1) }.toSet()
        }
        return when (val code = int(i)) {
            in 1..7 -> setOf(DayOfWeek.of((code + 4) % 7 + 1), DayOfWeek.of((code + 5) % 7 + 1))
            in 11..17 -> setOf(DayOfWeek.of((code - 11 + 6) % 7 + 1))
            else -> fail(FormulaEngine.NUM)
        }
    }

    private fun Args.workday(off: Set<DayOfWeek>, holidays: Set<LocalDate>): Value {
        var d = date(0)
        var left = int(1)
        if (abs(left) > 1_000_000) fail(FormulaEngine.NUM)
        while (left != 0) {
            d = d.plusDays(if (left > 0) 1 else -1)
            if (isWorkday(d, off, holidays)) left += if (left > 0) -1 else 1
        }
        return day(d)
    }

    private fun Args.workdays(off: Set<DayOfWeek>, holidays: Set<LocalDate>): Value {
        val from = date(0)
        val to = date(1)
        val a = minOf(from, to)
        val z = maxOf(from, to)
        val days = ChronoUnit.DAYS.between(a, z) + 1
        var count = days / 7 * (7 - off.size)
        for (i in 0 until days % 7) if (a.plusDays(days / 7 * 7 + i).dayOfWeek !in off) count++
        count -= holidays.count { it in a..z && it.dayOfWeek !in off }
        return n((if (from > to) -count else count).toDouble())
    }

    private fun days360(a: LocalDate, z: LocalDate, european: Boolean): Int {
        var d1 = a.dayOfMonth
        var d2 = z.dayOfMonth
        if (european) { d1 = min(d1, 30); d2 = min(d2, 30) } else {
            val lastFebruary = a.monthValue == 2 && a.dayOfMonth == a.lengthOfMonth()
            if (lastFebruary && z.monthValue == 2 && z.dayOfMonth == z.lengthOfMonth()) d2 = 30
            if (lastFebruary) d1 = 30
            if (d2 == 31 && d1 >= 30) d2 = 30
            if (d1 == 31) d1 = 30
        }
        return (z.year - a.year) * 360 + (z.monthValue - a.monthValue) * 30 + d2 - d1
    }

    private fun dates() {
        fn("TODAY", 0) { day(engine.time().toLocalDate()) }
        fn("NOW", 0) { engine.time().let { n(engine.serial(it.toLocalDate()) + it.toLocalTime().toSecondOfDay() / 86400.0) } }
        one("DATE", 3) {
            val y = int(0).let { if (it in 0..1899) it + 1900 else it }
            if (y !in 0..9999 || abs(num(2)) > 4e6) fail(FormulaEngine.NUM)
            day(months(LocalDate.of(y, 1, 1), int(1) - 1).plusDays(int(2) - 1L))
        }
        one("TIME", 3) { (num(0) * 3600 + num(1) * 60 + num(2)).let { if (it < 0) fail(FormulaEngine.NUM) else n(it % 86400 / 86400) } }
        one("DATEVALUE", 1) { n(floor(NumberFormat.parseInput(text(0), engine.locale)?.takeIf { NumberFormat.isDate(it.second) }?.first ?: fail(FormulaEngine.VALUE)) - engine.workbook.dateOffset) }
        one("TIMEVALUE", 1) { n((NumberFormat.parseInput(text(0), engine.locale)?.takeIf { NumberFormat.isDate(it.second) }?.first ?: fail(FormulaEngine.VALUE)) % 1) }
        // The day before the first one, which is what an empty cell stands for, is 0 January 1900.
        fun Args.none() = num(0).let { it >= 0 && it < 1 } && engine.workbook.dateOffset == 0
        one("YEAR", 1) { n(if (none()) 1900 else date(0).year) }
        one("MONTH", 1) { n(if (none()) 1 else date(0).monthValue) }
        one("DAY", 1) { n(if (none()) 0 else date(0).dayOfMonth) }
        one("HOUR", 1) { n(LocalTime.ofSecondOfDay(seconds(0)).hour) }
        one("MINUTE", 1) { n(LocalTime.ofSecondOfDay(seconds(0)).minute) }
        one("SECOND", 1) { n(LocalTime.ofSecondOfDay(seconds(0)).second) }
        one("WEEKDAY", 1, 2) {
            val iso = date(0).dayOfWeek.value
            n(when (val type = int(1, 1)) {
                1, 17 -> iso % 7 + 1
                2, 11 -> iso
                3 -> iso - 1
                in 12..16 -> (iso - (type - 10) + 7) % 7 + 1
                else -> fail(FormulaEngine.NUM)
            })
        }
        one("WEEKNUM", 1, 2) {
            val d = date(0)
            val type = int(1, 1)
            if (type == 21) return@one n(d.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR))
            val first = when (type) { 1, 17 -> 7; 2, 11 -> 1; in 12..16 -> type - 10; else -> fail(FormulaEngine.NUM) }
            val start = LocalDate.of(d.year, 1, 1)
            n((d.dayOfYear - 1 + (start.dayOfWeek.value - first + 7) % 7) / 7 + 1)
        }
        one("ISOWEEKNUM", 1) { n(date(0).get(IsoFields.WEEK_OF_WEEK_BASED_YEAR)) }
        one("EDATE", 2) { day(months(date(0), int(1))) }
        one("EOMONTH", 2) { day(months(date(0), int(1)).let { it.withDayOfMonth(it.lengthOfMonth()) }) }
        one("DAYS", 2) { n(ChronoUnit.DAYS.between(date(1), date(0)).toDouble()) }
        one("DAYS360", 2, 3) { n(days360(date(0), date(1), flag(2, false))) }
        fn("NETWORKDAYS", 2, 3) { workdays(WEEKEND, holidays(2)) }
        fn("NETWORKDAYS.INTL", 2, 4) { workdays(weekend(2), holidays(3)) }
        fn("WORKDAY", 2, 3) { workday(WEEKEND, holidays(2)) }
        fn("WORKDAY.INTL", 2, 4) { workday(weekend(2), holidays(3)) }
        one("YEARFRAC", 2, 3) {
            val a = minOf(date(0), date(1))
            val z = maxOf(date(0), date(1))
            val days = ChronoUnit.DAYS.between(a, z).toDouble()
            n(when (int(2, 0)) {
                0 -> days360(a, z, false) / 360.0
                1 -> if (a.year == z.year || a.plusYears(1) >= z) {
                    val leap = (a.year..z.year).any { y -> LocalDate.of(y, 1, 1).isLeapYear && LocalDate.of(y, 2, 29).let { it in a..z } } || a.year == z.year && a.isLeapYear
                    days / if (leap) 366 else 365
                } else {
                    days / ((ChronoUnit.DAYS.between(LocalDate.of(a.year, 1, 1), LocalDate.of(z.year + 1, 1, 1))).toDouble() / (z.year - a.year + 1))
                }
                2 -> days / 360
                3 -> days / 365
                4 -> days360(a, z, true) / 360.0
                else -> fail(FormulaEngine.NUM)
            })
        }
        one("DATEDIF", 3) {
            val a = date(0)
            val z = date(1)
            if (z < a) fail(FormulaEngine.NUM)
            n(when (text(2).uppercase(Locale.ROOT)) {
                "Y" -> ChronoUnit.YEARS.between(a, z)
                "M" -> ChronoUnit.MONTHS.between(a, z)
                "D" -> ChronoUnit.DAYS.between(a, z)
                "YM" -> ChronoUnit.MONTHS.between(a, z) % 12
                "MD" -> java.time.Period.between(a, z).days.toLong()
                "YD" -> ChronoUnit.DAYS.between(a.plusYears(ChronoUnit.YEARS.between(a, z)), z)
                else -> fail(FormulaEngine.NUM)
            }.toDouble())
        }
    }

    // --- questions about values -----------------------------------------------------------------------

    private fun questions() {
        one("ISBLANK", 1) { b(raw(0) == Value.Empty) }
        one("ISNUMBER", 1) { b(raw(0) is Value.Num) }
        one("ISTEXT", 1) { b(raw(0) is Value.Text) }
        one("ISNONTEXT", 1) { b(raw(0) !is Value.Text) }
        one("ISLOGICAL", 1) { b(raw(0) is Value.Bool) }
        fun error(name: String, test: (String) -> Boolean) = fn(name, 1) {
            val o = try { operand(0) } catch (f: Fault) { Value.Err(f.code) }
            if (ctx.array && (o is Grid || o is AreaRef && !o.area.isCell)) engine.grid(ctx, o).let { g -> Grid.of(g.rows, g.cols) { r, c -> b((g[r, c] as? Value.Err)?.let { test(it.code) } == true) } }
            else b((engine.reduce(ctx, o) as? Value.Err)?.let { test(it.code) } == true)
        }
        error("ISERROR") { true }
        error("ISERR") { it != FormulaEngine.NA }
        error("ISNA") { it == FormulaEngine.NA }
        one("ISEVEN", 1) { b(truncate(abs(num(0))) % 2 == 0.0) }
        one("ISODD", 1) { b(truncate(abs(num(0))) % 2 == 1.0) }
        fn("ISREF", 1) { b(try { operand(0).let { it is AreaRef || it is AreaList } } catch (_: Fault) { false }) }
        // `A1#`: all cells that the array formula in A1 fills.
        fn("ANCHORARRAY", 1) {
            area(0).let { a ->
                val at = CellRef(a.area.top, a.area.left)
                AreaRef(a.sheet, a.sheet.formulaMeta[at]?.filled(at) ?: fail(FormulaEngine.REF))
            }
        }
        fn("ISFORMULA", 1) { area(0).let { a -> b(a.sheet[CellRef(a.area.top, a.area.left)].startsWith("=")) } }
        fn("FORMULATEXT", 1) { area(0).let { a -> a.sheet[CellRef(a.area.top, a.area.left)].let { if (it.startsWith("=")) t(FunctionNames.plain(it)) else fail(FormulaEngine.NA) } } }
        fn("NA", 0) { fail(FormulaEngine.NA) }
        fn("TYPE", 1) {
            when (val o = operand(0)) {
                is Grid -> n(64)
                else -> when (engine.reduce(ctx, o)) { is Value.Text -> n(2); is Value.Bool -> n(4); is Value.Err -> n(16); else -> n(1) }
            }
        }
        fn("ERROR.TYPE", 1) {
            val code = (raw(0) as? Value.Err)?.code ?: fail(FormulaEngine.NA)
            n(listOf("#NULL!", "#DIV/0!", "#VALUE!", "#REF!", "#NAME?", "#NUM!", "#N/A", "#GETTING_DATA").indexOf(code).let { if (it < 0) fail(FormulaEngine.NA) else it + 1 })
        }
    }

    // --- money ---------------------------------------------------------------------------------------------

    private fun payment(rate: Double, count: Double, present: Double, future: Double, atStart: Boolean): Double {
        if (count == 0.0) throw Fault(FormulaEngine.NUM)
        if (rate == 0.0) return -(present + future) / count
        val growth = (1 + rate).pow(count)
        return -(present * growth + future) * rate / ((growth - 1) * if (atStart) 1 + rate else 1.0)
    }

    private fun future(rate: Double, count: Double, payment: Double, present: Double, atStart: Boolean): Double {
        if (rate == 0.0) return -(present + payment * count)
        val growth = (1 + rate).pow(count)
        return -(present * growth + payment * (if (atStart) 1 + rate else 1.0) * (growth - 1) / rate)
    }

    private fun Args.interest(): Double {
        val rate = num(0)
        val period = num(1)
        val count = num(2)
        val atStart = num(5, 0.0) != 0.0
        if (period < 1 || period >= count + 1) fail(FormulaEngine.NUM)
        val pay = payment(rate, count, num(3), num(4, 0.0), atStart)
        if (atStart && period == 1.0) return 0.0
        val owed = future(rate, period - 1, pay, num(3), atStart)
        return if (atStart) (owed - pay) * rate / (1 + rate) else owed * rate
    }

    /** Finds where [f] is zero, first with Newton's steps and then by halving. */
    private fun solve(guess: Double, f: (Double) -> Double): Double {
        var x = guess
        repeat(100) {
            val y = f(x)
            val slope = (f(x + 1e-7) - y) / 1e-7
            if (y.isNaN() || slope == 0.0 || slope.isNaN()) return@repeat
            val next = x - y / slope
            if (abs(next - x) < 1e-12 * max(1.0, abs(next)) && next > -1) return next
            x = if (next <= -1) (x - 1) / 2 else next
        }
        var low = -0.9999
        var high = 1.0
        while (f(low) * f(high) > 0 && high < 1e9) high *= 2
        if (f(low) * f(high) > 0) throw Fault(FormulaEngine.NUM)
        repeat(200) { val mid = (low + high) / 2; if (f(low) * f(mid) <= 0) high = mid else low = mid }
        return (low + high) / 2
    }

    private fun money() {
        one("PMT", 3, 5) { n(payment(num(0), num(1), num(2), num(3, 0.0), num(4, 0.0) != 0.0)) }
        one("FV", 3, 5) { n(future(num(0), num(1), num(2), num(3, 0.0), num(4, 0.0) != 0.0)) }
        one("PV", 3, 5) {
            val rate = num(0)
            val count = num(1)
            val pay = num(2)
            val later = num(3, 0.0)
            if (rate == 0.0) return@one n(-(later + pay * count))
            val growth = (1 + rate).pow(count)
            n(-(later + pay * (if (num(4, 0.0) != 0.0) 1 + rate else 1.0) * (growth - 1) / rate) / growth)
        }
        one("NPER", 3, 5) {
            val rate = num(0)
            val pay = num(1) * if (num(4, 0.0) != 0.0) 1 + rate else 1.0
            val present = num(2)
            val later = num(3, 0.0)
            if (rate == 0.0) return@one if (pay == 0.0) fail(FormulaEngine.NUM) else n(-(present + later) / pay)
            n(ln((pay - later * rate) / (present * rate + pay)) / ln(1 + rate))
        }
        one("RATE", 3, 6) {
            val count = num(0)
            val pay = num(1)
            val present = num(2)
            val later = num(3, 0.0)
            val atStart = num(4, 0.0) != 0.0
            n(solve(num(5, 0.1)) { future(it, count, pay, present, atStart) - later })
        }
        one("IPMT", 4, 6) { n(interest()) }
        one("PPMT", 4, 6) { n(payment(num(0), num(2), num(3), num(4, 0.0), num(5, 0.0) != 0.0) - interest()) }
        fn("NPV", 2, MANY) { val rate = num(0); numbers(1).let { l -> n(l.indices.sumOf { l[it] / (1 + rate).pow(it + 1) }) } }
        fn("IRR", 1, 2) {
            val l = numbers(0, 1)
            if (l.none { it > 0 } || l.none { it < 0 }) fail(FormulaEngine.NUM)
            n(solve(num(1, 0.1)) { r -> l.indices.sumOf { l[it] / (1 + r).pow(it) } })
        }
        one("SLN", 3) { if (num(2) == 0.0) fail(FormulaEngine.DIV0) else n((num(0) - num(1)) / num(2)) }
        one("EFFECT", 2) { floor(num(1)).let { k -> if (num(0) <= 0 || k < 1) fail(FormulaEngine.NUM) else n((1 + num(0) / k).pow(k) - 1) } }
        one("NOMINAL", 2) { floor(num(1)).let { k -> if (num(0) <= 0 || k < 1) fail(FormulaEngine.NUM) else n(((1 + num(0)).pow(1 / k) - 1) * k) } }
    }
}
