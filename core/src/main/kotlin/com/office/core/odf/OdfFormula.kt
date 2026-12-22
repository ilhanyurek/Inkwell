package com.office.core.odf

import com.office.core.formula.FormulaPieces
import com.office.core.formula.FormulaRefs
import com.office.core.formula.FormulaSyntaxException
import com.office.core.formula.FunctionNames
import com.office.core.formula.Kind
import com.office.core.formula.Piece
import com.office.core.formula.SheetNames

/** Converts formulas between OpenFormula (`of:=SUM([.A1:.B2])`) and the Excel style the app uses. */
object OdfFormula {

    private val PREFIX = Regex("""^(?:[A-Za-z][\w.-]*:)?=""")
    private val ERROR = Regex("""#(?:REF!|VALUE!|DIV/0!|NUM!|N/A|NAME\?|NULL!)""")
    private val VENDOR = Regex("""^(?:COM\.MICROSOFT|ORG\.LIBREOFFICE|ORG\.OPENOFFICE|LEGACY)\.""", RegexOption.IGNORE_CASE)

    /** Functions that OpenFormula knows by their plain name although Excel's files need a prefix for them. */
    private val PLAIN = (
        "IFNA DAYS ISOWEEKNUM NUMBERVALUE UNICHAR UNICODE XOR BITAND BITOR BITXOR BITLSHIFT BITRSHIFT SHEET SHEETS GAMMA GAUSS PHI BASE DECIMAL ARABIC " +
            "COMBINA PERMUTATIONA MUNIT PDURATION RRI SEC SECH CSC CSCH COT COTH ACOT ACOTH ISFORMULA SKEWP BINOM.DIST.RANGE FORMULA IMTAN IMSEC IMCSC IMCOT IMSINH IMCOSH"
        ).split(' ').toSet()

    /** `of:=SUM([.A1:.B2];[Sheet2.C3])` → `=SUM(A1:B2,Sheet2!C3)`. */
    fun toExcel(formula: String): String {
        val body = PREFIX.replaceFirst(formula, "")
        val sb = StringBuilder("=")
        var braces = 0
        var i = 0
        while (i < body.length) {
            val c = body[i]
            when {
                c == '"' -> {
                    val end = quoteEnd(body, i, '"')
                    sb.append(body, i, end)
                    i = end
                }
                c == '\'' -> {
                    val end = quoteEnd(body, i, '\'')
                    sb.append(body, i, end)
                    i = end
                }
                c == '[' -> {
                    val close = bracketEnd(body, i)
                    if (close < 0) { sb.append(c); i++; continue }
                    // `Table[[#Data];[Price]]` is a table, not a cell.
                    if (sb.last().let { it.isLetterOrDigit() || it == '_' }) sb.append(body.substring(i, close + 1).replace(';', ','))
                    else sb.append(Address.parse(body.substring(i + 1, close))?.excel() ?: "#REF!")
                    i = close + 1
                }
                c == '#' -> {
                    val m = ERROR.matchAt(body, i)
                    sb.append(m?.value ?: "#")
                    i += m?.value?.length ?: 1
                }
                c == '{' -> { braces++; sb.append(c); i++ }
                c == '}' -> { braces--; sb.append(c); i++ }
                c == '|' && braces > 0 -> { sb.append(';'); i++ }
                c == ';' || c == '~' -> { sb.append(','); i++ }
                c == '!' -> { sb.append(' '); i++ }
                c.isLetter() || c == '_' -> {
                    var end = i + 1
                    while (end < body.length && (body[end].isLetterOrDigit() || body[end] == '_' || body[end] == '.')) end++
                    val word = body.substring(i, end)
                    val call = body.substring(end).trimStart().startsWith("(")
                    sb.append(if (call) VENDOR.replaceFirst(word, "").let { if (it.equals("FORMULA", true)) "FORMULATEXT" else it } else word)
                    i = end
                }
                else -> { sb.append(c); i++ }
            }
        }
        return sb.toString()
    }

    private fun quoteEnd(s: String, start: Int, quote: Char): Int {
        var j = start + 1
        while (j < s.length) {
            if (s[j] == quote) {
                if (j + 1 < s.length && s[j + 1] == quote) { j += 2; continue }
                return j + 1
            }
            j++
        }
        return s.length
    }

    /** Where the bracket opened at [start] ends; names of sheets may contain brackets in quotes. */
    private fun bracketEnd(s: String, start: Int): Int {
        var depth = 0
        var i = start
        while (i < s.length) {
            when (s[i]) {
                '\'' -> { i = quoteEnd(s, i, '\''); continue }
                '[' -> depth++
                ']' -> if (--depth == 0) return i
            }
            i++
        }
        return -1
    }

