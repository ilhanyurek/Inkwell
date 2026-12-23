package com.office.core.epub

import com.office.core.text.Alignment
import com.office.core.xml.XmlElement

/** What the style sheets of a book say about an element; null where they say nothing. */
internal data class BookLook(
    val bold: Boolean? = null,
    val italic: Boolean? = null,
    val underline: Boolean? = null,
    val strike: Boolean? = null,
    val align: Alignment? = null,
    val hidden: Boolean? = null,
    val script: Int? = null,
    /** Times the size of the text around it, or with [rem] of the normal text. */
    val size: Float? = null,
    val rem: Boolean = false,
    val upper: Boolean? = null,
    val pre: Boolean? = null,
    val markers: String? = null,
) {
    fun under(o: BookLook) = BookLook(
        o.bold ?: bold, o.italic ?: italic, o.underline ?: underline, o.strike ?: strike, o.align ?: align, o.hidden ?: hidden,
        o.script ?: script, o.size ?: size, if (o.size != null) o.rem else rem, o.upper ?: upper, o.pre ?: pre, o.markers ?: markers,
    )
}

/**
 * The rules of a book's style sheets that change how its text reads: slanted, heavy, centred, hidden, raised and large
 * text. Books made by converters say all of this in style sheets only.
 */
internal class BookStyles private constructor(private val rules: List<Rule>) {

    /** One part of a selector: `p.note#first`. */
    private class Part(val tag: String?, val classes: List<String>, val id: String?, val direct: Boolean) {
        fun fits(e: XmlElement): Boolean {
            if (tag != null && !e.localName.equals(tag, ignoreCase = true)) return false
            if (id != null && e.attr("id") != id) return false
            if (classes.isEmpty()) return true
            val own = e.attr("class")?.split(' ', '\n', '\t') ?: return false
            return classes.all { it in own }
        }
    }

    private class Rule(val parts: List<Part>, val look: BookLook, val order: Int) {
        val weight = parts.sumOf { (if (it.id != null) 10_000 else 0) + it.classes.size * 100 + (if (it.tag != null) 1 else 0) }

        /** [parents] are the elements around [e], the nearest one last. */
        fun fits(e: XmlElement, parents: List<XmlElement>): Boolean {
            if (!parts.last().fits(e)) return false
            var at = parents.size - 1
            for (i in parts.size - 2 downTo 0) {
                if (parts[i + 1].direct) {
                    if (at < 0 || !parts[i].fits(parents[at])) return false
                    at--
                } else {
                    while (at >= 0 && !parts[i].fits(parents[at])) at--
                    if (at < 0) return false
                    at--
                }
            }
            return true
        }
    }

    // A rule is looked for under the name that the element itself has to have.
    private val byClass = HashMap<String, MutableList<Rule>>()
    private val byTag = HashMap<String, MutableList<Rule>>()
    private val others = ArrayList<Rule>()

    init {
        for (r in rules) {
            val last = r.parts.last()
            when {
                last.classes.isNotEmpty() -> byClass.getOrPut(last.classes[0]) { ArrayList() } += r
                last.tag != null -> byTag.getOrPut(last.tag.lowercase()) { ArrayList() } += r
                else -> others += r
            }
        }
    }

    fun of(e: XmlElement, parents: List<XmlElement>): BookLook {
        val found = ArrayList<Rule>()
        byTag[e.localName.lowercase()]?.filterTo(found) { it.fits(e, parents) }
        e.attr("class")?.split(' ', '\n', '\t')?.distinct()?.forEach { c -> byClass[c]?.filterTo(found) { it.fits(e, parents) } }
        others.filterTo(found) { it.fits(e, parents) }
        var look = BookLook()
        if (found.size > 1) found.sortWith(compareBy({ it.weight }, { it.order }))
        for (r in found) look = look.under(r.look)
        e.attr("style")?.let { look = look.under(declarations(it)) }
        return look
    }

    /** These rules and then those of [other], as when a page names two style sheets. */
    operator fun plus(other: BookStyles): BookStyles = when {
        other.rules.isEmpty() -> this
        rules.isEmpty() -> other
        else -> BookStyles(rules + other.rules.map { Rule(it.parts, it.look, it.order + rules.size) })
    }

