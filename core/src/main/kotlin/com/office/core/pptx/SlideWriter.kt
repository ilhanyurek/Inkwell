package com.office.core.pptx

import com.office.core.docx.LayoutItem
import com.office.core.docx.TableLayout
import com.office.core.drawing.Edges
import com.office.core.drawing.Fill
import com.office.core.drawing.Geometry
import com.office.core.drawing.PictureChanges
import com.office.core.drawing.Shadow
import com.office.core.drawing.ShapeLook
import com.office.core.drawing.Stroke
import com.office.core.drawing.Tip
import com.office.core.image.PictureKind
import com.office.core.text.Alignment
import com.office.core.text.BorderLine
import com.office.core.text.ParaLook
import com.office.core.text.TabStop
import com.office.core.xml.xmlEscape
import java.util.IdentityHashMap

/** The pictures of a presentation that is being written, each of them once. [known] turns those that Office does not know into others. */
internal class SlideMedia(private val known: (ByteArray) -> ByteArray?) {
    private val names = IdentityHashMap<ByteArray, String>()
    private val files = LinkedHashMap<String, ByteArray>()
    val parts: List<Pair<String, ByteArray>> get() = files.map { (n, b) -> "ppt/media/$n" to b }

    /** The endings of their names, and what kind of file each of them stands for. */
    val types: Map<String, String> get() = files.values.map(PictureKind::of).distinct().associate { it.ending to it.type }

    fun add(image: ByteArray): String = names.getOrPut(image) {
        val shown = known(image) ?: image
        files.entries.firstOrNull { it.value.contentEquals(shown) }?.key ?: "image${files.size + 1}.${PictureKind.of(shown).ending}".also { files[it] = shown }
    }
}

/** Writes the shapes of one slide or layout; [rels] collects what they refer to. */
internal class SlideWriter(private val media: SlideMedia) {
    val rels = StringBuilder()
    private var count = 0

    private fun relation(kind: String, target: String, external: Boolean = false): String {
        val id = "rId${100 + count++}"
        rels.append("<Relationship Id=\"$id\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/$kind\" Target=\"${xmlEscape(target)}\"${if (external) " TargetMode=\"External\"" else ""}/>")
        return id
    }

