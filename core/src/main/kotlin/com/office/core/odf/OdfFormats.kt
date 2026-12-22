package com.office.core.odf

import com.office.core.sheet.NumberFormat
import com.office.core.sheet.NumberFormat.Tok
import com.office.core.xml.XmlElement
import com.office.core.xml.XmlText
import com.office.core.xml.xmlEscape

/** Data styles of OpenDocument files, read as Excel format codes and written from them. */
internal class OdfFormats(containers: List<XmlElement>) {

    private val elements = HashMap<String, XmlElement>().also { map ->
        for (c in containers) for (e in c.elements) if (e.localName.endsWith("-style") && e.name.startsWith("number:")) e.attr("style:name")?.let { map[it] = e }
    }
    private val codes = HashMap<String, String?>()

    val names: Set<String> get() = elements.keys

    /** The format code of the data style [name]; null when it is the general format or unknown. */
    fun code(name: String?): String? {
        val e = elements[name ?: return null] ?: return null
        return codes.getOrPut(name) { read(e).takeIf { it != GENERAL } }
    }

    private fun read(e: XmlElement): String {
        val maps = e.children("map").mapNotNull { m ->
            val c = m.attr("style:condition")?.replace(" ", "")?.removePrefix("value()") ?: return@mapNotNull null
            val to = elements[m.attr("style:apply-style-name")] ?: return@mapNotNull null
            c.replace("!=", "<>") to body(to)
        }
        val main = body(e)
        if (maps.isEmpty()) return main
        val usual = when (maps.size) {
            1 -> maps[0].first == ">=0"
            2 -> maps[0].first == ">0" && maps[1].first == "<0"
            else -> maps[0].first == ">0" && maps[1].first == "<0" && maps[2].first == "=0"
        }
        val parts = maps.map { (c, code) -> if (usual) code else "[$c]$code" } + main
        return parts.joinToString(";")
    }

    private fun body(e: XmlElement): String {
        val kind = e.localName
        val time = kind == "time-style"
        val date = kind == "date-style" || time
        val elapsed = time && e.attr("number:truncate-on-overflow") == "false"
        var first = true
        val sb = StringBuilder()
        e.child("text-properties")?.attr("fo:color")?.lowercase()?.let { c -> COLORS[c]?.let { sb.append('[').append(it).append(']') } }
        fun long(c: XmlElement) = c.attr("number:style") == "long"
        fun span(c: XmlElement, unit: Char) {
            val code = unit.toString().repeat(if (long(c)) 2 else 1)
            sb.append(if (elapsed && first) "[$code]" else code)
            first = false
        }
        for (c in e.elements) when (c.localName) {
            "number" -> sb.append(number(c))
            "scientific-number" -> {
                sb.append(number(c)).append(if (c.attr("number:forced-exponent-sign") == "false") "E-" else "E+")
                sb.append("0".repeat((c.attr("number:min-exponent-digits")?.toIntOrNull() ?: 2).coerceIn(1, 5)))
            }
            "fraction" -> {
                val whole = c.attr("number:min-integer-digits")?.toIntOrNull()
                if (whole != null) sb.append(if (whole > 0) "0".repeat(whole.coerceAtMost(9)) else "#").append(' ')
                sb.append("?".repeat((c.attr("number:min-numerator-digits")?.toIntOrNull() ?: 1).coerceIn(1, 5))).append('/')
                sb.append(c.attr("number:denominator-value") ?: "?".repeat((c.attr("number:min-denominator-digits")?.toIntOrNull() ?: 1).coerceIn(1, 5)))
            }
            "text" -> {
                val t = c.text()
                if (kind == "percentage-style" && t.contains('%')) sb.append(literal(t.substringBefore('%'), false)).append('%').append(literal(t.substringAfter('%'), false))
                else sb.append(literal(t, date))
            }
            "currency-symbol" -> sb.append(literal(c.text(), false))
            "day" -> sb.append(if (long(c)) "dd" else "d")
            "day-of-week" -> sb.append(if (long(c)) "dddd" else "ddd")
            "month" -> sb.append(if (c.attr("number:textual") == "true") (if (long(c)) "mmmm" else "mmm") else if (long(c)) "mm" else "m")
            "year" -> sb.append(if (long(c)) "yyyy" else "yy")
            "hours" -> span(c, 'h')
            "minutes" -> span(c, 'm')
            "seconds" -> {
                span(c, 's')
                c.attr("number:decimal-places")?.toIntOrNull()?.takeIf { it > 0 }?.let { sb.append('.').append("0".repeat(it.coerceAtMost(6))) }
            }
            "am-pm" -> sb.append("AM/PM")
            "text-content" -> sb.append('@')
            "boolean" -> return GENERAL
        }
        return sb.toString().ifEmpty { if (kind == "text-style") "@" else GENERAL }
    }

