package com.office.app.ui.pdf

import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSNumber
import com.tom_roush.pdfbox.cos.COSStream
import com.tom_roush.pdfbox.cos.COSString
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.fixup.processor.AcroFormDefaultsProcessor
import com.tom_roush.pdfbox.pdmodel.fixup.processor.AcroFormOrphanWidgetsProcessor
import com.tom_roush.pdfbox.pdmodel.font.PDFont
import com.tom_roush.pdfbox.pdmodel.font.PDType0Font
import com.tom_roush.pdfbox.pdmodel.font.PDType1CFont
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationWidget
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAppearanceStream
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDAcroForm
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDButton
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDCheckBox
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDChoice
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDComboBox
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDField
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDRadioButton
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDTextField
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDVariableText
import java.io.ByteArrayOutputStream
import java.util.IdentityHashMap
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

enum class FieldType { TEXT, CHECKBOX, CHOICE, RADIO }

/** One of the choices of a field: what the file keeps, and what the reader sees. */
data class FieldChoice(val value: String, val label: String = value)

/**
 * An interactive form field and its current value: "true" or "false" for check boxes, empty when nothing is chosen,
 * and one choice per line for lists that take several.
 */
data class FormField(
    val name: String,
    val label: String,
    val type: FieldType,
    val value: String,
    val options: List<FieldChoice> = emptyList(),
    val readOnly: Boolean = false,
    val multiline: Boolean = false,
    val password: Boolean = false,
    /** Longest text the field takes. */
    val maxLength: Int? = null,
    /** Several choices at once. */
    val several: Boolean = false,
    /** Takes text besides the choices. */
    val free: Boolean = false,
    /** Where it is on the pages. */
    val places: List<FieldPlace> = emptyList(),
)

/** One box of a field, normalised like [PagePoint]; [state] is what choosing it gives a check box or radio button. */
data class FieldPlace(val page: Int, val box: PageBox, val state: String? = null)

/** Reads and fills in the forms of PDFs, and gives fields without a look of their own the one they should have. */
internal object PdfForms {

    private const val OFF = "Off"
    private val RICH_VALUE = COSName.getPDFName("RV")
    private val NEEDS_RENDERING = COSName.getPDFName("NeedsRendering")

    /** The document's form with the entries every form needs, or null when it has none. */
    fun form(doc: PDDocument): PDAcroForm? {
        val form = doc.documentCatalog.getAcroForm(null) ?: return null
        runCatching { AcroFormDefaultsProcessor(doc).process() }
        if (form.needAppearances && form.fields.isEmpty()) runCatching { AcroFormOrphanWidgetsProcessor(doc).process() }
        return form
    }

    private fun PDAcroForm.all(): List<PDField> = runCatching { fieldTree.toList() }.getOrDefault(emptyList())

    /** The fields a reader can fill in. Fields of the same name are one field. */
    fun fields(doc: PDDocument): List<FormField> {
        val all = form(doc)?.all().orEmpty().ifEmpty { return emptyList() }
        val on = IdentityHashMap<COSDictionary, Int>()
        doc.pages.forEachIndexed { i, page ->
            val list = page.cosObject.getDictionaryObject(COSName.ANNOTS) as? COSArray ?: return@forEachIndexed
            for (k in 0 until list.size()) (list.getObject(k) as? COSDictionary)?.let { on[it] = i }
        }
        return all.mapNotNull { f -> runCatching { info(f)?.copy(places = places(doc, f, on)) }.getOrNull() }
            .groupBy { it.name }.values.map { same -> same[0].copy(places = same.flatMap { it.places }) }
    }

    private fun places(doc: PDDocument, f: PDField, on: Map<COSDictionary, Int>): List<FieldPlace> = f.widgets.mapIndexedNotNull { i, w ->
        val index = on[w.cosObject] ?: return@mapIndexedNotNull null
        if (w.isHidden || w.isNoView) return@mapIndexedNotNull null
        val r = w.rectangle ?: return@mapIndexedNotNull null
        val page = doc.getPage(index)
        val a = PdfTools.fromUser(page, r.lowerLeftX, r.lowerLeftY)
        val b = PdfTools.fromUser(page, r.upperRightX, r.upperRightY)
        val state = (f as? PDButton)?.let { it.exportValues.orEmpty().getOrNull(i) ?: ownState(w) }
        FieldPlace(index, PageBox(min(a.x, b.x), min(a.y, b.y), max(a.x, b.x), max(a.y, b.y)), state)
    }

