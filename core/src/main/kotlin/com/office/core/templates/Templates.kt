package com.office.core.templates

import com.office.core.FileKind
import com.office.core.docx.DocxTable
import com.office.core.docx.DocxWriter
import com.office.core.pptx.PptxSlides
import com.office.core.pptx.SlideTheme
import com.office.core.sheet.CellRef
import com.office.core.sheet.CellStyle
import com.office.core.sheet.Sheet
import com.office.core.sheet.Workbook
import com.office.core.text.EMBED_CHAR
import com.office.core.text.Embed
import com.office.core.text.ListType
import com.office.core.text.Paragraph
import com.office.core.text.ParagraphStyle
import com.office.core.text.TextDocument
import com.office.core.text.TextRun
import com.office.core.xlsx.XlsxWriter
import java.io.ByteArrayOutputStream

/** The documents offered under "New from template". */
enum class TemplateKind(val file: FileKind) {
    RESUME(FileKind.DOCUMENT),
    COVER_LETTER(FileKind.DOCUMENT),
    LETTER(FileKind.DOCUMENT),
    MEETING_NOTES(FileKind.DOCUMENT),
    TODO(FileKind.DOCUMENT),
    INVOICE(FileKind.SPREADSHEET),
    BUDGET(FileKind.SPREADSHEET),
    SLIDES_MIDNIGHT(FileKind.PRESENTATION),
    SLIDES_PAPER(FileKind.PRESENTATION),
    SLIDES_BOLD(FileKind.PRESENTATION),
}

/**
 * The words of the templates. The app fills them from its string resources, so each template comes in the
 * reader's language; [today] is the date in their format.
 */
interface TemplateWords {
    operator fun get(key: Word): String
    val today: String
}

/** Every word a template uses. */
enum class Word {
    YOUR_NAME, JOB_TITLE, CITY,
    RESUME_PROFILE, RESUME_PROFILE_TEXT, RESUME_EXPERIENCE, RESUME_ROLE, RESUME_ACHIEVEMENT, RESUME_EDUCATION,
    RESUME_DEGREE, RESUME_SKILLS, RESUME_SKILLS_TEXT, RESUME_LANGUAGES, RESUME_LANGUAGES_TEXT,
    RECIPIENT, COVER_GREETING, COVER_P1, COVER_P2, COVER_P3, CLOSING,
    LETTER_SUBJECT, LETTER_GREETING, LETTER_BODY,
    MEETING_TITLE, DATE, ATTENDEES, AGENDA, TOPIC, NOTES, DECISIONS, ACTION_ITEMS, TASK, OWNER, DUE,
    TODO_TITLE, TODO_TODAY, TODO_WEEK, TODO_LATER,
    INVOICE, INVOICE_NUMBER, DUE_DATE, BILL_TO, CUSTOMER, DESCRIPTION, QUANTITY, UNIT_PRICE, AMOUNT,
    SUBTOTAL, TAX_RATE, TAX, TOTAL, INVOICE_ITEM_1, INVOICE_ITEM_2, INVOICE_THANKS,
    BUDGET_TITLE, INCOME, SALARY, OTHER_INCOME, EXPENSES, PLANNED, ACTUAL, DIFFERENCE,
    RENT, UTILITIES, GROCERIES, TRANSPORT, SAVINGS, OTHER, BALANCE,
    SLIDES_TITLE, SLIDES_KEY_POINTS, SLIDES_NEXT_STEPS, SLIDES_POINT, SLIDES_THANKS,
}

object Templates {

    /** The file of [kind], filled with [w]. */
    fun build(kind: TemplateKind, w: TemplateWords): ByteArray = when (kind) {
        TemplateKind.RESUME -> docx(resume(w))
        TemplateKind.COVER_LETTER -> docx(coverLetter(w))
        TemplateKind.LETTER -> docx(letter(w))
        TemplateKind.MEETING_NOTES -> docx(meetingNotes(w))
        TemplateKind.TODO -> docx(todo(w))
        TemplateKind.INVOICE -> xlsx(invoice(w))
        TemplateKind.BUDGET -> xlsx(budget(w))
        TemplateKind.SLIDES_MIDNIGHT -> slides(w, SlideTheme.MIDNIGHT)
        TemplateKind.SLIDES_PAPER -> slides(w, SlideTheme.PAPER)
        TemplateKind.SLIDES_BOLD -> slides(w, SlideTheme.BOLD)
    }

