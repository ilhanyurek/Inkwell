package com.office.core.formula

import java.util.Locale

/** What functions are called in other places than in our own formulas: in Turkish, and inside Excel files. */
object FunctionNames {

    /** English → Turkish, as in the Turkish version of Excel. */
    val TURKISH: Map<String, String> = linkedMapOf(
        "SUM" to "TOPLA", "AVERAGE" to "ORTALAMA", "MIN" to "MİN", "MAX" to "MAK", "PRODUCT" to "ÇARPIM",
        "COUNT" to "BAĞ_DEĞ_SAY", "COUNTA" to "BAĞ_DEĞ_DOLU_SAY", "COUNTBLANK" to "BOŞLUKSAY",
        "IF" to "EĞER", "IFERROR" to "EĞERHATA", "IFNA" to "EĞERYOKSA", "IFS" to "ÇOKEĞER", "SWITCH" to "İLKEŞLEŞEN", "CHOOSE" to "ELEMAN",
        "AND" to "VE", "OR" to "YADA", "XOR" to "ÖZELVEYA", "NOT" to "DEĞİL",
        "ROUND" to "YUVARLA", "ROUNDUP" to "YUKARIYUVARLA", "ROUNDDOWN" to "AŞAĞIYUVARLA", "MROUND" to "KYUVARLA",
        "CEILING" to "TAVANAYUVARLA", "CEILING.MATH" to "TAVANAYUVARLA.MATEMATİK", "FLOOR" to "TABANAYUVARLA", "FLOOR.MATH" to "TABANAYUVARLA.MATEMATİK",
        "TRUNC" to "NSAT", "INT" to "TAMSAYI", "EVEN" to "ÇİFT", "ODD" to "TEK", "ABS" to "MUTLAK", "SIGN" to "İŞARET",
        "SQRT" to "KAREKÖK", "POWER" to "KUVVET", "EXP" to "ÜS", "MOD" to "MOD", "QUOTIENT" to "BÖLÜM", "GCD" to "OBEB", "LCM" to "OKEK",
        "RADIANS" to "RADYAN", "DEGREES" to "DERECE", "SIN" to "SİN", "ASIN" to "ASİN", "SINH" to "SİNH",
        "RAND" to "S_SAYI_ÜRET", "RANDBETWEEN" to "RASTGELEARADA", "FACT" to "ÇARPINIM", "COMBIN" to "KOMBİNASYON", "PERMUT" to "PERMÜTASYON",
        "SUMPRODUCT" to "TOPLA.ÇARPIM", "SUMSQ" to "TOPKARE", "SUBTOTAL" to "ALTTOPLAM", "AGGREGATE" to "TOPLAMA",
        "SUMIF" to "ETOPLA", "SUMIFS" to "ÇOKETOPLA", "COUNTIF" to "EĞERSAY", "COUNTIFS" to "ÇOKEĞERSAY",
        "AVERAGEIF" to "EĞERORTALAMA", "AVERAGEIFS" to "ÇOKEĞERORTALAMA", "MINIFS" to "ÇOKEĞERMİN", "MAXIFS" to "ÇOKEĞERMAK",
        "AVERAGEA" to "ORTALAMAA", "MEDIAN" to "ORTANCA", "MODE" to "ENÇOK_OLAN", "MODE.SNGL" to "ENÇOK_OLAN.TEK", "LARGE" to "BÜYÜK", "SMALL" to "KÜÇÜK",
        "RANK.EQ" to "RANK.EŞİT", "RANK.AVG" to "RANK.ORT", "STDEV" to "STDSAPMA", "STDEV.S" to "STDSAPMA.S", "STDEV.P" to "STDSAPMA.P", "STDEVP" to "STDSAPMAS",
        "VARP" to "VARS", "PERCENTILE" to "YÜZDEBİRLİK", "PERCENTILE.INC" to "YÜZDEBİRLİK.DHL", "QUARTILE" to "DÖRTTEBİRLİK", "QUARTILE.INC" to "DÖRTTEBİRLİK.DHL",
        "GEOMEAN" to "GEOORT", "HARMEAN" to "HARORT", "CORREL" to "KORELASYON", "SLOPE" to "EĞİM", "INTERCEPT" to "KESMENOKTASI",
        "FORECAST" to "TAHMİN", "FORECAST.LINEAR" to "TAHMİN.DOĞRUSAL", "RSQ" to "RKARE",
        "CONCAT" to "ARALIKBİRLEŞTİR", "CONCATENATE" to "BİRLEŞTİR", "TEXTJOIN" to "METİNBİRLEŞTİR", "LEN" to "UZUNLUK",
        "UPPER" to "BÜYÜKHARF", "LOWER" to "KÜÇÜKHARF", "PROPER" to "YAZIM.DÜZENİ", "TRIM" to "KIRP", "CLEAN" to "TEMİZ",
        "LEFT" to "SOLDAN", "RIGHT" to "SAĞDAN", "MID" to "PARÇAAL", "FIND" to "BUL", "SEARCH" to "MBUL", "SUBSTITUTE" to "YERİNEKOY", "REPLACE" to "DEĞİŞTİR",
        "REPT" to "YİNELE", "EXACT" to "ÖZDEŞ", "TEXT" to "METNEÇEVİR", "VALUE" to "SAYIYAÇEVİR", "NUMBERVALUE" to "SAYIDEĞERİ", "FIXED" to "SAYIDÜZENLE",
        "CHAR" to "DAMGA", "CODE" to "KOD", "UNICHAR" to "UNICODEKARAKTERİ", "UNICODE" to "UNICODE", "T" to "M", "N" to "S",
        "VLOOKUP" to "DÜŞEYARA", "HLOOKUP" to "YATAYARA", "LOOKUP" to "ARA", "XLOOKUP" to "ÇAPRAZARA", "MATCH" to "KAÇINCI", "XMATCH" to "ÇAPRAZEŞLEŞTİR",
        "INDEX" to "İNDİS", "OFFSET" to "KAYDIR", "INDIRECT" to "DOLAYLI", "ROW" to "SATIR", "ROWS" to "SATIRSAY", "COLUMN" to "SÜTUN", "COLUMNS" to "SÜTUNSAY",
        "ADDRESS" to "ADRES", "TRANSPOSE" to "DEVRİK_DÖNÜŞÜM", "HYPERLINK" to "KÖPRÜ",
        "SORT" to "SIRALA", "SORTBY" to "SIRALAÖLÇÜT", "UNIQUE" to "BENZERSİZ", "FILTER" to "FİLTRE", "SEQUENCE" to "SIRALI", "FREQUENCY" to "SIKLIK", "MMULT" to "DÇARP",
        "TODAY" to "BUGÜN", "NOW" to "ŞİMDİ", "DATE" to "TARİH", "TIME" to "ZAMAN", "DATEVALUE" to "TARİHSAYISI", "TIMEVALUE" to "ZAMANSAYISI",
        "YEAR" to "YIL", "MONTH" to "AY", "DAY" to "GÜN", "HOUR" to "SAAT", "MINUTE" to "DAKİKA", "SECOND" to "SANİYE",
        "WEEKDAY" to "HAFTANINGÜNÜ", "WEEKNUM" to "HAFTASAY", "ISOWEEKNUM" to "ISOHAFTASAY", "DATEDIF" to "ETARİHLİ", "DAYS" to "GÜNSAY", "DAYS360" to "GÜN360",
        "EDATE" to "SERİTARİH", "EOMONTH" to "SERİAY", "WORKDAY" to "İŞGÜNÜ", "NETWORKDAYS" to "TAMİŞGÜNÜ", "YEARFRAC" to "YILORAN",
        "ISBLANK" to "EBOŞSA", "ISNUMBER" to "ESAYIYSA", "ISTEXT" to "EMETİNSE", "ISNONTEXT" to "EMETİNDEĞİLSE", "ISLOGICAL" to "EMANTIKSALSA",
        "ISERROR" to "EHATALIYSA", "ISERR" to "EHATA", "ISNA" to "EYOKSA", "ISEVEN" to "ÇİFTMİ", "ISODD" to "TEKMİ", "ISREF" to "EREFSE", "ISFORMULA" to "EFORMÜLSE",
        "NA" to "YOKSAY", "TYPE" to "TÜR", "ERROR.TYPE" to "HATA.TİPİ",
        "PMT" to "DEVRESEL_ÖDEME", "PV" to "BD", "FV" to "GD", "NPER" to "TAKSİT_SAYISI", "RATE" to "FAİZ_ORANI", "IPMT" to "FAİZTUTARI", "PPMT" to "ANA_PARA_ÖDEMESİ",
        "NPV" to "NBD", "IRR" to "İÇ_VERİM_ORANI", "SLN" to "DA",
    )