    /** What a button of its own calls being on. */
    private fun ownState(w: PDAnnotationWidget): String? =
        ((w.cosObject.getDictionaryObject(COSName.AP) as? COSDictionary)?.getDictionaryObject(COSName.N) as? COSDictionary)
            ?.keySet()?.map { it.name }?.firstOrNull { it != OFF }

    private fun info(f: PDField): FormField? {
        val name = f.fullyQualifiedName ?: return null
        val label = f.alternateFieldName?.takeIf { it.isNotBlank() } ?: f.partialName?.takeIf { it.isNotBlank() } ?: name
        return when (f) {
            is PDTextField -> FormField(
                name, label, FieldType.TEXT, f.value.orEmpty().replace("\r\n", "\n").replace('\r', '\n'), readOnly = f.isReadOnly,
                multiline = f.isMultiline, password = f.isPassword, maxLength = f.maxLen.takeIf { it > 0 },
            )
            is PDCheckBox -> {
                val on = states(f)
                if (on.size > 1) {
                    FormField(name, label, FieldType.RADIO, value(f), on.map { FieldChoice(it) }, f.isReadOnly)
                } else {
                    FormField(name, label, FieldType.CHECKBOX, (value(f).isNotEmpty()).toString(), readOnly = f.isReadOnly)
                }
            }
            is PDRadioButton -> FormField(name, label, FieldType.RADIO, value(f), states(f).map { FieldChoice(it) }, f.isReadOnly)
            is PDChoice -> {
                val several = f.isMultiSelect
                val chosen = f.value.orEmpty()
                FormField(
                    name, label, FieldType.CHOICE, if (several) chosen.joinToString("\n") else chosen.firstOrNull().orEmpty(),
                    choices(f), f.isReadOnly, several = several, free = f is PDComboBox && f.isEdit,
                )
            }
            else -> null
        }
    }

    private fun choices(f: PDChoice): List<FieldChoice> {
        val kept = f.optionsExportValues.orEmpty()
        val shown = f.optionsDisplayValues.orEmpty()
        return kept.mapIndexed { i, v -> FieldChoice(v, shown.getOrNull(i)?.takeIf { it.isNotBlank() } ?: v) }.distinctBy { it.value }
    }

    /** The values the buttons of a group stand for. */
    private fun states(f: PDButton): List<String> = f.onValues.orEmpty().filter { it.isNotEmpty() && it != OFF }

    /** The value of a button or group of buttons, empty when it is off. */
    private fun value(f: PDButton): String = f.value.orEmpty().takeIf { it != OFF }.orEmpty()

    /** Writes [values] by the names of the fields. Fields that take no such value keep theirs. */
    fun fill(doc: PDDocument, values: Map<String, String>) {
        val form = form(doc) ?: return
        val looks = Looks(doc, form)
        var any = false
        for (f in form.all()) {
            val value = values[runCatching { f.fullyQualifiedName }.getOrNull() ?: continue] ?: continue
            runCatching {
                when (f) {
                    is PDCheckBox, is PDRadioButton -> press(looks, f as PDButton, value)
                    is PDTextField -> {
                        val text = f.maxLen.takeIf { it > 0 }?.let { value.take(it) } ?: value
                        f.cosObject.setString(COSName.V, text)
                        f.cosObject.removeItem(RICH_VALUE)
                        looks.text(f)
                    }
                    is PDChoice -> {
                        val chosen = if (f.isMultiSelect) value.split('\n').filter { it.isNotEmpty() } else listOf(value).filter { it.isNotEmpty() }
                        choose(f, chosen)
                        looks.text(f)
                    }
                    else -> return@runCatching
                }
                any = true
            }
        }
        // Other apps show the XML twin of a form when there is one, which would still have the old values.
        if (any) {
            form.cosObject.removeItem(COSName.XFA)
            doc.documentCatalog.cosObject.removeItem(NEEDS_RENDERING)
        }
    }

    private fun choose(f: PDChoice, chosen: List<String>) {
        val d = f.cosObject
        when (chosen.size) {
            0 -> d.removeItem(COSName.V)
            1 -> d.setString(COSName.V, chosen[0])
            else -> d.setItem(COSName.V, COSArray().apply { chosen.forEach { add(COSString(it)) } })
        }
        val at = f.optionsExportValues.orEmpty().let { all -> chosen.map { all.indexOf(it) }.filter { it >= 0 }.sorted() }
        f.selectedOptionsIndex = if (f.isMultiSelect && at.isNotEmpty()) at else null
    }

