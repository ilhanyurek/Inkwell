package com.office.core.sheet

import com.office.core.formula.FormulaEngine
import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode
import java.text.DateFormatSymbols
import java.text.DecimalFormatSymbols
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.Month
import java.time.chrono.IsoChronology
import java.time.format.DateTimeFormatterBuilder
import java.time.format.FormatStyle
import java.time.format.TextStyle
import java.time.temporal.ChronoUnit
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs
import kotlin.math.floor

/** Shows numbers, dates and text as Excel's number format codes ask for, and reads the dates and amounts people type. */
object NumberFormat {

    /** Formats shown in the format picker. */
    val PRESETS = listOf(
        "General" to null,
        "0" to "0",
        "0.00" to "0.00",
        "1,234" to "#,##0",
        "1,234.56" to "#,##0.00",
        "%" to "0%",
        "%.00" to "0.00%",
        "₺" to "#,##0.00 \"₺\"",
        "$" to "\"$\"#,##0.00",
        "€" to "#,##0.00 \"€\"",
        "Date" to "dd.mm.yyyy",
        "ISO date" to "yyyy-mm-dd",
        "Time" to "hh:mm",
        "Text" to "@",
    )

    /** The date and the date with the time as the phone's language writes them: formats 14 and 22 of Excel. */
    const val LOCAL_DATE = "[$-x-local]dd.mm.yyyy"
    const val LOCAL_DATE_TIME = "[$-x-local]dd.mm.yyyy hh:mm"

    private val BUILTIN = mapOf(
        0 to "General", 1 to "0", 2 to "0.00", 3 to "#,##0", 4 to "#,##0.00", 9 to "0%", 10 to "0.00%",
        11 to "0.00E+00", 12 to "# ?/?", 13 to "# ??/??", 14 to LOCAL_DATE, 15 to "d-mmm-yy", 16 to "d-mmm",
        17 to "mmm-yy", 18 to "h:mm AM/PM", 19 to "h:mm:ss AM/PM", 20 to "h:mm", 21 to "h:mm:ss",
        22 to LOCAL_DATE_TIME, 37 to "#,##0 ;(#,##0)", 38 to "#,##0 ;[Red](#,##0)", 39 to "#,##0.00 ;(#,##0.00)",
        40 to "#,##0.00 ;[Red](#,##0.00)", 41 to "_-* #,##0_-;-* #,##0_-;_-* \"-\"_-;_-@_-",
        43 to "_-* #,##0.00_-;-* #,##0.00_-;_-* \"-\"??_-;_-@_-", 45 to "mm:ss", 46 to "[h]:mm:ss", 47 to "mm:ss.0",
        48 to "##0.0E+0", 49 to "@",
    )

    fun builtin(id: Int): String? = BUILTIN[id]

    /** Ids of formats Excel has built in, so we do not redeclare them. */
    fun builtinId(code: String): Int? = BUILTIN.entries.firstOrNull { it.value == code }?.key

    // --- format codes ----------------------------------------------------------------------

    internal sealed class Tok {
        class Lit(val text: String) : Tok()
        class Digit(val c: Char) : Tok()
        object Point : Tok()
        object Comma : Tok()
        object Percent : Tok()
        object Slash : Tok()
        object At : Tok()
        object General : Tok()
        class Exp(val plus: Boolean) : Tok()
        /** `y`, `m` (month), `d`, `h`, `n` (minute) or `s`. */
        class Part(val unit: Char, val count: Int) : Tok()
        class Elapsed(val unit: Char, val count: Int) : Tok()
        class HalfDay(val short: Boolean) : Tok()
        /** Decimals of a second. */
        class Fraction(val digits: Int) : Tok()
    }

    internal class Section(
        val tokens: List<Tok>,
        val condition: Pair<String, Double>?,
        val color: Long?,
        val locale: Locale?,
        /** `D` for the long date of the phone's language, `T` for its time, `L` for the short date. */
        val system: Char?,
    ) {
        val date = tokens.any { it is Tok.Part || it is Tok.Elapsed || it is Tok.HalfDay }
        val text = tokens.any { it === Tok.At }

        fun holds(v: Double): Boolean = when (condition?.first) {
            null -> true
            "<" -> v < condition.second
            ">" -> v > condition.second
            "<=" -> v <= condition.second
            ">=" -> v >= condition.second
            "=" -> v == condition.second
            else -> v != condition.second
        }
    }

    private val cache = ConcurrentHashMap<String, List<Section>>()

    internal fun sections(code: String): List<Section> {
        cache[code]?.let { return it }
        if (cache.size > 2000) cache.clear()
        return split(code).map(::section).also { cache[code] = it }
    }

    private fun split(code: String): List<String> {
        val out = ArrayList<String>()
        val sb = StringBuilder()
        var i = 0
        while (i < code.length) {
            val c = code[i]
            when (c) {
                '"' -> { val end = code.indexOf('"', i + 1).let { if (it < 0) code.length - 1 else it }; sb.append(code, i, end + 1); i = end }
                '\\', '_', '*' -> { sb.append(c); if (i + 1 < code.length) sb.append(code[++i]) }
                '[' -> { val end = code.indexOf(']', i).let { if (it < 0) code.length - 1 else it }; sb.append(code, i, end + 1); i = end }
                ';' -> { out += sb.toString(); sb.setLength(0) }
                else -> sb.append(c)
            }
            i++
        }
        out += sb.toString()
        return out
    }

