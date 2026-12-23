package com.office.core.util

/** A line-level difference between two texts (longest common subsequence). */
object TextDiff {

    enum class Kind { SAME, ADDED, REMOVED }

    data class Line(val kind: Kind, val text: String)

    fun lines(a: String, b: String): List<Line> = diff(split(a), split(b))

    fun diff(a: List<String>, b: List<String>): List<Line> = ArrayList<Line>().also { diff(a, b, it) }

    private fun diff(a: List<String>, b: List<String>, out: MutableList<Line>) {
        // The common head and tail are left out, so that the quadratic table only covers the changed middle.
        var head = 0
        while (head < a.size && head < b.size && a[head] == b[head]) head++
        var tail = 0
        while (tail < a.size - head && tail < b.size - head && a[a.size - 1 - tail] == b[b.size - 1 - tail]) tail++
        val am = a.subList(head, a.size - tail)
        val bm = b.subList(head, b.size - tail)
        a.subList(0, head).forEach { out += Line(Kind.SAME, it) }
        if (am.size.toLong() * bm.size <= 4_000_000L) table(am, bm, out) else {
            // Too large for a table: lines that are in each text just once tell which parts belong together.
            var i = 0
            var j = 0
            for ((x, y) in anchors(am, bm)) {
                diff(am.subList(i, x), bm.subList(j, y), out)
                out += Line(Kind.SAME, am[x])
                i = x + 1
                j = y + 1
            }
            if (i > 0) diff(am.subList(i, am.size), bm.subList(j, bm.size), out) else {
                am.forEach { out += Line(Kind.REMOVED, it) }
                bm.forEach { out += Line(Kind.ADDED, it) }
            }
        }
        a.subList(a.size - tail, a.size).forEach { out += Line(Kind.SAME, it) }
    }

    private fun table(a: List<String>, b: List<String>, out: MutableList<Line>) {
        val lcs = Array(a.size + 1) { IntArray(b.size + 1) }
        for (i in a.indices.reversed()) for (j in b.indices.reversed()) {
            lcs[i][j] = if (a[i] == b[j]) lcs[i + 1][j + 1] + 1 else maxOf(lcs[i + 1][j], lcs[i][j + 1])
        }
        var i = 0
        var j = 0
        while (i < a.size && j < b.size) {
            when {
                a[i] == b[j] -> { out += Line(Kind.SAME, a[i]); i++; j++ }
                lcs[i + 1][j] >= lcs[i][j + 1] -> { out += Line(Kind.REMOVED, a[i]); i++ }
                else -> { out += Line(Kind.ADDED, b[j]); j++ }
            }
        }
        while (i < a.size) out += Line(Kind.REMOVED, a[i++])
        while (j < b.size) out += Line(Kind.ADDED, b[j++])
    }

    /** The places of lines that each text has only once, as many of them as come in the same order in both. */
    private fun anchors(a: List<String>, b: List<String>): List<Pair<Int, Int>> {
        fun single(lines: List<String>): Map<String, Int> {
            val at = LinkedHashMap<String, Int>()
            lines.forEachIndexed { i, line -> at[line] = if (line in at) -1 else i }
            return at.filterValues { it >= 0 }
        }
        val inB = single(b)
        val pairs = single(a).mapNotNull { (line, i) -> inB[line]?.let { i to it } }.sortedBy { it.first }
        // The longest rising row of places in b: ends[n] is the pair that ends the best row of n + 1 pairs.
        val ends = ArrayList<Int>()
        val before = IntArray(pairs.size) { -1 }
        for (k in pairs.indices) {
            val at = ends.binarySearch { pairs[it].second.compareTo(pairs[k].second) }.let { if (it < 0) -it - 1 else it }
            if (at > 0) before[k] = ends[at - 1]
            if (at == ends.size) ends += k else ends[at] = k
        }
        val row = ArrayList<Pair<Int, Int>>()
        var k = ends.lastOrNull() ?: -1
        while (k >= 0) { row += pairs[k]; k = before[k] }
        return row.asReversed()
    }

    private fun split(text: String): List<String> =
        text.replace("\r\n", "\n").split('\n').map { it.trimEnd() }.dropLastWhile { it.isEmpty() }
}
