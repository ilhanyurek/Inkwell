package com.office.core.xml

import com.office.core.text.TextFormat
import java.nio.charset.Charset

/**
 * Reads web pages the way browsers do: end tags may be missing or crossed, names are written in any case and
 * attributes without quotes. Element names come out in lower case, under one root called `html`.
 */
object HtmlParser {

    private const val MAX_DEPTH = 150

    private val EMPTY = setOf("area", "base", "br", "col", "embed", "hr", "img", "input", "link", "meta", "param", "source", "track", "wbr", "frame")
    private val RAW = setOf("script", "style", "xmp", "noembed", "textarea", "title")

    /** Tags in front of which a paragraph ends without an end tag. */
    private val BLOCK = setOf(
        "p", "div", "table", "ul", "ol", "dl", "h1", "h2", "h3", "h4", "h5", "h6", "blockquote", "pre", "hr", "section",
        "article", "aside", "header", "footer", "main", "nav", "figure", "address", "form", "fieldset", "center",
    )

    private val TABLE = setOf("table", "tbody", "thead", "tfoot", "tr", "td", "th")

    /** What a start tag ends: the open elements named first, as far as the nearest element named second. */
    private val ENDS: Map<String, Pair<Set<String>, Set<String>>> = buildMap {
        put("li", setOf("li") to setOf("ul", "ol"))
        for (n in listOf("dt", "dd")) put(n, setOf("dt", "dd") to setOf("dl"))
        for (n in listOf("td", "th")) put(n, setOf("td", "th") to setOf("tr", "table"))
        put("tr", setOf("tr", "td", "th") to setOf("table"))
        for (n in listOf("tbody", "thead", "tfoot")) put(n, setOf("tbody", "thead", "tfoot", "tr", "td", "th") to setOf("table"))
        put("option", setOf("option") to setOf("select"))
        for (n in BLOCK) put(n, setOf("p") to setOf("td", "th", "li", "div", "table", "blockquote", "dd", "button"))
    }

    private class Open(val name: String, val attributes: Map<String, String>) {
        val children = ArrayList<XmlNode>()
        fun build() = XmlElement(name, attributes, children)
    }

    fun parse(bytes: ByteArray): XmlElement = parse(decode(bytes))

    /** Without a mark at the start the page itself may name its encoding. */
    fun decode(bytes: ByteArray): String {
        val (text, format) = TextFormat.read(bytes)
        if (format.mark || format.charset == Charsets.UTF_16LE || format.charset == Charsets.UTF_16BE) return text
        val head = String(bytes, 0, minOf(bytes.size, 4096), Charsets.ISO_8859_1)
        val name = Regex("""(?i)<meta[^>]+charset\s*=\s*["']?\s*([\w.:-]+)""").find(head)?.groupValues?.get(1)
            ?: Regex("""(?i)<\?xml[^>]+encoding\s*=\s*["']([\w.:-]+)""").find(head)?.groupValues?.get(1)
        // A page that says UTF-8 but is not has been read in the right old encoding above.
        val charset = name?.takeIf { !it.startsWith("utf", ignoreCase = true) }?.let { runCatching { Charset.forName(it) }.getOrNull() } ?: return text
        if (format.charset == Charsets.UTF_8 && bytes.any { it < 0 }) return text
        return TextFormat.normalized(String(bytes, charset))
    }

