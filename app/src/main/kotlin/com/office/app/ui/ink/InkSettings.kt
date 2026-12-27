package com.office.app.ui.ink

import android.content.Context
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.office.app.R
import com.office.core.ink.Dash
import com.office.core.ink.Paper
import com.office.core.ink.PaperStyle
import com.office.core.ink.Pen
import org.json.JSONArray
import org.json.JSONObject

enum class InkTool { PEN, HIGHLIGHTER, ERASER, LASSO, SHAPE, TEXT, LASER }

enum class EraserKind {
    /** Rubs out only what it touches. */
    PRECISE,
    /** Takes away whole lines. */
    STROKE,
}

enum class ShapeChoice { AUTO, LINE, ARROW, RECTANGLE, ELLIPSE, TRIANGLE }

/** What the pen does on the page while its button is held. */
enum class PenButton(val title: Int) {
    ERASER(R.string.pdf_mark_erase),
    LASSO(R.string.ink_select),
    NOTHING(R.string.pen_button_nothing),
}

/** What one finger does on a page, as the user chooses it: see [InkPrefs.fingerDraws]. */
enum class FingerUse(val draws: Boolean?, val title: Int, val detail: Int) {
    AUTO(null, R.string.pen_finger_auto, R.string.pen_finger_auto_desc),
    ALWAYS(true, R.string.pen_finger_always, R.string.pen_finger_always_desc),
    NEVER(false, R.string.pen_finger_never, R.string.pen_finger_never_desc),
}

/** The sheets a note can have, in points. */
enum class PageSize(val width: Float, val height: Float) {
    A4(595f, 842f),
    A5(420f, 595f),
    LETTER(612f, 792f),
}

/** What the list of notes is sorted by. */
enum class NoteOrder { CHANGED, CREATED, NAME }

@Immutable
data class PenStyle(val pen: Pen, val color: Int, val width: Float, val dash: Dash = Dash.SOLID)

/** A colour to choose, and how it looks on the page: black ink is white on a dark sheet. */
@Immutable
data class InkColor(val rgb: Int, val shown: Int)

