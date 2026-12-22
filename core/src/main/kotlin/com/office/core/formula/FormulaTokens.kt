package com.office.core.formula

import com.office.core.sheet.CellRef

/** Size of a worksheet in Excel. */
const val MAX_ROWS = 1_048_576
const val MAX_COLS = 16_384

class FormulaSyntaxException(message: String) : Exception(message)

internal enum class Kind {
    SPACE, NUMBER, TEXT,
    /** A function, a cell, a defined name or a table. */
    NAME,
    /** `Sheet1!`, `'My sheet'!`, `[1]Sheet1!` or `Jan:Dec!`, with the exclamation mark. */
    SHEET,
    /** `[...]` of a table reference. */
    BRACKET,
    ERROR, OP,
}

internal class Token(val kind: Kind, val text: String) {
    override fun toString() = "$kind($text)"
}

/** Splits formula text into tokens; joining their texts gives the formula back. */
internal object FormulaLexer {

    private val ERRORS = listOf(
        "#NULL!", "#DIV/0!", "#VALUE!", "#REF!", "#NAME?", "#NUM!", "#N/A", "#GETTING_DATA", "#SPILL!", "#CALC!", "#FIELD!",
        "#BLOCKED!", "#CONNECT!", "#UNKNOWN!", "#BUSY!", "#PYTHON!", "#EXTERNAL!", "#TIMEOUT!", "#CYCLE!", "#ERROR!",
    )

    private fun nameStart(c: Char) = c.isLetter() || c == '_' || c == '$' || c == '\\'
    private fun namePart(c: Char) = c.isLetterOrDigit() || c == '_' || c == '.' || c == '$' || c == '\\' || c == '?' ||
        Character.getType(c) == Character.NON_SPACING_MARK.toInt() || Character.getType(c) == Character.COMBINING_SPACING_MARK.toInt()

    private fun nameEnd(s: String, from: Int): Int {
        var i = from
        while (i < s.length && namePart(s[i])) i++
        return i
    }

    fun tokens(s: String): List<Token> {
        val out = ArrayList<Token>()
        var i = 0
        while (i < s.length) {
            val c = s[i]
            val start = i
            when {
                c.isWhitespace() -> {
                    while (i < s.length && s[i].isWhitespace()) i++
                    out += Token(Kind.SPACE, s.substring(start, i))
                }
                c.isDigit() || (c == '.' && i + 1 < s.length && s[i + 1].isDigit()) -> {
                    while (i < s.length && s[i].isDigit()) i++
                    if (i < s.length && s[i] == '.') { i++; while (i < s.length && s[i].isDigit()) i++ }
                    if (i < s.length && (s[i] == 'e' || s[i] == 'E')) {
                        val sign = if (i + 1 < s.length && (s[i + 1] == '+' || s[i + 1] == '-')) 1 else 0
                        if (i + 1 + sign < s.length && s[i + 1 + sign].isDigit()) {
                            i += 1 + sign
                            while (i < s.length && s[i].isDigit()) i++
                        }
                    }
                    out += Token(Kind.NUMBER, s.substring(start, i))
                }
                c == '"' -> {
                    i = quoted(s, i, '"')
                    out += Token(Kind.TEXT, s.substring(start, i))
                }
                c == '\'' -> {
                    i = quoted(s, i, '\'')
                    if (i >= s.length || s[i] != '!') throw FormulaSyntaxException("Bad sheet name")
                    i++
                    out += Token(Kind.SHEET, s.substring(start, i))
                }
                c == '[' -> {
                    i = bracket(s, i)
                    val end = nameEnd(s, i)
                    // [1]Sheet1! or [1]!Name: another workbook.
                    if (end < s.length && s[end] == '!' && (out.isEmpty() || out.last().kind != Kind.NAME)) {
                        i = end + 1
                        out += Token(Kind.SHEET, s.substring(start, i))
                    } else {
                        out += Token(Kind.BRACKET, s.substring(start, i))
                    }
                }
                c == '#' -> {
                    val error = ERRORS.firstOrNull { s.regionMatches(i, it, 0, it.length, ignoreCase = true) }
                    if (error != null) {
                        i += error.length
                        out += Token(Kind.ERROR, error)
                    } else {
                        i++
                        out += Token(Kind.OP, "#")
                    }
                }
                nameStart(c) -> {
                    i = nameEnd(s, i)
                    val word = s.substring(start, i)
                    if (i < s.length && s[i] == '!') {
                        i++
                        out += Token(Kind.SHEET, s.substring(start, i))
                    } else {
                        // Jan:Dec!A1 reads the same cell of several sheets.
                        val end = if (i < s.length && s[i] == ':' && RefPart.parse(word) == null) nameEnd(s, i + 1) else -1
                        if (end > i + 1 && end < s.length && s[end] == '!') {
                            i = end + 1
                            out += Token(Kind.SHEET, s.substring(start, i))
                        } else {
                            out += Token(Kind.NAME, word)
                        }
                    }
                }
                (c == '<' && i + 1 < s.length && (s[i + 1] == '=' || s[i + 1] == '>')) || (c == '>' && i + 1 < s.length && s[i + 1] == '=') -> {
                    i += 2
                    out += Token(Kind.OP, s.substring(start, i))
                }
                else -> {
                    i++
                    out += Token(Kind.OP, c.toString())
                }
            }
        }
        return out
    }