    internal val OLD_TURKISH = mapOf("MAKS" to "MAX", "VEYA" to "OR")

    /** Functions younger than Excel 2007. In the file their name needs a prefix, or Excel shows `#NAME?`. */
    private val PREFIXED: Map<String, String> = (
        "ACOT ACOTH AGGREGATE ARABIC BASE BETA.DIST BETA.INV BINOM.DIST BINOM.DIST.RANGE BINOM.INV BITAND BITLSHIFT BITOR BITRSHIFT BITXOR " +
            "CEILING.MATH CEILING.PRECISE CHISQ.DIST CHISQ.DIST.RT CHISQ.INV CHISQ.INV.RT CHISQ.TEST COMBINA CONCAT CONFIDENCE.NORM CONFIDENCE.T " +
            "COT COTH COVARIANCE.P COVARIANCE.S CSC CSCH DAYS DECIMAL ERF.PRECISE ERFC.PRECISE EXPON.DIST F.DIST F.DIST.RT F.INV F.INV.RT F.TEST " +
            "FIELDVALUE FILTERXML FLOOR.MATH FLOOR.PRECISE FORECAST.ETS FORECAST.ETS.CONFINT FORECAST.ETS.SEASONALITY FORECAST.ETS.STAT " +
            "FORECAST.LINEAR FORMULATEXT GAMMA GAMMA.DIST GAMMA.INV GAMMALN.PRECISE GAUSS HYPGEOM.DIST IFNA IFS IMCOSH IMCOT IMCSC IMCSCH IMSEC " +
            "IMSECH IMSINH IMTAN ISFORMULA ISOMITTED ISOWEEKNUM LET LAMBDA LOGNORM.DIST LOGNORM.INV MAXIFS MINIFS MODE.MULT MODE.SNGL MUNIT " +
            "NEGBINOM.DIST NORM.DIST NORM.INV NORM.S.DIST NORM.S.INV NUMBERVALUE PDURATION PERCENTILE.EXC PERCENTILE.INC PERCENTRANK.EXC " +
            "PERCENTRANK.INC PERMUTATIONA PHI POISSON.DIST QUARTILE.EXC QUARTILE.INC RANDARRAY RANK.AVG RANK.EQ RRI SEC SECH SEQUENCE SHEET SHEETS " +
            "SKEW.P SORTBY STDEV.P STDEV.S SWITCH T.DIST T.DIST.2T T.DIST.RT T.INV T.INV.2T T.TEST TEXTJOIN UNICHAR UNICODE UNIQUE VAR.P VAR.S " +
            "WEBSERVICE WEIBULL.DIST XLOOKUP XMATCH XOR Z.TEST TEXTBEFORE TEXTAFTER TEXTSPLIT VSTACK HSTACK TOROW TOCOL WRAPROWS WRAPCOLS TAKE DROP " +
            "CHOOSEROWS CHOOSECOLS EXPAND ANCHORARRAY MAP REDUCE SCAN BYROW BYCOL MAKEARRAY VALUETOTEXT ARRAYTOTEXT GROUPBY PIVOTBY"
        ).split(' ').associateWith { "_xlfn.$it" } + mapOf("FILTER" to "_xlfn._xlws.FILTER", "SORT" to "_xlfn._xlws.SORT")