    private val COLORS = mapOf(
        "black" to 0xFF000000, "blue" to 0xFF0000FF, "cyan" to 0xFF00FFFF, "green" to 0xFF00B050, "magenta" to 0xFFFF00FF,
        "red" to 0xFFFF0000, "white" to 0xFFFFFFFF, "yellow" to 0xFFFFFF00,
    )
    private val INDEXED = longArrayOf(
        0x000000, 0xFFFFFF, 0xFF0000, 0x00FF00, 0x0000FF, 0xFFFF00, 0xFF00FF, 0x00FFFF, 0x800000, 0x008000, 0x000080, 0x808000, 0x800080, 0x008080,
        0xC0C0C0, 0x808080, 0x9999FF, 0x993366, 0xFFFFCC, 0xCCFFFF, 0x660066, 0xFF8080, 0x0066CC, 0xCCCCFF, 0x000080, 0xFF00FF, 0xFFFF00, 0x00FFFF,
        0x800080, 0x800000, 0x008080, 0x0000FF, 0x00CCFF, 0xCCFFFF, 0xCCFFCC, 0xFFFF99, 0x99CCFF, 0xFF99CC, 0xCC99FF, 0xFFCC99, 0x3366FF, 0x33CCCC,
        0x99CC00, 0xFFCC00, 0xFF9900, 0xFF6600, 0x666699, 0x969696, 0x003366, 0x339966, 0x003300, 0x333300, 0x993300, 0x993366, 0x333399, 0x333333,
    )
    private val CONDITION = Regex("""(<=|>=|<>|<|>|=)\s*(-?\d+(?:\.\d+)?)""")

    private val LANGUAGES = mapOf(
        0x01 to "ar", 0x04 to "zh", 0x05 to "cs", 0x06 to "da", 0x07 to "de", 0x08 to "el", 0x09 to "en", 0x0A to "es", 0x0B to "fi", 0x0C to "fr",
        0x0D to "he", 0x0E to "hu", 0x10 to "it", 0x11 to "ja", 0x12 to "ko", 0x13 to "nl", 0x14 to "nb", 0x15 to "pl", 0x16 to "pt", 0x18 to "ro",
        0x19 to "ru", 0x1B to "sk", 0x1D to "sv", 0x1E to "th", 0x1F to "tr", 0x20 to "ur", 0x21 to "id", 0x22 to "uk", 0x24 to "sl", 0x29 to "fa",
        0x2A to "vi", 0x2C to "az", 0x39 to "hi", 0x3E to "ms", 0x41 to "sw", 0x45 to "bn", 0x49 to "ta", 0x4A to "te", 0x4E to "mr",
    )

    private fun language(tag: String): Locale? {
        val id = tag.toLongOrNull(16)?.and(0xFFFF)?.toInt() ?: return if (tag.length in 2..12 && tag[0].isLetter()) Locale.forLanguageTag(tag) else null
        return LANGUAGES[id and 0x3FF]?.let { Locale.forLanguageTag(it) }
    }

    private fun section(s: String): Section {
        val out = ArrayList<Tok>()
        var condition: Pair<String, Double>? = null
        var color: Long? = null
        var locale: Locale? = null
        var system: Char? = null
        fun literal(t: String) { if (t.isNotEmpty()) out += Tok.Lit(t) }
        var i = 0
        while (i < s.length) {
            val c = s[i]
            when {
                c == '"' -> {
                    val end = s.indexOf('"', i + 1).let { if (it < 0) s.length else it }
                    literal(s.substring(i + 1, end))
                    i = end + 1
                }
                c == '\\' -> { if (i + 1 < s.length) literal(s[i + 1].toString()); i += 2 }
                c == '_' -> { literal(" "); i += 2 }
                c == '*' -> i += 2
                c == '[' -> {
                    val end = s.indexOf(']', i).let { if (it < 0) s.length else it }
                    val inner = s.substring(i + 1, end)
                    val lower = inner.lowercase(Locale.ROOT)
                    when {
                        inner.startsWith("$") -> {
                            val tag = inner.substring(1).substringAfter('-', "")
                            literal(inner.substring(1).substringBefore('-'))
                            when (tag.lowercase(Locale.ROOT)) {
                                "f800", "x-sysdate" -> system = 'D'
                                "f400", "x-systime" -> system = 'T'
                                "x-local" -> system = 'L'
                                "" -> {}
                                else -> language(tag.substringBefore(',').substringBefore('-'))?.let { locale = it }
                            }
                        }
                        lower.isNotEmpty() && lower.all { it == lower[0] } && lower[0] in "hms" -> out += Tok.Elapsed(if (lower[0] == 'm') 'n' else lower[0], lower.length)
                        COLORS.containsKey(lower) -> color = COLORS[lower]
                        lower.startsWith("color") -> lower.drop(5).trim().toIntOrNull()?.let { n -> INDEXED.getOrNull(n - 1)?.let { color = it or 0xFF000000 } }
                        else -> CONDITION.matchEntire(inner.trim())?.let { condition = it.groupValues[1] to it.groupValues[2].toDouble() }
                    }
                    i = end + 1
                }
                c == '0' || c == '#' || c == '?' -> { out += Tok.Digit(c); i++ }
                c == '.' -> { out += Tok.Point; i++ }
                c == ',' -> { out += Tok.Comma; i++ }
                c == '%' -> { out += Tok.Percent; i++ }
                c == '/' -> { out += Tok.Slash; i++ }
                c == '@' -> { out += Tok.At; i++ }
                (c == 'E' || c == 'e') && i + 1 < s.length && (s[i + 1] == '+' || s[i + 1] == '-') && out.any { it is Tok.Digit } -> {
                    out += Tok.Exp(s[i + 1] == '+')
                    i += 2
                }
                s.regionMatches(i, "General", 0, 7, ignoreCase = true) -> { out += Tok.General; i += 7 }
                s.regionMatches(i, "AM/PM", 0, 5, ignoreCase = true) -> { out += Tok.HalfDay(false); i += 5 }
                s.regionMatches(i, "A/P", 0, 3, ignoreCase = true) -> { out += Tok.HalfDay(true); i += 3 }
                c.lowercaseChar() in "ymdhse" -> {
                    var n = 1
                    while (i + n < s.length && s[i + n].equals(c, ignoreCase = true)) n++
                    out += Tok.Part(if (c.lowercaseChar() == 'e') 'y' else c.lowercaseChar(), n)
                    i += n
                }
                else -> { literal(c.toString()); i++ }
            }
        }
        return Section(if (out.any { it is Tok.Part || it is Tok.Elapsed || it is Tok.HalfDay }) times(out) else out, condition, color, locale, system)
    }