    /** End of a quoted part that starts at [from]; a doubled quote stands for the quote itself. */
    private fun quoted(s: String, from: Int, quote: Char): Int {
        var i = from + 1
        while (i < s.length) {
            if (s[i] == quote) {
                if (i + 1 < s.length && s[i + 1] == quote) { i += 2; continue }
                return i + 1
            }
            i++
        }
        throw FormulaSyntaxException("Unterminated string")
    }

    /** End of `[...]`, which may hold more brackets; an apostrophe escapes the next character. */
    private fun bracket(s: String, from: Int): Int {
        var depth = 0
        var i = from
        while (i < s.length) {
            when (s[i]) {
                '\'' -> i++
                '[' -> depth++
                ']' -> if (--depth == 0) return i + 1
            }
            i++
        }
        throw FormulaSyntaxException("Unterminated bracket")
    }
}

/** One end of a reference: `$A$1`, or a whole column (`A`, row = -1) or a whole row (`1`, col = -1). */
data class RefPart(val col: Int, val row: Int, val colAbs: Boolean, val rowAbs: Boolean) {

    val isCell get() = col >= 0 && row >= 0

    override fun toString() = buildString {
        if (col >= 0) { if (colAbs) append('$'); append(CellRef.columnName(col)) }
        if (row >= 0) { if (rowAbs) append('$'); append(row + 1) }
    }

    companion object {
        fun parse(s: String): RefPart? {
            var i = 0
            var colAbs = false
            var col = -1
            if (i < s.length && s[i] == '$') { colAbs = true; i++ }
            var letters = 0
            var n = 0
            while (i < s.length && (s[i] in 'A'..'Z' || s[i] in 'a'..'z')) {
                n = n * 26 + (s[i].uppercaseChar() - 'A' + 1)
                i++
                if (++letters > 3) return null
            }
            if (letters > 0) {
                if (n > MAX_COLS) return null
                col = n - 1
                if (i == s.length) return RefPart(col, -1, colAbs, false)
            }
            var rowAbs = false
            if (letters == 0) { rowAbs = colAbs; colAbs = false } else if (s[i] == '$') { rowAbs = true; i++ }
            val digits = i
            var row = 0
            while (i < s.length && s[i] in '0'..'9') {
                row = row * 10 + (s[i] - '0')
                i++
                if (i - digits > 7) return null
            }
            if (i == digits || i != s.length || row < 1 || row > MAX_ROWS) return null
            return RefPart(col, row - 1, colAbs, rowAbs)
        }
    }
}

/** A stretch of a formula: a reference, or text that is not one. */
internal sealed class Piece {
    class Plain(val token: Token) : Piece()

    /** A cell or an area; [sheet] is the prefix as written (`'My sheet'!`) or null. */
    class Ref(val sheet: String?, val from: RefPart, val to: RefPart?) : Piece()
}

internal object FormulaPieces {

    fun of(formula: String): List<Piece> = of(FormulaLexer.tokens(formula))

    fun of(tokens: List<Token>): List<Piece> {
        val out = ArrayList<Piece>()
        var i = 0
        while (i < tokens.size) {
            var at = i
            val sheet = tokens[at].takeIf { it.kind == Kind.SHEET }?.also { at++ }
            val from = tokens.getOrNull(at)?.let(::part)
            val colon = tokens.getOrNull(at + 1)?.let { it.kind == Kind.OP && it.text == ":" } == true
            val to = if (from != null && colon) tokens.getOrNull(at + 2)?.takeIf { !isCall(tokens, at + 2) }?.let(::part) else null
            if (from != null && to != null && from.isCell == to.isCell && (from.col < 0) == (to.col < 0)) {
                out += Piece.Ref(sheet?.text, from, to)
                i = at + 3
            } else if (from != null && from.isCell && !isCall(tokens, at)) {
                out += Piece.Ref(sheet?.text, from, null)
                i = at + 1
            } else {
                out += Piece.Plain(tokens[i])
                i++
            }
        }
        return out
    }

    private fun part(t: Token): RefPart? = when (t.kind) {
        Kind.NAME, Kind.NUMBER -> RefPart.parse(t.text)
        else -> null
    }

    private fun isCall(tokens: List<Token>, at: Int): Boolean {
        val next = tokens.getOrNull(at + 1) ?: return false
        return (next.kind == Kind.OP && next.text == "(") || next.kind == Kind.BRACKET
    }
}

/** Names of sheets as they appear in formulas. */
object SheetNames {

    private val plain = Regex("""[\p{L}_][\p{L}\p{N}_.]*""")
    private val rowColumn = Regex("""(?i)R\d*C?\d*|C\d*""")

    /** `'My sheet'!` or `[1]Data!` → the sheet's name; null when it is in another workbook or covers several sheets. */
    fun of(prefix: String): String? {
        val body = prefix.removeSuffix("!")
        val name = if (body.startsWith("'") && body.length >= 2) body.substring(1, body.length - 1).replace("''", "'") else body
        return name.takeIf { !it.contains('[') && !it.contains(':') }
    }

    /** [name] as a prefix, quoted when Excel needs that. */
    fun prefix(name: String): String =
        if (plain.matches(name) && RefPart.parse(name) == null && !rowColumn.matches(name)) "$name!" else "'${name.replace("'", "''")}'!"

    /** The name with the characters Excel does not allow taken out; empty when nothing is left. */
    fun clean(name: String): String =
        name.filter { it !in "[]:*?/\\" && it >= ' ' }.trim().take(31).trim().trim('\'').trim()
}