    private fun press(looks: Looks, f: PDButton, value: String) {
        looks.button(f)
        val on = if (f is PDCheckBox && states(f).size <= 1) (if (value == "true") f.onValue else OFF) else value.ifEmpty { OFF }
        f.setValue(on.ifEmpty { OFF })
    }

    /** Gives every field that shows a value but has no look the one it should have. True when there was any. */
    fun dress(doc: PDDocument): Boolean {
        val form = form(doc) ?: return false
        val all = form.needAppearances
        val looks = Looks(doc, form)
        var any = false
        for (f in form.all()) runCatching {
            when (f) {
                is PDButton -> if (!f.isPushButton && looks.button(f)) any = true
                is PDVariableText -> if (all || f.widgets.any { PdfLook.stream(it.cosObject) == null }) {
                    looks.text(f)
                    any = true
                }
            }
        }
        return any
    }

    /** Turns the fields into plain content of their pages. */
    fun flatten(doc: PDDocument) {
        dress(doc)
        for (page in doc.pages) runCatching { PdfLook.burn(doc, page) { it.getNameAsString(COSName.SUBTYPE) == "Widget" } }
        doc.documentCatalog.cosObject.removeItem(COSName.ACRO_FORM)
        doc.documentCatalog.cosObject.removeItem(NEEDS_RENDERING)
    }

    /** Draws the looks of fields; keeps the fonts it needed, so that each goes into the file once. */
    private class Looks(private val doc: PDDocument, private val form: PDAcroForm) {

        private val fonts: List<PDFont> by lazy {
            listOfNotNull(
                PdfText.bundledFont?.let { open -> runCatching { open(false).use { PDType0Font.load(doc, it) } }.getOrNull() },
                PdfTools.loadFont(doc).takeIf { it is PDType0Font },
            )
        }

        /** Makes the look of a text field or choice from its value. */
        fun text(f: PDVariableText) {
            val shown = shown(f)
            val d = f.cosObject
            val value = d.getItem(COSName.V)
            val text = shown ?: f.valueAsString.orEmpty()
            try {
                if (shown != null) d.setString(COSName.V, shown)
                val font = runCatching { size(f)?.let { (name, _) -> form.defaultResources?.getFont(name) } }.getOrNull()
                if (font != null && shows(font, text) && refresh(f)) return
                // The rest is laid out here: PDFBox only writes with fonts that are in the file already.
                d.setString(COSName.V, "")
                if (!refresh(f)) f.widgets.forEach { bare(it) }
            } finally {
                if (value == null) d.removeItem(COSName.V) else d.setItem(COSName.V, value)
            }
            val own = if (shaped(text)) null else fonts.firstOrNull { shows(it, text) }
            for (w in f.widgets) PdfLook.stream(w.cosObject)?.let { write(f, w, it, text.replace("\r\n", "\n").replace('\r', '\n'), own) }
        }

        private fun refresh(f: PDVariableText): Boolean = runCatching { form.refreshAppearances(listOf(f)) }.isSuccess

        /** What a field shows when that is not the value itself. */
        private fun shown(f: PDVariableText): String? = when {
            f is PDTextField && f.isPassword -> "*".repeat(f.value.orEmpty().length)
            f is PDComboBox -> f.value.firstOrNull()?.let { v -> choices(f).firstOrNull { it.value == v }?.label?.takeIf { it != v } }
            else -> null
        }

        /** The font name and size in the field's default appearance. */
        private fun size(f: PDVariableText): Pair<COSName, Float>? =
            FONT.find(f.widgets.firstNotNullOfOrNull { it.cosObject.getString(COSName.DA) } ?: f.defaultAppearance.orEmpty())
                ?.destructured?.let { (name, size) -> COSName.getPDFName(name) to (size.toFloatOrNull() ?: 0f) }

        /** A look with nothing but the background and border the field asks for. */
        private fun bare(w: PDAnnotationWidget) {
            val rect = w.rectangle ?: return
            w.cosObject.setItem(COSName.AP, COSDictionary().apply { setItem(COSName.N, look(rect.width, rect.height, frame(w, rect.width, rect.height, false))) })
        }

