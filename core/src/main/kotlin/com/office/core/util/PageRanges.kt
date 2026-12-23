package com.office.core.util

/**
 * Parses page selections such as "1-3, 5, 8-" into zero-based page indexes, in the order written and without
 * duplicates. "8-" runs to the last page, "-3" starts at the first. Returns null when the text is not valid.
 * Keyboards put in other dashes and commas, and digits of their own; spaces between numbers do as well.
 */
object PageRanges {

    private val DASH = Regex("\\s*[-\u2010-\u2015\u2212\uFF0D]\\s*")
    private val BETWEEN = Regex("[\\s,;\u060C\u061B\u3001\uFF0C\uFF1B]+")

    fun parse(text: String, pageCount: Int): List<Int>? {
        if (pageCount <= 0) return null
        val out = LinkedHashSet<Int>()
        for (part in text.trim().replace(DASH, "-").split(BETWEEN)) {
            if (part.isEmpty()) continue
            val dash = part.indexOf('-')
            if (dash < 0) {
                val n = part.toIntOrNull() ?: return null
                if (n !in 1..pageCount) return null
                out += n - 1
            } else {
                val a = part.substring(0, dash)
                val b = part.substring(dash + 1)
                val from = if (a.isEmpty()) 1 else a.toIntOrNull() ?: return null
                val to = if (b.isEmpty()) pageCount else b.toIntOrNull() ?: return null
                if (from !in 1..pageCount || to !in 1..pageCount) return null
                val range = if (from <= to) from..to else from downTo to
                for (n in range) out += n - 1
            }
        }
        return out.toList().ifEmpty { null }
    }

    /** Formats zero-based indexes back to a compact selection, e.g. [0,1,2,4] → "1-3, 5". */
    fun format(pages: List<Int>): String {
        if (pages.isEmpty()) return ""
        val sorted = pages.distinct().sorted()
        val parts = ArrayList<String>()
        var start = sorted[0]
        var prev = start
        for (p in sorted.drop(1) + Int.MIN_VALUE) {
            if (p == prev + 1) { prev = p; continue }
            parts += if (start == prev) "${start + 1}" else "${start + 1}-${prev + 1}"
            start = p
            prev = p
        }
        return parts.joinToString(", ")
    }
}