    /** `=SUM(A1:B2,Sheet2!C3)` → `of:=SUM([.A1:.B2];[$Sheet2.C3])`. */
    fun toOdf(formula: String): String {
        val body = formula.removePrefix("=")
        val pieces = try {
            FormulaPieces.of(body)
        } catch (_: FormulaSyntaxException) {
            return "of:=$body"
        }
        val sb = StringBuilder("of:=")
        // Whether each open bracket belongs to a function: a comma in the others joins areas.
        val calls = ArrayList<Boolean>()
        var braces = 0
        pieces.forEachIndexed { i, p ->
            if (p is Piece.Ref) {
                sb.append('[').append(Address.of(p)?.odf() ?: ((p.sheet ?: "") + p.from + (p.to?.let { ":$it" } ?: ""))).append(']')
                return@forEachIndexed
            }
            val t = (p as Piece.Plain).token
            val next = (pieces.getOrNull(i + 1) as? Piece.Plain)?.token
            val call = t.kind == Kind.NAME && next?.kind == Kind.OP && next.text == "("
            when {
                t.kind == Kind.NAME && call -> sb.append(functionName(t.text))
                t.kind == Kind.NAME && (t.text.equals("TRUE", true) || t.text.equals("FALSE", true)) -> sb.append(t.text.uppercase()).append("()")
                t.kind == Kind.BRACKET -> sb.append(t.text.replace(',', ';'))
                t.kind == Kind.SPACE && pieces.getOrNull(i - 1) is Piece.Ref && pieces.getOrNull(i + 1) is Piece.Ref -> sb.append('!')
                t.kind != Kind.OP -> sb.append(t.text)
                t.text == "(" -> { calls += (pieces.getOrNull(i - 1) as? Piece.Plain)?.token?.kind == Kind.NAME; sb.append('(') }
                t.text == ")" -> { calls.removeLastOrNull(); sb.append(')') }
                t.text == "{" -> { braces++; sb.append('{') }
                t.text == "}" -> { braces--; sb.append('}') }
                t.text == "," -> sb.append(if (braces == 0 && calls.lastOrNull() == false) '~' else ';')
                t.text == ";" -> sb.append(if (braces > 0) '|' else ';')
                else -> sb.append(t.text)
            }
        }
        return sb.toString()
    }

    private fun functionName(name: String): String {
        val upper = name.uppercase(java.util.Locale.ROOT)
        val file = FunctionNames.toFile("$upper()").removeSuffix("()")
        val bare = file.removePrefix("_xlfn.").removePrefix("_xlws.")
        return when {
            bare == "FORMULATEXT" -> "FORMULA"
            file == bare || bare in PLAIN -> bare
            else -> "COM.MICROSOFT.$bare"
        }
    }

    /** One address: `.A1`, `$Sheet2.$A$1:.$B$3`, `'My sheet'.A1:'My sheet'.B2`. */
    internal class Address(val sheet: String?, val lastSheet: String?, val fixed: Boolean, val first: String, val last: String?, val twice: Boolean) {

        fun excel(): String {
            val file = sheet?.lastIndexOf("'#")?.takeIf { it > 0 }
            val prefix = when {
                sheet == null -> ""
                file != null -> "'[" + sheet.substring(1, file) + "]" + sheet.substring(file + 2).removePrefix("$").removeSurrounding("'") + "'!"
                lastSheet != null && lastSheet != sheet -> SheetNames.prefix(sheet).removeSuffix("!").removeSurrounding("'").let { a ->
                    val b = SheetNames.prefix(lastSheet).removeSuffix("!").removeSurrounding("'")
                    if ((a + b).all { it.isLetterOrDigit() || it == '_' }) "$a:$b!" else "'$a:$b'!"
                }
                else -> SheetNames.prefix(sheet)
            }
            return prefix + first + (last?.let { ":$it" } ?: "")
        }

        fun odf(): String {
            fun name(s: String) = (if (fixed) "$" else "") + if (s.isNotEmpty() && s.all { it.isLetterOrDigit() || it == '_' }) s else "'" + s.replace("'", "''") + "'"
            val head = sheet?.let(::name).orEmpty() + "." + first
            if (last == null) return head
            return head + ":" + (if (sheet != null && (twice || lastSheet != null && lastSheet != sheet)) name(lastSheet ?: sheet) else "") + "." + last
        }

