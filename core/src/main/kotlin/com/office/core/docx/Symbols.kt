package com.office.core.docx

/** Characters of the picture fonts that Word comes with, as the signs everybody else has for them. */
object Symbols {
    private val WINGDINGS = mapOf(
        0x20 to " ", 0x21 to "✏", 0x22 to "✂", 0x23 to "✁", 0x24 to "👓", 0x25 to "🔔", 0x26 to "📖", 0x27 to "🕯", 0x28 to "☎", 0x29 to "✆", 0x2A to "✉", 0x2B to "✉", 0x2C to "📪", 0x2D to "📫",
        0x2E to "📬", 0x2F to "📭", 0x30 to "📁", 0x31 to "📂", 0x32 to "📄", 0x33 to "📃", 0x34 to "📑", 0x36 to "⌛", 0x37 to "⌨", 0x38 to "🖱", 0x3A to "💻", 0x3C to "💾", 0x3E to "✇", 0x3F to "✍",
        0x40 to "✍", 0x41 to "✌", 0x42 to "👌", 0x43 to "👍", 0x44 to "👎", 0x45 to "☜", 0x46 to "☞", 0x47 to "☝", 0x48 to "☟", 0x49 to "✋", 0x4A to "☺", 0x4B to "😐", 0x4C to "☹", 0x4D to "💣",
        0x4E to "☠", 0x4F to "⚐", 0x50 to "⚑", 0x51 to "✈", 0x52 to "☼", 0x53 to "💧", 0x54 to "❄", 0x55 to "✝", 0x56 to "✞", 0x57 to "✟", 0x58 to "✠", 0x59 to "✡", 0x5A to "☪", 0x5B to "☯",
        0x5C to "ॐ", 0x5D to "☸", 0x5E to "♈", 0x5F to "♉", 0x60 to "♊", 0x61 to "♋", 0x62 to "♌", 0x63 to "♍", 0x64 to "♎", 0x65 to "♏", 0x66 to "♐", 0x67 to "♑", 0x68 to "♒", 0x69 to "♓",
        0x6A to "&", 0x6B to "&", 0x6C to "●", 0x6D to "❍", 0x6E to "■", 0x6F to "□", 0x70 to "❐", 0x71 to "❑", 0x72 to "❒", 0x73 to "⬧", 0x74 to "⧫", 0x75 to "◆", 0x76 to "❖", 0x77 to "⬥", 0x78 to "⌧",
        0x79 to "⍓", 0x7A to "⌘", 0x7B to "❀", 0x7C to "✿", 0x7D to "❝", 0x7E to "❞", 0x80 to "⓪", 0x81 to "①", 0x82 to "②", 0x83 to "③", 0x84 to "④", 0x85 to "⑤", 0x86 to "⑥", 0x87 to "⑦", 0x88 to "⑧",
        0x89 to "⑨", 0x8A to "⑩", 0x8B to "⓿", 0x8C to "❶", 0x8D to "❷", 0x8E to "❸", 0x8F to "❹", 0x90 to "❺", 0x91 to "❻", 0x92 to "❼", 0x93 to "❽", 0x94 to "❾", 0x95 to "❿", 0x9E to "·", 0x9F to "•",
        0xA0 to "▪", 0xA1 to "○", 0xA2 to "⭕", 0xA4 to "◉", 0xA5 to "◎", 0xA7 to "▪", 0xA8 to "◻", 0xAA to "✦", 0xAB to "★", 0xAC to "✶", 0xAD to "✴", 0xAE to "✹", 0xAF to "✵", 0xB1 to "⌖", 0xB2 to "⟡",
        0xB3 to "⌑", 0xB5 to "✪", 0xB6 to "✰", 0xB7 to "🕐", 0xB8 to "🕑", 0xB9 to "🕒", 0xBA to "🕓", 0xBB to "🕔", 0xBC to "🕕", 0xBD to "🕖", 0xBE to "🕗", 0xBF to "🕘", 0xC0 to "🕙", 0xC1 to "🕚", 0xC2 to "🕛",
        0xD5 to "⌫", 0xD6 to "⌦", 0xD8 to "➢", 0xDC to "➲", 0xDF to "←", 0xE0 to "→", 0xE1 to "↑", 0xE2 to "↓", 0xE3 to "↖", 0xE4 to "↗", 0xE5 to "↙", 0xE6 to "↘", 0xE7 to "⬅", 0xE8 to "➔", 0xE9 to "⬆",
        0xEA to "⬇", 0xEB to "⬉", 0xEC to "⬈", 0xED to "⬋", 0xEE to "⬊", 0xEF to "⇦", 0xF0 to "⇨", 0xF1 to "⇧", 0xF2 to "⇩", 0xF3 to "⇔", 0xF4 to "⇕", 0xF9 to "▭", 0xFA to "▫", 0xFB to "✗", 0xFC to "✓",
        0xFD to "☒", 0xFE to "☑",
    )
    private val WINGDINGS2 = mapOf(
        0x4F to "✗", 0x50 to "✓", 0x51 to "☒", 0x52 to "☑", 0x53 to "☒", 0x54 to "☒", 0x97 to "●", 0x98 to "•", 0xA2 to "■", 0xA3 to "□",
    )
    private val WINGDINGS3 = mapOf(0x66 to "🡐", 0x67 to "→", 0x68 to "↑", 0x69 to "↓", 0x75 to "▶", 0x74 to "◀", 0x7D to "▶", 0x84 to "▲", 0x85 to "▼")
    private val SYMBOL = mapOf(
        0x22 to "∀", 0x24 to "∃", 0x27 to "∋", 0x2A to "∗", 0x2D to "−", 0x40 to "≅", 0x5C to "∴", 0x5E to "⊥", 0x7E to "∼",
        0xA2 to "′", 0xA3 to "≤", 0xA5 to "∞", 0xA7 to "♣", 0xA8 to "♦", 0xA9 to "♥", 0xAA to "♠", 0xAB to "↔", 0xAC to "←", 0xAD to "↑", 0xAE to "→", 0xAF to "↓",
        0xB0 to "°", 0xB1 to "±", 0xB2 to "″", 0xB3 to "≥", 0xB4 to "×", 0xB5 to "∝", 0xB6 to "∂", 0xB7 to "•", 0xB8 to "÷", 0xB9 to "≠", 0xBA to "≡", 0xBB to "≈", 0xBC to "…",
        0xC5 to "⊕", 0xC4 to "⊗", 0xC6 to "∅", 0xC7 to "∩", 0xC8 to "∪", 0xC9 to "⊃", 0xCA to "⊇", 0xCC to "⊂", 0xCD to "⊆", 0xCE to "∈", 0xCF to "∉",
        0xD0 to "∠", 0xD1 to "∇", 0xD5 to "∏", 0xD6 to "√", 0xD7 to "⋅", 0xD8 to "¬", 0xD9 to "∧", 0xDA to "∨", 0xDB to "⇔", 0xDC to "⇐", 0xDD to "⇑", 0xDE to "⇒", 0xDF to "⇓",
        0xE5 to "∑", 0xF2 to "∫",
    )
    private const val GREEK_CAPITALS = "ΑΒΧΔΕΦΓΗΙϑΚΛΜΝΟΠΘΡΣΤΥςΩΞΨΖ"
    private val WEBDINGS = mapOf(
        0x25 to "🏆", 0x33 to "◀", 0x34 to "▶", 0x35 to "▲", 0x36 to "▼", 0x37 to "⏪", 0x38 to "⏩", 0x39 to "⏮", 0x3A to "⏭", 0x3B to "⏸", 0x3C to "■", 0x3D to "●", 0x48 to "🏠", 0x4C to "🔍",
        0x4E to "👁", 0x4F to "👂", 0x58 to "🔈", 0x59 to "♥", 0x61 to "✔", 0x62 to "🚲", 0x63 to "□", 0x65 to "🎁", 0x67 to "■", 0x68 to "🚑", 0x69 to "ℹ", 0x6A to "✈", 0x6E to "●", 0x72 to "✖", 0x73 to "?",
        0x7E to "🔔", 0x80 to "👤", 0x81 to "👥", 0x97 to "☀", 0xB4 to "👪", 0xC8 to "📞", 0xCA to "📞",
    )