    companion object {
        val NONE = BookStyles(emptyList())

        fun parse(css: String): BookStyles {
            val rules = ArrayList<Rule>()
            block(css.replace(Regex("(?s)/\\*.*?\\*/"), " "), rules, 0)
            return if (rules.isEmpty()) NONE else BookStyles(rules)
        }

        private fun block(css: String, out: MutableList<Rule>, depth: Int) {
            var i = 0
            while (i < css.length) {
                val open = css.indexOf('{', i)
                if (open < 0) return
                val head = css.substring(i, open).substringAfterLast(';').trim()
                var level = 1
                var end = open + 1
                while (end < css.length && level > 0) { when (css[end]) { '{' -> level++; '}' -> level-- }; end++ }
                val body = css.substring(open + 1, if (level == 0) end - 1 else end)
                i = end
                if (head.startsWith("@")) {
                    // Rules for screens count, those for print or for certain readers do not.
                    if (depth < 3 && head.startsWith("@media") && (head.contains("screen") || head.contains("all"))) block(body, out, depth + 1)
                    continue
                }
                val look = declarations(body)
                if (look == EMPTY) continue
                for (selector in head.split(',')) parts(selector)?.let { out += Rule(it, look, out.size) }
            }
        }

        private val EMPTY = BookLook()
        private val PART = Regex("""([A-Za-z][\w-]*|\*)?((?:[.#][\w-]+)*)""")

        private fun parts(selector: String): List<Part>? {
            val out = ArrayList<Part>()
            var direct = false
            for (word in selector.replace(">", " > ").trim().split(Regex("\\s+"))) {
                if (word == ">") { direct = true; continue }
                // Selectors with states, attributes or neighbours are left out.
                val m = PART.matchEntire(word)?.takeIf { word.isNotEmpty() } ?: return null
                val marks = Regex("[.#][\\w-]+").findAll(m.groupValues[2]).map { it.value }.toList()
                out += Part(m.groupValues[1].takeIf { it.isNotEmpty() && it != "*" }, marks.filter { it[0] == '.' }.map { it.drop(1) }, marks.firstOrNull { it[0] == '#' }?.drop(1), direct)
                direct = false
            }
            return out.takeIf { it.isNotEmpty() }
        }

        fun declarations(css: String): BookLook {
            var look = EMPTY
            for (d in css.split(';')) {
                val colon = d.indexOf(':')
                if (colon < 0) continue
                val value = d.substring(colon + 1).replace("!important", "").trim().lowercase()
                look = when (d.substring(0, colon).trim().lowercase()) {
                    "font-weight" -> look.copy(bold = value.startsWith("bold") || (value.toIntOrNull() ?: 0) >= 600)
                    "font-style" -> look.copy(italic = value == "italic" || value == "oblique")
                    "font" -> look.copy(bold = "bold" in value || look.bold == true, italic = "italic" in value || look.italic == true)
                    "text-align" -> look.copy(
                        align = when (value) {
                            "center", "-webkit-center" -> Alignment.CENTER
                            "right", "end" -> Alignment.END
                            else -> Alignment.START
                        },
                    )
                    "text-decoration", "text-decoration-line" -> look.copy(underline = "underline" in value, strike = "line-through" in value)
                    "display" -> look.copy(hidden = value == "none")
                    "vertical-align" -> look.copy(script = when (value) { "super", "text-top" -> 1; "sub" -> -1; else -> 0 })
                    "text-transform" -> look.copy(upper = value == "uppercase")
                    "white-space" -> look.copy(pre = value.startsWith("pre") && value != "pre-line")
                    "list-style", "list-style-type" -> look.copy(markers = value.substringBefore(' '))
                    "font-size" -> size(value)?.let { (s, rem) -> look.copy(size = s, rem = rem) } ?: look
                    else -> look
                }
            }
            return look
        }

        private fun size(v: String): Pair<Float, Boolean>? {
            fun number(unit: String) = v.removeSuffix(unit).trim().toFloatOrNull()
            return when {
                v.endsWith("rem") -> number("rem")?.let { it to true }
                v.endsWith("em") -> number("em")?.let { it to false }
                v.endsWith("%") -> number("%")?.let { it / 100 to false }
                v.endsWith("px") -> number("px")?.let { it / 16 to true }
                v.endsWith("pt") -> number("pt")?.let { it / 12 to true }
                else -> when (v) {
                    "xx-small" -> 0.6f to true
                    "x-small" -> 0.75f to true
                    "small" -> 0.89f to true
                    "medium" -> 1f to true
                    "large" -> 1.2f to true
                    "x-large" -> 1.5f to true
                    "xx-large" -> 2f to true
                    "smaller" -> 0.83f to false
                    "larger" -> 1.2f to false
                    else -> null
                }
            }?.takeIf { it.first > 0 }
        }
    }
}
