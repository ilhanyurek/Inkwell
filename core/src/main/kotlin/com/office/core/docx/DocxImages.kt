package com.office.core.docx

import com.office.core.text.Alignment
import com.office.core.text.Embed
import com.office.core.text.EmbedKind
import com.office.core.text.EmbedMedia
import com.office.core.xml.XmlElement
import com.office.core.xml.XmlParser
import com.office.core.zip.ZipPackage
import kotlin.random.Random

/** The part of a picture that is shown, as shares of its size cut off at each side, and the degrees it is turned clockwise. */
data class PictureView(val left: Float = 0f, val top: Float = 0f, val right: Float = 0f, val bottom: Float = 0f, val turned: Float = 0f) {
    val cropped: Boolean get() = left > 0f || top > 0f || right > 0f || bottom > 0f
}

/** Where a picture stands that is not part of the text: [x] and [y] are points from [xFrom] and [yFrom] unless it is aligned there. */
data class PicturePlace(
    val xFrom: From, val x: Float, val xAlign: Alignment?,
    val yFrom: From, val y: Float, /** Top, middle or bottom, as start, centre and end. */ val yAlign: Alignment?,
    val wrap: Wrap,
    val behind: Boolean = false,
    /** Of two that cover each other one sees the one with the higher number. */
    val order: Long = 0L,
    /** The room that the text leaves free at each side, in points. */
    val left: Float = 9f, val top: Float = 0f, val right: Float = 9f, val bottom: Float = 0f,
    /** Its width and height when they are shares of something on the page. */
    val wide: Share? = null, val high: Share? = null,
    /** What its place is moved on, as a share of what it is counted from. */
    val xPart: Float? = null, val yPart: Float? = null,
    /** The edge that the text follows, as shares of the width and height of the picture, where it is not a box. */
    val edge: List<Pair<Float, Float>>? = null,
    /** False when it stands in a cell of a table without being part of it, so that the cell does not grow with it. */
    val inCell: Boolean = true,
    /** Where the text goes along it. */
    val side: Side = Side.BOTH,
    /** It is moved down when it would begin above the paper. */
    val onPaper: Boolean = false,
) {
    data class Share(val of: From, val part: Float)

    /** The whole page, the room for text on it, the text itself, or the margins in front of the text and behind it. */
    enum class Side { BOTH, LEFT, RIGHT, LARGEST }

    enum class From { PAGE, MARGIN, TEXT, BEFORE, AFTER }

    /** How the text goes around the picture: not at all, only above and below, or also beside it. */
    enum class Wrap { NONE, LINES, SIDES }
}

/** Finds the picture bytes behind image embeds and builds embeds for newly inserted pictures. */
object DocxImages {

    const val EMU_PER_PX = 9525L

    /** The picture of an image embed: from the embed itself when newly inserted, else from [pkg]. */
    fun bytes(embed: Embed, pkg: ZipPackage?): ByteArray? {
        embed.media?.let { return it.bytes }
        if (pkg == null || embed.kind != EmbedKind.IMAGE) return null
        val root = runCatching { XmlParser.parse(embed.xml) }.getOrNull() ?: return null
        // OpenDocument: <draw:frame><draw:image xlink:href="Pictures/…"/></draw:frame>
        (if (root.localName == "image") root else root.descendants("image").firstOrNull())?.attr("xlink:href")?.let { href ->
            return pkg.bytes(href.removePrefix("./"))
        }
        val relId = root.descendants("blip").firstNotNullOfOrNull { it.attr("r:embed") ?: it.attr("embed") }
            ?: root.descendants("imagedata").firstNotNullOfOrNull { it.attr("r:id") }
            ?: return null
        val rel = pkg.relationships(DocxReader.mainPart(pkg))[relId] ?: return null
        if (rel.external) return null
        return pkg.bytes(rel.target)
    }

    /** Display size in EMU from `wp:extent`, if present. */
    fun extent(embed: Embed): Pair<Long, Long>? {
        val root = runCatching { XmlParser.parse(embed.xml) }.getOrNull() ?: return null
        if (root.localName == "frame") {
            val w = com.office.core.odf.Odf.toEmu(root.attr("svg:width")) ?: return null
            val h = com.office.core.odf.Odf.toEmu(root.attr("svg:height")) ?: return null
            return if (w > 0 && h > 0) w to h else null
        }
        return extent(root)
    }