    /** Sorts out what `m` and `.0` mean in a format for dates and times, and takes everything else literally. */
    private fun times(tokens: List<Tok>): List<Tok> {
        val out = ArrayList<Tok>()
        var before = ' '
        var i = 0
        while (i < tokens.size) {
            val t = tokens[i]
            when (t) {
                is Tok.Part -> {
                    val next = tokens.subList(i + 1, tokens.size).firstOrNull { it is Tok.Part || it is Tok.Elapsed }
                    val minutes = t.unit == 'm' && t.count <= 2 &&
                        (before == 'h' || next is Tok.Part && next.unit == 's' || next is Tok.Elapsed && next.unit == 's')
                    val part = if (minutes) Tok.Part('n', t.count) else t
                    out += part
                    before = part.unit
                }
                is Tok.Elapsed -> { out += t; before = t.unit }
                Tok.Point -> {
                    var n = 0
                    while ((tokens.getOrNull(i + 1 + n) as? Tok.Digit)?.c == '0') n++
                    if (n > 0 && before == 's') { out += Tok.Fraction(n); i += n } else out += Tok.Lit(".")
                }
                Tok.Comma -> out += Tok.Lit(",")
                Tok.Slash -> out += Tok.Lit("/")
                Tok.Percent -> out += Tok.Lit("%")
                is Tok.Digit -> out += Tok.Lit(t.c.toString())
                is Tok.Exp -> out += Tok.Lit("E")
                else -> out += t
            }
            i++
        }
        return out
    }

    fun isDate(code: String?): Boolean = code != null && !code.equals("General", ignoreCase = true) && sections(code)[0].date

    /** Whether the format shows a day, a month or a year, not only a time or a length of time. */
    fun hasDay(code: String?): Boolean = isDate(code) && sections(code!!)[0].let { s -> s.tokens.any { it is Tok.Part && it.unit in "ymd" } }

    /** Whether the format shows its numbers as percentages. */
    fun isPercent(code: String?): Boolean = code != null && sections(code)[0].tokens.any { it === Tok.Percent }

    /** Whether everything typed into the cell stays text. */
    fun isText(code: String?): Boolean = code == "@"

    // --- numbers ----------------------------------------------------------------------------

    fun format(value: Double, code: String?, locale: Locale = Locale.getDefault()): String {
        if (code == null || code.equals("General", true) || code == "@" || value.isNaN() || value.isInfinite()) return general(value, locale)
        return try {
            val all = sections(code)
            val section = pick(all, value)
            when {
                section == null -> general(value, locale)
                section.date -> date(section, value, section.locale ?: locale) ?: general(value, locale)
                else -> number(section, all, value, locale)
            }
        } catch (_: ArithmeticException) {
            general(value, locale)
        } catch (_: java.time.DateTimeException) {
            general(value, locale)
        }
    }

    /** The colour that a part of the format asks for, as `[Red]` for negative numbers does. */
    fun color(value: Double, code: String?): Long? =
        if (code == null || !code.contains('[')) null else pick(sections(code), value)?.color

    private fun pick(all: List<Section>, value: Double): Section? {
        val numbers = if (all.size > 3) all.take(3) else if (all.size > 1 && all.last().text) all.dropLast(1) else all
        if (numbers.any { it.condition != null }) return numbers.firstOrNull { it.holds(value) } ?: numbers.last().takeIf { it.condition == null }
        return when {
            value < 0 && numbers.size > 1 -> numbers[1]
            value == 0.0 && numbers.size > 2 -> numbers[2]
            else -> numbers[0]
        }
    }

    private class Symbols(val decimal: String, val group: String)

    private val symbols = ConcurrentHashMap<Locale, Symbols>()

    private fun symbols(locale: Locale): Symbols = symbols.getOrPut(locale) {
        val s = DecimalFormatSymbols.getInstance(locale)
        // Languages with digits of their own still write a cell's number with ours, as Excel does.
        if (s.zeroDigit != '0') Symbols(".", ",") else Symbols(s.decimalSeparator.toString(), s.groupingSeparator.toString())
    }

    private fun general(value: Double, locale: Locale): String = Value.formatNumber(value).replace(".", symbols(locale).decimal)

