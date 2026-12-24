package com.office.core.word

/** What the numbers in older Office files stand for in a .docx file. Rich text and Word 97-2003 count alike. */
internal object WordValues {
    private val COLORS = listOf(
        "auto", "000000", "0000FF", "00FFFF", "00FF00", "FF00FF", "FF0000", "FFFF00", "FFFFFF",
        "000080", "008080", "008000", "800080", "800000", "808000", "808080", "C0C0C0",
    )
    private val HIGHLIGHTS = listOf(
        "none", "black", "blue", "cyan", "green", "magenta", "red", "yellow", "white",
        "darkBlue", "darkCyan", "darkGreen", "darkMagenta", "darkRed", "darkYellow", "darkGray", "lightGray",
    )
    private val BORDERS = listOf(
        "nil", "single", "thick", "double", "single", "single", "dotted", "dashed", "dotDash", "dotDotDash", "triple",
        "thinThickSmallGap", "thickThinSmallGap", "thinThickThinSmallGap", "thinThickMediumGap", "thickThinMediumGap", "thinThickThinMediumGap",
        "thinThickLargeGap", "thickThinLargeGap", "thinThickThinLargeGap", "wave", "doubleWave", "dashSmallGap", "dashDotStroked",
        "threeDEmboss", "threeDEngrave", "outset", "inset",
    )
    private val PATTERNS = listOf(
        "clear", "solid", "pct5", "pct10", "pct20", "pct25", "pct30", "pct40", "pct50", "pct60", "pct70", "pct75", "pct80", "pct90",
        "horzStripe", "vertStripe", "reverseDiagStripe", "diagStripe", "horzCross", "diagCross",
        "thinHorzStripe", "thinVertStripe", "thinReverseDiagStripe", "thinDiagStripe", "thinHorzCross", "thinDiagCross",
    )
    /** The finer shades from the number 35 on. */
    private val SHADES = listOf(
        "pct5", "pct10", "pct12", "pct15", "pct20", "pct20", "pct25", "pct30", "pct35", "pct37", "pct40", "pct45", "pct45", "pct50",
        "pct55", "pct60", "pct62", "pct65", "pct70", "pct70", "pct75", "pct80", "pct85", "pct87", "pct90", "pct95", "pct95", "pct95",
    )
    private val NUMBERS = listOf(
        "decimal", "upperRoman", "lowerRoman", "upperLetter", "lowerLetter", "ordinal", "cardinalText", "ordinalText", "hex", "chicago",
        "ideographDigital", "japaneseCounting", "aiueo", "iroha", "decimalFullWidth", "decimalHalfWidth", "japaneseLegal", "japaneseDigitalTenThousand",
        "decimalEnclosedCircle", "decimalFullWidth2", "aiueoFullWidth", "irohaFullWidth", "decimalZero", "bullet", "ganada", "chosung",
        "decimalEnclosedFullstop", "decimalEnclosedParen", "decimalEnclosedCircleChinese", "ideographEnclosedCircle", "ideographTraditional",
        "ideographZodiac", "ideographZodiacTraditional", "taiwaneseCounting", "ideographLegalTraditional", "taiwaneseCountingThousand",
        "taiwaneseDigital", "chineseCounting", "chineseLegalSimplified", "chineseCountingThousand", "decimal", "koreanDigital", "koreanCounting",
        "koreanLegal", "koreanDigital2", "hebrew1", "arabicAlpha", "hebrew2", "arabicAbjad", "hindiVowels", "hindiConsonants", "hindiNumbers",
        "hindiCounting", "thaiLetters", "thaiNumbers", "thaiCounting", "vietnameseCounting", "numberInDash", "russianLower", "russianUpper",
    )
    private val UNDERLINES = mapOf(
        0 to "none", 1 to "single", 2 to "words", 3 to "double", 4 to "dotted", 6 to "thick", 7 to "dash", 9 to "dotDash", 10 to "dotDotDash", 11 to "wave",
        20 to "dottedHeavy", 23 to "dashedHeavy", 25 to "dashDotHeavy", 26 to "dashDotDotHeavy", 27 to "wavyHeavy", 39 to "dashLong", 43 to "wavyDouble", 55 to "dashLongHeavy",
    )
    private val ALIGNMENTS = listOf("left", "center", "right", "both", "distribute", "mediumKashida", "both", "highKashida", "lowKashida", "thaiDistribute")

    fun color(index: Int): String = COLORS.getOrElse(index) { "auto" }
    fun highlight(index: Int): String = HIGHLIGHTS.getOrElse(index) { "none" }
    /** The numbers from 64 on are rows of small pictures around a page. */
    fun border(kind: Int): String = BORDERS.getOrElse(kind) { if (kind == 0xFF) "nil" else "single" }
    fun pattern(kind: Int): String = PATTERNS.getOrNull(kind) ?: SHADES.getOrNull(kind - 35) ?: "clear"
    fun number(format: Int): String = if (format == 0xFF) "none" else NUMBERS.getOrElse(format) { "decimal" }
    fun underline(kind: Int): String = UNDERLINES[kind] ?: "single"
    fun align(kind: Int): String = ALIGNMENTS.getOrElse(kind) { "left" }

    /** The tag of a language, such as "tr-TR", by the number Windows gives it. */
    fun language(id: Int): String? = LANGUAGES[id]

