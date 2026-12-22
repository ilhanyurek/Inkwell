package com.office.core

import com.office.core.csv.Csv
import com.office.core.formula.FormulaEngine
import com.office.core.sheet.CellRef
import com.office.core.text.ListType
import com.office.core.text.MarkdownCodec
import com.office.core.text.Paragraph
import com.office.core.text.ParagraphStyle
import com.office.core.text.PlainTextCodec
import com.office.core.text.RichText
import com.office.core.text.TextDocument
import com.office.core.text.TextFormat
import com.office.core.text.TextRun
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import java.nio.charset.Charset
import java.util.Locale

/** Text files are saved the way they came. */
class TextKeepsTest {

    private val turkish = Charset.forName("windows-1254")

    private fun csv(bytes: ByteArray, change: (com.office.core.sheet.Workbook) -> Unit = {}): ByteArray {
        val p = Csv.parse(bytes)
        val book = Csv.toWorkbook(p)
        change(book)
        return Csv.encode(Csv.fromSheet(book.sheets[0], p.layout), p.layout)
    }

    @Test fun csvComesBackTheSame() {
        for (text in listOf(
            "a;b;;\n1;2;;\n", "a,b\r\n\"x,1\",\"q\"\"\"\r\n", "007\t+90555\t1.50\n12345678901234567890\t'x\t0,5", "a;b\n\n;;\nc\n", "sep=;\na;b\n", "tek\n", "x", "", "\n", "a,\"iki\nsatır\"\nb,c",
        )) {
            for (format in listOf(TextFormat(), TextFormat(mark = true), TextFormat(Charsets.UTF_16LE, true))) {
                val bytes = TextFormat(format.charset, format.mark).encode(text)
                assertEquals(text, TextFormat.read(csv(bytes)).first.let { if (text.contains("\r\n")) it.replace("\n", "\r\n") else it })
                assertArrayEquals(text, bytes, csv(bytes))
            }
        }
        val old = "şehir;ılık;İğdır\r\n1;2;3\r\n".toByteArray(turkish)
        assertArrayEquals(old, csv(old))
        // A letter the old encoding does not have.
        assertEquals("şehir;€→\r\n", String(csv("şehir;x\r\n".toByteArray(turkish)) { it.sheets[0][CellRef(0, 1)] = "€→" }, Charsets.UTF_8).removePrefix("\uFEFF"))
    }

    @Test fun csvFollowsNewRowsAndColumns() {
        fun after(text: String, change: (com.office.core.sheet.Workbook) -> Unit) = String(csv(text.toByteArray(), change))
        assertEquals("a;;b;\n1;;2;\n", after("a;b;\n1;2;\n") { it.restructure(0, rows = false, at = 1, count = 1) })
        assertEquals("a;b;\n;;\n1;2;\n", after("a;b;\n1;2;\n") { it.restructure(0, rows = true, at = 1, count = 1) })
        assertEquals("a;\n1;\n", after("a;b;\n1;2;\n") { it.restructure(0, rows = false, at = 1, count = -1) })
        assertEquals("a;b;c;;\nx\n", after("a;b;c;;\ny\nx\n") { it.restructure(0, rows = true, at = 1, count = -1) })
    }

    @Test fun csvNumbers() {
        val book = Csv.toWorkbook(Csv.parse("kod,tutar\n007,\"1,250\"\n+90,\"1,250.75\"\n"))
        val e = FormulaEngine(book, Locale.ROOT)
        val s = book.sheets[0]
        assertEquals("007", e.display(s, CellRef(1, 0)))
        assertEquals("+90", e.display(s, CellRef(2, 0)))
        assertEquals("2500.75", e.evaluateFormula(s, "SUM(B2:B3)").display())
        val semicolon = Csv.toWorkbook(Csv.parse("a;1,250\nb;2,5\n"))
        assertEquals("3.75", FormulaEngine(semicolon, Locale.ROOT).evaluateFormula(semicolon.sheets[0], "SUM(B1:B2)").display())
        assertEquals(';', Csv.parse("3,5;4,5;1,2\n1,5;2,5;3,3\n").delimiter)
    }

