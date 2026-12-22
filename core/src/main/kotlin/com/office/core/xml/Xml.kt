package com.office.core.xml

/**
 * A tiny, dependency-free XML DOM good enough for Office Open XML parts.
 *
 * Android ships XmlPullParser but the JVM does not, and StAX is missing on Android,
 * so the core module carries its own small parser that works identically on both.
 */
sealed class XmlNode

class XmlText(val text: String) : XmlNode()

class XmlElement(
    /** Qualified name as written, e.g. `w:p`. */
    val name: String,
    val attributes: Map<String, String>,
    val children: List<XmlNode>,
) : XmlNode() {

    /** Name without namespace prefix, e.g. `p` for `w:p`. */
    val localName: String get() = name.substringAfter(':')

    val elements: List<XmlElement> get() = children.filterIsInstance<XmlElement>()

    fun child(localName: String): XmlElement? = elements.firstOrNull { it.localName == localName }

    fun children(localName: String): List<XmlElement> = elements.filter { it.localName == localName }

    /** Follows a path of local names, e.g. `path("spPr", "xfrm", "off")`. */
    fun path(vararg localNames: String): XmlElement? {
        var current: XmlElement? = this
        for (n in localNames) current = current?.child(n) ?: return null
        return current
    }

    /** Attribute lookup by exact qualified name first, then by local name. */
    fun attr(name: String): String? =
        attributes[name] ?: attributes.entries.firstOrNull { it.key.substringAfter(':') == name }?.value

    /** All descendant elements with the given local name, depth-first, document order. */
    fun descendants(localName: String): List<XmlElement> {
        val out = ArrayList<XmlElement>()
        fun walk(e: XmlElement) {
            for (c in e.elements) {
                if (c.localName == localName) out += c
                walk(c)
            }
        }
        walk(this)
        return out
    }

    /** Concatenated text content of this element and all descendants. */
    fun text(): String {
        val sb = StringBuilder()
        fun walk(n: XmlNode) {
            when (n) {
                is XmlText -> sb.append(n.text)
                is XmlElement -> n.children.forEach(::walk)
            }
        }
        walk(this)
        return sb.toString()
    }
}

class XmlParseException(message: String) : Exception(message)

object XmlParser {

    fun parse(bytes: ByteArray): XmlElement = parse(decode(bytes))

    fun parse(input: String): XmlElement = Parser(input, null, {}).document()

    /**
     * Hands every element called [localName] to [each] as soon as it is read and leaves it out of the result, so that
     * a part with a million of them does not have to be in memory at once.
     */
    fun parse(bytes: ByteArray, localName: String, each: (XmlElement) -> Unit): XmlElement = Parser(decode(bytes), localName, each).document()

    private val encoding = Regex("""^\s*<\?xml[^>]*?encoding\s*=\s*["']([A-Za-z0-9._-]+)["']""")

    private fun decode(bytes: ByteArray): String {
        // UTF-16 BOMs; OOXML is almost always UTF-8.
        if (bytes.size >= 2) {
            if (bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()) return String(bytes, 2, bytes.size - 2, Charsets.UTF_16BE)
            if (bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte()) return String(bytes, 2, bytes.size - 2, Charsets.UTF_16LE)
        }
        var start = 0
        if (bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()) start = 3
        val declared = if (start > 0) null else encoding.find(String(bytes, 0, minOf(bytes.size, 200), Charsets.ISO_8859_1))?.groupValues?.get(1)
        val charset = declared?.takeIf { !it.equals("utf-8", ignoreCase = true) && !it.startsWith("utf-16", ignoreCase = true) }
            ?.let { runCatching { charset(it) }.getOrNull() } ?: Charsets.UTF_8
        return String(bytes, start, bytes.size - start, charset)
    }

    /** Deeper nesting than any real document has; a broken file must not exhaust the stack. */
    private const val MAX_DEPTH = 700

    private class Parser(private val s: String, private val single: String?, private val each: (XmlElement) -> Unit) {
        private var i = 0
        private var depth = 0

        fun document(): XmlElement {
            skipProlog()
            if (i >= s.length || s[i] != '<') throw XmlParseException("No root element")
            return element()
        }

        private fun skipProlog() {
            while (i < s.length) {
                skipWhitespace()
                when {
                    s.startsWith("<?", i) -> skipPast("?>")
                    s.startsWith("<!--", i) -> skipPast("-->")
                    s.startsWith("<!DOCTYPE", i) -> skipDoctype()
                    else -> return
                }
            }
        }

        private fun skipDoctype() {
            var depth = 0
            while (i < s.length) {
                val c = s[i++]
                if (c == '[') depth++
                if (c == ']') depth--
                if (c == '>' && depth <= 0) return
            }
        }