        /** Writes [text] into [look] with [font], or as the outlines Android draws it with when there is none. */
        private fun write(f: PDVariableText, w: PDAnnotationWidget, look: COSStream, text: String, font: PDFont?) {
            if (text.isEmpty()) return
            val box = (look.getDictionaryObject(COSName.BBOX) as? COSArray)?.let { runCatching { PDRectangle(it) }.getOrNull() } ?: return
            // Looks often share their resources with each other or with the form.
            val resources = COSDictionary(look.getDictionaryObject(COSName.RESOURCES) as? COSDictionary ?: COSDictionary())
            (resources.getDictionaryObject(COSName.FONT) as? COSDictionary)?.let { resources.setItem(COSName.FONT, COSDictionary(it)) }
            look.setItem(COSName.RESOURCES, resources)
            val buffer = ByteArrayOutputStream()
            PDPageContentStream(doc, PDAppearanceStream(look), buffer).use { cs ->
                cs.saveGraphicsState()
                cs.addRect(box.lowerLeftX, box.lowerLeftY, box.width, box.height)
                cs.clip()
                color(f, w).let { c ->
                    when (c.size) {
                        1 -> cs.setNonStrokingColor(c[0])
                        3 -> cs.setNonStrokingColor(c[0], c[1], c[2])
                        else -> cs.setNonStrokingColor(c[0], c[1], c[2], c[3])
                    }
                }
                lay(f, box, text, font) { row, size, x, y ->
                    if (font != null) {
                        cs.beginText()
                        cs.setFont(font, size)
                        cs.newLineAtOffset(x, y)
                        cs.showText(row)
                        cs.endText()
                    } else {
                        val outline = TextOutline.of(row, MarkFonts.text, size).contours
                        for (c in outline) {
                            cs.moveTo(x + c[0], y - c[1])
                            for (j in 2 until c.size - 1 step 2) cs.lineTo(x + c[j], y - c[j + 1])
                            cs.closePath()
                        }
                        if (outline.isNotEmpty()) cs.fill()
                    }
                }
                cs.restoreGraphicsState()
            }
            // Between the marks that say what belongs to the value, so the next app takes it out again.
            val before = look.createInputStream().use { it.readBytes() }.toString(Charsets.ISO_8859_1)
            val end = before.lastIndexOf("EMC")
            look.createOutputStream(COSName.FLATE_DECODE).use { out ->
                out.write((if (end < 0) before + "\n/Tx BMC\n" else before.substring(0, end) + "\n").toByteArray(Charsets.ISO_8859_1))
                out.write(buffer.toByteArray())
                out.write((if (end < 0) "\nEMC\n" else "\n" + before.substring(end)).toByteArray(Charsets.ISO_8859_1))
            }
        }

        /** Puts the rows of [text] into [box] as the field asks for: its size, side and number of lines. */
        private fun lay(f: PDVariableText, box: PDRectangle, text: String, font: PDFont?, draw: (row: String, size: Float, x: Float, y: Float) -> Unit) {
            val pad = 2f
            val room = (box.width - 2 * pad).coerceAtLeast(1f)
            val paint = markPaint(MarkFonts.text)
            fun wide(s: String, size: Float) = if (font != null) font.getStringWidth(s) * size / 1000f else paint.measureText(s) * size / paint.textSize
            val lines = f is PDTextField && f.isMultiline
            val source = if (lines) text.split('\n') else listOf(text.replace('\n', ' '))
            fun wrapped(size: Float): List<String> = if (!lines) source else source.flatMap { line ->
                val out = ArrayList<String>()
                var current = ""
                for (word in line.split(' ')) {
                    val next = if (current.isEmpty()) word else "$current $word"
                    if (current.isNotEmpty() && wide(next, size) > room) { out += current; current = word } else current = next
                }
                out + current
            }
            val wanted = size(f)?.second ?: 0f
            var size = if (wanted > 0f) wanted else if (lines) 12f else min(12f, (box.height - 2 * pad) / 1.25f).coerceAtLeast(4f)
            if (wanted <= 0f) while (size > 4f && wrapped(size).let { l -> l.size * size * 1.25f > box.height || l.any { wide(it, size) > room } }) size -= 0.5f
            val ascent = if (font != null) (font.fontDescriptor?.ascent ?: 800f) * size / 1000f else -paint.fontMetrics.ascent * size / paint.textSize
            val descent = if (font != null) abs(font.fontDescriptor?.descent ?: 200f) * size / 1000f else paint.fontMetrics.descent * size / paint.textSize
            val top = if (lines) box.upperRightY - pad else box.lowerLeftY + (box.height + ascent + descent) / 2
            if (f is PDTextField && f.isComb && !lines && f.maxLen > 0) {
                val cell = box.width / f.maxLen
                source[0].forEachIndexed { i, c -> draw("$c", size, box.lowerLeftX + i * cell + (cell - wide("$c", size)) / 2, top - ascent) }
                return
            }
            wrapped(size).forEachIndexed { i, row ->
                if (row.isEmpty()) return@forEachIndexed
                val x = box.lowerLeftX + when (f.q) {
                    1 -> (box.width - wide(row, size)) / 2
                    2 -> box.width - pad - wide(row, size)
                    else -> pad
                }
                draw(row, size, x, top - ascent - i * size * 1.25f)
            }
        }

