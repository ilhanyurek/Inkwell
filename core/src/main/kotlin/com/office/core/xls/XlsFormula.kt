package com.office.core.xls

import com.office.core.formula.RefPart
import com.office.core.formula.SheetNames
import com.office.core.ole.Bin
import com.office.core.sheet.Value

/** What formulas of a workbook refer to by number. */
internal class XlsLinks(
    val biff8: Boolean,
    val charset: java.nio.charset.Charset,
    /** All sheets, also those without cells. */
    val sheets: List<String>,
    /** First and last sheet of each external reference; null for one to another file. */
    val refs: List<IntRange?>,
    val names: List<String>,
    /** Names of functions of add-ins, by external reference. */
    val addIns: List<List<String>>,
)

/** Turns the calculation steps of a formula in an old Excel file back into text. */
internal class XlsFormula(private val links: XlsLinks) {

    /** The formula used something that has no counterpart here, such as cells of another file. */
    class Unreadable(message: String) : Exception(message)

    /** Text and whether it is a single item, which needs no brackets. */
    private val stack = ArrayList<String>()

    /**
     * The text of the steps at [start]..[start]+[length]; what belongs to array constants follows behind them. [row] and
     * [col] are the cell, for formulas shared by several cells.
     */
    fun text(data: ByteArray, start: Int, length: Int, row: Int = 0, col: Int = 0): String {
        val b = Bin(data)
        var p = start
        val end = start + length
        if (end > data.size) throw Unreadable("cut off")
        var extra = end
        stack.clear()
        fun pop() = stack.removeLastOrNull() ?: throw Unreadable("nothing on the stack")
        fun binary(op: String) { val y = pop(); val x = pop(); stack += x + op + y }
        fun call(name: String, n: Int) {
            if (n > stack.size) throw Unreadable("arguments")
            val args = stack.subList(stack.size - n, stack.size)
            val text = args.joinToString(",", "$name(", ")")
            args.clear()
            stack += text
        }
        while (p < end) {
            val id = b.u8(p++)
            val token = if (id and 0x40 != 0) (id or 0x20) and 0x3F else id and 0x3F
            when (token) {
                0x03 -> binary("+")
                0x04 -> binary("-")
                0x05 -> binary("*")
                0x06 -> binary("/")
                0x07 -> binary("^")
                0x08 -> binary("&")
                0x09 -> binary("<")
                0x0A -> binary("<=")
                0x0B -> binary("=")
                0x0C -> binary(">=")
                0x0D -> binary(">")
                0x0E -> binary("<>")
                0x0F -> binary(" ")
                0x10 -> binary(",")
                0x11 -> binary(":")
                0x12 -> stack += "+" + pop()
                0x13 -> stack += "-" + pop()
                0x14 -> stack += pop() + "%"
                0x15 -> stack += "(" + pop() + ")"
                0x16 -> stack += ""
                0x17 -> {
                    val n = b.u8(p++)
                    val s = if (!links.biff8) String(data, p, minOf(n, data.size - p), links.charset).also { p += n }
                    else {
                        val wide = b.u8(p++) and 1 != 0
                        chars(b, p, n, wide).also { p += if (wide) n * 2 else n }
                    }
                    stack += "\"" + s.replace("\"", "\"\"") + "\""
                }
                0x19 -> {
                    val kind = b.u8(p)
                    val n = b.u16(p + 1)
                    p += 3
                    if (kind and 0x04 != 0) p += (n + 1) * 2
                    if (kind and 0x10 != 0) call("SUM", 1)
                }
                0x1C -> stack += XlsReader.ERRORS[b.u8(p++)] ?: throw Unreadable("error value")
                0x1D -> stack += if (b.u8(p++) != 0) "TRUE" else "FALSE"
                0x1E -> { stack += b.u16(p).toString(); p += 2 }
                0x1F -> { stack += Value.raw(b.f64(p)); p += 8 }
                0x20 -> {
                    p += 7
                    val cols = if (links.biff8) b.u8(extra) + 1 else b.u8(extra).let { if (it == 0) 256 else it }
                    val rows = b.u16(extra + 1) + if (links.biff8) 1 else 0
                    extra += 3
                    if (rows.toLong() * cols > 20_000) throw Unreadable("array")
                    stack += (0 until rows).joinToString(";", "{", "}") {
                        (0 until cols).joinToString(",") {
                            val type = b.u8(extra++)
                            when (type) {
                                0x01 -> Value.raw(b.f64(extra)).also { extra += 8 }
                                0x02 -> if (links.biff8) {
                                    val n = b.u16(extra)
                                    val wide = b.u8(extra + 2) and 1 != 0
                                    val s = chars(b, extra + 3, n, wide)
                                    extra += 3 + if (wide) n * 2 else n
                                    "\"" + s.replace("\"", "\"\"") + "\""
                                } else {
                                    val n = b.u8(extra)
                                    val s = String(data, minOf(extra + 1, data.size), minOf(n, maxOf(0, data.size - extra - 1)), links.charset)
                                    extra += 1 + n
                                    "\"" + s.replace("\"", "\"\"") + "\""
                                }
                                0x04 -> (if (b.u8(extra) != 0) "TRUE" else "FALSE").also { extra += 8 }
                                0x10 -> (XlsReader.ERRORS[b.u8(extra)] ?: "#N/A").also { extra += 8 }
                                else -> { extra += 8; "" }
                            }
                        }
                    }
                }
                0x21 -> {
                    val f = FUNCTIONS[b.u16(p)] ?: throw Unreadable("function ${b.u16(p)}")
                    p += 2
                    call(f.first, f.second ?: throw Unreadable("function ${f.first}"))
                }
                0x22 -> {
                    val n = b.u8(p) and 0x7F
                    val index = b.u16(p + 1) and 0x7FFF
                    p += 3
                    if (index == 0xFF) {
                        if (n < 1 || n > stack.size) throw Unreadable("arguments")
                        val name = stack.removeAt(stack.size - n)
                        call(name.removePrefix("_xlfn.").removePrefix("_xlws."), n - 1)
                    } else call((FUNCTIONS[index] ?: throw Unreadable("function $index")).first, n)
                }
                0x23 -> {
                    stack += links.names.getOrNull(b.u16(p) - 1)?.ifEmpty { null } ?: throw Unreadable("name")
                    p += if (links.biff8) 4 else 14
                }
                0x24, 0x2C -> { stack += cell(b, p, token == 0x2C, row, col); p += if (links.biff8) 4 else 3 }
                0x25, 0x2D -> { stack += area(b, p, token == 0x2D, row, col); p += if (links.biff8) 8 else 6 }
                0x26, 0x27, 0x28 -> p += 6
                0x29 -> p += 2
                0x2A -> { stack += REF; p += if (links.biff8) 4 else 3 }
                0x2B -> { stack += REF; p += if (links.biff8) 8 else 6 }
                0x39 -> if (links.biff8) {
                    val at = b.u16(p)
                    val index = b.u16(p + 2)
                    p += 6
                    stack += links.addIns.getOrNull(at)?.getOrNull(index - 1)?.ifEmpty { null }
                        ?: links.refs.getOrNull(at)?.let { links.names.getOrNull(index - 1) } ?: throw Unreadable("name of another file")
                } else {
                    val index = b.u16(p + 10)
                    if (b.i16(p) >= 0) throw Unreadable("name of another file")
                    p += 24
                    stack += links.names.getOrNull(index - 1) ?: throw Unreadable("name")
                }
                0x3A -> { val s = sheets(b, p); p += s.second; stack += s.first + cell(b, p, false, row, col); p += if (links.biff8) 4 else 3 }
                0x3B -> { val s = sheets(b, p); p += s.second; stack += s.first + area(b, p, false, row, col); p += if (links.biff8) 8 else 6 }
                0x3C -> { stack += REF; p += if (links.biff8) 6 else 17 }
                0x3D -> { stack += REF; p += if (links.biff8) 10 else 20 }
                else -> throw Unreadable("step $token")
            }
        }
        return stack.singleOrNull()?.takeIf { it.isNotEmpty() } ?: throw Unreadable("left over")
    }