    // --- documents ------------------------------------------------------------------------------------------

    private const val ACCENT = "2F56B8"
    private const val MUTED = "5F6673"

    private class Doc {
        val paragraphs = ArrayList<Paragraph>()
        val embeds = HashMap<Int, Embed>()

        fun p(vararg runs: TextRun, style: ParagraphStyle = ParagraphStyle.NORMAL, list: ListType = ListType.NONE) {
            paragraphs += Paragraph(runs.toList(), style, list)
        }

        fun text(t: String, style: ParagraphStyle = ParagraphStyle.NORMAL, list: ListType = ListType.NONE) = p(TextRun(t), style = style, list = list)

        fun blank() = p(TextRun(""))

        fun table(rows: List<List<String>>) {
            val id = embeds.size + 1
            embeds[id] = DocxTable.embed(DocxTable.create(rows.size, rows.maxOf { it.size }, rows))
            paragraphs += Paragraph(listOf(TextRun(EMBED_CHAR.toString(), embedId = id)))
        }

        fun build() = TextDocument(paragraphs, embeds = embeds)
    }

    private fun color(hex: String) = """<w:color w:val="$hex"/>"""

    private fun muted(t: String, sizePt: Float? = null) = TextRun(t, sizePt = sizePt, extraXml = color(MUTED))

    private fun docx(doc: TextDocument): ByteArray = ByteArrayOutputStream().also { DocxWriter.write(doc, it) }.toByteArray()

    private fun contact(w: TemplateWords) = listOf(w[Word.JOB_TITLE], "name@example.com", "+00 000 000 0000", w[Word.CITY]).joinToString("  ·  ")

    fun resume(w: TemplateWords): TextDocument = Doc().apply {
        p(TextRun(w[Word.YOUR_NAME], bold = true, sizePt = 26f, extraXml = color(ACCENT)), style = ParagraphStyle.TITLE)
        p(muted(contact(w)))
        text(w[Word.RESUME_PROFILE], ParagraphStyle.HEADING1)
        text(w[Word.RESUME_PROFILE_TEXT])
        text(w[Word.RESUME_EXPERIENCE], ParagraphStyle.HEADING1)
        for (years in listOf("2022 – 2026", "2019 – 2022")) {
            text(w[Word.RESUME_ROLE], ParagraphStyle.HEADING2)
            p(muted(years))
            repeat(2) { text(w[Word.RESUME_ACHIEVEMENT], list = ListType.BULLET) }
        }
        text(w[Word.RESUME_EDUCATION], ParagraphStyle.HEADING1)
        text(w[Word.RESUME_DEGREE], ParagraphStyle.HEADING2)
        p(muted("2015 – 2019"))
        text(w[Word.RESUME_SKILLS], ParagraphStyle.HEADING1)
        text(w[Word.RESUME_SKILLS_TEXT], list = ListType.BULLET)
        text(w[Word.RESUME_LANGUAGES], ParagraphStyle.HEADING1)
        text(w[Word.RESUME_LANGUAGES_TEXT], list = ListType.BULLET)
    }.build()

    private fun Doc.senderBlock(w: TemplateWords) {
        p(TextRun(w[Word.YOUR_NAME], bold = true, sizePt = 16f, extraXml = color(ACCENT)))
        p(muted(contact(w)))
        blank()
        text(w.today)
        blank()
    }

    fun coverLetter(w: TemplateWords): TextDocument = Doc().apply {
        senderBlock(w)
        w[Word.RECIPIENT].split('\n').forEach { text(it) }
        blank()
        text(w[Word.COVER_GREETING])
        text(w[Word.COVER_P1])
        text(w[Word.COVER_P2])
        text(w[Word.COVER_P3])
        blank()
        text(w[Word.CLOSING])
        blank()
        p(TextRun(w[Word.YOUR_NAME], bold = true))
    }.build()

    fun letter(w: TemplateWords): TextDocument = Doc().apply {
        senderBlock(w)
        w[Word.RECIPIENT].split('\n').forEach { text(it) }
        blank()
        p(TextRun(w[Word.LETTER_SUBJECT], bold = true))
        blank()
        text(w[Word.LETTER_GREETING])
        w[Word.LETTER_BODY].split('\n').forEach { text(it) }
        blank()
        text(w[Word.CLOSING])
        blank()
        p(TextRun(w[Word.YOUR_NAME], bold = true))
    }.build()