        private fun skipWhitespace() {
            while (i < s.length && s[i].isWhitespace()) i++
        }

        private fun skipPast(token: String) {
            val idx = s.indexOf(token, i)
            if (idx < 0) throw XmlParseException("Unterminated construct, expected $token")
            i = idx + token.length
        }

        private fun name(): String {
            val start = i
            while (i < s.length) {
                val c = s[i]
                if (c.isWhitespace() || c == '>' || c == '/' || c == '=') break
                i++
            }
            if (start == i) throw XmlParseException("Expected name at $i")
            return s.substring(start, i)
        }

        private fun element(): XmlElement {
            if (++depth > MAX_DEPTH) throw XmlParseException("Nested too deeply")
            return read().also { depth-- }
        }

        private fun read(): XmlElement {
            // at '<'
            i++
            val name = name()
            val attrs = LinkedHashMap<String, String>()
            while (true) {
                skipWhitespace()
                if (i >= s.length) throw XmlParseException("Unexpected end in <$name>")
                val c = s[i]
                if (c == '/') {
                    if (s.startsWith("/>", i)) {
                        i += 2
                        return XmlElement(name, attrs, emptyList())
                    }
                    throw XmlParseException("Malformed tag <$name>")
                }
                if (c == '>') {
                    i++
                    break
                }
                val attrName = name()
                skipWhitespace()
                if (i >= s.length || s[i] != '=') throw XmlParseException("Expected '=' after $attrName")
                i++
                skipWhitespace()
                val quote = if (i < s.length) s[i] else ' '
                if (quote != '"' && quote != '\'') throw XmlParseException("Expected quote for $attrName")
                i++
                val end = s.indexOf(quote, i)
                if (end < 0) throw XmlParseException("Unterminated attribute $attrName")
                attrs[attrName] = unescape(s.substring(i, end))
                i = end + 1
            }

            val children = ArrayList<XmlNode>()
            val text = StringBuilder()
            fun flushText() {
                if (text.isNotEmpty()) {
                    children += XmlText(text.toString())
                    text.setLength(0)
                }
            }
            while (true) {
                if (i >= s.length) throw XmlParseException("Unclosed element <$name>")
                val lt = s.indexOf('<', i)
                if (lt < 0) throw XmlParseException("Unclosed element <$name>")
                if (lt > i) {
                    text.append(unescape(s.substring(i, lt)))
                    i = lt
                }
                when {
                    s.startsWith("</", i) -> {
                        i += 2
                        val closing = name()
                        skipWhitespace()
                        if (closing != name) throw XmlParseException("Mismatched </$closing>, expected </$name>")
                        if (i >= s.length || s[i] != '>') throw XmlParseException("Malformed closing tag")
                        i++
                        flushText()
                        return XmlElement(name, attrs, children)
                    }
                    s.startsWith("<!--", i) -> skipPast("-->")
                    s.startsWith("<![CDATA[", i) -> {
                        val end = s.indexOf("]]>", i)
                        if (end < 0) throw XmlParseException("Unterminated CDATA")
                        text.append(s, i + 9, end)
                        i = end + 3
                    }
                    s.startsWith("<?", i) -> skipPast("?>")
                    else -> {
                        flushText()
                        val child = element()
                        if (single != null && child.localName == single) each(child) else children += child
                    }
                }
            }
        }
    }

    private fun character(code: Int?): String? =
        if (code == null || code <= 0 || !Character.isValidCodePoint(code)) null else String(Character.toChars(code))

    fun unescape(raw: String): String {
        if (raw.indexOf('&') < 0) return raw
        val sb = StringBuilder(raw.length)
        var i = 0
        while (i < raw.length) {
            val c = raw[i]
            if (c == '&') {
                val semi = raw.indexOf(';', i)
                if (semi > i) {
                    val entity = raw.substring(i + 1, semi)
                    val replacement: String? = when {
                        entity == "lt" -> "<"
                        entity == "gt" -> ">"
                        entity == "amp" -> "&"
                        entity == "quot" -> "\""
                        entity == "apos" -> "'"
                        entity.startsWith("#x") || entity.startsWith("#X") ->
                            character(entity.substring(2).toIntOrNull(16))
                        entity.startsWith("#") -> character(entity.substring(1).toIntOrNull())
                        // A few HTML entities that e-books use without declaring them.
                        else -> HTML_ENTITIES[entity]
                    }
                    if (replacement != null) {
                        sb.append(replacement)
                        i = semi + 1
                        continue
                    }
                }
            }
            sb.append(c)
            i++
        }
        return sb.toString()
    }
}