    private fun number(s: Section, all: List<Section>, value: Double, locale: Locale): String {
        val sym = symbols(locale)
        val limit = s.condition
        // The second part of a format is for negative numbers and shows the sign itself.
        val signless = if (limit != null) limit.first[0] == '<' && limit.first != "<>" && limit.second <= 0 else all.size > 1 && s !== all[0]
        val sign = if (value < 0 && !signless) "-" else ""
        val size = abs(value)
        if (s.tokens.any { it === Tok.General || it === Tok.At }) {
            return sign + s.tokens.joinToString("") { if (it is Tok.Lit) it.text else if (it === Tok.General || it === Tok.At) general(size, locale) else "" }
        }
        if (s.tokens.none { it is Tok.Digit }) return s.tokens.joinToString("") { if (it is Tok.Lit) it.text else if (it === Tok.Percent) "%" else "" }.let { if (it.isEmpty()) it else sign + it }
        var v = BigDecimal(size).round(MathContext(15))
        repeat(s.tokens.count { it === Tok.Percent }) { v = v.movePointRight(2) }
        if (s.tokens.any { it === Tok.Slash }) fraction(s, v)?.let { return sign + it }

        val exp = s.tokens.indexOfFirst { it is Tok.Exp }
        val point = s.tokens.indexOfFirst { it === Tok.Point }.let { if (exp in 0 until it) -1 else it }
        val end = if (exp < 0) s.tokens.size else exp
        val lastDigit = (0 until end).last { s.tokens[it] is Tok.Digit }
        // Commas after the last digit divide by a thousand each, those between digits group them.
        val lastWhole = if (point < 0) lastDigit else (0 until point).lastOrNull { s.tokens[it] is Tok.Digit } ?: -1
        var i = lastDigit + 1
        while (i < end && s.tokens[i] === Tok.Comma) { v = v.movePointLeft(3); i++ }
        if (point >= 0) { i = lastWhole + 1; while (i < point && s.tokens[i] === Tok.Comma) { v = v.movePointLeft(3); i++ } }
        val firstDigit = s.tokens.indexOfFirst { it is Tok.Digit }
        val grouped = lastWhole > firstDigit && (firstDigit..lastWhole).any { s.tokens[it] === Tok.Comma }
        val decimals = if (point < 0) 0 else (point until end).count { s.tokens[it] is Tok.Digit }
        val places = (0 until if (point < 0) end else point).count { s.tokens[it] is Tok.Digit }

        var power = 0
        if (exp >= 0 && v.signum() != 0) {
            power = v.precision() - v.scale() - 1
            if (places > 1) power = Math.floorDiv(power, places) * places
            if (places == 0) power++
            v = v.movePointLeft(power)
            if (v.setScale(decimals, RoundingMode.HALF_UP) >= BigDecimal.TEN.pow(maxOf(places, 1)).let { if (places == 0) BigDecimal.ONE else it }) {
                v = v.movePointLeft(maxOf(places, 1))
                power += maxOf(places, 1)
            }
        }
        val digits = v.setScale(decimals, RoundingMode.HALF_UP).toPlainString()
        val whole = digits.substringBefore('.').let { if (it == "0") "" else it }
        val rest = digits.substringAfter('.', "")

        val out = arrayOfNulls<String>(s.tokens.size)
        // Whole digits fill their places from the right; the first place takes all that are left.
        var left = whole.length
        var written = 0
        fun put(d: Char): String {
            val group = grouped && written > 0 && written % 3 == 0
            written++
            return if (group) d + sym.group else d.toString()
        }
        for (k in (if (point < 0) end else point) - 1 downTo 0) {
            val t = s.tokens[k] as? Tok.Digit ?: continue
            val sb = StringBuilder()
            if (left > 0) sb.append(put(whole[--left])) else if (t.c == '0') sb.append(put('0')) else if (t.c == '?') sb.append(' ')
            if (k == firstDigit) while (left > 0) sb.insert(0, put(whole[--left]))
            out[k] = sb.toString()
        }
        if (point >= 0) {
            out[point] = (if (places == 0) whole else "") + sym.decimal
            var n = 0
            for (k in point + 1 until end) {
                val t = s.tokens[k] as? Tok.Digit ?: continue
                val more = rest.substring(n).any { it != '0' }
                out[k] = if (more || t.c == '0') rest[n].toString() else if (t.c == '?') " " else ""
                n++
            }
        }
        if (exp >= 0) {
            val count = (exp until s.tokens.size).count { s.tokens[it] is Tok.Digit }
            out[exp] = "E" + (if (power < 0) "-" else if ((s.tokens[exp] as Tok.Exp).plus) "+" else "") + abs(power).toString().padStart(count, '0')
        }
        return sign + buildString {
            s.tokens.forEachIndexed { k, t ->
                when {
                    out[k] != null -> append(out[k])
                    t is Tok.Lit -> append(t.text)
                    t === Tok.Percent -> append('%')
                    t === Tok.Slash -> append('/')
                }
            }
        }
    }

    /** `# ?/?`, `# ??/16`; null when the format is no fraction after all. */
    private fun fraction(s: Section, value: BigDecimal): String? {
        val slash = s.tokens.indexOfFirst { it === Tok.Slash }
        var from = slash
        while (from > 0 && s.tokens[from - 1] is Tok.Digit) from--
        if (from == slash) return null
        var until = slash + 1
        val below = StringBuilder()
        var digits = 0
        while (until < s.tokens.size) {
            val t = s.tokens[until]
            if (t is Tok.Digit) { digits++; if (t.c == '0') below.append('0') } else if (t is Tok.Lit && t.text.length == 1 && t.text[0].isDigit()) below.append(t.text) else break
            until++
        }
        if (until == slash + 1) return null
        val mixed = s.tokens.subList(0, from).any { it is Tok.Digit }
        val x = value.toDouble()
        var whole = if (mixed) floor(x) else 0.0
        val part = x - whole
        val fixed = below.toString().toIntOrNull()?.takeIf { it > 0 }
        var num: Long
        var den: Long
        if (fixed != null) {
            den = fixed.toLong()
            num = Math.round(part * den)
        } else {
            val (a, b) = approximate(part, Math.pow(10.0, digits.coerceAtMost(4).toDouble()).toLong() - 1)
            num = a
            den = b
        }
        if (mixed && num == den) { whole++; num = 0 }
        val wholeText = if (mixed && (whole > 0 || num == 0L)) BigDecimal(whole).toPlainString() else ""
        val head = s.tokens.subList(0, from).filterIsInstance<Tok.Lit>().joinToString("") { it.text }
        val tail = s.tokens.subList(until, s.tokens.size).filterIsInstance<Tok.Lit>().joinToString("") { it.text }
        val text = if (num == 0L && mixed) wholeText else if (wholeText.isEmpty()) "$num/$den" else "$wholeText $num/$den"
        return (head.trimEnd() + (if (head.isNotBlank()) " " else "") + text + tail).trim()
    }

    /** The fraction closest to [x] (0 or more) whose denominator is not above [max]. */
    private fun approximate(x: Double, max: Long): Pair<Long, Long> {
        var best = Math.round(x) to 1L
        var error = abs(x - best.first)
        for (d in 2..max) {
            val n = Math.round(x * d)
            val e = abs(x - n.toDouble() / d)
            if (e < error - 1e-12) { best = n to d; error = e }
        }
        return best
    }

    // --- dates --------------------------------------------------------------------------------

