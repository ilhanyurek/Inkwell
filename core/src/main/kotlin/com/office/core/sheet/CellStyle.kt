package com.office.core.sheet

enum class HAlign { LEFT, CENTER, RIGHT }

/** One edge of a cell. [style] is Excel's word for the line: `thin`, `medium`, `thick`, `double`, `dotted`, `dashed`… */
data class BorderSide(val style: String = "thin", val color: Long? = null) {
    /** Thickness on the screen, in units of a thin line. */
    val width: Float get() = when {
        style == "hair" -> 0.5f
        style.startsWith("medium") || style == "slantDashDot" -> 2f
        style == "thick" || style == "double" -> 3f
        else -> 1f
    }
}

data class CellBorders(val left: BorderSide? = null, val top: BorderSide? = null, val right: BorderSide? = null, val bottom: BorderSide? = null) {
    val isEmpty: Boolean get() = left == null && top == null && right == null && bottom == null

    companion object {
        private val SIDE = BorderSide("thin", 0xFF999999)
        /** A thin line all around, which is what the border button gives. */
        val BOX = CellBorders(SIDE, SIDE, SIDE, SIDE)
    }
}

/** Visual formatting of a cell. Colours are ARGB. */
data class CellStyle(
    val bold: Boolean = false,
    val italic: Boolean = false,
    val underline: Boolean = false,
    val strike: Boolean = false,
    val fontColor: Long? = null,
    val fontSizePt: Float? = null,
    val fill: Long? = null,
    val borders: CellBorders? = null,
    val hAlign: HAlign? = null,
    val wrap: Boolean = false,
    /** Excel number format code, e.g. `#,##0.00` or `dd.mm.yyyy`; null means General. */
    val numFmt: String? = null,
    /**
     * Index of the cellXfs record this style was read from. Saving takes over from that record whatever is not
     * modelled here (font name, vertical alignment, protection…), also after the style was changed.
     */
    val sourceXf: Int? = null,
) {
    val isDefault: Boolean get() = this == DEFAULT

    val border: Boolean get() = borders != null

    companion object {
        val DEFAULT = CellStyle()
    }
}