/** How the writing tools are set. */
@Immutable
data class InkPrefs(
    val tool: InkTool = InkTool.PEN,
    val pen: Pen = Pen.BALLPOINT,
    /** Every pen remembers its own colour and thickness. */
    val pens: Map<Pen, PenStyle> = DEFAULT_PENS,
    /** Pens the user keeps at hand. */
    val favourites: List<PenStyle> = DEFAULT_FAVOURITES,
    val eraser: EraserKind = EraserKind.PRECISE,
    /** Across, in dp on the screen. */
    val eraserSize: Float = 18f,
    val eraseHighlighterOnly: Boolean = false,
    val shape: ShapeChoice = ShapeChoice.AUTO,
    val shapeFill: Boolean = false,
    /** The line of the shapes. They have their own, so that a red frame does not leave the pen red. */
    val shapeStyle: PenStyle = PenStyle(Pen.BALLPOINT, 0x1A1D23, 1.2f),
    val straightHighlighter: Boolean = false,
    /** 0 to 1: how strongly shaky lines are smoothed. */
    val smoothing: Float = 0.35f,
    /** Holding the pen still at the end of a line turns it into a clean shape. */
    val holdForShape: Boolean = true,
    /** Null: fingers draw until a pen is used for the first time, then only the pen does. */
    val fingerDraws: Boolean? = null,
    val penSeen: Boolean = false,
    val button: PenButton = PenButton.ERASER,
    /** A click of the button opens a menu at the tip of the pen. */
    val quickMenu: Boolean = true,
    /** While the pens are out, a touch at the edge of the screen does not leave the page: see [StrayTouchGuard]. */
    val guardEdges: Boolean = true,
    val textSize: Float = 16f,
    val textColor: Int = 0x1A1D23,
    val textBold: Boolean = false,
    /** Colours picked with the colour wheel, newest first. */
    val ownColors: List<Int> = emptyList(),
    /** What the next new note is made of. */
    val paper: Paper = Paper(),
    /** Null until chosen: a small sheet on phones, a large one on tablets. */
    val pageSize: PageSize? = null,
    val landscape: Boolean = false,
    val order: NoteOrder = NoteOrder.CHANGED,
    /** The user knows how fingers and pen work here. */
    val hintSeen: Boolean = false,
) {
    val drawsWithFinger: Boolean get() = fingerDraws ?: !penSeen
    val style: PenStyle get() = pens[pen] ?: DEFAULT_PENS.getValue(pen)
    val marker: PenStyle get() = pens[Pen.HIGHLIGHTER] ?: DEFAULT_PENS.getValue(Pen.HIGHLIGHTER)

    /** The line that the tool in hand draws; null for the tools that draw none. */
    val drawn: PenStyle? get() = when (tool) {
        InkTool.PEN -> style
        InkTool.HIGHLIGHTER -> marker
        InkTool.SHAPE -> shapeStyle
        else -> null
    }

    /** Changes the line in hand. With a tool that draws none it is the pen's, and the pen is taken in hand. */
    fun drawing(change: PenStyle.() -> PenStyle): InkPrefs = when (tool) {
        InkTool.HIGHLIGHTER -> withStyle(marker.change())
        InkTool.SHAPE -> copy(shapeStyle = shapeStyle.change())
        else -> withStyle(style.change()).copy(tool = InkTool.PEN)
    }

    /** The colour of what is written next. */
    val color: Int? get() = if (tool == InkTool.TEXT) textColor else drawn?.color
    fun colored(rgb: Int): InkPrefs = if (tool == InkTool.TEXT) copy(textColor = rgb) else drawing { copy(color = rgb) }

    fun withStyle(s: PenStyle): InkPrefs = copy(pens = pens + (s.pen to s))

    /** Takes a pen in hand. */
    fun using(s: PenStyle): InkPrefs = withStyle(s).let { if (s.pen == Pen.HIGHLIGHTER) it.copy(tool = InkTool.HIGHLIGHTER) else it.copy(tool = InkTool.PEN, pen = s.pen) }

    /** The colours to choose from for the tool in hand, on a sheet of this colour. */
    fun palette(paper: Int): List<InkColor> =
        if (tool == InkTool.HIGHLIGHTER) (among(MARKER_COLORS, marker.color)).map { InkColor(it, it) }
        else onPaper(among(COLORS, color), color, paper)

    /** The user's own colours first, and the one in use even if it is neither theirs nor the app's. */
    private fun among(colors: List<Int>, now: Int?): List<Int> = (listOfNotNull(now.takeIf { it !in ownColors }) + ownColors).filter { it !in colors } + colors

    /** Remembers a colour picked with the colour wheel. */
    fun withOwnColor(rgb: Int): InkPrefs = copy(ownColors = (listOf(rgb) + (ownColors - rgb)).take(OWN_COLORS))

    companion object {
        /** Black, white, greys and clear colours that also look right in print. */
        val COLORS = listOf(
            0x1A1D23, 0x5B6472, 0xFFFFFF, 0xD93A2B, 0xF97316, 0xEAB308, 0x16A34A, 0x0F766E,
            0x0EA5E9, 0x2563EB, 0x1E3A8A, 0x7C3AED, 0xDB2777, 0x92400E,
        )
        val MARKER_COLORS = listOf(0xFFE14D, 0x8CE99A, 0x7DD3FC, 0xFDA4AF, 0xFDBA74, 0xD8B4FE)

        /** How colours look on a sheet of this colour. A dark one has no second white beside the black that turned white. */
        fun onPaper(colors: List<Int>, now: Int?, paper: Int): List<InkColor> {
            val dark = Paper(color = paper).dark
            return colors.filter { !dark || it != Paper.WHITE || it == now }.map { InkColor(it, if (dark) Paper.readable(it, paper) else it) }
        }

        val DEFAULT_PENS = mapOf(
            Pen.BALLPOINT to PenStyle(Pen.BALLPOINT, 0x1A1D23, 1.2f),
            Pen.FOUNTAIN to PenStyle(Pen.FOUNTAIN, 0x1E3A8A, 1.5f),
            Pen.BRUSH to PenStyle(Pen.BRUSH, 0x1A1D23, 3.5f),
            Pen.CALLIGRAPHY to PenStyle(Pen.CALLIGRAPHY, 0x1A1D23, 2.8f),
            Pen.PENCIL to PenStyle(Pen.PENCIL, 0x3A3F47, 1.4f),
            Pen.HIGHLIGHTER to PenStyle(Pen.HIGHLIGHTER, 0xFFE14D, 12f),
        )
        val DEFAULT_FAVOURITES = listOf(
            PenStyle(Pen.BALLPOINT, 0x1A1D23, 1.2f),
            PenStyle(Pen.BALLPOINT, 0xD93A2B, 1.2f),
            PenStyle(Pen.FOUNTAIN, 0x1E3A8A, 1.5f),
        )

        /** The thinnest and the thickest line of a pen, in points. */
        fun widths(pen: Pen): ClosedFloatingPointRange<Float> = when (pen) {
            Pen.HIGHLIGHTER -> 4f..30f
            Pen.BRUSH, Pen.CALLIGRAPHY -> 1f..14f
            else -> 0.4f..8f
        }

        /** Thin, medium and thick for a pen. */
        fun presets(pen: Pen): List<Float> = when (pen) {
            Pen.BALLPOINT -> listOf(0.8f, 1.2f, 2.2f)
            Pen.FOUNTAIN -> listOf(1f, 1.5f, 2.6f)
            Pen.BRUSH -> listOf(2f, 3.5f, 6.5f)
            Pen.CALLIGRAPHY -> listOf(1.8f, 2.8f, 5f)
            Pen.PENCIL -> listOf(0.9f, 1.4f, 2.6f)
            Pen.HIGHLIGHTER -> listOf(8f, 12f, 18f)
        }

        private const val OWN_COLORS = 8
    }
}