    private val LANGUAGES: Map<Int, String> by lazy {
        """0401ar-SA 0402bg-BG 0403ca-ES 0404zh-TW 0405cs-CZ 0406da-DK 0407de-DE 0408el-GR 0409en-US 040Aes-ES 040Bfi-FI 040Cfr-FR 040Dhe-IL 040Ehu-HU
        040Fis-IS 0410it-IT 0411ja-JP 0412ko-KR 0413nl-NL 0414nb-NO 0415pl-PL 0416pt-BR 0417rm-CH 0418ro-RO 0419ru-RU 041Ahr-HR 041Bsk-SK 041Csq-AL
        041Dsv-SE 041Eth-TH 041Ftr-TR 0420ur-PK 0421id-ID 0422uk-UA 0423be-BY 0424sl-SI 0425et-EE 0426lv-LV 0427lt-LT 0428tg-Cyrl-TJ 0429fa-IR 042Avi-VN
        042Bhy-AM 042Caz-Latn-AZ 042Deu-ES 042Ehsb-DE 042Fmk-MK 0430st-ZA 0432tn-ZA 0434xh-ZA 0435zu-ZA 0436af-ZA 0437ka-GE 0438fo-FO 0439hi-IN 043Amt-MT
        043Bse-NO 043Ems-MY 043Fkk-KZ 0440ky-KG 0441sw-KE 0442tk-TM 0443uz-Latn-UZ 0444tt-RU 0445bn-IN 0446pa-IN 0447gu-IN 0448or-IN 0449ta-IN 044Ate-IN
        044Bkn-IN 044Cml-IN 044Das-IN 044Emr-IN 044Fsa-IN 0450mn-MN 0451bo-CN 0452cy-GB 0453km-KH 0454lo-LA 0455my-MM 0456gl-ES 0457kok-IN 045Bsi-LK
        045Eam-ET 0461ne-NP 0462fy-NL 0463ps-AF 0464fil-PH 0465dv-MV 0468ha-Latn-NG 046Ayo-NG 046Csaf-ZA 046Elb-LU 0470ig-NG 047Ebr-FR 0480ug-CN 0481mi-NZ
        0801ar-IQ 0804zh-CN 0807de-CH 0809en-GB 080Aes-MX 080Cfr-BE 0810it-CH 0812ko-KR 0813nl-BE 0814nn-NO 0816pt-PT 0818ro-MD 0819ru-MD 081Asr-Latn-CS
        081Dsv-FI 0820ur-IN 082Caz-Cyrl-AZ 0843uz-Cyrl-UZ 0845bn-BD 0C01ar-EG 0C04zh-HK 0C07de-AT 0C09en-AU 0C0Aes-ES 0C0Cfr-CA 0C1Asr-Cyrl-CS
        1001ar-LY 1004zh-SG 1007de-LU 1009en-CA 100Aes-GT 100Cfr-CH 101Ahr-BA 1401ar-DZ 1404zh-MO 1407de-LI 1409en-NZ 140Aes-CR 140Cfr-LU 141Abs-Latn-BA
        1801ar-MA 1809en-IE 180Aes-PA 180Cfr-MC 1C01ar-TN 1C09en-ZA 1C0Aes-DO 1C0Cfr-029 2001ar-OM 2009en-JM 200Aes-VE 200Cfr-RE 2401ar-YE 2409en-029 240Aes-CO
        240Cfr-CD 2801ar-SY 2809en-BZ 280Aes-PE 280Cfr-SN 2C01ar-JO 2C09en-TT 2C0Aes-AR 2C0Cfr-CM 3001ar-LB 3009en-ZW 300Aes-EC 300Cfr-CI 3401ar-KW 3409en-PH
        340Aes-CL 340Cfr-ML 3801ar-AE 380Aes-UY 380Cfr-MA 3C01ar-BH 3C0Aes-PY 3C0Cfr-HT 4001ar-QA 4009en-IN 400Aes-BO 4409en-MY 440Aes-SV 4809en-SG 480Aes-HN
        4C0Aes-NI 500Aes-PR 540Aes-US"""
            .trim().split(Regex("\\s+")).associate { it.substring(0, 4).toInt(16) to it.substring(4) }
    }

    /** The English names of the styles that Word knows by a number, as .docx files have them. */
    fun style(number: Int): String? = STYLES.getOrNull(number)?.ifEmpty { null }

    private val STYLES: List<String> by lazy {
        fun numbered(name: String, from: Int, to: Int) = (from..to).map { "$name $it" }
        listOf("Normal") + numbered("heading", 1, 9) + numbered("index", 1, 9) + numbered("toc", 1, 9) + listOf(
            "Normal Indent", "footnote text", "annotation text", "header", "footer", "index heading", "caption", "table of figures",
            "envelope address", "envelope return", "footnote reference", "annotation reference", "line number", "page number", "endnote reference",
            "endnote text", "table of authorities", "macro", "toa heading", "List", "List Bullet", "List Number",
        ) + numbered("List", 2, 5) + numbered("List Bullet", 2, 5) + numbered("List Number", 2, 5) + listOf(
            "Title", "Closing", "Signature", "Default Paragraph Font", "Body Text", "Body Text Indent", "List Continue",
        ) + numbered("List Continue", 2, 5) + listOf(
            "Message Header", "Subtitle", "Salutation", "Date", "Body Text First Indent", "Body Text First Indent 2", "Note Heading", "Body Text 2", "Body Text 3",
            "Body Text Indent 2", "Body Text Indent 3", "Block Text", "Hyperlink", "FollowedHyperlink", "Strong", "Emphasis", "Document Map", "Plain Text",
            "E-mail Signature", "HTML Top of Form", "HTML Bottom of Form", "Normal (Web)", "HTML Acronym", "HTML Address", "HTML Cite", "HTML Code",
            "HTML Definition", "HTML Keyboard", "HTML Preformatted", "HTML Sample", "HTML Typewriter", "HTML Variable", "Normal Table", "annotation subject", "No List",
        )
    }
}