    internal fun extent(root: XmlElement): Pair<Long, Long>? {
        val ext = root.descendants("extent").firstOrNull()
        if (ext != null) {
            val cx = ext.attr("cx")?.toLongOrNull() ?: return null
            val cy = ext.attr("cy")?.toLongOrNull() ?: return null
            return if (cx > 0 && cy > 0) cx to cy else null
        }
        // Drawings of older versions of Word have their size in a style, as on a web page.
        for (shape in root.descendants("shape") + root.descendants("rect")) {
            val style = css(shape.attr("style"))
            val w = length(style["width"]) ?: continue
            val h = length(style["height"]) ?: continue
            if (w > 0 && h > 0) return (w * 12700).toLong() to (h * 12700).toLong()
        }
        return null
    }

    internal fun css(style: String?): Map<String, String> =
        style.orEmpty().split(';').mapNotNull { p -> p.split(':', limit = 2).takeIf { it.size == 2 }?.let { (k, v) -> k.trim().lowercase() to v.trim() } }.toMap()

    /** A length of a style in points. One without a unit counts [plain] points for each. */
    internal fun length(v: String?, plain: Float = 0.75f): Float? {
        val m = Regex("^(-?[0-9.]+)([a-z]*)$").find(v?.trim()?.lowercase() ?: return null) ?: return null
        val n = m.groupValues[1].toFloatOrNull() ?: return null
        return when (m.groupValues[2]) { "pt" -> n; "in" -> n * 72; "cm" -> n * 28.3465f; "mm" -> n * 2.83465f; "px" -> n * 0.75f; "" -> n * plain; "pc", "pi" -> n * 12; "emu" -> n / 12700; else -> null }
    }

    /** How much of the picture is shown, and which way up. Word turns photos taken upright this way. */
    fun view(embed: Embed): PictureView = view(runCatching { XmlParser.parse(embed.xml) }.getOrNull())

    internal fun view(root: XmlElement?): PictureView {
        val pic = root?.descendants("pic")?.firstOrNull() ?: return PictureView()
        val crop = pic.descendants("srcRect").firstOrNull()
        fun share(name: String) = ((crop?.attr(name)?.toFloatOrNull() ?: 0f) / 100_000f).coerceIn(0f, 0.95f)
        val turned = pic.child("spPr")?.child("xfrm")?.attr("rot")?.toFloatOrNull()?.div(60_000f) ?: 0f
        val view = PictureView(share("l"), share("t"), share("r"), share("b"), ((turned % 360f) + 360f) % 360f)
        return if (view.left + view.right >= 1f || view.top + view.bottom >= 1f) view.copy(left = 0f, top = 0f, right = 0f, bottom = 0f) else view
    }

    /** Where a floating picture or text box stands; null when it is part of the text. */
    internal fun place(root: XmlElement): PicturePlace? {
        val anchor = root.descendants("anchor").firstOrNull()
        if (anchor == null) {
            val style = (root.descendants("shape") + root.descendants("rect")).firstOrNull()?.attr("style")?.let(::css) ?: return null
            if (style["position"] != "absolute") return null
            fun from(v: String?) = when (v) { "page" -> PicturePlace.From.PAGE; "margin" -> PicturePlace.From.MARGIN; else -> PicturePlace.From.TEXT }
            val wrap = (root.descendants("wrap").firstOrNull()?.attr("type")).let {
                when (it) { "square", "tight", "through" -> PicturePlace.Wrap.SIDES; "topAndBottom" -> PicturePlace.Wrap.LINES; else -> PicturePlace.Wrap.NONE }
            }
            return PicturePlace(
                from(style["mso-position-horizontal-relative"]), length(style["margin-left"]) ?: 0f, align(style["mso-position-horizontal"]),
                from(style["mso-position-vertical-relative"]), length(style["margin-top"]) ?: 0f, align(style["mso-position-vertical"]),
                wrap, style["z-index"]?.startsWith("-") == true,
            )
        }
        fun from(e: XmlElement?) = when (e?.attr("relativeFrom")) {
            "page", "leftMargin", "topMargin", "insideMargin" -> PicturePlace.From.PAGE
            "margin", "rightMargin", "bottomMargin", "outsideMargin" -> PicturePlace.From.MARGIN
            else -> PicturePlace.From.TEXT
        }
        val h = anchor.child("positionH")
        val v = anchor.child("positionV")
        val wrap = when {
            anchor.child("wrapTopAndBottom") != null -> PicturePlace.Wrap.LINES
            anchor.child("wrapSquare") != null || anchor.child("wrapTight") != null || anchor.child("wrapThrough") != null -> PicturePlace.Wrap.SIDES
            else -> PicturePlace.Wrap.NONE
        }
        fun offset(e: XmlElement?) = (e?.child("posOffset")?.text()?.trim()?.toFloatOrNull() ?: 0f) / 12700f
        return PicturePlace(
            from(h), offset(h), align(h?.child("align")?.text()?.trim()),
            from(v), offset(v), align(v?.child("align")?.text()?.trim()),
            wrap, anchor.attr("behindDoc").let { it == "1" || it == "true" },
        )
    }

