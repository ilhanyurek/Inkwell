package com.office.core.pptx

import com.office.core.drawing.Fill
import com.office.core.drawing.Palette
import com.office.core.drawing.Theme
import com.office.core.drawing.yes
import com.office.core.xml.XmlElement
import com.office.core.zip.ZipPackage
import java.io.InputStream

/** Reads PowerPoint presentations: the slides with everything their layouts, masters and themes say about them. */
object PptxReader {

    fun read(input: InputStream): Presentation = read(ZipPackage.read(input))

    fun read(pkg: ZipPackage): Presentation = SlideReader(pkg).presentation()
}

private class SlideReader(private val pkg: ZipPackage) {

    private class Backdrop(val shapes: List<SlideShape>, val numbered: Boolean)

    private val presentationPath = pkg.relationships("").values.firstOrNull { it.type.endsWith("/officeDocument") }?.target ?: "ppt/presentation.xml"
    private val pres = pkg.xml(presentationPath) ?: throw IllegalArgumentException("Missing presentation part")
    private val presRels = pkg.relationships(presentationPath)
    private val source = DrawingSource(pkg, pres.child("defaultTextStyle")) { presRels.target("tableStyles")?.let(::xml) }
    private val themes = HashMap<String?, Theme>()
    private val backdrops = HashMap<Any, Backdrop>()

    private fun xml(path: String): XmlElement? = source.xml(path)

    private fun part(path: String?): DrawingPart? = source.part(path)

    fun presentation(): Presentation {
        val size = pres.child("sldSz")
        val ids = pres.child("sldIdLst")?.children("sldId").orEmpty().mapNotNull { id -> (id.attr("r:id") ?: id.attr("id"))?.let { presRels[it]?.target } }
        val first = pres.attr("firstSlideNum")?.toIntOrNull() ?: 1
        val slides = ids.mapIndexedNotNull { i, path -> xml(path)?.let { slide(DrawingPart(path, it, pkg.relationships(path)), first + i) } }
        return Presentation(size?.attr("cx")?.toLongOrNull()?.takeIf { it > 0 } ?: 12192000L, size?.attr("cy")?.toLongOrNull()?.takeIf { it > 0 } ?: 6858000L, slides)
    }

    private fun slide(part: DrawingPart, number: Int): Slide {
        val layout = part(part.target("slideLayout"))
        val master = part(layout?.target("slideMaster"))
        val common = themes.getOrPut(master?.path) {
            val path = master?.target("theme") ?: presRels.target("theme")
            if (path == null) Theme.read(null) else Theme.read(xml(path), source.pictures(path))
        }
        val theme = source.own(layout?.let { source.own(common, it.rels) } ?: common, part.rels)
        val own = part.root.path("clrMapOvr", "overrideClrMapping") ?: layout?.root?.path("clrMapOvr", "overrideClrMapping")
        val map = Palette.map(own ?: master?.root?.child("clrMap"))
        val palette = Palette(theme, map)

        val scene = Scene(source, part, layout, master, palette, number)
        val shapes = part.root.path("cSld", "spTree")?.let(scene::shapes).orEmpty() + part.root.path("cSld", "controls")?.let(scene::shapes).orEmpty()
        val background = listOfNotNull(part, layout, master).firstNotNullOfOrNull { p -> Scene(source, p, null, null, palette, number).background() }

        val backdrop = if (layout == null || !part.showsMaster) emptyList() else {
            val key = listOf(layout.path, map, theme)
            val known = backdrops[key]
            (known?.takeIf { !it.numbered } ?: backdrop(layout, master, palette, number).also { backdrops[key] = it }).shapes
        }
        val notes = part.target("notesSlide")?.let(::xml)
            ?.descendants("sp")?.filter { sp -> sp.path("nvSpPr", "nvPr", "ph")?.attr("type") == "body" }
            ?.joinToString("\n") { sp -> sp.child("txBody")?.children("p").orEmpty().joinToString("\n", transform = ::plain) }.orEmpty()
        return Slide(shapes, background.takeIf { it != Fill.None }, notes.trim(), part.path, backdrop, part.root.attr("show").let { it != null && !it.yes() })
    }

    private fun plain(p: XmlElement): String = p.elements.joinToString("") { if (it.localName == "br") "\n" else it.child("t")?.text().orEmpty() }

    /** What the master and the layout show themselves; the places they leave for the slide to fill are not part of it. */
    private fun backdrop(layout: DrawingPart, master: DrawingPart?, palette: Palette, number: Int): Backdrop {
        var numbered = false
        val shapes = listOfNotNull(master.takeIf { layout.showsMaster }, layout).flatMap { p ->
            val scene = Scene(source, p, null, master, palette, number, empty = true)
            p.root.path("cSld", "spTree")?.let(scene::shapes).orEmpty().also { if (scene.numbered) numbered = true }
        }
        return Backdrop(shapes, numbered)
    }
}