        /** The colour of the value: grey, RGB or CMYK. */
        private fun color(f: PDVariableText, w: PDAnnotationWidget): List<Float> =
            COLOR.find(w.cosObject.getString(COSName.DA) ?: f.defaultAppearance.orEmpty())?.value?.trim()?.split(Regex("\\s+"))
                ?.mapNotNull { it.toFloatOrNull()?.coerceIn(0f, 1f) }?.takeIf { it.size in listOf(1, 3, 4) } ?: listOf(0f)

        /** Gives a check box or radio button the looks for on and off when it has none. True when one was missing. */
        fun button(f: PDButton): Boolean {
            val bare = f.widgets.filter { (it.cosObject.getDictionaryObject(COSName.AP) as? COSDictionary)?.getDictionaryObject(COSName.N) !is COSDictionary }
            if (bare.isEmpty()) return false
            val names = f.exportValues.orEmpty()
            val current = (f.cosObject.getDictionaryObject(COSName.V) as? COSName)?.name
            f.widgets.forEachIndexed { i, w ->
                if (w !in bare && bare.none { it.cosObject === w.cosObject }) return@forEachIndexed
                val state = w.cosObject.getNameAsString(COSName.AS)?.takeIf { it != OFF }
                val on = state ?: if (names.isNotEmpty()) "$i" else if (f is PDRadioButton && f.widgets.size > 1) "${i + 1}" else current?.takeIf { it != OFF } ?: "Yes"
                val rect = w.rectangle ?: return@forEachIndexed
                val looks = COSDictionary()
                looks.setItem(COSName.getPDFName(on), mark(w, rect, f is PDRadioButton, ticked = true))
                looks.setItem(COSName.getPDFName(OFF), mark(w, rect, f is PDRadioButton, ticked = false))
                w.cosObject.setItem(COSName.AP, COSDictionary().apply { setItem(COSName.N, looks) })
                val isOn = state != null || current != null && (current == on || names.getOrNull(i) == current)
                w.cosObject.setName(COSName.AS, if (isOn) on else OFF)
            }
            return true
        }

        private fun mark(w: PDAnnotationWidget, rect: PDRectangle, round: Boolean, ticked: Boolean): COSStream {
            val width = rect.width
            val height = rect.height
            val mk = w.cosObject.getDictionaryObject(COSName.MK) as? COSDictionary
            val s = StringBuilder("q\n").append(frame(w, width, height, round))
            if (ticked) {
                val side = min(width, height)
                val x = (width - side) / 2
                val y = (height - side) / 2
                fun p(fx: Float, fy: Float) = "${n(x + side * fx)} ${n(y + side * fy)}"
                val ink = COLOR.find(w.cosObject.getString(COSName.DA).orEmpty())?.value ?: "0 g"
                val stroke = ink.replace("rg", "RG").replace(Regex("g$"), "G").replace(Regex("k$"), "K")
                when (mk?.getString(COSName.CA) ?: if (round) "l" else "4") {
                    "l" -> s.append("$ink\n${circle(width / 2, height / 2, side * 0.27f)}f\n")
                    "8" -> s.append("$stroke\n${n(side * 0.1f)} w 1 J\n${p(0.25f, 0.25f)} m ${p(0.75f, 0.75f)} l ${p(0.25f, 0.75f)} m ${p(0.75f, 0.25f)} l S\n")
                    "n" -> s.append("$ink\n${n(x + side * 0.25f)} ${n(y + side * 0.25f)} ${n(side / 2)} ${n(side / 2)} re f\n")
                    "u" -> s.append("$ink\n${p(0.5f, 0.2f)} m ${p(0.8f, 0.5f)} l ${p(0.5f, 0.8f)} l ${p(0.2f, 0.5f)} l h f\n")
                    else -> s.append("$stroke\n${n(side * 0.12f)} w 1 J 1 j\n${p(0.22f, 0.5f)} m ${p(0.42f, 0.27f)} l ${p(0.8f, 0.76f)} l S\n")
                }
            }
            return look(width, height, s.append("Q\n").toString())
        }