    private fun number(c: XmlElement): String {
        val decimals = c.attr("number:decimal-places")?.toIntOrNull()?.coerceIn(0, 20)
        val whole = (c.attr("number:min-integer-digits")?.toIntOrNull() ?: 0).coerceIn(0, 20)
        val grouping = c.attr("number:grouping") == "true"
        if (decimals == null && whole <= 1 && !grouping && c.localName == "number" && c.elements.isEmpty()) return GENERAL
        val least = (c.attr("number:min-decimal-places")?.toIntOrNull() ?: decimals ?: 0).coerceIn(0, decimals ?: 0)
        val digits = StringBuilder("0".repeat(whole).ifEmpty { "#" })
        if (grouping) {
            while (digits.length < 4) digits.insert(0, '#')
            var i = digits.length - 3
            while (i > 0) { digits.insert(i, ','); i -= 3 }
        }
        // Text between the digits, as in phone numbers; its place is counted from the right.
        for (t in c.children("embedded-text").sortedByDescending { it.attr("number:position")?.toIntOrNull() ?: 0 }) {
            val at = digits.length - (t.attr("number:position")?.toIntOrNull() ?: continue)
            // Texts further left are in already and do not count.
            if (at in 0..digits.length) digits.insert(at, literal(t.text(), false))
        }
        if ((decimals ?: 0) > 0) digits.append('.').append("0".repeat(least)).append("#".repeat(decimals!! - least))
        c.attr("number:display-factor")?.toDoubleOrNull()?.let { f -> if (f > 1) digits.append(",".repeat(Math.round(Math.log10(f) / 3).toInt().coerceIn(0, 6))) }
        return digits.toString()
    }

    private fun literal(text: String, date: Boolean): String {
        if (text.isEmpty()) return ""
        val plain = if (date) " -/:.," else " -()+"
        return if (text.all { it in plain }) text else "\"" + text.replace("\"", "\"\\\"\"") + "\""
    }