    fun parse(html: String): XmlElement {
        val stack = arrayListOf(Open("html", emptyMap()))
        fun close() {
            val done = stack.removeAt(stack.size - 1)
            stack.last().children += done.build()
        }
        fun text(raw: String) {
            if (raw.isNotEmpty()) stack.last().children += XmlText(XmlParser.unescape(raw))
        }
        var i = 0
        while (i < html.length) {
            val lt = html.indexOf('<', i)
            if (lt < 0) { text(html.substring(i)); break }
            val next = html.getOrNull(lt + 1)
            if (next == null || !(next.isLetter() || next == '/' || next == '!' || next == '?')) {
                text(html.substring(i, lt + 1))
                i = lt + 1
                continue
            }
            text(html.substring(i, lt))
            if (html.startsWith("<!--", lt)) {
                val end = html.indexOf("-->", lt + 4)
                i = if (end < 0) html.length else end + 3
                continue
            }
            if (html.startsWith("<![CDATA[", lt)) {
                val end = html.indexOf("]]>", lt + 9)
                stack.last().children += XmlText(html.substring(lt + 9, if (end < 0) html.length else end))
                i = if (end < 0) html.length else end + 3
                continue
            }
            if (next == '!' || next == '?') {
                val end = html.indexOf('>', lt)
                i = if (end < 0) html.length else end + 1
                continue
            }
            if (next == '/') {
                val end = html.indexOf('>', lt).let { if (it < 0) html.length else it }
                val name = html.substring(lt + 2, end).trim().lowercase()
                i = minOf(end + 1, html.length)
                // An end tag inside a cell does not end anything around the cell, unless it belongs to the table.
                var at = -1
                for (k in stack.lastIndex downTo 1) {
                    val open = stack[k].name
                    if (open == name) { at = k; break }
                    if (open == "table" || (open == "td" || open == "th") && name !in TABLE) break
                }
                if (at > 0) while (stack.size > at) close()
                continue
            }
            var p = lt + 1
            while (p < html.length && !html[p].isWhitespace() && html[p] != '>' && html[p] != '/') p++
            val name = html.substring(lt + 1, p).lowercase()
            val attributes = LinkedHashMap<String, String>()
            var selfClosed = false
            while (p < html.length && html[p] != '>') {
                if (html[p].isWhitespace() || html[p] == '/') { selfClosed = html[p] == '/' || selfClosed && html[p].isWhitespace(); p++; continue }
                selfClosed = false
                val from = p
                while (p < html.length && !html[p].isWhitespace() && html[p] != '=' && html[p] != '>' && html[p] != '/') p++
                val key = html.substring(from, p).lowercase()
                while (p < html.length && html[p].isWhitespace()) p++
                var value = ""
                if (p < html.length && html[p] == '=') {
                    p++
                    while (p < html.length && html[p].isWhitespace()) p++
                    val quote = html.getOrNull(p)
                    if (quote == '"' || quote == '\'') {
                        val end = html.indexOf(quote, p + 1).let { if (it < 0) html.length else it }
                        value = html.substring(p + 1, end)
                        p = minOf(end + 1, html.length)
                    } else {
                        val start = p
                        while (p < html.length && !html[p].isWhitespace() && html[p] != '>') p++
                        value = html.substring(start, p)
                    }
                }
                if (key.isNotEmpty()) attributes.putIfAbsent(key, XmlParser.unescape(value)) else if (p == from) p++
            }
            i = minOf(p + 1, html.length)
            if (name == "html") continue
            ENDS[name]?.let { (ended, until) ->
                var first = -1
                for (k in stack.lastIndex downTo 1) {
                    if (stack[k].name in until) break
                    if (stack[k].name in ended) first = k
                }
                if (first > 0) while (stack.size > first) close()
            }
            when {
                name in EMPTY || selfClosed && name !in BLOCK && ':' in name -> stack.last().children += XmlElement(name, attributes, emptyList())
                name in RAW -> {
                    val end = html.indexOf("</$name", i, ignoreCase = true).let { if (it < 0) html.length else it }
                    val inside = html.substring(i, end)
                    stack.last().children += XmlElement(name, attributes, if (inside.isEmpty()) emptyList() else listOf(XmlText(if (name == "title" || name == "textarea") XmlParser.unescape(inside) else inside)))
                    i = html.indexOf('>', end).let { if (it < 0) html.length else it + 1 }
                }
                stack.size < MAX_DEPTH -> stack += Open(name, attributes)
            }
        }
        while (stack.size > 1) close()
        return stack[0].build()
    }
}
