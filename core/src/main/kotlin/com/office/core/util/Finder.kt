package com.office.core.util

import java.text.Normalizer
import java.util.Locale

/** Searching as people type: neither capitals nor accents matter, and the words may stand in any order. */
object Finder {

    private val MARKS = Regex("[\\u0300-\\u036f]+")
    private val SPACE = Regex("\\s+")

    /** Letters that no accent can be taken off. */
    private val LETTERS = mapOf('ı' to "i", 'ł' to "l", 'ø' to "o", 'đ' to "d", 'ß' to "ss", 'æ' to "ae", 'œ' to "oe")

    /** [text] in small letters without accents. */
    fun plain(text: String): String {
        val small = text.lowercase(Locale.ROOT)
        if (small.all { it.code < 0x80 }) return small
        val bare = MARKS.replace(Normalizer.normalize(small, Normalizer.Form.NFD), "")
        return if (bare.none { it in LETTERS }) bare else buildString { for (c in bare) append(LETTERS[c] ?: c) }
    }

    /** A search for [query]: tells for each text whether all words of the query are in it. An empty query finds everything. */
    fun search(query: String): (String) -> Boolean {
        val words = plain(query).split(SPACE).filter { it.isNotEmpty() }
        return { text -> words.isEmpty() || plain(text).let { t -> words.all { it in t } } }
    }
}