        companion object {
            private val CELL = Regex("""\$?[A-Za-z]{1,3}\$?\d{1,7}|\$?[A-Za-z]{1,3}|\$?\d{1,7}""")

            fun parse(text: String): Address? {
                val ends = split(text, ':')
                if (ends.size !in 1..2) return null
                val a = end(ends[0]) ?: return null
                val b = if (ends.size == 2) end(ends[1]) ?: return null else null
                if (!CELL.matches(a.second) || b != null && !CELL.matches(b.second)) return null
                return Address(a.first?.let(::bare), b?.first?.let(::bare), a.first?.startsWith("$") == true, a.second, b?.second, b?.first != null)
            }

            private fun end(s: String): Pair<String?, String>? {
                val dot = s.lastIndexOf('.')
                return if (dot < 0) null else s.substring(0, dot).ifEmpty { null } to s.substring(dot + 1)
            }

            private fun bare(sheet: String): String {
                if (sheet.contains("'#")) return sheet
                val s = sheet.removePrefix("$")
                return if (s.length > 1 && s.startsWith("'") && s.endsWith("'")) s.substring(1, s.length - 1).replace("''", "'") else s
            }

            fun of(p: Piece.Ref): Address? {
                if (p.sheet == null) return Address(null, null, true, p.from.toString(), p.to?.toString(), false)
                SheetNames.of(p.sheet)?.let { return Address(it, null, true, p.from.toString(), p.to?.toString(), false) }
                val ends = p.sheet.removeSuffix("!").removeSurrounding("'").replace("''", "'").split(':')
                if (ends.size != 2 || p.sheet.contains('[')) return null
                return Address(ends[0], ends[1], true, p.from.toString(), (p.to ?: p.from).toString(), true)
            }

            /** Splits at [by] outside of quotes. */
            fun split(s: String, by: Char): List<String> {
                val out = ArrayList<String>()
                var start = 0
                var i = 0
                while (i < s.length) {
                    if (s[i] == '\'') { i = quoteEnd(s, i, '\''); continue }
                    if (s[i] == by) { out += s.substring(start, i); start = i + 1 }
                    i++
                }
                out += s.substring(start)
                return out
            }
        }
    }

    /** `'Sheet 1'.A1:'Sheet 1'.B2` → `'Sheet 1'!A1:B2`; null for what is no address. */
    fun address(text: String): String? = Address.parse(text)?.excel()

    /** The other way around of [address], with the sheet's name in both ends as the attributes have it. */
    fun toAddress(reference: String): String? {
        val p = runCatching { FormulaPieces.of(reference.removePrefix("=")).singleOrNull() as? Piece.Ref }.getOrNull() ?: return null
        return Address.of(p)?.let { Address(it.sheet, it.lastSheet, it.fixed, it.first, it.last, true).odf() }
    }

    /** `Sheet!A1:B2,Sheet!D1:D5` as a list of addresses; null when it is something else. */
    fun addresses(references: String): String? {
        val pieces = runCatching { FormulaPieces.of(references.removePrefix("=")) }.getOrNull() ?: return null
        val refs = pieces.filterIsInstance<Piece.Ref>()
        if (refs.isEmpty() || pieces.any { it is Piece.Plain && it.token.text != "," && it.token.kind != Kind.SPACE }) return null
        return refs.map { r -> Address.of(r)?.let { Address(it.sheet, it.lastSheet, it.fixed, it.first, it.last, true).odf() } ?: return null }.joinToString(" ")
    }

    /** Changes every address of a space-separated [list] with [change], which works on Excel references; gone ones are left out. */
    internal fun changed(list: String, change: (String) -> String): String =
        Address.split(list, ' ').filter { it.isNotEmpty() }.mapNotNull { text -> one(text, change) }.joinToString(" ")

    /** Changes the references in brackets of a condition. */
    internal fun changedInBrackets(text: String, change: (String) -> String): String {
        if (!text.contains('[')) return text
        val sb = StringBuilder()
        var i = 0
        while (i < text.length) {
            val c = text[i]
            if (c == '"') { val end = quoteEnd(text, i, '"'); sb.append(text, i, end); i = end; continue }
            val close = if (c == '[') bracketEnd(text, i) else -1
            if (close < 0) { sb.append(c); i++; continue }
            sb.append('[').append(one(text.substring(i + 1, close), change) ?: "#REF!").append(']')
            i = close + 1
        }
        return sb.toString()
    }

    private fun one(text: String, change: (String) -> String): String? {
        val a = Address.parse(text) ?: return text
        val excel = a.excel()
        val new = change(excel)
        if (new == excel) return text
        val p = runCatching { FormulaPieces.of(new).singleOrNull() as? Piece.Ref }.getOrNull() ?: return null
        return Address.of(p)?.let { Address(it.sheet, it.lastSheet, a.fixed, it.first, it.last, a.twice).odf() }
    }
}