/** Keeps [InkPrefs] between sessions; shared by the note editor and the PDF pen mode. */
class InkSettings(context: Context) {
    private val store = context.getSharedPreferences("ink", Context.MODE_PRIVATE)

    var prefs: InkPrefs by mutableStateOf(runCatching { read(store.getString("prefs", null)) }.getOrDefault(InkPrefs()))
        private set

    fun update(change: InkPrefs.() -> InkPrefs) {
        val next = prefs.change()
        if (next == prefs) return
        prefs = next
        store.edit().putString("prefs", write(next)).apply()
    }

    private fun style(s: PenStyle) = JSONObject().put("pen", s.pen.code).put("color", s.color).put("width", s.width.toDouble()).put("dash", s.dash.code)
    private fun style(o: JSONObject) = PenStyle(Pen.of(o.getInt("pen")), o.getInt("color"), o.getDouble("width").toFloat(), Dash.of(o.optInt("dash")))

    private fun write(p: InkPrefs): String = JSONObject().apply {
        put("tool", p.tool.name); put("pen", p.pen.code)
        put("pens", JSONArray(p.pens.values.map(::style)))
        put("favourites", JSONArray(p.favourites.map(::style)))
        put("eraser", p.eraser.name); put("eraserSize", p.eraserSize.toDouble()); put("markerOnly", p.eraseHighlighterOnly)
        put("shape", p.shape.name); put("fill", p.shapeFill); put("shapeStyle", style(p.shapeStyle)); put("straight", p.straightHighlighter)
        put("smoothing", p.smoothing.toDouble()); put("hold", p.holdForShape)
        p.fingerDraws?.let { put("finger", it) }
        put("penSeen", p.penSeen); put("button", p.button.name); put("quick", p.quickMenu); put("guard", p.guardEdges)
        put("textSize", p.textSize.toDouble()); put("textColor", p.textColor); put("textBold", p.textBold)
        put("own", JSONArray(p.ownColors))
        put("paper", p.paper.style.name); put("paperColor", p.paper.color); put("spacing", p.paper.spacing.toDouble())
        p.pageSize?.let { put("page", it.name) }
        put("landscape", p.landscape); put("hintSeen", p.hintSeen); put("order", p.order.name)
    }.toString()

    private fun read(json: String?): InkPrefs {
        if (json == null) return InkPrefs()
        val o = JSONObject(json)
        val d = InkPrefs()
        fun <T : Enum<T>> named(key: String, all: List<T>, default: T) = all.firstOrNull { it.name == o.optString(key) } ?: default
        fun styles(key: String) = o.optJSONArray(key)?.let { a -> (0 until a.length()).map { style(a.getJSONObject(it)) } }
        // The laser is for showing something once; the next session starts with a pen.
        val tool = named("tool", InkTool.entries, d.tool).let { if (it == InkTool.LASER || it == InkTool.LASSO || it == InkTool.ERASER) InkTool.PEN else it }
        return InkPrefs(
            tool = tool,
            pen = Pen.of(o.optInt("pen", d.pen.code)).let { if (it == Pen.HIGHLIGHTER) d.pen else it },
            pens = d.pens + styles("pens").orEmpty().associateBy { it.pen },
            favourites = styles("favourites") ?: d.favourites,
            eraser = named("eraser", EraserKind.entries, d.eraser),
            eraserSize = o.optDouble("eraserSize", d.eraserSize.toDouble()).toFloat(),
            eraseHighlighterOnly = o.optBoolean("markerOnly"),
            shape = named("shape", ShapeChoice.entries, d.shape),
            shapeFill = o.optBoolean("fill"),
            shapeStyle = o.optJSONObject("shapeStyle")?.let(::style) ?: d.shapeStyle,
            straightHighlighter = o.optBoolean("straight"),
            smoothing = o.optDouble("smoothing", d.smoothing.toDouble()).toFloat().coerceIn(0f, 1f),
            holdForShape = o.optBoolean("hold", d.holdForShape),
            fingerDraws = if (o.has("finger")) o.getBoolean("finger") else null,
            penSeen = o.optBoolean("penSeen"),
            button = named("button", PenButton.entries, d.button),
            quickMenu = o.optBoolean("quick", d.quickMenu),
            guardEdges = o.optBoolean("guard", d.guardEdges),
            textSize = o.optDouble("textSize", d.textSize.toDouble()).toFloat(),
            textColor = o.optInt("textColor", d.textColor),
            textBold = o.optBoolean("textBold"),
            ownColors = o.optJSONArray("own")?.let { a -> (0 until a.length()).map(a::getInt) }.orEmpty(),
            paper = Paper(named("paper", PaperStyle.entries, d.paper.style), o.optInt("paperColor", d.paper.color), o.optDouble("spacing", d.paper.spacing.toDouble()).toFloat()),
            pageSize = PageSize.entries.firstOrNull { it.name == o.optString("page") },
            landscape = o.optBoolean("landscape"),
            hintSeen = o.optBoolean("hintSeen"),
            order = named("order", NoteOrder.entries, d.order),
        )
    }
}
