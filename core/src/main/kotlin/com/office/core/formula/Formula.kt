package com.office.core.formula

import com.office.core.sheet.CellArea
import java.util.Locale

/** Formula syntax tree. */
sealed class Expr {
    data class Num(val v: Double) : Expr()
    data class Str(val v: String) : Expr()
    data class Bool(val v: Boolean) : Expr()
    data class Error(val code: String) : Expr()

    /** Cells of a sheet; whole columns and rows reach to the end of the sheet. */
    data class Area(val sheet: String?, val area: CellArea) : Expr()

    /** The same cells of all sheets from [first] to [last]. */
    data class Span(val first: String, val last: String, val area: CellArea) : Expr()

    data class Name(val sheet: String?, val name: String) : Expr()

    /** Part of a table, as in `Sales[Amount]`; without [table] it is the one the formula is in. */
    data class Column(val table: String?, val parts: Set<Part>, val from: String?, val to: String?) : Expr()
    enum class Part { ALL, HEADERS, DATA, TOTALS, THIS_ROW }

    data class Unary(val op: Char, val expr: Expr) : Expr()
    data class Percent(val expr: Expr) : Expr()
    data class Binary(val op: String, val left: Expr, val right: Expr) : Expr()
    data class Call(val name: String, val args: List<Expr>) : Expr()

    /** An argument that was left out, as in `IF(A1,,1)`. */
    object Missing : Expr()

    /** `{1,2;3,4}` */
    data class Table(val rows: List<List<Expr>>) : Expr()

    /** `(A1:A3,C1:C3)` */
    data class Union(val items: List<Expr>) : Expr()

    /** `left:right` where an end is worked out, as in `A1:INDEX(B:B,3)`. */
    data class Join(val left: Expr, val right: Expr) : Expr()

    /** The cells two areas have in common (`A:A 3:3`). */
    data class Cross(val left: Expr, val right: Expr) : Expr()

    /** `@area`: the cell of the area in the row or column of the formula. */
    data class Single(val expr: Expr) : Expr()

    /** Something this app cannot work out, such as a link to another workbook. */
    data class Unknown(val text: String) : Expr()
}

object FormulaParser {

    private const val MAX_DEPTH = 150

    /** Parses formula text without the leading `=`. */
    fun parse(text: String): Expr {
        val p = P(FormulaPieces.of(text))
        if (p.atEnd()) throw FormulaSyntaxException("Empty formula")
        val e = p.comparison()
        if (!p.atEnd()) throw FormulaSyntaxException("Unexpected token near end")
        return e
    }

    fun isValid(text: String): Boolean = try {
        parse(text)
        true
    } catch (_: FormulaSyntaxException) {
        false
    }

    /** `_xlfn.XLOOKUP` and `xlookup` → `XLOOKUP`. */
    internal fun functionName(text: String): String =
        text.uppercase(Locale.ROOT).removePrefix("_XLFN.").removePrefix("_XLWS.").removePrefix("_XLFN.")

    private class Item(val piece: Piece, val spaced: Boolean)

    private class P(pieces: List<Piece>) {
        private val items = ArrayList<Item>()
        private var pos = 0
        private var depth = 0

        init {
            var spaced = false
            for (p in pieces) {
                if (p is Piece.Plain && p.token.kind == Kind.SPACE) { spaced = true; continue }
                items += Item(p, spaced)
                spaced = false
            }
        }

        fun atEnd() = pos >= items.size

        private fun token(at: Int = pos): Token? = (items.getOrNull(at)?.piece as? Piece.Plain)?.token
        private fun isOp(op: String, at: Int = pos): Boolean = token(at)?.let { it.kind == Kind.OP && it.text == op } == true
        private fun isSeparator() = isOp(",") || isOp(";")

        private fun op(vararg ops: String): String? = token()?.takeIf { it.kind == Kind.OP && it.text in ops }?.text?.also { pos++ }

        private fun expect(op: String) {
            if (!isOp(op)) throw FormulaSyntaxException("Expected $op")
            pos++
        }

        fun comparison(): Expr {
            if (++depth > MAX_DEPTH) throw FormulaSyntaxException("Too many nested parts")
            var left = concat()
            while (true) {
                val op = op("=", "<>", "<", ">", "<=", ">=") ?: break
                left = Expr.Binary(op, left, concat())
            }
            depth--
            return left
        }

        private fun concat(): Expr {
            var left = additive()
            while (op("&") != null) left = Expr.Binary("&", left, additive())
            return left
        }

        private fun additive(): Expr {
            var left = multiplicative()
            while (true) {
                val op = op("+", "-") ?: return left
                left = Expr.Binary(op, left, multiplicative())
            }
        }