    private fun chars(b: Bin, at: Int, n: Int, wide: Boolean) = String(CharArray(n) { i -> (if (wide) b.u16(at + i * 2) else b.u8(at + i)).toChar() })

    /** The sheets a reference is about, and how many bytes said so. */
    private fun sheets(b: Bin, p: Int): Pair<String, Int> {
        val range: IntRange?
        val size: Int
        if (links.biff8) {
            range = links.refs.getOrNull(b.u16(p))
            size = 2
        } else {
            // Other files have positive numbers here.
            range = if (b.i16(p) < 0) b.u16(p + 10)..b.u16(p + 12) else null
            size = 14
        }
        if (range == null) throw Unreadable("another file")
        if (range.first == 0xFFFF || range.first == 0xFFFE) return "" to size
        val first = links.sheets.getOrNull(range.first) ?: throw Unreadable("sheet")
        if (range.last == range.first) return SheetNames.prefix(first) to size
        val last = links.sheets.getOrNull(range.last) ?: throw Unreadable("sheet")
        return ("'" + first.replace("'", "''") + ":" + last.replace("'", "''") + "'!") to size
    }

    private fun part(rowBits: Int, colBits: Int, shared: Boolean, row: Int, col: Int): RefPart {
        val flags = if (links.biff8) colBits else rowBits
        val rowRel = flags and 0x8000 != 0
        val colRel = flags and 0x4000 != 0
        var r = if (links.biff8) rowBits else rowBits and 0x3FFF
        var c = colBits and 0xFF
        if (shared) {
            val rows = if (links.biff8) 0x10000 else 0x4000
            if (rowRel) r = Math.floorMod(row + r, rows)
            if (colRel) c = (col + c) and 0xFF
        }
        return RefPart(c, r, !colRel, !rowRel)
    }