    private fun mapNames(formula: String, change: (String) -> String): String {
        val tokens = try {
            FormulaLexer.tokens(formula)
        } catch (_: FormulaSyntaxException) {
            return formula
        }
        return buildString(formula.length + 16) {
            tokens.forEachIndexed { i, t ->
                val call = t.kind == Kind.NAME && tokens.getOrNull(i + 1)?.let { it.kind == Kind.OP && it.text == "(" } == true
                append(if (call) change(t.text) else t.text)
            }
        }
    }

    /**
     * The formula as it has to be in an Excel file: English names, prefixes for the younger functions and commas between
     * arguments, also when the file was made by a version of the app that stored formulas as they were typed.
     */
    fun toFile(formula: String): String {
        val tokens = try {
            FormulaLexer.tokens(formula)
        } catch (_: FormulaSyntaxException) {
            return formula
        }
        var braces = 0
        return buildString(formula.length + 16) {
            tokens.forEachIndexed { i, t ->
                val open = tokens.getOrNull(i + 1)?.let { it.kind == Kind.OP && it.text == "(" } == true
                if (t.kind == Kind.OP && t.text == "{") braces++
                if (t.kind == Kind.OP && t.text == "}") braces--
                append(
                    when {
                        t.kind == Kind.NAME && open -> fileName(t.text)
                        t.kind == Kind.NAME && t.text.equals("DOĞRU", ignoreCase = true) -> "TRUE"
                        t.kind == Kind.NAME && t.text.uppercase(Locale.ROOT) == "YANLIŞ" -> "FALSE"
                        t.kind == Kind.OP && t.text == ";" && braces == 0 -> ","
                        else -> t.text
                    },
                )
            }
        }
    }

    private fun fileName(name: String): String {
        val upper = name.uppercase(Locale.ROOT)
        val own = FormulaEngine.ALIASES[FormulaEngine.key(upper)]
        return if (upper.startsWith("_XL")) name else PREFIXED[upper] ?: PREFIXED[own] ?: own ?: name
    }

    /** The formula as it is shown: without the prefixes that only mean something in the file. */
    internal fun plain(formula: String): String =
        if (!formula.contains("_xl", ignoreCase = true)) formula
        else mapNames(formula) { name -> FormulaParser.functionName(name).takeIf { it in PREFIXED } ?: name }

