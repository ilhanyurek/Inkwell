package com.office.core.docx

import com.office.core.text.Alignment
import com.office.core.xml.XmlElement

/** Where the frames around paragraphs and the tables stand that the text goes around. */
internal object FramePlace {
    /** The place that a `w:framePr` says. */
    fun of(e: XmlElement): PicturePlace {
        val across = pt(e, "hSpace") ?: 0f
        val down = pt(e, "vSpace") ?: 0f
        val wrap = when (e.attr("wrap")) { "notBeside" -> PicturePlace.Wrap.LINES; "through", "none" -> PicturePlace.Wrap.NONE; else -> PicturePlace.Wrap.SIDES }
        // A large first letter may stand in the margin in front of its paragraph.
        if (e.attr("dropCap") == "margin") return PicturePlace(PicturePlace.From.BEFORE, 0f, Alignment.END, PicturePlace.From.TEXT, 0f, null, wrap, left = across, top = down, right = across, bottom = down)
        return PicturePlace(
            from(e.attr("hAnchor"), PicturePlace.From.TEXT), pt(e, "x") ?: 0f, along(e.attr("xAlign")),
            from(e.attr("vAnchor"), PicturePlace.From.MARGIN), pt(e, "y") ?: 0f, along(e.attr("yAlign")),
            wrap, left = across, top = down, right = across, bottom = down, onPaper = true,
        )
    }

    /** The place that a `w:tblpPr` says, or null when it only has distances. */
    fun ofTable(e: XmlElement): PicturePlace? {
        if (PLACES.none { e.attr(it) != null }) return null
        return PicturePlace(
            from(e.attr("horzAnchor"), PicturePlace.From.TEXT), pt(e, "tblpX") ?: 0f, along(e.attr("tblpXSpec")),
            from(e.attr("vertAnchor"), PicturePlace.From.MARGIN), pt(e, "tblpY") ?: 0f, along(e.attr("tblpYSpec")),
            PicturePlace.Wrap.SIDES, left = pt(e, "leftFromText") ?: 0f, top = pt(e, "topFromText") ?: 0f, right = pt(e, "rightFromText") ?: 0f, bottom = pt(e, "bottomFromText") ?: 0f, onPaper = true,
        )
    }

    private fun pt(e: XmlElement, name: String) = e.attr(name)?.toFloatOrNull()?.div(20f)

    private fun from(name: String?, plain: PicturePlace.From) = when (name) { "page" -> PicturePlace.From.PAGE; "margin" -> PicturePlace.From.MARGIN; "text" -> PicturePlace.From.TEXT; else -> plain }

    private fun along(name: String?): Alignment? = when (name) {
        "left", "top", "inside" -> Alignment.START
        "center" -> Alignment.CENTER
        "right", "bottom", "outside" -> Alignment.END
        else -> null
    }

    private val PLACES = listOf("horzAnchor", "vertAnchor", "tblpX", "tblpY", "tblpXSpec", "tblpYSpec")
}