    @Test fun plainTextKeepsItsEncodingAndLineEnds() {
        for (bytes in listOf("a\r\nş\r\n\r\n".toByteArray(turkish), "a\nş\n".toByteArray(), byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + "ş\r\nb".toByteArray(), "a\rb\r".toByteArray(), ByteArray(0), "metin".toByteArray(Charsets.UTF_16LE))) {
            val (text, format) = TextFormat.read(bytes, Locale("tr"))
            assertArrayEquals(bytes, PlainTextCodec.write(PlainTextCodec.read(text), format))
        }
        assertEquals("Привет", TextFormat.read("Привет".toByteArray(charset("windows-1251")), Locale("ru")).first)
        assertEquals("日本語テキスト", TextFormat.read("日本語テキスト".toByteArray(charset("windows-31j")), Locale.JAPAN).first)
        val list = TextDocument(listOf(Paragraph.plain("x").copy(list = ListType.NUMBERED), Paragraph.plain("y").copy(list = ListType.NUMBERED), Paragraph.plain("z").copy(list = ListType.BULLET)))
        assertEquals("1. x\n2. y\n• z", String(PlainTextCodec.write(list)))
    }

    private val markdown = """
        # Başlık #
        snake_case_name ve 2 * 3 * 4
        Bir \* yıldız, C:\yol\dosya ve `a*b*c` kodu
        * yıldızlı madde
          - içteki madde
        3. üç
        4. dört
        ***
        __kalın__ ve _eğik_ ve ***ikisi***
        | a | b |
        |---|:-:|
        ```kotlin
        val x = a * b * c // **değil**
        ```
        [bağ](https://example.org/a_b_(c)) <br>
        #### dördüncü
        son satır  
    """.trimIndent()

    @Test fun markdownComesBackTheSame() {
        val doc = RichText.fromDocument(MarkdownCodec.read(markdown.toByteArray())).toDocument()
        assertEquals(markdown, String(MarkdownCodec.write(doc)))
        val p = doc.paragraphs
        assertEquals("snake_case_name ve 2 * 3 * 4", p[1].text)
        assertEquals(1, p[1].runs.size)
        assertEquals("Bir * yıldız, C:\\yol\\dosya ve `a*b*c` kodu", p[2].text)
        assertEquals(ListType.BULLET, p[3].list)
        assertEquals("***", p[7].text)
        assertEquals(listOf(TextRun("kalın", bold = true), TextRun(" ve "), TextRun("eğik", italic = true), TextRun(" ve "), TextRun("ikisi", bold = true, italic = true)), p[8].runs)
        assertEquals("val x = a * b * c // **değil**", p[12].text)
        assertEquals("[bağ](https://example.org/a_b_(c)) <br>", p[14].text)
    }

    @Test fun changedMarkdownLines() {
        fun edited(text: String, line: Int, change: (Paragraph) -> Paragraph): String {
            val doc = MarkdownCodec.read(text.toByteArray())
            return String(MarkdownCodec.write(doc.copy(paragraphs = doc.paragraphs.mapIndexed { i, p -> if (i == line) change(p) else p })))
        }
        fun add(more: String) = { p: Paragraph -> p.copy(runs = p.runs + TextRun(more)).normalized() }
        assertEquals("snake_case ve 2 * 3 \\*x\\*", edited("snake_case ve 2 * 3 ", 0, add("*x*")))
        assertEquals("```\na * b_c_\n```", edited("```\na * b\n```", 1, add("_c_")))
        assertEquals("* bir!\n* iki", edited("* bir\n* iki", 0, add("!")))
        assertEquals("3. a\n4. b!\n5. c", edited("3. a\n4. b\n5. c", 1, add("!")))
        assertEquals("**kalın** metin", String(MarkdownCodec.write(TextDocument(listOf(Paragraph(listOf(TextRun("kalın ", bold = true), TextRun("metin"))))))))
        assertEquals("C:\\yol x", edited("C:\\yol", 0, add(" x")))
        // An item in the middle gives those behind it new numbers.
        val doc = MarkdownCodec.read("1. a\n2. b\n3. c".toByteArray())
        val more = doc.copy(paragraphs = listOf(doc.paragraphs[0], Paragraph.plain("yeni").copy(list = ListType.NUMBERED), doc.paragraphs[1], doc.paragraphs[2]))
        assertEquals("1. a\n2. yeni\n3. b\n4. c", String(MarkdownCodec.write(more)))
        assertEquals("## a", edited("# a", 0) { it.copy(style = ParagraphStyle.HEADING2) })
        for (s in listOf("a*b", "*a* b", "_x_", "a\\*b", "~~x~~", "`x", "`*x*`", "x `a` *b* \\", "a**b**c", "* x")) {
            val p = TextDocument(listOf(Paragraph(listOf(TextRun("metin $s")))))
            assertEquals(s, p.paragraphs[0].text, MarkdownCodec.read(MarkdownCodec.write(p)).paragraphs[0].text)
        }
    }
}