    private fun cell(b: Bin, p: Int, shared: Boolean, row: Int, col: Int): String =
        part(b.u16(p), if (links.biff8) b.u16(p + 2) else b.u8(p + 2), shared, row, col).toString()

    private fun area(b: Bin, p: Int, shared: Boolean, row: Int, col: Int): String {
        val from = part(b.u16(p), if (links.biff8) b.u16(p + 4) else b.u8(p + 4), shared, row, col)
        val to = part(b.u16(p + 2), if (links.biff8) b.u16(p + 6) else b.u8(p + 5), shared, row, col)
        // Whole columns and rows reach further in newer files.
        if (from.row == 0 && to.row == (if (links.biff8) 0xFFFF else 0x3FFF)) return from.copy(row = -1).toString() + ":" + to.copy(row = -1)
        if (from.col == 0 && to.col == 0xFF) return from.copy(col = -1).toString() + ":" + to.copy(col = -1)
        return "$from:$to"
    }

    companion object {
        private const val REF = "#REF!"

        /** Functions by number, with the number of arguments where it never changes. */
        private val FUNCTIONS: Map<Int, Pair<String, Int?>> by lazy {
            TABLE.split(' ').associate { it.split(':').let { p -> p[0].toInt() to (p[1] to p.getOrNull(2)?.toInt()) } }
        }

        private const val TABLE = "0:COUNT 1:IF 2:ISNA:1 3:ISERROR:1 4:SUM 5:AVERAGE 6:MIN 7:MAX 8:ROW 9:COLUMN 10:NA:0 11:NPV 12:STDEV 13:DOLLAR 14:FIXED 15:SIN:1 16:COS:1 17:TAN:1 " +
        "18:ATAN:1 19:PI:0 20:SQRT:1 21:EXP:1 22:LN:1 23:LOG10:1 24:ABS:1 25:INT:1 26:SIGN:1 27:ROUND:2 28:LOOKUP 29:INDEX 30:REPT:2 31:MID:3 32:LEN:1 " +
        "33:VALUE:1 34:TRUE:0 35:FALSE:0 36:AND 37:OR 38:NOT:1 39:MOD:2 40:DCOUNT:3 41:DSUM:3 42:DAVERAGE:3 43:DMIN:3 44:DMAX:3 45:DSTDEV:3 46:VAR 47:DVAR:3 " +
        "48:TEXT:2 49:LINEST 50:TREND 51:LOGEST 52:GROWTH 56:PV 57:FV 58:NPER 59:PMT 60:RATE 61:MIRR:3 62:IRR 63:RAND:0 64:MATCH 65:DATE:3 66:TIME:3 67:DAY:1 " +
        "68:MONTH:1 69:YEAR:1 70:WEEKDAY 71:HOUR:1 72:MINUTE:1 73:SECOND:1 74:NOW:0 75:AREAS:1 76:ROWS:1 77:COLUMNS:1 78:OFFSET 82:SEARCH 83:TRANSPOSE:1 " +
        "86:TYPE:1 92:SERIESSUM:4 97:ATAN2:2 98:ASIN:1 99:ACOS:1 100:CHOOSE 101:HLOOKUP 102:VLOOKUP 105:ISREF:1 109:LOG 111:CHAR:1 112:LOWER:1 113:UPPER:1 " +
        "114:PROPER:1 115:LEFT 116:RIGHT 117:EXACT:2 118:TRIM:1 119:REPLACE:4 120:SUBSTITUTE 121:CODE:1 124:FIND 125:CELL 126:ISERR:1 127:ISTEXT:1 " +
        "128:ISNUMBER:1 129:ISBLANK:1 130:T:1 131:N:1 140:DATEVALUE:1 141:TIMEVALUE:1 142:SLN:3 143:SYD:4 144:DDB 148:INDIRECT 162:CLEAN:1 163:MDETERM:1 " +
        "164:MINVERSE:1 165:MMULT:2 167:IPMT 168:PPMT 169:COUNTA 183:PRODUCT 184:FACT:1 189:DPRODUCT:3 190:ISNONTEXT:1 193:STDEVP 194:VARP 195:DSTDEVP:3 " +
        "196:DVARP:3 197:TRUNC 198:ISLOGICAL:1 199:DCOUNTA:3 204:USDOLLAR 205:FINDB 206:SEARCHB 207:REPLACEB:4 208:LEFTB 209:RIGHTB 210:MIDB:3 211:LENB:1 " +
        "212:ROUNDUP:2 213:ROUNDDOWN:2 214:ASC:1 215:DBCS:1 216:RANK 219:ADDRESS 220:DAYS360 221:TODAY:0 222:VDB 227:MEDIAN 228:SUMPRODUCT 229:SINH:1 " +
        "230:COSH:1 231:TANH:1 232:ASINH:1 233:ACOSH:1 234:ATANH:1 235:DGET:3 244:INFO:1 247:DB 252:FREQUENCY:2 261:ERROR.TYPE:1 269:AVEDEV 270:BETADIST " +
        "271:GAMMALN:1 272:BETAINV 273:BINOMDIST:4 274:CHIDIST:2 275:CHIINV:2 276:COMBIN:2 277:CONFIDENCE:3 278:CRITBINOM:3 279:EVEN:1 280:EXPONDIST:3 " +
        "281:FDIST:3 282:FINV:3 283:FISHER:1 284:FISHERINV:1 285:FLOOR:2 286:GAMMADIST:4 287:GAMMAINV:3 288:CEILING:2 289:HYPGEOMDIST:4 290:LOGNORMDIST:3 " +
        "291:LOGINV:3 292:NEGBINOMDIST:3 293:NORMDIST:4 294:NORMSDIST:1 295:NORMINV:3 296:NORMSINV:1 297:STANDARDIZE:3 298:ODD:1 299:PERMUT:2 300:POISSON:3 " +
        "301:TDIST:3 302:WEIBULL:4 303:SUMXMY2:2 304:SUMX2MY2:2 305:SUMX2PY2:2 306:CHITEST:2 307:CORREL:2 308:COVAR:2 309:FORECAST:3 310:FTEST:2 " +
        "311:INTERCEPT:2 312:PEARSON:2 313:RSQ:2 314:STEYX:2 315:SLOPE:2 316:TTEST:4 317:PROB 318:DEVSQ 319:GEOMEAN 320:HARMEAN 321:SUMSQ 322:KURT 323:SKEW " +
        "324:ZTEST 325:LARGE:2 326:SMALL:2 327:QUARTILE:2 328:PERCENTILE:2 329:PERCENTRANK 330:MODE 331:TRIMMEAN:2 332:TINV:2 336:CONCATENATE 337:POWER:2 " +
        "342:RADIANS:1 343:DEGREES:1 344:SUBTOTAL 345:SUMIF 346:COUNTIF:2 347:COUNTBLANK:1 350:ISPMT:4 351:DATEDIF:3 352:DATESTRING:1 353:NUMBERSTRING:2 " +
        "354:ROMAN 358:GETPIVOTDATA:2 359:HYPERLINK 360:PHONETIC:1 361:AVERAGEA 362:MAXA 363:MINA 364:STDEVPA 365:VARPA 366:STDEVA 367:VARA 368:BAHTTEXT:1 " +
        "369:THAIDAYOFWEEK:1 370:THAIDIGIT:1 371:THAIMONTHOFYEAR:1 372:THAINUMSOUND:1 373:THAINUMSTRING:1 374:THAISTRINGLENGTH:1 375:ISTHAIDIGIT:1 " +
        "376:ROUNDBAHTDOWN:1 377:ROUNDBAHTUP:1 378:THAIYEAR:1 379:RTD"
    }
}
