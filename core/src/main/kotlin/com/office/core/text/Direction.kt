package com.office.core.text

/** Which way text runs. */
object Direction {
    /** Whether the first letter of [text] belongs to a script that is written from right to left. */
    fun isRtl(text: String): Boolean {
        var i = 0
        while (i < text.length) {
            val c = text.codePointAt(i)
            when (Character.getDirectionality(c)) {
                Character.DIRECTIONALITY_LEFT_TO_RIGHT -> return false
                Character.DIRECTIONALITY_RIGHT_TO_LEFT, Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC -> return true
            }
            i += Character.charCount(c)
        }
        return false
    }

    /** Whether Word treats [text] as a complex script: Hebrew, Arabic, the scripts of India, Thai and others. */
    fun isComplex(text: String): Boolean = text.any { it in '\u0590'..'\u109F' || it in '\u1780'..'\u17FF' || it in '\uFB1D'..'\uFDFF' || it in '\uFE70'..'\uFEFC' }
}
