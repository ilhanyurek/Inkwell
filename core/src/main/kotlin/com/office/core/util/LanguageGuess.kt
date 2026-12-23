package com.office.core.util

import java.lang.Character.UnicodeScript

/** Guesses the language a text is written in, so that it can be read aloud with the right voice. */
object LanguageGuess {

    /** The language as a two or three letter code, or null when the text says too little. */
    fun of(text: String): String? {
        val scripts = HashMap<UnicodeScript, Int>()
        var letters = 0
        var i = 0
        while (i < text.length && letters < MANY) {
            val c = text.codePointAt(i)
            i += Character.charCount(c)
            if (!Character.isLetter(c)) continue
            val s = UnicodeScript.of(c)
            if (s == UnicodeScript.COMMON || s == UnicodeScript.INHERITED) continue
            scripts.merge(s, 1, Int::plus)
            letters++
        }
        if (letters == 0) return null
        // Japanese is Chinese signs with some of its own between them.
        val kana = (scripts[UnicodeScript.HIRAGANA] ?: 0) + (scripts[UnicodeScript.KATAKANA] ?: 0)
        val han = scripts[UnicodeScript.HAN] ?: 0
        if (kana + han > letters / 2) return if (kana * 12 > han) "ja" else "zh"
        val (script, n) = scripts.maxBy { it.value }
        if (n * 2 <= letters) return null
        fun has(signs: String) = text.any { it in signs }
        return when (script) {
            UnicodeScript.LATIN -> latin(text)
            UnicodeScript.CYRILLIC -> when {
                has("ґєїҐЄЇ") -> "uk"
                has("ўЎ") -> "be"
                has("ђћљњџЂЋЉЊЏ") -> "sr"
                has("ыэЫЭ") -> "ru"
                has("ъЪ") -> "bg"
                else -> "ru"
            }
            UnicodeScript.ARABIC -> when {
                has("ٹڈڑںےہ") -> "ur"
                has("پچژگ") -> "fa"
                else -> "ar"
            }
            UnicodeScript.DEVANAGARI -> if (words(text).any { it in MARATHI }) "mr" else "hi"
            else -> SCRIPTS[script]
        }
    }

    private fun words(text: String): Sequence<String> = WORD.findAll(text).take(MANY / 4).map { it.value.lowercase() }

    /** Languages with the same letters are told apart by their most common words and by letters only they have. */
    private fun latin(text: String): String? {
        val count = IntArray(COMMON.size)
        var all = 0
        for (w in words(text)) {
            all++
            for ((k, l) in COMMON.withIndex()) {
                if (w in l.words) count[k] += 2
                if (w.any { it in l.letters }) count[k] += 2
            }
        }
        val best = count.indices.maxBy { count[it] }
        val second = count.indices.filter { it != best }.maxOf { count[it] }
        // Four signs in all, one in ten words, and clearly more than for any other language.
        if (count[best] < 8 || count[best] * 5 < all || count[best] * 4 < second * 5) return null
        return COMMON[best].code
    }

    private class Language(val code: String, val letters: String, words: String) {
        val words: Set<String> = words.split(' ').toHashSet()
    }

    private const val MANY = 4000
    private val WORD = Regex("[\\p{L}\\p{M}]+")
    private val MARATHI = setOf("आहे", "आणि", "आहेत", "नाही", "मध्ये", "होते", "केले", "किंवा")

    private val COMMON = listOf(
        Language("en", "", "the of and to in is that for it with as was on are be this by from or have an not at which you we their has were"),
        Language("tr", "ğış", "ve bir bu ile için olarak da de olan daha gibi en çok ne veya kadar sonra ancak ise her değil tarafından olduğu göre"),
        Language("de", "ß", "der die und den von zu das mit sich des auf für ist im dem nicht ein eine als auch es an werden aus er hat dass sie nach wird bei einer"),
        Language("fr", "œ", "le la les de et des du un une est que en dans pour qui sur pas par plus au avec ce sont ne se il elle vous nous cette aux"),
        Language("es", "ñ¿", "el la los las de y que en un una por con para es del se no al lo como más su sus pero este esta son"),
        Language("it", "", "il di che e la per un una del in non con della sono da si le dei al come anche più gli nel alla delle questo"),
        Language("pt", "ãõ", "o a os as de e que do da em um uma para com não no na por se dos das mais ao como mas foi são pela pelo"),
        Language("nl", "", "de het een en van in is dat op te zijn met voor niet aan er om ook als dan maar bij of uit naar wordt deze door"),
        Language("sv", "", "och att det som en på är av för med den till inte om ett men var jag så från kan ska eller har de vi"),
        Language("da", "", "og at det som en på er af for med den til ikke om et men var jeg så fra kan skal eller har de vi"),
        Language("nb", "", "og at det som en på er av for med den til ikke om et men var jeg så fra kan skal eller har de vi"),
        Language("fi", "", "ja on ei että se hän oli mutta ovat kun niin kuin tai joka myös sen ole mukaan olla vain sekä"),
        Language("pl", "łżąęśźń", "i w na z do się nie to że jest o jak po od za przez dla są czy przy oraz tym"),
        Language("cs", "řěů", "a v na se je že s z do to o k i ve pro jsou za by ale jako po od nebo při"),
        Language("ro", "ășțşţ", "și de la în a cu pe din că pentru nu este un o care mai sau fi au ce prin sunt"),
        Language("hu", "őű", "a az és hogy nem is egy ez volt de csak meg mint el vagy már van még lehet kell"),
        Language("id", "", "yang dan di itu dengan untuk tidak ini dari dalam akan pada juga saya ke karena ada mereka oleh sebagai adalah atau dapat"),
        Language("vi", "đơưạảấầẩẫậắằẳẵặẹẻẽếềểễệỉịọỏốồổỗộớờởỡợụủứừửữựỳỵỷỹ", "và của là có không một cho trong được với người các những này để đã"),
        Language("sw", "", "ya na wa kwa ni katika za la kuwa cha hii au kama pia yake hiyo watu vya kwamba hivyo ambao"),
        Language("fil", "", "ng sa ang na mga ay at para ito hindi may ni kung si ko mo siya nito kanyang isang"),
    )

    private val SCRIPTS = mapOf(
        UnicodeScript.HANGUL to "ko", UnicodeScript.GREEK to "el", UnicodeScript.HEBREW to "he", UnicodeScript.BENGALI to "bn",
        UnicodeScript.TAMIL to "ta", UnicodeScript.TELUGU to "te", UnicodeScript.THAI to "th", UnicodeScript.GUJARATI to "gu",
        UnicodeScript.GURMUKHI to "pa", UnicodeScript.KANNADA to "kn", UnicodeScript.MALAYALAM to "ml", UnicodeScript.GEORGIAN to "ka",
        UnicodeScript.ARMENIAN to "hy", UnicodeScript.KHMER to "km", UnicodeScript.LAO to "lo", UnicodeScript.MYANMAR to "my",
        UnicodeScript.SINHALA to "si", UnicodeScript.ETHIOPIC to "am",
    )
}