    /** Year, month and day of a stored day; Excel counts a 29 February 1900 that never was, and day 0 before 1 January. */
    private fun civil(days: Long): IntArray = when {
        days == 0L -> intArrayOf(1900, 1, 0)
        days == 60L -> intArrayOf(1900, 2, 29)
        else -> LocalDate.of(1899, 12, 30).plusDays(if (days < 60) days + 1 else days).let { intArrayOf(it.year, it.monthValue, it.dayOfMonth) }
    }

    private fun date(s: Section, serial: Double, locale: Locale): String? {
        if (serial < 0 || serial >= 2_958_466) return null
        when (s.system) {
            'L' -> return format(serial, shortDate(locale) + if (s.tokens.any { it is Tok.Part && it.unit == 'h' }) " " + time(locale) else "", locale)
            'D' -> return format(serial, longDate(locale), locale)
            'T' -> return format(serial, time(locale).replace("mm", "mm:ss"), locale)
        }
        val perSecond = Math.pow(10.0, (s.tokens.firstOrNull { it is Tok.Fraction } as? Tok.Fraction)?.digits?.coerceAtMost(3)?.toDouble() ?: 0.0).toLong()
        val ticks = Math.round(serial * 86400 * perSecond)
        val seconds = ticks / perSecond
        val days = seconds / 86400
        val inDay = (seconds % 86400).toInt()
        val (year, month, day) = civil(days)
        val weekday = DayOfWeek.of(((days + 5) % 7 + 1).toInt())
        val half = s.tokens.any { it is Tok.HalfDay }
        val hasDay = s.tokens.any { it is Tok.Part && it.unit == 'd' && it.count <= 2 }
        fun pad(n: Long, count: Int) = n.toString().padStart(count, '0')
        return buildString {
            for (t in s.tokens) when (t) {
                is Tok.Lit -> append(t.text)
                is Tok.Part -> when (t.unit) {
                    'y' -> append(if (t.count <= 2) pad(year % 100L, 2) else pad(year.toLong(), 4))
                    'm' -> append(
                        when (t.count) {
                            1 -> month.toString()
                            2 -> pad(month.toLong(), 2)
                            3 -> monthName(month, short = true, alone = !hasDay, locale)
                            5 -> monthName(month, short = false, alone = true, locale).take(1)
                            else -> monthName(month, short = false, alone = !hasDay, locale)
                        },
                    )
                    'd' -> append(
                        when (t.count) {
                            1 -> day.toString()
                            2 -> pad(day.toLong(), 2)
                            3 -> weekday.getDisplayName(TextStyle.SHORT, locale)
                            else -> weekday.getDisplayName(TextStyle.FULL, locale)
                        },
                    )
                    'h' -> append(pad((inDay / 3600).let { if (half) (it + 11) % 12 + 1 else it }.toLong(), t.count.coerceAtMost(2)))
                    'n' -> append(pad(inDay / 60 % 60L, t.count))
                    's' -> append(pad(inDay % 60L, t.count.coerceAtMost(2)))
                }
                is Tok.Elapsed -> append(pad(when (t.unit) { 'h' -> seconds / 3600; 'n' -> seconds / 60; else -> seconds }, t.count))
                is Tok.HalfDay -> append(if (t.short) (if (inDay < 43200) "A" else "P") else DateFormatSymbols.getInstance(locale).amPmStrings[if (inDay < 43200) 0 else 1])
                is Tok.Fraction -> append(symbols(locale).decimal).append(pad(ticks % perSecond, t.digits.coerceAtMost(3)).padEnd(t.digits, '0'))
                else -> {}
            }
        }
    }

    private fun monthName(month: Int, short: Boolean, alone: Boolean, locale: Locale): String {
        val m = Month.of(month)
        val style = if (short) (if (alone) TextStyle.SHORT_STANDALONE else TextStyle.SHORT) else if (alone) TextStyle.FULL_STANDALONE else TextStyle.FULL
        val name = m.getDisplayName(style, locale)
        // Some versions of Android only know the number for the form without a day.
        return if (name.any { it.isLetter() }) name else m.getDisplayName(if (short) TextStyle.SHORT else TextStyle.FULL, locale)
    }

    private fun pattern(date: FormatStyle?, time: FormatStyle?, locale: Locale): String? =
        runCatching { DateTimeFormatterBuilder.getLocalizedDateTimePattern(date, time, IsoChronology.INSTANCE, locale) }.getOrNull()

    private val shortDates = ConcurrentHashMap<Locale, String>()

    /** The code for a short date in [locale], always with the full year: `dd.mm.yyyy`, `m/d/yyyy`, `yyyy/mm/dd`. */
    fun shortDate(locale: Locale): String = shortDates.getOrPut(locale) {
        if (locale.language.isEmpty()) return@getOrPut "dd.mm.yyyy"
        val p = pattern(FormatStyle.SHORT, null, locale).orEmpty().filter { it in "yMduLG./- " }.replace(Regex("[uy]+"), "yyyy").replace('L', 'M').replace("G", "").trim()
        val order = p.filter { it in "yMd" }.toList().distinct()
        if (order.size != 3) return@getOrPut "dd.mm.yyyy"
        // Day and month with two digits line up better in a column; American dates are the exception.
        val padded = if (order[0] == 'M') p else p.replace(Regex("d+"), "dd").replace(Regex("M+"), "MM")
        padded.lowercase(Locale.ROOT)
    }

    private fun longDate(locale: Locale): String {
        val p = pattern(FormatStyle.FULL, null, locale) ?: return "dddd, d mmmm yyyy"
        val out = StringBuilder()
        var i = 0
        while (i < p.length) {
            val c = p[i]
            if (c == '\'') {
                val end = p.indexOf('\'', i + 1).let { if (it < 0) p.length else it }
                out.append('"').append(p, i + 1, end).append('"')
                i = end + 1
                continue
            }
            var n = 1
            while (i + n < p.length && p[i + n] == c) n++
            out.append(when (c) { 'E', 'c' -> if (n > 3) "dddd" else "ddd"; 'y', 'u' -> "yyyy"; 'M', 'L' -> "m".repeat(n); 'd' -> "d".repeat(n); else -> if (c.isLetter()) "\"$c\"" else p.substring(i, i + n) })
            i += n
        }
        return out.toString()
    }