    /**
     * A formula as people write it in their language: `=IF(A1>0.5,1,0)` becomes `=EĞER(A1>0,5;1;0)` in Turkish. Where
     * the comma is used for decimals, a semicolon separates arguments.
     */
    fun localized(formula: String, locale: Locale): String {
        val shown = plain(formula)
        val comma = decimalComma(locale)
        val turkish = locale.language == "tr"
        if (!comma && !turkish) return shown
        val tokens = try {
            FormulaLexer.tokens(shown)
        } catch (_: FormulaSyntaxException) {
            return shown
        }
        var braces = 0
        return buildString(shown.length + 16) {
            tokens.forEachIndexed { i, t ->
                val next = tokens.getOrNull(i + 1)
                if (t.kind == Kind.OP && t.text == "{") braces++
                if (t.kind == Kind.OP && t.text == "}") braces--
                append(
                    when {
                        turkish && t.kind == Kind.NAME && next?.kind == Kind.OP && next.text == "(" -> TURKISH[t.text.uppercase(Locale.ROOT)] ?: t.text
                        turkish && t.kind == Kind.NAME && t.text.equals("TRUE", ignoreCase = true) -> "DOĞRU"
                        turkish && t.kind == Kind.NAME && t.text.equals("FALSE", ignoreCase = true) -> "YANLIŞ"
                        comma && t.kind == Kind.NUMBER && braces == 0 -> t.text.replace('.', ',')
                        comma && t.kind == Kind.OP && t.text == "," && braces == 0 -> ";"
                        else -> t.text
                    },
                )
            }
        }
    }

    fun decimalComma(locale: Locale): Boolean = java.text.DecimalFormatSymbols.getInstance(locale).decimalSeparator == ','

    /**
     * What was typed as the formula that is stored: English function names, commas between arguments and points in
     * numbers, whatever the language. A closing bracket that was forgotten at the end is added.
     */
    fun normalized(typed: String, locale: Locale): String {
        val formula = typed.trim().replace('\u00a0', ' ')
        val comma = decimalComma(locale)
        val tokens = try {
            FormulaLexer.tokens(formula)
        } catch (_: FormulaSyntaxException) {
            // Most likely the last quote is missing.
            if (formula.count { it == '"' } % 2 == 1) return normalized("$formula\"", locale)
            return formula
        }
        // With semicolons between the arguments, a comma between digits can only be a decimal comma.
        var level = 0
        var braces = 0
        val semicolons = tokens.any { t ->
            if (t.kind == Kind.OP) when (t.text) { "{" -> braces++; "}" -> braces-- }
            t.kind == Kind.OP && t.text == ";" && braces == 0
        }
        braces = 0
        val sb = StringBuilder(formula.length + 8)
        var i = 0
        while (i < tokens.size) {
            val t = tokens[i]
            val next = tokens.getOrNull(i + 1)
            val after = tokens.getOrNull(i + 2)
            if (t.kind == Kind.OP) when (t.text) { "(" -> level++; ")" -> level--; "{" -> braces++; "}" -> braces-- }
            when {
                t.kind == Kind.NUMBER && comma && (semicolons || level == 0) && braces == 0 && next?.kind == Kind.OP && next.text == "," &&
                    after?.kind == Kind.NUMBER && t.text.all { it.isDigit() } && after.text[0].isDigit() && !after.text.contains('.') -> {
                    sb.append(t.text).append('.').append(after.text)
                    i += 2
                }
                t.kind == Kind.OP && t.text == ";" && braces == 0 -> sb.append(',')
                t.kind == Kind.NAME && next?.kind == Kind.OP && next.text == "(" -> {
                    val upper = t.text.uppercase(Locale.ROOT)
                    // In Turkish "indis" has a capital İ, which the plain rules for capitals do not give.
                    sb.append(FormulaEngine.ALIASES[FormulaEngine.key(upper)] ?: if (Functions.all.containsKey(upper) || upper in PREFIXED) upper else t.text)
                }
                t.kind == Kind.NAME && t.text.uppercase(Locale.ROOT).let { it == "DOĞRU" || it == "TRUE" } -> sb.append("TRUE")
                t.kind == Kind.NAME && t.text.uppercase(Locale.ROOT).let { it == "YANLIŞ" || it == "FALSE" } -> sb.append("FALSE")
                t.kind == Kind.NAME && RefPart.parse(t.text) != null -> sb.append(t.text.uppercase(Locale.ROOT))
                else -> sb.append(t.text)
            }
            i++
        }
        if (level > 0) {
            val closed = sb.toString().trimEnd() + ")".repeat(level)
            if (FormulaParser.isValid(closed.removePrefix("="))) return closed
        }
        return sb.toString()
    }
}
