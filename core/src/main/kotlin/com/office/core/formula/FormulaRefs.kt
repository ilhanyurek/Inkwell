package com.office.core.formula

import com.office.core.sheet.StructureEdit

/**
 * Rewrites the references in formulas: when a formula is copied, when rows and columns come and go, and when a sheet
 * gets another name. Everything else in the formula stays as it was written; a formula that cannot be read is returned
 * unchanged.
 */
object FormulaRefs {

    private const val GONE = "#REF!"

    private inline fun rewrite(formula: String, change: (Piece.Ref) -> String?, sheet: (String) -> String? = { null }): String {
        val pieces = try {
            FormulaPieces.of(formula)
        } catch (_: FormulaSyntaxException) {
            return formula
        }
        var changed = false
        val sb = StringBuilder(formula.length + 8)
        for (p in pieces) {
            when (p) {
                is Piece.Plain -> {
                    val new = if (p.token.kind == Kind.SHEET) sheet(p.token.text) else null
                    if (new != null) changed = true
                    sb.append(new ?: p.token.text)
                }
                is Piece.Ref -> {
                    val new = change(p)
                    if (new != null) { changed = true; sb.append(new) } else sb.append(text(p.sheet, p.from, p.to))
                }
            }
        }
        return if (changed) sb.toString() else formula
    }

    private fun text(sheet: String?, from: RefPart, to: RefPart?) = buildString {
        if (sheet != null) append(sheet)
        append(from)
        if (to != null) append(':').append(to)
    }

    /** The formula as it reads after being copied [rows] down and [cols] to the right. */
    fun shift(formula: String, rows: Int, cols: Int): String {
        if (rows == 0 && cols == 0) return formula
        fun moved(p: RefPart): RefPart? {
            val row = if (p.row < 0 || p.rowAbs) p.row else p.row + rows
            val col = if (p.col < 0 || p.colAbs) p.col else p.col + cols
            if (p.row >= 0 && row !in 0 until MAX_ROWS) return null
            if (p.col >= 0 && col !in 0 until MAX_COLS) return null
            return p.copy(row = row, col = col)
        }
        return rewrite(formula, change = { r ->
            val from = moved(r.from)
            val to = r.to?.let { moved(it) }
            if (from == null || (r.to != null && to == null)) (r.sheet ?: "") + GONE else text(r.sheet, from, to)
        })
    }

    /** Functions whose result depends on where a cell is. */
    internal val POSITION = Regex("""\b(?:ROW|COLUMN|CELL|ADDRESS|FORMULATEXT)\s*\(""", RegexOption.IGNORE_CASE)

    /** What a structure change did to a formula. */
    class Edited(val formula: String, /** The cells it uses are fewer or more than before, so its result may be another one now. */ val resized: Boolean)

    /**
     * The formula after [edit] on the sheet named [sheet]; [home] tells that the formula itself is on that sheet, so
     * references without a sheet name mean it too. Null when nothing changes.
     */
    fun edit(formula: String, sheet: String, home: Boolean, edit: StructureEdit): Edited? {
        var resized = POSITION.containsMatchIn(formula)
        val out = rewrite(formula, change = { r ->
            val target = r.sheet?.let { SheetNames.of(it) }
            val hit = if (r.sheet == null) home else target != null && target.equals(sheet, ignoreCase = true)
            if (!hit) null else {
                val a = if (edit.rows) r.from.row else r.from.col
                val b = r.to?.let { if (edit.rows) it.row else it.col } ?: a
                if (a < 0) null else {
                    val range = edit.map(minOf(a, b), maxOf(a, b))
                    if (range == null) {
                        resized = true
                        (r.sheet ?: "") + GONE
                    } else {
                        if (range.last - range.first != maxOf(a, b) - minOf(a, b)) resized = true
                        val first = if (a <= b) range.first else range.last
                        val last = if (a <= b) range.last else range.first
                        if (first == a && last == b) null
                        else if (edit.rows) text(r.sheet, r.from.copy(row = first), r.to?.copy(row = last))
                        else text(r.sheet, r.from.copy(col = first), r.to?.copy(col = last))
                    }
                }
            }
        })
        return if (out == formula) null else Edited(out, resized)
    }

    /** The formula with the sheet [old] called [new]. */
    fun rename(formula: String, old: String, new: String): String {
        fun renamed(prefix: String) =
            if (SheetNames.of(prefix)?.equals(old, ignoreCase = true) == true) SheetNames.prefix(new) else renamedSpan(prefix, old, new)
        return rewrite(
            formula,
            change = { r -> r.sheet?.let(::renamed)?.let { text(it, r.from, r.to) } },
            sheet = ::renamed,
        )
    }

    /** `Jan:Dec!` with one of its ends renamed. */
    private fun renamedSpan(prefix: String, old: String, new: String): String? {
        val body = prefix.removeSuffix("!")
        val plain = if (body.startsWith("'")) body.substring(1, body.length - 1).replace("''", "'") else body
        if (plain.contains('[') || !plain.contains(':')) return null
        val ends = plain.split(':')
        if (ends.none { it.equals(old, ignoreCase = true) }) return null
        val joined = ends.joinToString(":") { if (it.equals(old, ignoreCase = true)) new else it }
        return if (ends.all { SheetNames.prefix(it) == "$it!" } && SheetNames.prefix(new) == "$new!") "$joined!" else "'${joined.replace("'", "''")}'!"
    }

    /** The formula after the sheet [name] is gone. */
    fun remove(formula: String, name: String): String {
        fun gone(prefix: String) = SheetNames.of(prefix)?.equals(name, ignoreCase = true) == true
        return rewrite(
            formula,
            change = { r -> if (r.sheet != null && gone(r.sheet)) GONE else null },
            sheet = { if (gone(it)) "" else null },
        )
    }

    /**
     * The formula after column [old] of [table] got the name [new]. [inside] says that the formula itself is in that
     * table, where the table's name can be left out.
     */
    fun renameColumn(formula: String, table: String, old: String, new: String, inside: Boolean): String {
        val tokens = try {
            FormulaLexer.tokens(formula)
        } catch (_: FormulaSyntaxException) {
            return formula
        }
        fun same(text: String) = TableRefs.unescape(text.trim()).equals(old, ignoreCase = true)
        return buildString(formula.length + 8) {
            tokens.forEachIndexed { i, t ->
                val owner = tokens.getOrNull(i - 1)?.takeIf { it.kind == Kind.NAME }
                val mine = t.kind == Kind.BRACKET && if (owner != null) owner.text.equals(table, ignoreCase = true) else inside
                if (!mine) { append(t.text); return@forEachIndexed }
                val inner = t.text.substring(1, t.text.length - 1)
                val at = inner.trimStart().startsWith("@")
                val body = if (at) inner.trimStart().substring(1) else inner
                append(
                    when {
                        body.trimStart().startsWith("[") -> TableRefs.replaceGroups(t.text) { if (same(it)) TableRefs.escape(new) else null }
                        !same(body) -> t.text
                        at && new.any { !it.isLetterOrDigit() && it != '_' } -> "[@[${TableRefs.escape(new)}]]"
                        else -> (if (at) "[@" else "[") + TableRefs.escape(new) + "]"
                    },
                )
            }
        }
    }
}
