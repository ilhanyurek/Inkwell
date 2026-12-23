package com.office.core.docx

/** Characters of the picture fonts that Word comes with, as the signs everybody else has for them. */
internal object Symbols {
    private val WINGDINGS = mapOf(
        0x21 to "✏", 0x22 to "✂", 0x28 to "☎", 0x2A to "✉", 0x36 to "⌛", 0x3F to "✍", 0x41 to "✌", 0x43 to "👍", 0x44 to "👎", 0x45 to "☜", 0x46 to "☞",
        0x47 to "☝", 0x48 to "☟", 0x4A to "☺", 0x4B to "😐", 0x4C to "☹", 0x4E to "☠", 0x51 to "✈", 0x52 to "☼", 0x54 to "❄", 0x58 to "✠", 0x59 to "✡",
        0x5A to "☪", 0x5B to "☯", 0x6C to "●", 0x6D to "❍", 0x6E to "■", 0x6F to "□", 0x71 to "❑", 0x72 to "❒", 0x74 to "⧫", 0x75 to "◆", 0x76 to "❖",
        0x77 to "⬥", 0x78 to "⌧", 0x9E to "·", 0x9F to "•", 0xA1 to "○", 0xA4 to "◉", 0xA7 to "▪", 0xA8 to "◻", 0xAB to "★", 0xB6 to "✰",
        0xD8 to "➢", 0xDC to "➲", 0xDF to "←", 0xE0 to "→", 0xE1 to "↑", 0xE2 to "↓", 0xE7 to "⬅", 0xE8 to "➔", 0xE9 to "⬆", 0xEA to "⬇",
        0xEF to "⇦", 0xF0 to "⇨", 0xF1 to "⇧", 0xF2 to "⇩", 0xF3 to "⇔", 0xFB to "✗", 0xFC to "✓", 0xFD to "☒", 0xFE to "☑",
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
}