    private fun time(locale: Locale): String = if (pattern(null, FormatStyle.SHORT, locale).orEmpty().contains('h')) "h:mm AM/PM" else "hh:mm"

    // --- text -----------------------------------------------------------------------------------

    /** Text in a cell with this format; most formats leave it as it is. */
    fun formatText(text: String, code: String?): String {
        if (code == null || !code.contains('@') || code == "@") return if (code != null && code.count { it == ';' } == 3 && code.endsWith(";")) "" else text
        val s = sections(code).last().takeIf { it.text } ?: return text
        return s.tokens.joinToString("") { if (it is Tok.Lit) it.text else if (it === Tok.At) text else "" }
    }

    /** What a cell with this format shows. [dateOffset] is the workbook's. */
    fun text(value: Value, code: String?, locale: Locale, dateOffset: Int = 0): String = when (value) {
        is Value.Num -> format(if (dateOffset != 0 && value.v >= 0 && hasDay(code)) value.v + dateOffset else value.v, code, locale)
        is Value.Text -> formatText(value.v, code)
        is Value.Bool -> truth(value.v, locale)
        is Value.Err -> value.code
        Value.Empty -> ""
    }

    fun truth(v: Boolean, locale: Locale): String =
        if (locale.language == "tr") (if (v) "DOĞRU" else "YANLIŞ") else if (v) "TRUE" else "FALSE"

    /**
     * The code that TEXT is given: in some languages dates are written with letters of their own (`gg.aa.yyyy` in
     * Turkish), and separators are the ones of the language (`#.##0,00`).
     */
    fun canonical(code: String, locale: Locale): String {
        val bare = code.replace(Regex("\"[^\"]*\"|\\\\.|\\[[^]]*]"), "").lowercase(Locale.ROOT)
        if (bare.contains("general") || bare == "genel" || bare == "standard" && locale.language == "de") return "General"
        val turkish = bare.contains('g') || locale.language == "tr" && (bare.contains("ss:dd") || bare.contains("s:dd") || bare.contains("dd:nn") || Regex("(^|[^a-z])a{1,4}($|[^a-z/])").containsMatchIn(bare))
        val letters: Map<Char, Char> = when {
            turkish -> mapOf('g' to 'd', 'a' to 'm', 's' to 'h', 'd' to 'm', 'n' to 's')
            bare.contains('t') && bare.none { it == 'd' } || locale.language == "de" && bare.contains('j') -> mapOf('t' to 'd', 'j' to 'y')
            bare.contains('j') && !bare.contains('d') -> mapOf('j' to 'd', 'a' to 'y')
            bare.contains('j') -> mapOf('j' to 'y')
            bare.contains("aa") && bare.contains('m') -> mapOf('a' to 'y')
            bare.any { it in "дмгчс" } -> mapOf('д' to 'd', 'м' to 'm', 'г' to 'y', 'ч' to 'h', 'с' to 's')
            else -> emptyMap()
        }
        val date = letters.isNotEmpty() || isDate(code)
        val local = symbols(locale)
        // `#,##0` and `0.00` mean the same everywhere; `0,00` and `#.##0` only where the comma is for decimals.
        val swap = !date && local.decimal == "," && bare.any { it == ',' || it == '.' } &&
            !Regex("""#,##0|0\.0|0,+$|0,+[^0#?]""").containsMatchIn(bare)
        if (letters.isEmpty() && !swap) return code
        return buildString {
            var i = 0
            while (i < code.length) {
                val c = code[i]
                if (c == '"' || c == '[') {
                    val end = code.indexOf(if (c == '"') '"' else ']', i + 1).let { if (it < 0) code.length - 1 else it }
                    append(code, i, end + 1)
                    i = end + 1
                    continue
                }
                if (c == '\\' && i + 1 < code.length) { append(c).append(code[i + 1]); i += 2; continue }
                append(if (swap && c == ',') '.' else if (swap && c == '.') ',' else letters[c.lowercaseChar()] ?: c)
                i++
            }
        }
    }

    // --- what people type ---------------------------------------------------------------------

    private val ISO = Regex("""(\d{4})-(\d{1,2})-(\d{1,2})""")
    private val DATE = Regex("""(\d{1,4})([./-])\s?(\d{1,2})\2\s?(\d{4}|\d{2})\.?""")
    private val NAMED = Regex("""(\d{1,2})[. -]\s*(\p{L}{3,}\.?)[ -]\s*(\d{4}|\d{2})""")
    private val NAMED_FIRST = Regex("""(\p{L}{3,}\.?)\s+(\d{1,2}),?\s+(\d{4})""")
    private val TIME = Regex("""(\d{1,4}):(\d{2})(?::(\d{2})(?:[.,](\d{1,3}))?)?(?:\s*(\p{L}[\p{L}.]{0,4}))?""")
    private val PERCENT = Regex("""(%\s*-?[\d.,]+|-?[\d.,]+\s*%)""")
    private val MONEY = Regex("""(-?)\s*(₺|TL|TRY|\$|USD|€|EUR|£|GBP)?\s*(-?[\d.,\u00a0\u202f ]*\d)\s*(₺|TL|TRY|\$|USD|€|EUR|£|GBP)?""", RegexOption.IGNORE_CASE)
    private val MIXED = Regex("""(-?)(\d{1,9}) (\d{1,4})/(\d{1,4})""")