    internal fun align(v: String?): Alignment? = when (v) {
        "left", "top", "inside" -> Alignment.START
        "center" -> Alignment.CENTER
        "right", "bottom", "outside" -> Alignment.END
        else -> null
    }

    /**
     * An inline picture run for [bytes] ([extension] like `png` or `jpeg`), shown [widthPx] × [heightPx]
     * pixels at 96 dpi but at most [maxWidthPx] wide.
     */
    fun newImage(bytes: ByteArray, extension: String, widthPx: Int, heightPx: Int, maxWidthPx: Int = 600): Embed {
        val tag = Random.nextLong(0x10000000L, 0xFFFFFFFFL).toString(16)
        val relId = "rIdInkwell$tag"
        val ext = extension.lowercase().let { if (it == "jpg") "jpeg" else it }
        val fileName = "inkwell_$tag.$ext"
        val scale = if (widthPx > maxWidthPx) maxWidthPx.toDouble() / widthPx else 1.0
        val cx = (widthPx * scale * EMU_PER_PX).toLong().coerceAtLeast(EMU_PER_PX)
        val cy = (heightPx * scale * EMU_PER_PX).toLong().coerceAtLeast(EMU_PER_PX)
        val docPrId = (tag.takeLast(6).toLong(16) % 1_000_000L) + 10_000
        val xml = """<w:r xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"><w:drawing>""" +
            """<wp:inline distT="0" distB="0" distL="0" distR="0" xmlns:wp="http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing">""" +
            """<wp:extent cx="$cx" cy="$cy"/><wp:docPr id="$docPrId" name="Picture $docPrId"/>""" +
            """<a:graphic xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main"><a:graphicData uri="http://schemas.openxmlformats.org/drawingml/2006/picture">""" +
            """<pic:pic xmlns:pic="http://schemas.openxmlformats.org/drawingml/2006/picture"><pic:nvPicPr><pic:cNvPr id="0" name="$fileName"/><pic:cNvPicPr/></pic:nvPicPr>""" +
            """<pic:blipFill><a:blip r:embed="$relId" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"/><a:stretch><a:fillRect/></a:stretch></pic:blipFill>""" +
            """<pic:spPr><a:xfrm><a:off x="0" y="0"/><a:ext cx="$cx" cy="$cy"/></a:xfrm><a:prstGeom prst="rect"><a:avLst/></a:prstGeom></pic:spPr></pic:pic>""" +
            """</a:graphicData></a:graphic></wp:inline></w:drawing></w:r>"""
        return Embed(EmbedKind.IMAGE, xml, label = fileName, media = EmbedMedia(relId, fileName, bytes, contentType(ext)))
    }

    fun contentType(ext: String) = when (ext.lowercase()) {
        "jpg", "jpeg" -> "image/jpeg"
        "gif" -> "image/gif"
        "webp" -> "image/webp"
        "bmp" -> "image/bmp"
        else -> "image/png"
    }
}