    fun meetingNotes(w: TemplateWords): TextDocument = Doc().apply {
        text(w[Word.MEETING_TITLE], ParagraphStyle.TITLE)
        p(TextRun(w[Word.DATE] + ": ", bold = true), TextRun(w.today))
        p(TextRun(w[Word.ATTENDEES] + ": ", bold = true), TextRun(""))
        text(w[Word.AGENDA], ParagraphStyle.HEADING1)
        repeat(3) { text(w[Word.TOPIC], list = ListType.NUMBERED) }
        text(w[Word.NOTES], ParagraphStyle.HEADING1)
        blank()
        text(w[Word.DECISIONS], ParagraphStyle.HEADING1)
        text("", list = ListType.BULLET)
        text(w[Word.ACTION_ITEMS], ParagraphStyle.HEADING1)
        table(listOf(listOf(w[Word.TASK], w[Word.OWNER], w[Word.DUE])) + List(3) { listOf("", "", "") })
    }.build()

    fun todo(w: TemplateWords): TextDocument = Doc().apply {
        text(w[Word.TODO_TITLE], ParagraphStyle.TITLE)
        for (h in listOf(Word.TODO_TODAY, Word.TODO_WEEK, Word.TODO_LATER)) {
            text(w[h], ParagraphStyle.HEADING1)
            repeat(3) { text("☐  ") }
        }
    }.build()

    // --- spreadsheets ---------------------------------------------------------------------------------------

    private fun xlsx(book: Workbook): ByteArray = ByteArrayOutputStream().also { XlsxWriter.write(book, it) }.toByteArray()

    private const val MONEY = "#,##0.00"
    private val HEADER = CellStyle(bold = true, fill = 0xFF2F56B8, fontColor = 0xFFFFFFFF)
    private val TITLE = CellStyle(bold = true, fontSizePt = 18f, fontColor = 0xFF2F56B8)
    private val LABEL = CellStyle(bold = true)
    private val MONEY_CELL = CellStyle(numFmt = MONEY)
    private val TOTAL = CellStyle(bold = true, numFmt = MONEY, borders = com.office.core.sheet.CellBorders.BOX)

    private fun Sheet.put(row: Int, col: Int, value: String, style: CellStyle? = null) {
        val ref = CellRef(row, col)
        this[ref] = value
        if (style != null) setStyle(ref, style)
    }

    fun invoice(w: TemplateWords): Workbook {
        val s = Sheet(w[Word.INVOICE].take(31))
        s.columnWidths[0] = 34f
        s.columnWidths[1] = 12f
        s.columnWidths[2] = 14f
        s.columnWidths[3] = 16f
        s.put(0, 0, w[Word.INVOICE], TITLE)
        s.put(1, 0, w[Word.YOUR_NAME], LABEL)
        s.put(2, 0, "name@example.com")
        s.put(3, 0, w[Word.CITY])
        s.put(1, 2, w[Word.INVOICE_NUMBER], LABEL); s.put(1, 3, "0001")
        s.put(2, 2, w[Word.DATE], LABEL); s.put(2, 3, w.today)
        s.put(3, 2, w[Word.DUE_DATE], LABEL); s.put(3, 3, "")
        s.put(5, 0, w[Word.BILL_TO], LABEL)
        s.put(6, 0, w[Word.CUSTOMER])
        val head = 8
        listOf(Word.DESCRIPTION, Word.QUANTITY, Word.UNIT_PRICE, Word.AMOUNT).forEachIndexed { c, k -> s.put(head, c, w[k], HEADER) }
        val items = listOf(w[Word.INVOICE_ITEM_1] to ("10" to "50"), w[Word.INVOICE_ITEM_2] to ("4" to "80"))
        val first = head + 1
        val last = head + 6
        for (r in first..last) {
            val item = items.getOrNull(r - first)
            s.put(r, 0, item?.first.orEmpty())
            s.put(r, 1, item?.second?.first.orEmpty())
            s.put(r, 2, item?.second?.second.orEmpty(), MONEY_CELL)
            s.put(r, 3, "=IF(B${r + 1}=\"\",\"\",B${r + 1}*C${r + 1})", MONEY_CELL)
        }
        val sub = last + 2
        s.put(sub, 2, w[Word.SUBTOTAL], LABEL); s.put(sub, 3, "=SUM(D${first + 1}:D${last + 1})", MONEY_CELL)
        s.put(sub + 1, 2, w[Word.TAX_RATE], LABEL); s.put(sub + 1, 3, "0.2", CellStyle(numFmt = "0%"))
        s.put(sub + 2, 2, w[Word.TAX], LABEL); s.put(sub + 2, 3, "=D${sub + 1}*D${sub + 2}", MONEY_CELL)
        s.put(sub + 3, 2, w[Word.TOTAL], LABEL); s.put(sub + 3, 3, "=D${sub + 1}+D${sub + 3}", TOTAL)
        s.put(sub + 5, 0, w[Word.INVOICE_THANKS], CellStyle(italic = true))
        return Workbook(mutableListOf(s))
    }

