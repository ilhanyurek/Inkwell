package com.office.core.pptx

import com.office.core.xml.XmlElement
import com.office.core.xml.XmlNode
import com.office.core.xml.XmlText
import com.office.core.xml.XmlWriter
import com.office.core.xml.withChildren
import com.office.core.zip.ZipPackage

/** Edits slide text in place, keeping every other part of the package untouched. */
object PptxEditor {

    /**
     * Replaces the text of shape [shapeId] on [slidePath] with [paragraphs]. Each new paragraph
     * reuses the paragraph and first-run formatting of the original paragraph at the same position
     * (or the last one), so the slide keeps its look.
     */
    fun replaceText(pkg: ZipPackage, slidePath: String, shapeId: String, paragraphs: List<String>): ZipPackage {
        val root = pkg.xml(slidePath) ?: return pkg
        var changed = false
        val updated = transform(root) { el ->
            if (el.localName != "sp" || el.path("nvSpPr", "cNvPr")?.attr("id") != shapeId) return@transform null
            val body = el.child("txBody") ?: return@transform null
            changed = true
            el.withChildren(el.children.map { if (it === body) newBody(body, paragraphs) else it })
        }
        if (!changed) return pkg
        val entries = LinkedHashMap(pkg.entries)
        entries[slidePath] = XmlWriter.write(updated, declaration = true).toByteArray(Charsets.UTF_8)
        return ZipPackage(entries)
    }

    private fun newBody(body: XmlElement, paragraphs: List<String>): XmlElement {
        val old = body.children("p")
        val aPrefix = old.firstOrNull()?.name?.substringBefore(':', "")?.let { if (it.isEmpty() || it == old.first().name) "" else "$it:" } ?: "a:"
        val kept = body.children.filter { it !is XmlElement || it.localName != "p" }
        val newParas = paragraphs.ifEmpty { listOf("") }.mapIndexed { i, text ->
            val template = old.getOrNull(minOf(i, old.lastIndex))
            val pPr = template?.child("pPr")
            val rPr = template?.children("r")?.firstOrNull()?.child("rPr") ?: template?.child("endParaRPr")?.let {
                XmlElement(it.name.replace("endParaRPr", "rPr"), it.attributes, it.children)
            }
            val end = template?.child("endParaRPr")
            val children = ArrayList<XmlNode>()
            pPr?.let { children += it }
            if (text.isNotEmpty()) {
                val run = ArrayList<XmlNode>()
                rPr?.let { run += it }
                run += XmlElement("${aPrefix}t", emptyMap(), listOf(XmlText(text)))
                children += XmlElement("${aPrefix}r", emptyMap(), run)
            }
            end?.let { children += it }
            XmlElement("${aPrefix}p", emptyMap(), children)
        }
        // Keep bodyPr/lstStyle first, then the new paragraphs.
        return body.withChildren(kept + newParas)
    }

    /** Rebuilds the tree, replacing any element for which [replace] returns a new element. */
    private fun transform(el: XmlElement, replace: (XmlElement) -> XmlElement?): XmlElement {
        replace(el)?.let { return it }
        var changed = false
        val kids = el.children.map { c ->
            if (c is XmlElement) transform(c, replace).also { if (it !== c) changed = true } else c
        }
        return if (changed) el.withChildren(kids) else el
    }
}