        private fun multiplicative(): Expr {
            var left = power()
            while (true) {
                val op = op("*", "/") ?: return left
                left = Expr.Binary(op, left, power())
            }
        }

        private fun power(): Expr {
            var left = unary()
            while (op("^") != null) left = Expr.Binary("^", left, unary())
            return left
        }

        private fun unary(): Expr {
            var minus = false
            var signs = 0
            while (true) {
                val op = op("+", "-") ?: break
                signs++
                if (op == "-") minus = !minus
            }
            val e = postfix()
            return if (minus) Expr.Unary('-', e) else if (signs > 0 && e !is Expr.Num) Expr.Unary('+', e) else e
        }

        private fun postfix(): Expr {
            var e = area()
            while (op("%") != null) e = Expr.Percent(e)
            return e
        }

        /** References put together with `:` and spaces, which bind closer than anything else. */
        private fun area(): Expr {
            if (op("@") != null) return Expr.Single(area())
            var left = primary()
            while (true) {
                val next = items.getOrNull(pos) ?: return left
                left = when {
                    isOp(":") -> { pos++; Expr.Join(left, primary()) }
                    isOp("#") -> { pos++; Expr.Unknown("#") }
                    next.spaced && isReference(left) && startsReference(next.piece) -> Expr.Cross(left, primary())
                    else -> return left
                }
            }
        }

        private fun isReference(e: Expr) = e is Expr.Area || e is Expr.Name || e is Expr.Join || e is Expr.Cross || e is Expr.Column

        private fun startsReference(p: Piece) = p is Piece.Ref || (p is Piece.Plain && (p.token.kind == Kind.NAME || p.token.kind == Kind.SHEET))

        private fun primary(): Expr {
            val item = items.getOrNull(pos) ?: throw FormulaSyntaxException("Unexpected end of formula")
            pos++
            return when (val p = item.piece) {
                is Piece.Ref -> reference(p)
                is Piece.Plain -> when (p.token.kind) {
                    Kind.NUMBER -> Expr.Num(p.token.text.toDoubleOrNull() ?: throw FormulaSyntaxException("Bad number"))
                    Kind.TEXT -> Expr.Str(p.token.text.substring(1, p.token.text.length - 1).replace("\"\"", "\""))
                    Kind.ERROR -> Expr.Error(p.token.text)
                    Kind.SHEET -> onSheet(p.token.text)
                    Kind.BRACKET -> TableRefs.parse(null, p.token.text)
                    Kind.NAME -> name(p.token.text)
                    Kind.OP -> when (p.token.text) {
                        "(" -> inParentheses()
                        "{" -> constants()
                        else -> throw FormulaSyntaxException("Unexpected ${p.token.text}")
                    }
                    Kind.SPACE -> throw FormulaSyntaxException("Unexpected space")
                }
            }
        }

        private fun inParentheses(): Expr {
            val e = comparison()
            if (!isSeparator()) { expect(")"); return e }
            val all = arrayListOf(e)
            while (isSeparator()) { pos++; all += comparison() }
            expect(")")
            return Expr.Union(all)
        }

        private fun constants(): Expr {
            val rows = ArrayList<List<Expr>>()
            var row = ArrayList<Expr>()
            while (true) {
                val sign = op("+", "-")
                val t = token() ?: throw FormulaSyntaxException("Unexpected end of array")
                pos++
                row += when (t.kind) {
                    Kind.NUMBER -> Expr.Num((t.text.toDoubleOrNull() ?: throw FormulaSyntaxException("Bad number")) * if (sign == "-") -1 else 1)
                    Kind.TEXT -> Expr.Str(t.text.substring(1, t.text.length - 1).replace("\"\"", "\""))
                    Kind.ERROR -> Expr.Error(t.text)
                    Kind.NAME -> constant(t.text) ?: throw FormulaSyntaxException("Unexpected ${t.text}")
                    else -> throw FormulaSyntaxException("Unexpected ${t.text}")
                }
                when (op(",", ";", "}")) {
                    "," -> {}
                    ";" -> { rows += row; row = ArrayList() }
                    "}" -> { rows += row; break }
                    else -> throw FormulaSyntaxException("Unexpected end of array")
                }
            }
            if (rows.any { it.size != rows[0].size }) throw FormulaSyntaxException("Rows of different length")
            return Expr.Table(rows)
        }

        private fun constant(word: String): Expr? = when (word.uppercase(Locale.ROOT)) {
            "TRUE", "DOĞRU", "DOGRU" -> Expr.Bool(true)
            "FALSE", "YANLIŞ", "YANLIS" -> Expr.Bool(false)
            else -> null
        }