    companion object {
        private const val GENERAL = "General"
        private val COLORS = mapOf(
            "#ff0000" to "Red", "#0000ff" to "Blue", "#00ff00" to "Green", "#00b050" to "Green", "#ffff00" to "Yellow", "#00ffff" to "Cyan",
            "#ff00ff" to "Magenta", "#000000" to "Black", "#ffffff" to "White",
        )

        /** Data styles for the format [code]; the main one is called [name]. Null when the general format does it. */
        fun write(code: String, name: String): String? {
            if (code.equals(GENERAL, ignoreCase = true)) return null
            val all = NumberFormat.sections(code).take(4).let { if (it.size == 2 && it[1].text) it.take(1) else it }
            if (all.size == 1) return element(all[0], name, all[0].date, "")
            val custom = all.any { it.condition != null }
            val usual = when (all.size) { 2 -> listOf(">=0"); 3 -> listOf(">0", "<0"); else -> listOf(">0", "<0", "=0") }
            val sb = StringBuilder()
            val maps = StringBuilder()
            for ((i, s) in all.dropLast(1).withIndex()) {
                val part = "${name}P$i"
                sb.append(element(s, part, s.date, ""))
                val condition = if (custom) s.condition?.let { "${it.first.replace("<>", "!=")}${it.second.let { v -> if (v == Math.rint(v)) v.toLong().toString() else v.toString() }}" } ?: ">=0"
                else usual[i]
                maps.append("""<style:map style:condition="value()${xmlEscape(condition)}" style:apply-style-name="$part"/>""")
            }
            return sb.append(element(all.last(), name, all.last().date, maps.toString())).toString()
        }

        private fun element(s: NumberFormat.Section, name: String, date: Boolean, maps: String): String {
            val color = s.color?.let { """<style:text-properties fo:color="#%06x"/>""".format(java.util.Locale.ROOT, it and 0xFFFFFF) }.orEmpty()
            fun wrap(tag: String, inner: String, more: String = "") = """<number:$tag style:name="$name"$more>$color$inner$maps</number:$tag>"""
            if (date) {
                val days = s.tokens.any { it is Tok.Part && it.unit in "ymd" }
                val elapsed = s.tokens.any { it is Tok.Elapsed }
                return wrap(if (days) "date-style" else "time-style", moments(s.tokens), if (elapsed && !days) """ number:truncate-on-overflow="false"""" else "")
            }
            if (s.tokens.any { it === Tok.At }) return wrap("text-style", s.tokens.joinToString("") { if (it === Tok.At) "<number:text-content/>" else if (it is Tok.Lit) text(it.text) else "" })
            val percent = s.tokens.any { it === Tok.Percent }
            return wrap(if (percent) "percentage-style" else "number-style", numbers(s.tokens))
        }

        private fun text(s: String) = if (s.isEmpty()) "" else "<number:text>${xmlEscape(s)}</number:text>"

        private fun moments(tokens: List<Tok>): String = buildString {
            for ((i, t) in tokens.withIndex()) when (t) {
                is Tok.Lit -> append(text(t.text))
                is Tok.Part -> {
                    val long = if (t.count == 2 || t.unit == 'y' && t.count > 2) """ number:style="long"""" else ""
                    append(
                        when (t.unit) {
                            'y' -> if (t.count > 2) """<number:year number:style="long"/>""" else "<number:year/>"
                            'm' -> if (t.count > 2) """<number:month${if (t.count == 4) """ number:style="long"""" else ""} number:textual="true"/>""" else "<number:month$long/>"
                            'd' -> if (t.count > 2) """<number:day-of-week${if (t.count > 3) """ number:style="long"""" else ""}/>""" else "<number:day$long/>"
                            'h' -> "<number:hours$long/>"
                            'n' -> "<number:minutes$long/>"
                            else -> {
                                val digits = (tokens.getOrNull(i + 1) as? Tok.Fraction)?.digits
                                "<number:seconds$long${digits?.let { """ number:decimal-places="$it"""" } ?: ""}/>"
                            }
                        },
                    )
                }
                is Tok.Elapsed -> append("<number:${when (t.unit) { 'h' -> "hours"; 'n' -> "minutes"; else -> "seconds" }}${if (t.count > 1) """ number:style="long"""" else ""}/>")
                is Tok.HalfDay -> append("<number:am-pm/>")
                else -> {}
            }
        }

        private fun numbers(tokens: List<Tok>): String {
            val first = tokens.indexOfFirst { it is Tok.Digit || it === Tok.General }
            if (first < 0) return tokens.joinToString("") { if (it is Tok.Lit) text(it.text) else if (it === Tok.Percent) text("%") else "" }
            val slash = tokens.indexOfFirst { it === Tok.Slash }
            val exp = tokens.indexOfFirst { it is Tok.Exp }
            var last = tokens.indexOfLast { it is Tok.Digit || it === Tok.General }
            while (last + 1 < tokens.size && tokens[last + 1] === Tok.Comma) last++
            val sb = StringBuilder()
            for (t in tokens.subList(0, first)) if (t is Tok.Lit) sb.append(text(t.text)) else if (t === Tok.Percent) sb.append(text("%"))
            val point = tokens.indexOfFirst { it === Tok.Point }.let { if (it < 0 || exp in 0 until it) -1 else it }
            val end = if (exp >= 0) exp else last + 1
            val whole = tokens.subList(first, if (point >= 0) maxOf(point, first) else end)
            val decimals = if (point < 0) emptyList() else tokens.subList(point + 1, end).filterIsInstance<Tok.Digit>()
            val least = decimals.count { it.c == '0' }
            when {
                tokens[first] === Tok.General -> sb.append("""<number:number number:min-integer-digits="1"/>""")
                slash >= 0 -> {
                    val below = tokens.subList(slash + 1, last + 1)
                    var from = slash
                    while (from > first && tokens[from - 1] is Tok.Digit) from--
                    val mixed = tokens.subList(first, from).filterIsInstance<Tok.Digit>()
                    val fixed = below.joinToString("") { if (it is Tok.Lit) it.text else "" }.toIntOrNull()
                    sb.append("<number:fraction")
                    if (mixed.isNotEmpty()) sb.append(""" number:min-integer-digits="${mixed.count { it.c == '0' }}"""")
                    sb.append(""" number:min-numerator-digits="${slash - from}"""")
                    sb.append(if (fixed != null) """ number:denominator-value="$fixed"""" else """ number:min-denominator-digits="${below.count { it is Tok.Digit }.coerceAtLeast(1)}"""").append("/>")
                }
                else -> {
                    val places = whole.filterIsInstance<Tok.Digit>()
                    val lastWhole = whole.indexOfLast { it is Tok.Digit }
                    val grouping = whole.withIndex().any { it.value === Tok.Comma && it.index < lastWhole }
                    val thousands = tokens.subList(first, last + 1).reversed().takeWhile { it === Tok.Comma }.size
                    sb.append(if (exp >= 0) "<number:scientific-number" else "<number:number")
                    sb.append(""" number:decimal-places="${decimals.size}" number:min-decimal-places="$least" number:min-integer-digits="${places.count { it.c == '0' }}"""")
                    if (grouping) sb.append(""" number:grouping="true"""")
                    if (thousands > 0) sb.append(""" number:display-factor="${Math.pow(1000.0, thousands.toDouble()).toLong()}"""")
                    if (exp >= 0) sb.append(""" number:min-exponent-digits="${tokens.subList(exp, tokens.size).count { it is Tok.Digit }.coerceAtLeast(1)}"""")
                    val inside = StringBuilder()
                    if (exp < 0) whole.forEachIndexed { i, t ->
                        if (t is Tok.Lit && i < lastWhole) inside.append("""<number:embedded-text number:position="${whole.subList(i, whole.size).count { it is Tok.Digit }}">${xmlEscape(t.text)}</number:embedded-text>""")
                    }
                    if (inside.isEmpty()) sb.append("/>") else sb.append('>').append(inside).append("</number:number>")
                }
            }
            for (t in tokens.subList(if (exp >= 0 || slash >= 0) last + 1 else last + 1, tokens.size)) if (t is Tok.Lit) sb.append(text(t.text)) else if (t === Tok.Percent) sb.append(text("%"))
            return sb.toString()
        }
    }
}

/** Text inside the paragraphs of a cell. */
internal object OdfText {

    fun read(e: XmlElement): String {
        val sb = StringBuilder()
        fun walk(n: XmlElement) {
            for (c in n.children) when (c) {
                is XmlText -> sb.append(c.text)
                is XmlElement -> when (c.localName) {
                    "s" -> sb.append(" ".repeat((c.attr("text:c")?.toIntOrNull() ?: 1).coerceIn(1, 1000)))
                    "tab" -> sb.append('\t')
                    "line-break" -> sb.append('\n')
                    "annotation", "note" -> {}
                    else -> walk(c)
                }
            }
        }
        walk(e)
        return sb.toString()
    }

    /** [text] as paragraphs; spaces that XML readers would drop are written as elements. */
    fun paragraphs(text: String): String = text.split('\n').joinToString("") { line ->
        buildString {
            append("<text:p>")
            var i = 0
            while (i < line.length) {
                val c = line[i]
                if (c == '\t') { append("<text:tab/>"); i++; continue }
                if (c == ' ') {
                    var n = 1
                    while (i + n < line.length && line[i + n] == ' ') n++
                    val edge = i == 0 || i + n == line.length
                    if (!edge) append(' ')
                    val left = if (edge) n else n - 1
                    if (left > 0) append(if (left == 1) "<text:s/>" else """<text:s text:c="$left"/>""")
                    i += n
                    continue
                }
                var end = i
                while (end < line.length && line[end] != ' ' && line[end] != '\t') end++
                append(xmlEscape(line.substring(i, end)))
                i = end
            }
            append("</text:p>")
        }
    }
}