    fun budget(w: TemplateWords): Workbook {
        val s = Sheet(w[Word.BUDGET_TITLE].take(31))
        s.columnWidths[0] = 26f
        for (c in 1..3) s.columnWidths[c] = 14f
        s.put(0, 0, w[Word.BUDGET_TITLE], TITLE)
        listOf(Word.INCOME, Word.PLANNED, Word.ACTUAL, Word.DIFFERENCE).forEachIndexed { c, k -> s.put(2, c, w[k], HEADER) }
        val income = listOf(Word.SALARY to ("3000" to "3000"), Word.OTHER_INCOME to ("200" to "150"))
        income.forEachIndexed { i, (k, v) ->
            val r = 3 + i
            s.put(r, 0, w[k]); s.put(r, 1, v.first, MONEY_CELL); s.put(r, 2, v.second, MONEY_CELL)
            s.put(r, 3, "=C${r + 1}-B${r + 1}", MONEY_CELL)
        }
        val incomeTotal = 3 + income.size
        s.put(incomeTotal, 0, w[Word.TOTAL], LABEL)
        for (c in 1..3) {
            val col = 'A' + c
            s.put(incomeTotal, c, "=SUM(${col}4:$col$incomeTotal)", TOTAL)
        }
        val head = incomeTotal + 2
        listOf(Word.EXPENSES, Word.PLANNED, Word.ACTUAL, Word.DIFFERENCE).forEachIndexed { c, k -> s.put(head, c, w[k], HEADER) }
        val expenses = listOf(
            Word.RENT to ("1000" to "1000"), Word.UTILITIES to ("150" to "170"), Word.GROCERIES to ("400" to "380"),
            Word.TRANSPORT to ("120" to "110"), Word.SAVINGS to ("500" to "500"), Word.OTHER to ("200" to "240"),
        )
        expenses.forEachIndexed { i, (k, v) ->
            val r = head + 1 + i
            s.put(r, 0, w[k]); s.put(r, 1, v.first, MONEY_CELL); s.put(r, 2, v.second, MONEY_CELL)
            s.put(r, 3, "=B${r + 1}-C${r + 1}", MONEY_CELL)
        }
        val expenseTotal = head + 1 + expenses.size
        s.put(expenseTotal, 0, w[Word.TOTAL], LABEL)
        for (c in 1..3) {
            val col = 'A' + c
            s.put(expenseTotal, c, "=SUM(${col}${head + 2}:$col$expenseTotal)", TOTAL)
        }
        val balance = expenseTotal + 2
        s.put(balance, 0, w[Word.BALANCE], CellStyle(bold = true, fontSizePt = 13f))
        s.put(balance, 1, "=B${incomeTotal + 1}-B${expenseTotal + 1}", TOTAL)
        s.put(balance, 2, "=C${incomeTotal + 1}-C${expenseTotal + 1}", TOTAL)
        return Workbook(mutableListOf(s))
    }

    // --- presentations --------------------------------------------------------------------------------------

    private fun slides(w: TemplateWords, theme: SlideTheme): ByteArray = PptxSlides.newPresentation(
        title = w[Word.SLIDES_TITLE],
        subtitle = w[Word.YOUR_NAME] + "  ·  " + w.today,
        theme = theme,
        slides = listOf(
            w[Word.AGENDA] to listOf(w[Word.SLIDES_KEY_POINTS], w[Word.SLIDES_NEXT_STEPS]),
            w[Word.SLIDES_KEY_POINTS] to List(3) { w[Word.SLIDES_POINT] },
            w[Word.SLIDES_NEXT_STEPS] to List(3) { w[Word.SLIDES_POINT] },
            w[Word.SLIDES_THANKS] to listOf("name@example.com"),
        ),
    )
}