/** Escapes text for use in XML content or, with [attribute], attribute values; strips characters illegal in XML 1.0. */
fun xmlEscape(text: String, attribute: Boolean = false): String {
    val sb = StringBuilder(text.length + 16)
    for (c in text) {
        when (c) {
            '<' -> sb.append("&lt;")
            '>' -> sb.append("&gt;")
            '&' -> sb.append("&amp;")
            '"' -> sb.append("&quot;")
            '\'' -> sb.append("&apos;")
            // Readers turn plain line breaks and tabs in attributes into spaces.
            '\t' -> sb.append(if (attribute) "&#9;" else "\t")
            '\n' -> sb.append(if (attribute) "&#10;" else "\n")
            '\r' -> sb.append("&#13;")
            else -> if (isXmlChar(c)) sb.append(c)
        }
    }
    return sb.toString()
}

private fun isXmlChar(c: Char) = c >= ' ' && c != '\uFFFE' && c != '\uFFFF'

/** Text content only needs <, > and & escaped; quotes are kept readable. */
internal fun xmlEscapeText(text: String): String {
    val sb = StringBuilder(text.length + 16)
    for (c in text) {
        when (c) {
            '<' -> sb.append("&lt;")
            '>' -> sb.append("&gt;")
            '&' -> sb.append("&amp;")
            '\t', '\n' -> sb.append(c)
            '\r' -> sb.append("&#13;")
            else -> if (isXmlChar(c)) sb.append(c)
        }
    }
    return sb.toString()
}

private val HTML_ENTITIES: Map<String, String> by lazy {
    fun range(first: Int, names: String) = names.split(' ').mapIndexed { i, n -> n to (first + i).toChar().toString() }.filter { it.first != "-" }
    // Letters with accents and signs in the order of their codes.
    val latin = "nbsp iexcl cent pound curren yen brvbar sect uml copy ordf laquo not shy reg macr deg plusmn sup2 sup3 acute micro para middot " +
        "cedil sup1 ordm raquo frac14 frac12 frac34 iquest Agrave Aacute Acirc Atilde Auml Aring AElig Ccedil Egrave Eacute Ecirc Euml Igrave " +
        "Iacute Icirc Iuml ETH Ntilde Ograve Oacute Ocirc Otilde Ouml times Oslash Ugrave Uacute Ucirc Uuml Yacute THORN szlig agrave aacute " +
        "acirc atilde auml aring aelig ccedil egrave eacute ecirc euml igrave iacute icirc iuml eth ntilde ograve oacute ocirc otilde ouml " +
        "divide oslash ugrave uacute ucirc uuml yacute thorn yuml"
    val greek = "Alpha Beta Gamma Delta Epsilon Zeta Eta Theta Iota Kappa Lambda Mu Nu Xi Omicron Pi Rho - Sigma Tau Upsilon Phi Chi Psi Omega " +
        "- - - - - - - alpha beta gamma delta epsilon zeta eta theta iota kappa lambda mu nu xi omicron pi rho sigmaf sigma tau upsilon phi chi psi omega"
    val rest = mapOf(
        "ndash" to 0x2013, "mdash" to 0x2014, "hellip" to 0x2026, "lsquo" to 0x2018, "rsquo" to 0x2019, "sbquo" to 0x201A, "ldquo" to 0x201C,
        "rdquo" to 0x201D, "bdquo" to 0x201E, "dagger" to 0x2020, "Dagger" to 0x2021, "bull" to 0x2022, "permil" to 0x2030, "prime" to 0x2032,
        "Prime" to 0x2033, "lsaquo" to 0x2039, "rsaquo" to 0x203A, "euro" to 0x20AC, "trade" to 0x2122, "larr" to 0x2190, "uarr" to 0x2191,
        "rarr" to 0x2192, "darr" to 0x2193, "harr" to 0x2194, "minus" to 0x2212, "infin" to 0x221E, "asymp" to 0x2248, "ne" to 0x2260,
        "le" to 0x2264, "ge" to 0x2265, "radic" to 0x221A, "sum" to 0x2211, "part" to 0x2202, "OElig" to 0x152, "oelig" to 0x153,
        "Scaron" to 0x160, "scaron" to 0x161, "Yuml" to 0x178, "fnof" to 0x192, "circ" to 0x2C6, "tilde" to 0x2DC, "ensp" to 0x2002,
        "emsp" to 0x2003, "thinsp" to 0x2009, "zwnj" to 0x200C, "zwj" to 0x200D, "lrm" to 0x200E, "rlm" to 0x200F, "inodot" to 0x131,
        "Idot" to 0x130, "scedil" to 0x15F, "Scedil" to 0x15E, "gbreve" to 0x11F, "Gbreve" to 0x11E,
    )
    (range(0xA0, latin) + range(0x391, greek) + rest.map { it.key to it.value.toChar().toString() }).toMap()
}