    /** The signs of Zapf Dingbats that are not in the order Unicode has them in. */
    private val DINGBATS = mapOf(
        0x20 to " ", 0x25 to "☎", 0x2A to "☛", 0x2B to "☞", 0x48 to "★", 0x6C to "●", 0x6E to "■", 0x73 to "▲", 0x74 to "▼", 0x75 to "◆", 0x77 to "◗", 0xA8 to "♣", 0xA9 to "♦", 0xAA to "♥", 0xAB to "♠",
        0xAC to "①", 0xAD to "②", 0xAE to "③", 0xAF to "④", 0xB0 to "⑤", 0xB1 to "⑥", 0xB2 to "⑦", 0xB3 to "⑧", 0xB4 to "⑨", 0xB5 to "⑩", 0xD5 to "→", 0xD6 to "↔", 0xD7 to "↕",
    )
    private const val GREEK_SMALL = "αβχδεφγηιϕκλμνοπθρστυϖωξψζ"

    /** The character [char] (hexadecimal) of [font] as ordinary text; a box when nobody knows it. */
    fun show(font: String?, char: String?): String {
        val code = char?.toIntOrNull(16) ?: return "□"
        val low = if (code in 0xF000..0xF0FF) code - 0xF000 else code
        val name = font.orEmpty().lowercase()
        val sign = when {
            name == "wingdings" -> WINGDINGS[low]
            name == "wingdings 2" -> WINGDINGS2[low]
            name == "wingdings 3" -> WINGDINGS3[low]
            "webdings" in name -> WEBDINGS[low]
            "sorts" in name || "dingbats" in name -> DINGBATS[low] ?: when (low) {
                in 0x21..0x7E -> (0x2700 + low - 0x20).toChar().toString()
                in 0xA1..0xFE -> (0x2700 + low - 0x40).toChar().toString().takeIf { low != 0xF0 }
                else -> null
            }
            name == "symbol" -> SYMBOL[low] ?: when (low) {
                in 0x41..0x5A -> GREEK_CAPITALS[low - 0x41].toString()
                in 0x61..0x7A -> GREEK_SMALL[low - 0x61].toString()
                in 0x20..0x7E -> low.toChar().toString()
                else -> null
            }
            else -> null
        }
        return sign ?: if (code in 0xE000..0xF8FF || !Character.isDefined(code) || code < 0x20) "□" else String(Character.toChars(code))
    }

    /** A font whose letters are pictures. */
    fun isFont(name: String?): Boolean = name != null && name.lowercase().let { "wingdings" in it || "webdings" in it || it == "symbol" || "monotype sorts" in it || "zapfdingbats" in it || "zapf dingbats" in it }

    /** [text] in letters that every font has: those of a picture [font], and the ones that stand in the place where such fonts have theirs. */
    fun plain(text: String, font: String?, symbols: String? = null): String {
        val own = isFont(font)
        if (!own && text.none { it in PLACE }) return text
        val out = StringBuilder(text.length)
        for (c in text) out.append(
            when {
                c in PLACE -> show(if (own) font else symbols?.takeIf(::isFont) ?: "Wingdings", "%X".format(c.code))
                own && c.code in 0x21..0xFF -> show(font, "%X".format(c.code))
                else -> c
            },
        )
        return out.toString()
    }

    private val PLACE = '\uF020'..'\uF0FF'
}