    /** A date, time, percentage, amount of money or fraction as typed, with the format that shows it the same way. */
    fun parseInput(text: String, locale: Locale = Locale.getDefault()): Pair<Double, String?>? {
        val t = text.trim()
        if (t.isEmpty() || t.length > 60 || t.none { it.isDigit() }) return null
        PERCENT.matchEntire(t)?.let {
            val n = CellInput.number(t.replace("%", "").trim(), locale) ?: return null
            val digits = t.replace("%", "").trim()
            return n / 100 to if (n == Math.rint(n) && digits.none { c -> c == '.' || c == ',' }) "0%" else "0.00%"
        }
        date(t, locale)?.let { return it }
        // A date and a time after it.
        val gap = t.lastIndexOf(' ', t.indexOf(':').let { if (it < 0) 0 else it }.coerceAtLeast(0))
        if (gap > 0 && t.indexOf(':') > gap) {
            val day = date(t.substring(0, gap).trim().trimEnd(','), locale)
            val hour = time(t.substring(gap + 1), locale)
            if (day != null && hour != null && hour.first < 1) return day.first + hour.first to day.second + " " + hour.second
        }
        time(t, locale)?.let { return it }
        MIXED.matchEntire(t)?.let { m ->
            val below = m.groupValues[4].toInt()
            if (below == 0) return null
            val v = m.groupValues[2].toDouble() + m.groupValues[3].toDouble() / below
            return (if (m.groupValues[1] == "-") -v else v) to if (below > 9) "# ??/??" else "# ?/?"
        }
        MONEY.matchEntire(t)?.let { m ->
            val before = m.groupValues[2].uppercase(Locale.ROOT)
            val after = m.groupValues[4].uppercase(Locale.ROOT)
            if (before.isEmpty() == after.isEmpty()) return null
            val v = CellInput.number(m.groupValues[3], locale) ?: return null
            val sign = when (before + after) { "₺", "TL", "TRY" -> "₺"; "$", "USD" -> "$"; "€", "EUR" -> "€"; else -> "£" }
            val format = when {
                sign == "₺" -> "#,##0.00 \"₺\""
                sign == "$" && after.isEmpty() -> "\"$\"#,##0.00"
                before.isEmpty() || sign == "€" -> "#,##0.00 \"$sign\""
                else -> "\"$sign\"#,##0.00"
            }
            return (if (m.groupValues[1] == "-") -v else v) to format
        }
        return null
    }

    private fun day(y: Int, m: Int, d: Int): Double? {
        val year = if (y < 30) 2000 + y else if (y < 100) 1900 + y else y
        if (year !in 1900..9999) return null
        return runCatching { serial(year, m, d) }.getOrNull()
    }

    private fun date(t: String, locale: Locale): Pair<Double, String>? {
        ISO.matchEntire(t)?.let { m ->
            val (y, mo, d) = m.destructured
            return day(y.toInt(), mo.toInt(), d.toInt())?.let { it to "yyyy-mm-dd" }
        }
        DATE.matchEntire(t)?.let { m ->
            val (a, sep, b, c) = m.destructured
            if (a.length == 3) return null
            if (a.length == 4) return day(a.toInt(), b.toInt(), c.toInt())?.let { it to "yyyy${sep}mm${sep}dd" }
            val years = if (c.length == 2) "yy" else "yyyy"
            val local = shortDate(locale)
            // 1/2/2026 is in January or in February, depending on the country; with points the day always comes first.
            val monthFirst = sep != "." && local.startsWith("m")
            if (sep != "." && local.startsWith("y") && c.length == 2) return day(a.toInt(), b.toInt(), c.toInt())?.let { it to "yy${sep}mm${sep}dd" }
            val first = if (monthFirst) day(c.toInt(), a.toInt(), b.toInt()) else day(c.toInt(), b.toInt(), a.toInt())
            return first?.let { it to if (monthFirst) "m${sep}d$sep$years" else "dd${sep}mm$sep$years" }
        }
        NAMED.matchEntire(t)?.let { m ->
            val (d, name, y) = m.destructured
            val (month, full) = monthNamed(name, locale) ?: return null
            return day(y.toInt(), month, d.toInt())?.let { it to "d ${if (full) "mmmm" else "mmm"} yyyy" }
        }
        NAMED_FIRST.matchEntire(t)?.let { m ->
            val (name, d, y) = m.destructured
            val (month, full) = monthNamed(name, locale) ?: return null
            return day(y.toInt(), month, d.toInt())?.let { it to "${if (full) "mmmm" else "mmm"} d, yyyy" }
        }
        return null
    }

    /** The number of a month, and whether its name was written in full. */
    private fun monthNamed(name: String, locale: Locale): Pair<Int, Boolean>? {
        val bare = name.trimEnd('.')
        for (l in listOf(locale, Locale.ENGLISH)) for (m in 1..12) {
            for (alone in listOf(false, true)) {
                if (monthName(m, false, alone, l).equals(bare, ignoreCase = true) || monthName(m, false, alone, l).lowercase(l) == bare.lowercase(l)) return m to true
                if (monthName(m, true, alone, l).trimEnd('.').let { it.equals(bare, ignoreCase = true) || it.lowercase(l) == bare.lowercase(l) }) return m to false
            }
        }
        return null
    }

    private fun time(t: String, locale: Locale): Pair<Double, String>? {
        val m = TIME.matchEntire(t) ?: return null
        val (h, mi, s, ms, half) = m.destructured
        var hours = h.toInt()
        if (mi.toInt() > 59 || (s.toIntOrNull() ?: 0) > 59) return null
        var format = if (s.isEmpty()) "hh:mm" else if (ms.isEmpty()) "hh:mm:ss" else "hh:mm:ss." + "0".repeat(ms.length)
        if (half.isNotEmpty()) {
            val names = DateFormatSymbols.getInstance(locale).amPmStrings
            val plain = half.replace(".", "").lowercase(Locale.ROOT)
            val pm = when {
                plain == "pm" || plain == "p" || half.equals(names[1], ignoreCase = true) -> true
                plain == "am" || plain == "a" || half.equals(names[0], ignoreCase = true) -> false
                else -> return null
            }
            if (hours !in 1..12) return null
            hours = hours % 12 + if (pm) 12 else 0
            format = format.replace("hh", "h") + " AM/PM"
        } else if (hours > 23) {
            format = format.replace("hh", "[h]")
        }
        val seconds = hours * 3600.0 + mi.toInt() * 60 + (s.toIntOrNull() ?: 0) + (if (ms.isEmpty()) 0.0 else "0.$ms".toDouble())
        return seconds / 86400 to format
    }