    fun shape(shape: SlideShape, id: Int): String = when (shape) {
        is SlideShape.Figure -> {
            val g = shape.look.geometry
            if (g.isLine) "<p:cxnSp><p:nvCxnSpPr><p:cNvPr id=\"$id\" name=\"Line $id\"/><p:cNvCxnSpPr/><p:nvPr/></p:nvCxnSpPr>${properties(shape.frame, shape.look)}</p:cxnSp>"
            else "<p:sp${hole(shape.look)}><p:nvSpPr><p:cNvPr id=\"$id\" name=\"Shape $id\"/><p:cNvSpPr/><p:nvPr/></p:nvSpPr>${properties(shape.frame, shape.look)}</p:sp>"
        }
        is SlideShape.Picture -> "<p:pic><p:nvPicPr><p:cNvPr id=\"$id\" name=\"Picture $id\"/><p:cNvPicPr><a:picLocks noChangeAspect=\"1\"/></p:cNvPicPr><p:nvPr/></p:nvPicPr>" +
            "<p:blipFill>${blip(shape.image, shape.changes)}${edges("srcRect", shape.cut)}<a:stretch><a:fillRect/></a:stretch></p:blipFill>${properties(shape.frame, shape.look, nothing = false)}</p:pic>"
        is SlideShape.TextBox -> {
            val ph = if (shape.isTitle) "<p:ph type=\"title\"/>" else ""
            val body = paragraphs(shape.paragraphs)
            "<p:sp${hole(shape.look)}><p:nvSpPr><p:cNvPr id=\"$id\" name=\"Text $id\"/><p:cNvSpPr${if (ph.isEmpty() && !shape.look.visible) " txBox=\"1\"" else ""}/><p:nvPr>$ph</p:nvPr></p:nvSpPr>" +
                "${properties(shape.frame, shape.look)}<p:txBody>${place(shape.place)}<a:lstStyle/>$body</p:txBody></p:sp>"
        }
        is SlideShape.Table -> {
            val f = shape.frame
            "<p:graphicFrame><p:nvGraphicFramePr><p:cNvPr id=\"$id\" name=\"Table $id\"/><p:cNvGraphicFramePr><a:graphicFrameLocks noGrp=\"1\"/></p:cNvGraphicFramePr><p:nvPr/></p:nvGraphicFramePr>" +
                "<p:xfrm>${box(f)}</p:xfrm>" +
                "<a:graphic><a:graphicData uri=\"http://schemas.openxmlformats.org/drawingml/2006/table\">${table(shape.layout)}</a:graphicData></a:graphic></p:graphicFrame>"
        }
        // Only files that are written in this format already have them.
        is SlideShape.Chart, is SlideShape.Words -> ""
    }

    private fun hole(look: ShapeLook) = if (look.fill == Fill.Behind) " useBgFill=\"1\"" else ""

    fun background(fill: Fill?): String = if (fill == null || fill == Fill.None) "" else "<p:bg><p:bgPr>${fill(fill)}<a:effectLst/></p:bgPr></p:bg>"

    /** A file with a size below nothing would not be opened. */
    private fun box(f: Frame) = "<a:off x=\"${f.x}\" y=\"${f.y}\"/><a:ext cx=\"${f.width.coerceAtLeast(0)}\" cy=\"${f.height.coerceAtLeast(0)}\"/>"

    private fun properties(f: Frame, look: ShapeLook, nothing: Boolean = true): String {
        val turn = (if (f.turned != 0f) " rot=\"${(f.turned * 60000).toInt()}\"" else "") + (if (f.flipH) " flipH=\"1\"" else "") + (if (f.flipV) " flipV=\"1\"" else "")
        return "<p:spPr><a:xfrm$turn>${box(f)}</a:xfrm>${form(look.geometry)}" +
            (look.fill?.let(::fill) ?: if (nothing && !look.geometry.isLine) "<a:noFill/>" else "") + (look.stroke?.let(::line) ?: if (nothing) "<a:ln><a:noFill/></a:ln>" else "") + look.shadow?.let(::shadow).orEmpty() + "</p:spPr>"
    }

    private fun form(g: Geometry): String = if (g.name == null) g.custom() else
        "<a:prstGeom prst=\"${g.name}\">${adjust(g.adjust)}</a:prstGeom>"

    private fun adjust(all: Map<String, Double>) = all.entries.joinToString("", "<a:avLst>", "</a:avLst>") { (n, v) -> "<a:gd name=\"$n\" fmla=\"val ${v.toLong()}\"/>" }

    private fun color(argb: Long): String {
        val alpha = argb ushr 24 and 0xFF
        val hex = "%06X".format(argb and 0xFFFFFF)
        return if (alpha == 255L) "<a:srgbClr val=\"$hex\"/>" else "<a:srgbClr val=\"$hex\"><a:alpha val=\"${alpha * 100000 / 255}\"/></a:srgbClr>"
    }

    private fun solid(argb: Long) = "<a:solidFill>${color(argb)}</a:solidFill>"

    private fun share(v: Float) = (v * 100000).toInt()

    private fun edges(name: String, e: Edges) = if (e.none) "" else "<a:$name l=\"${share(e.left)}\" t=\"${share(e.top)}\" r=\"${share(e.right)}\" b=\"${share(e.bottom)}\"/>"

    private fun blip(image: ByteArray, c: PictureChanges): String {
        val rel = relation("image", "../media/${media.add(image)}")
        val changes = (if (c.opacity < 1f) "<a:alphaModFix amt=\"${share(c.opacity)}\"/>" else "") + (if (c.gray) "<a:grayscl/>" else "") +
            (if (c.brightness != 0f || c.contrast != 0f) "<a:lum bright=\"${share(c.brightness)}\" contrast=\"${share(c.contrast)}\"/>" else "") +
            c.blackBelow?.let { "<a:biLevel thresh=\"${share(it)}\"/>" }.orEmpty() + c.duotone?.let { "<a:duotone>${color(it.first)}${color(it.second)}</a:duotone>" }.orEmpty() +
            c.clear?.let { "<a:clrChange><a:clrFrom>${color(it)}</a:clrFrom><a:clrTo>${color(it and 0xFFFFFF)}</a:clrTo></a:clrChange>" }.orEmpty()
        return if (changes.isEmpty()) "<a:blip r:embed=\"$rel\"/>" else "<a:blip r:embed=\"$rel\">$changes</a:blip>"
    }

    private fun fill(f: Fill): String = when (f) {
        Fill.None -> "<a:noFill/>"
        Fill.Behind -> ""
        is Fill.Solid -> solid(f.color)
        is Fill.Gradient -> "<a:gradFill rotWithShape=\"1\"><a:gsLst>${f.stops.joinToString("") { (at, c) -> "<a:gs pos=\"${share(at)}\">${color(c)}</a:gs>" }}</a:gsLst>" + when (f.kind) {
            Fill.Gradient.Kind.LINEAR -> "<a:lin ang=\"${(f.angle.mod(360f) * 60000).toInt()}\" scaled=\"${if (f.scaled) 1 else 0}\"/>"
            else -> "<a:path path=\"${if (f.kind == Fill.Gradient.Kind.ROUND) "circle" else "rect"}\"><a:fillToRect l=\"${share(f.centerX)}\" t=\"${share(f.centerY)}\" r=\"${share(1 - f.centerX)}\" b=\"${share(1 - f.centerY)}\"/></a:path>"
        } + "</a:gradFill>"
        is Fill.Pattern -> "<a:pattFill prst=\"${f.name}\"><a:fgClr>${color(f.front)}</a:fgClr><a:bgClr>${color(f.back)}</a:bgClr></a:pattFill>"
        is Fill.Image -> "<a:blipFill dpi=\"0\" rotWithShape=\"1\">${blip(f.image, f.changes)}${edges("srcRect", f.cut)}" + (
            f.tile?.let { t -> "<a:tile tx=\"${t.x}\" ty=\"${t.y}\" sx=\"${share(t.scaleX)}\" sy=\"${share(t.scaleY)}\" flip=\"${t.mirror.ifEmpty { "none" }}\" algn=\"${t.from}\"/>" }
                ?: "<a:stretch>${edges("fillRect", f.inset).ifEmpty { "<a:fillRect/>" }}</a:stretch>"
            ) + "</a:blipFill>"
    }

    private fun line(s: Stroke): String {
        fun tip(name: String, t: Tip?): String {
            fun size(n: Int) = if (n <= 2) "sm" else if (n >= 5) "lg" else "med"
            return t?.let { "<a:$name type=\"${it.kind.name.lowercase()}\" w=\"${size(it.width)}\" len=\"${size(it.length)}\"/>" }.orEmpty()
        }
        return "<a:ln w=\"${(s.widthPt * 12700).toInt()}\"${if (s.round) " cap=\"rnd\"" else ""}>${solid(s.color)}${dashes(s)}${if (s.miter) "<a:miter lim=\"800000\"/>" else "<a:round/>"}" +
            tip("headEnd", s.start) + tip("tailEnd", s.end) + "</a:ln>"
    }

    private fun dashes(s: Stroke): String =
        if (s.pattern.size < 2) s.dash?.let { "<a:prstDash val=\"$it\"/>" }.orEmpty()
        else s.pattern.chunked(2).joinToString("", "<a:custDash>", "</a:custDash>") { d -> "<a:ds d=\"${share(d[0])}\" sp=\"${share(d.getOrElse(1) { 1f })}\"/>" }

    private fun shadow(s: Shadow): String {
        val far = kotlin.math.hypot(s.rightPt.toDouble(), s.downPt.toDouble())
        val way = Math.toDegrees(kotlin.math.atan2(s.downPt.toDouble(), s.rightPt.toDouble())).mod(360.0)
        fun lean(v: Float) = (Math.toDegrees(kotlin.math.atan(v.toDouble())) * 60000).toInt()
        val form = if (!s.lies) " algn=\"ctr\"" else " sx=\"${share(s.wide)}\" sy=\"${share(s.high)}\" kx=\"${lean(s.leanX)}\" ky=\"${lean(s.leanY)}\" algn=\"${s.from}\""
        return "<a:effectLst><a:outerShdw blurRad=\"${(s.blurPt * 12700).toInt()}\" dist=\"${(far * 12700).toInt()}\" dir=\"${(way * 60000).toInt()}\"$form rotWithShape=\"0\">${color(s.color)}</a:outerShdw></a:effectLst>"
    }

    private fun place(p: TextPlace): String {
        fun emu(v: Float) = (v * 12700).toInt()
        val turn = p.turned.mod(360f)
        val way = when (turn) { 90f -> " vert=\"vert\""; 270f -> " vert=\"vert270\""; 0f -> ""; else -> " rot=\"${(turn * 60000).toInt()}\"" }
        val bent = p.warp?.let { "<a:prstTxWarp prst=\"${xmlEscape(it.name)}\">${adjust(it.adjust)}</a:prstTxWarp>" }.orEmpty()
        return "<a:bodyPr$way${if (p.warp?.stretched == true) " fromWordArt=\"1\"" else ""} wrap=\"${if (p.wrap) "square" else "none"}\" lIns=\"${emu(p.left)}\" tIns=\"${emu(p.top)}\" rIns=\"${emu(p.right)}\" bIns=\"${emu(p.bottom)}\"" +
            (if (p.columns > 1) " numCol=\"${p.columns}\" spcCol=\"${emu(p.columnGap)}\"" else "") + " anchor=\"${when (p.anchor) { 1 -> "ctr"; 2 -> "b"; else -> "t" }}\"${if (p.centered) " anchorCtr=\"1\"" else ""}>" + bent +
            (if (p.shrinks) "<a:normAutofit/>" else if (p.fitted) "<a:spAutoFit/>" else "<a:noAutofit/>") + "</a:bodyPr>"
    }

    /** Every paragraph of a list says with which number the list begins. */
    private fun paragraphs(all: List<SlideParagraph>): String {
        val first = IntArray(9) { 1 }
        return all.joinToString("") { p ->
            val level = p.level.coerceIn(0, 8)
            if (p.numbering != null && p.startsList) first[level] = p.number
            paragraph(p, first[level])
        }.ifEmpty { "<a:p/>" }
    }

    private fun paragraph(p: SlideParagraph, first: Int = 1): String {
        val k = p.look
        fun emu(v: Float) = (v * 12700).toInt()
        val attributes = StringBuilder()
        attributes.append(" marL=\"${emu(if (k.rtl) k.indentRight else k.indentLeft)}\"")
        (if (k.rtl) k.indentLeft else k.indentRight).let { if (it > 0f) attributes.append(" marR=\"${emu(it)}\"") }
        if (p.level > 0) attributes.append(" lvl=\"${p.level.coerceAtMost(8)}\"")
        attributes.append(" indent=\"${emu(k.firstLine)}\"")
        attributes.append(
            when (p.alignment) {
                Alignment.CENTER -> " algn=\"ctr\""
                Alignment.END -> if (k.rtl) " algn=\"l\"" else " algn=\"r\""
                Alignment.JUSTIFY -> " algn=\"just\""
                Alignment.START -> if (k.rtl) " algn=\"r\"" else " algn=\"l\""
            },
        )
        k.tabEvery?.let { attributes.append(" defTabSz=\"${emu(it)}\"") }
        if (k.rtl) attributes.append(" rtl=\"1\"")
        // "At least so high" is not known here. It only matters where it is more than the letters need anyway.
        val exact = k.lineExactPt?.takeIf { !k.lineAtLeast || it > 1.2f * (p.runs.maxOfOrNull { r -> r.sizePt ?: 18f } ?: 18f) }
        val space = (k.lineMultiple?.let { "<a:lnSpc><a:spcPct val=\"${share(it)}\"/></a:lnSpc>" } ?: exact?.let { "<a:lnSpc><a:spcPts val=\"${(it * 100).toInt()}\"/></a:lnSpc>" }).orEmpty() +
            "<a:spcBef><a:spcPts val=\"${(k.spaceBefore * 100).toInt()}\"/></a:spcBef><a:spcAft><a:spcPts val=\"${(k.spaceAfter * 100).toInt()}\"/></a:spcAft>"
        val marker = p.marker
        val lead = p.runs.firstOrNull { it.text.isNotEmpty() } ?: p.runs.firstOrNull()
        val bullet = if (marker == null) "<a:buNone/>" else {
            val size = if (marker.sizePt != null && lead?.sizePt != null && marker.sizePt != lead.sizePt) "<a:buSzPct val=\"${share(marker.sizePt / lead.sizePt).coerceIn(25000, 400000)}\"/>" else ""
            (marker.color?.takeIf { it != lead?.color }?.let { "<a:buClr>${color(it)}</a:buClr>" }.orEmpty()) + size + "<a:buFont typeface=\"${xmlEscape(marker.font ?: "Arial")}\"/>" +
                if (p.sign != null) "<a:buBlip>${blip(p.sign.image, PictureChanges())}</a:buBlip>" else if (p.numbering != null) "<a:buAutoNum type=\"${p.numbering}\"${if (first > 1) " startAt=\"$first\"" else ""}/>" else "<a:buChar char=\"${xmlEscape(marker.text.trim().ifEmpty { "•" })}\"/>"
        }
        val tabs = if (k.tabs.isEmpty()) "" else k.tabs.joinToString("", "<a:tabLst>", "</a:tabLst>") { t ->
            "<a:tab pos=\"${emu(t.at)}\" algn=\"${when (t.kind) { TabStop.Kind.LEFT -> "l"; TabStop.Kind.CENTER -> "ctr"; TabStop.Kind.RIGHT -> "r"; TabStop.Kind.DECIMAL -> "dec" }}\"/>"
        }
        val sb = StringBuilder("<a:p><a:pPr$attributes>$space$bullet$tabs</a:pPr>")
        for (run in p.runs) {
            val look = text(run)
            run.text.split('\n').forEachIndexed { i, piece ->
                if (i > 0) sb.append("<a:br>${text(run.copy(link = null))}</a:br>")
                if (piece.isNotEmpty()) sb.append("<a:r>$look<a:t>${xmlEscape(piece)}</a:t></a:r>")
            }
        }
        val end = p.runs.lastOrNull()?.sizePt?.let { " sz=\"${(it * 100).toInt().coerceIn(100, 400000)}\"" }.orEmpty()
        return sb.append("<a:endParaRPr lang=\"en-US\"$end dirty=\"0\"/></a:p>").toString()
    }

    private fun text(run: SlideRun): String {
        val a = StringBuilder(" lang=\"en-US\"")
        run.sizePt?.let { a.append(" sz=\"${(it * 100).toInt().coerceIn(100, 400000)}\"") }
        a.append(if (run.bold) " b=\"1\"" else " b=\"0\"")
        a.append(if (run.italic) " i=\"1\"" else " i=\"0\"")
        if (run.underline) a.append(" u=\"sng\"")
        if (run.strike) a.append(" strike=\"sngStrike\"")
        if (run.smallCaps) a.append(" cap=\"small\"")
        if (run.spacingPt != 0f) a.append(" spc=\"${(run.spacingPt * 100).toInt()}\"")
        if (run.vertical != 0) a.append(" baseline=\"${if (run.vertical > 0) 30000 else -25000}\"")
        val fonts = run.font?.let { f -> xmlEscape(f).let { "<a:latin typeface=\"$it\"/><a:cs typeface=\"$it\"/>" } }.orEmpty()
        // A link has the colour of the text and not that of the links in the theme.
        val own = "<a:extLst><a:ext uri=\"{A12FA001-AC4F-418D-AE19-62706E023703}\"><ahyp:hlinkClr xmlns:ahyp=\"http://schemas.microsoft.com/office/drawing/2018/hyperlinkcolor\" val=\"tx\"/></a:ext></a:extLst>"
        val link = run.link?.let { "<a:hlinkClick r:id=\"${relation("hyperlink", it, external = true)}\">${if (run.color != null) own else ""}</a:hlinkClick>" }.orEmpty()
        val fill = (run.fill ?: run.color?.let { Fill.Solid(it) })?.let(::fill).orEmpty()
        return "<a:rPr$a dirty=\"0\">${run.outline?.let(::line).orEmpty()}$fill${run.shadow?.let(::shadow).orEmpty()}${run.highlight?.let { "<a:highlight>${color(it)}</a:highlight>" }.orEmpty()}$fonts$link</a:rPr>"
    }

    private fun table(t: TableLayout): String {
        val sb = StringBuilder("<a:tbl><a:tblPr/><a:tblGrid>${t.columnsPt.joinToString("") { "<a:gridCol w=\"${(it * 12700).toInt()}\"/>" }}</a:tblGrid>")
        // Which places are covered by a cell that begins elsewhere, and whether that one is in the same row.
        val covered = HashMap<Pair<Int, Int>, Boolean>()
        for ((r, row) in t.rows.withIndex()) {
            sb.append("<a:tr h=\"${((row.heightPt ?: 0f) * 12700).toInt()}\">")
            for (c in t.columnsPt.indices) {
                val cell = row.cells.firstOrNull { it.col == c && it.rowSpan > 0 }
                if (cell == null) {
                    val side = covered[r to c] == true
                    sb.append("<a:tc${if (side) " hMerge=\"1\"" else if (r to c in covered) " vMerge=\"1\"" else ""}><a:txBody><a:bodyPr/><a:lstStyle/><a:p/></a:txBody><a:tcPr/></a:tc>")
                    continue
                }
                for (rr in r until r + cell.rowSpan) for (cc in c until c + cell.span) if (rr != r || cc != c) covered[rr to cc] = cc != c
                val paragraphs = paragraphs(
                    cell.items.filterIsInstance<LayoutItem.Para>().map { p ->
                        SlideParagraph(
                            p.runs.map { r -> r.look.let { l -> SlideRun(r.text, l.bold, l.italic, l.underline, l.sizePt, l.color, l.font, l.strike, l.vertical, l.highlight, l.smallCaps, spacingPt = l.spacingPt, shadow = l.shadow, fill = l.fill, outline = l.outline) } }.ifEmpty { listOf(SlideRun("", sizePt = p.emptySizePt)) },
                            alignment = p.alignment, look = p.look, marker = p.label?.let { l -> SlideRun(l.text.trim(), sizePt = l.look.sizePt, color = l.look.color, font = l.look.font) },
                            numbering = p.numbering, number = p.number, startsList = p.startsList,
                        )
                    },
                )
                fun emu(v: Float) = (v * 12700).toInt()
                fun side(name: String, l: BorderLine?) = "<a:$name w=\"${emu(l?.widthPt ?: 1f)}\">${if (l == null) "<a:noFill/>" else solid(l.color ?: 0xFF000000)}</a:$name>"
                val d = cell.padding
                sb.append("<a:tc${if (cell.span > 1) " gridSpan=\"${cell.span}\"" else ""}${if (cell.rowSpan > 1) " rowSpan=\"${cell.rowSpan}\"" else ""}><a:txBody><a:bodyPr/><a:lstStyle/>$paragraphs</a:txBody>")
                sb.append("<a:tcPr marL=\"${emu(d.left)}\" marR=\"${emu(d.right)}\" marT=\"${emu(d.top)}\" marB=\"${emu(d.bottom)}\" anchor=\"${when (cell.vAlign) { 1 -> "ctr"; 2 -> "b"; else -> "t" }}\"${if (cell.turned == 0) "" else if (cell.turned == 270) " vert=\"vert270\"" else " vert=\"vert\""}>")
                sb.append(side("lnL", cell.left) + side("lnR", cell.right) + side("lnT", cell.top) + side("lnB", cell.bottom) + (cell.paint?.let(::fill) ?: cell.fill?.let(::solid) ?: "<a:noFill/>") + "</a:tcPr></a:tc>")
            }
            sb.append("</a:tr>")
        }
        return sb.append("</a:tbl>").toString()
    }
}

/** Indents of a list item at this [level] where a file does not say them. */
internal fun listLook(level: Int, bullet: Boolean, look: ParaLook = ParaLook()): ParaLook =
    if (bullet) look.copy(indentLeft = 27f + level * 31.5f, firstLine = -27f) else look.copy(indentLeft = level * 31.5f)