        private fun look(width: Float, height: Float, content: String): COSStream = doc.document.createCOSStream().apply {
            setItem(COSName.TYPE, COSName.XOBJECT)
            setItem(COSName.SUBTYPE, COSName.FORM)
            setItem(COSName.BBOX, PDRectangle(0f, 0f, width, height).cosArray)
            setItem(COSName.RESOURCES, COSDictionary())
            createOutputStream(COSName.FLATE_DECODE).use { it.write(content.toByteArray(Charsets.ISO_8859_1)) }
        }

        /** The background and border of a field. */
        private fun frame(w: PDAnnotationWidget, width: Float, height: Float, round: Boolean): String {
            val mk = w.cosObject.getDictionaryObject(COSName.MK) as? COSDictionary ?: return ""
            val line = (w.cosObject.getDictionaryObject(COSName.BS) as? COSDictionary)?.getFloat(COSName.W, 1f) ?: 1f
            fun shape(inset: Float) = if (round) circle(width / 2, height / 2, min(width, height) / 2 - inset) else "${n(inset)} ${n(inset)} ${n(width - 2 * inset)} ${n(height - 2 * inset)} re\n"
            val s = StringBuilder()
            paint(mk.getDictionaryObject(COSName.BG), fill = true)?.let { s.append("$it\n${shape(0f)}f\n") }
            paint(mk.getDictionaryObject(COSName.BC), fill = false)?.takeIf { line > 0f }?.let { s.append("$it\n${n(line)} w\n${shape(line / 2)}S\n") }
            return s.toString()
        }

        private fun circle(cx: Float, cy: Float, r: Float): String {
            val k = 0.5522848f * r
            return "${n(cx + r)} ${n(cy)} m\n" +
                "${n(cx + r)} ${n(cy + k)} ${n(cx + k)} ${n(cy + r)} ${n(cx)} ${n(cy + r)} c\n" +
                "${n(cx - k)} ${n(cy + r)} ${n(cx - r)} ${n(cy + k)} ${n(cx - r)} ${n(cy)} c\n" +
                "${n(cx - r)} ${n(cy - k)} ${n(cx - k)} ${n(cy - r)} ${n(cx)} ${n(cy - r)} c\n" +
                "${n(cx + k)} ${n(cy - r)} ${n(cx + r)} ${n(cy - k)} ${n(cx + r)} ${n(cy)} c h\n"
        }

        /** The operator that sets a colour of a /MK dictionary; null when it is none. */
        private fun paint(c: Any?, fill: Boolean): String? {
            val a = (c as? COSArray)?.let { list -> List(list.size()) { (list.getObject(it) as? COSNumber)?.floatValue() ?: 0f } } ?: return null
            val op = when (a.size) { 1 -> "g"; 3 -> "rg"; 4 -> "k"; else -> return null }
            return a.joinToString(" ") { n(it) } + " " + if (fill) op else op.uppercase(Locale.ROOT)
        }
    }

    private val FONT = Regex("/(\\S+)\\s+(-?[0-9]*\\.?[0-9]+)\\s+Tf")
    private val COLOR = Regex("(?:[0-9]*\\.?[0-9]+\\s+){1,4}(?:rg|g|k)(?=\\s|$)")

    private fun n(v: Float): String = String.format(Locale.ROOT, "%.3f", v).trimEnd('0').trimEnd('.').ifEmpty { "0" }.let { if (it == "-0") "0" else it }

    /** Whether [font] has a shape for every letter of [text]. A font the file does not have in it is made up by the viewer. */
    private fun shows(font: PDFont, text: String): Boolean {
        val chars = text.filter { it != '\n' && it != '\r' && it != '\t' }
        val bytes = runCatching { font.encode(chars) }.getOrNull() ?: return false
        // Type 1 fonts have already refused what they lack.
        if (font is PDType1Font || font is PDType1CFont || !font.isEmbedded && font !is PDType0Font) return true
        return PdfText.hasGlyphs(font, bytes)
    }

    /** Scripts whose letters change with their neighbours, or run from right to left. */
    private fun shaped(text: String): Boolean = text.any { c ->
        when (Character.UnicodeBlock.of(c)) {
            null -> false
            else -> Character.getDirectionality(c).let { it == Character.DIRECTIONALITY_RIGHT_TO_LEFT || it == Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC } ||
                c.code in 0x0900..0x109F || c.code in 0x1780..0x17FF || Character.isSurrogate(c)
        }
    }
}