    fun serial(year: Int, month: Int, day: Int): Double =
        ChronoUnit.DAYS.between(LocalDate.of(1899, 12, 30), LocalDate.of(year, month, day)).let { if (it in 1..60) it - 1 else it }.toDouble()
}

/** What people type into a cell and see while they edit it, as their language writes it. */
object CellInput {

    class Typed(val raw: String, /** Number format for a cell that has none yet. */ val format: String? = null)

    private val spaced = Regex("""[+-]?\d{1,3}([ '’]\d{3})+([.,]\d+)?""")
    private val pointGroups = Regex("""[+-]?[1-9]\d{0,2}(\.\d{3})+""")
    private val commaGroups = Regex("""[+-]?[1-9]\d{0,2}(,\d{3})+""")

    /** A number as people write it in [locale]: `1.250` is a thousand in Turkish and not much more than one in English. */
    fun number(text: String, locale: Locale): Double? {
        var t = text.trim()
        if (t.isEmpty() || t.length > 400) return null
        if (t.any { it > '~' }) {
            t = buildString {
                for (c in t) append(
                    when {
                        c.isDigit() -> '0' + Character.digit(c, 10)
                        c == '\u00a0' || c == '\u202f' || c == '\u2009' -> ' '
                        c == '\u2212' -> '-'
                        c == '\u066b' -> '.'
                        c == '\u066c' -> ' '
                        else -> c
                    },
                )
            }
        }
        if (spaced.matches(t)) t = t.filter { it != ' ' && it != '\'' && it != '’' }
        val comma = com.office.core.formula.FunctionNames.decimalComma(locale)
        return when {
            comma && pointGroups.matches(t) -> t.replace(".", "").toDoubleOrNull()
            !comma && commaGroups.matches(t) -> t.replace(",", "").toDoubleOrNull()
            else -> FormulaEngine.parseNumber(t)
        }
    }

    /** Turns what was typed into cell content. [format] is the cell's number format, [dateOffset] the workbook's. */
    fun read(text: String, format: String?, locale: Locale, dateOffset: Int = 0): Typed {
        if (text.isEmpty()) return Typed("")
        if (NumberFormat.isText(format)) return Typed(if (text.startsWith("'")) text else FormulaEngine.quoted(text))
        if (text.startsWith("'")) return Typed(text)
        val t = text.trim()
        if (t.length > 1 && t.startsWith("=")) return Typed(com.office.core.formula.FunctionNames.normalized(t, locale))
        when (t.uppercase(Locale.ROOT)) {
            "TRUE", "DOĞRU" -> return Typed("TRUE")
            "FALSE", "YANLIŞ" -> return Typed("FALSE")
        }
        // A percentage in a cell that does not show percentages yet brings its format along.
        val n = if (t.contains('%') && !NumberFormat.isPercent(format)) null else number(t, locale)
        if (n != null) {
            val digits = t.count { it.isDigit() }
            // Phone and card numbers are no numbers to calculate with: every digit counts.
            val whole = t.all { it.isDigit() }
            if (whole && (digits > 15 || digits > 1 && t[0] == '0')) return Typed("'$t")
            val percent = NumberFormat.isPercent(format) && !t.contains('%')
            return Typed(Value.raw(if (percent) hundredth(n) else n))
        }
        NumberFormat.parseInput(t, locale)?.let { (v, code) ->
            return Typed(Value.raw(if (t.contains('%')) hundredth(v * 100) else if (dateOffset != 0 && NumberFormat.hasDay(code)) v - dateOffset else v), code)
        }
        return Typed(FormulaEngine.quoted(text))
    }

    /** A hundredth without the noise of the division: 7% is 0.07. */
    private fun hundredth(n: Double): Double = BigDecimal(n).round(MathContext(15)).movePointLeft(2).toDouble()

    /** Cell content as it is offered for editing; [read] gives the same content back. */
    fun show(raw: String, format: String?, locale: Locale, dateOffset: Int = 0): String {
        if (raw.isEmpty()) return ""
        if (raw.startsWith("=")) return com.office.core.formula.FunctionNames.localized(raw, locale)
        if (NumberFormat.isText(format) && raw.startsWith("'")) return raw.substring(1)
        when (val v = FormulaEngine.literal(raw)) {
            is Value.Bool -> return NumberFormat.truth(v.v, locale)
            is Value.Num -> {
                val decimal = DecimalFormatSymbols.getInstance(locale).let { if (it.zeroDigit != '0') "." else it.decimalSeparator.toString() }
                if (NumberFormat.isPercent(format)) return Value.plain(BigDecimal(v.v).round(MathContext(15)).movePointRight(2).toDouble()).replace(".", decimal) + "%"
                val x = if (dateOffset != 0 && NumberFormat.hasDay(format)) v.v + dateOffset else v.v
                if (NumberFormat.isDate(format) && x in 0.0..2_958_465.0) {
                    val seconds = Math.round(x * 86400)
                    val clock = if (seconds % 60 == 0L) "hh:mm" else "hh:mm:ss"
                    val shown = when {
                        x >= 1 && seconds % 86400 == 0L -> NumberFormat.format(x, NumberFormat.shortDate(locale), locale)
                        // More than a day without a date is a length of time.
                        format!!.contains("[h", ignoreCase = true) -> NumberFormat.format(x, clock.replace("hh", "[h]"), locale)
                        x < 1 -> NumberFormat.format(x, clock, locale)
                        else -> NumberFormat.format(x, NumberFormat.shortDate(locale) + " " + clock, locale)
                    }
                    // Only when it is read back as the same moment.
                    val back = NumberFormat.parseInput(shown, locale)?.first
                    if (back != null && abs(back - x) < 1e-9) return shown
                }
                // What was typed as text with digits only is shown as it is stored.
                return if (raw.length > 15 && raw.all { it.isDigit() }) raw else Value.plain(v.v).replace(".", decimal)
            }
            else -> return raw
        }
    }
}