        private fun name(word: String): Expr {
            if (isOp("(")) {
                pos++
                val args = ArrayList<Expr>()
                if (!isOp(")")) {
                    while (true) {
                        args += if (isSeparator() || isOp(")")) Expr.Missing else comparison()
                        if (!isSeparator()) break
                        pos++
                    }
                }
                expect(")")
                return Expr.Call(functionName(word), args)
            }
            token()?.takeIf { it.kind == Kind.BRACKET }?.let { pos++; return TableRefs.parse(word, it.text) }
            return constant(word) ?: Expr.Name(null, word)
        }

        private fun onSheet(prefix: String): Expr {
            val t = token() ?: throw FormulaSyntaxException("Expected reference after sheet name")
            pos++
            val sheet = SheetNames.of(prefix)
            return when {
                t.kind == Kind.ERROR -> Expr.Error(t.text)
                t.kind == Kind.NAME && sheet != null -> Expr.Name(sheet, t.text)
                t.kind == Kind.NAME -> Expr.Unknown(prefix + t.text)
                else -> throw FormulaSyntaxException("Expected reference after sheet name")
            }
        }

        private fun reference(p: Piece.Ref): Expr {
            val b = p.to ?: p.from
            val area = CellArea(
                top = if (p.from.row < 0) 0 else minOf(p.from.row, b.row),
                left = if (p.from.col < 0) 0 else minOf(p.from.col, b.col),
                bottom = if (p.from.row < 0) MAX_ROWS - 1 else maxOf(p.from.row, b.row),
                right = if (p.from.col < 0) MAX_COLS - 1 else maxOf(p.from.col, b.col),
            )
            if (p.sheet == null) return Expr.Area(null, area)
            SheetNames.of(p.sheet)?.let { return Expr.Area(it, area) }
            val body = p.sheet.removeSuffix("!").removeSurrounding("'").replace("''", "'")
            val ends = body.split(':')
            return if (ends.size == 2 && !body.contains('[')) Expr.Span(ends[0], ends[1], area) else Expr.Unknown(p.sheet)
        }
    }
}

/** The part in brackets of a table reference. */
internal object TableRefs {

    fun parse(table: String?, text: String): Expr.Column {
        var s = text.substring(1, text.length - 1).trim()
        val parts = LinkedHashSet<Expr.Part>()
        if (s.startsWith("@")) { parts += Expr.Part.THIS_ROW; s = s.substring(1).trim() }
        val columns = ArrayList<String>()
        for (item in if (s.startsWith("[")) groups(s) else listOf(s)) {
            val name = item.trim()
            when {
                name.isEmpty() -> {}
                name.startsWith("#") -> parts += when (name.lowercase(Locale.ROOT)) {
                    "#all" -> Expr.Part.ALL
                    "#headers" -> Expr.Part.HEADERS
                    "#data" -> Expr.Part.DATA
                    "#totals" -> Expr.Part.TOTALS
                    "#this row" -> Expr.Part.THIS_ROW
                    else -> throw FormulaSyntaxException("Unknown part $name")
                }
                else -> columns += unescape(item)
            }
        }
        if (columns.size > 2) throw FormulaSyntaxException("Too many columns")
        return Expr.Column(table, parts, columns.firstOrNull(), columns.getOrNull(1))
    }

    /** `[#Headers],[Q1]:[Q3]` → the texts in the brackets. */
    private fun groups(s: String): List<String> {
        val out = ArrayList<String>()
        var i = 0
        while (i < s.length) {
            if (s[i] != '[') { i++; continue }
            val start = i + 1
            while (i < s.length && s[i] != ']') i += if (s[i] == '\'') 2 else 1
            out += s.substring(start, minOf(i, s.length))
            i++
        }
        return out
    }

    /** Replaces the texts of the innermost brackets for which [change] gives another one. */
    fun replaceGroups(text: String, change: (String) -> String?): String {
        val sb = StringBuilder()
        var i = 1
        sb.append('[')
        while (i < text.length - 1) {
            if (text[i] != '[') { sb.append(text[i++]); continue }
            val start = i + 1
            var end = start
            while (end < text.length && text[end] != ']') end += if (text[end] == '\'') 2 else 1
            val inner = text.substring(start, minOf(end, text.length))
            sb.append('[').append(change(inner) ?: inner).append(']')
            i = end + 1
        }
        return sb.append(']').toString()
    }

    fun unescape(s: String): String {
        if (!s.contains('\'')) return s
        val sb = StringBuilder()
        var i = 0
        while (i < s.length) {
            if (s[i] == '\'' && i + 1 < s.length) i++
            sb.append(s[i++])
        }
        return sb.toString()
    }

    /** [column] as it is written between brackets. */
    fun escape(column: String): String = buildString {
        for (c in column) {
            if (c in "[]#'@") append('\'')
            append(c)
        }
    }
}
