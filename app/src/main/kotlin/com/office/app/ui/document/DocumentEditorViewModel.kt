package com.office.app.ui.document

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.office.app.AppContainer
import com.office.app.R
import com.office.app.data.Draft
import com.office.app.data.DraftAutosaver
import com.office.app.data.DraftStore
import com.office.app.data.FileInfo
import com.office.app.export.PdfExporter
import com.office.app.ui.common.Pictures
import com.office.app.ui.common.startLoading
import com.office.core.FileKind
import com.office.core.doc.EncryptedFileException
import com.office.core.docx.DocxFormatting
import com.office.core.docx.DocxImages
import com.office.core.docx.DocxLayout
import com.office.core.docx.DocxReader
import com.office.core.docx.DocxTable
import com.office.core.docx.DocxWriter
import com.office.core.docx.LayoutItem
import com.office.core.odf.Odf
import com.office.core.odf.OdtReader
import com.office.core.odf.OdtWriter
import com.office.core.odf.OfficeReaders
import com.office.core.rtf.Rtf
import com.office.core.text.Alignment
import com.office.core.text.CharStyle
import com.office.core.text.Embed
import com.office.core.text.EmbedKind
import com.office.core.text.InlineAttr
import com.office.core.text.ListType
import com.office.core.text.MarkdownCodec
import com.office.core.text.ParagraphStyle
import com.office.core.text.PlainTextCodec
import com.office.core.text.RichText
import com.office.core.text.RichTextHistory
import com.office.core.text.TextDocument
import com.office.core.text.TextFormat
import com.office.core.text.TextFormatting
import com.office.core.text.has
import com.office.core.text.with
import com.office.core.zip.ZipPackage
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class DocumentEditorViewModel(
    private val container: AppContainer,
    initialUri: Uri?,
    info: FileInfo?,
    val kind: FileKind,
    draftKey: String? = null,
) : ViewModel() {

    sealed interface LoadState {
        data object Loading : LoadState
        data object Ready : LoadState
        data class Failed(val message: String?) : LoadState
    }

    var loadState by mutableStateOf<LoadState>(if (initialUri == null) LoadState.Ready else LoadState.Loading)
        private set
    var uri by mutableStateOf(initialUri)
        private set
    var fileName by mutableStateOf(info?.name)
        private set
    var model by mutableStateOf(RichText.empty())
        private set
    var value by mutableStateOf(TextFieldValue(""))
        private set
    /** Formatting chosen with a collapsed selection, applied to the next typed characters. */
    var pendingStyle by mutableStateOf<CharStyle?>(null)
        private set
    var dirty by mutableStateOf(false)
        private set
    var lossyImport by mutableStateOf(false)
        private set
    var saving by mutableStateOf(false)
        private set

    /** Images, tables, links… from the source file; kept as-is and written back on save. */
    var embeds by mutableStateOf<Map<Int, Embed>>(emptyMap())
        private set

    /** The DOCX package the document came from, so saving keeps everything we do not edit. */
    private var originalPackage: ZipPackage? = null
    /** An RTF file as it was opened: saving changes only what is new in it. */
    private var originalRtf: ByteArray? = null

    /** The .doc file this editor was opened with, which saving must not overwrite. */
    private val initialLegacyUri: Uri? = initialUri

    /** The encoding and line ends of a text file; it is saved with the same ones. */
    private var textFormat = TextFormat()

    private val bitmaps = HashMap<Int, ImageBitmap?>()

    /** The document's own fonts, colours, indents and list numbers; null for text and Markdown. */
    var formatting by mutableStateOf<TextFormatting?>(if (kind == FileKind.DOCUMENT) DocxFormatting.ofNewDocument() else null)
        private set

    /** Draws tables, headers and footers of a Word document as they are laid out in the file. */
    var layout by mutableStateOf<DocxLayout?>(null)
        private set

    /** Header and footer of the first page, for display only. */
    var headerFooter by mutableStateOf<Pair<List<LayoutItem>?, List<LayoutItem>?>>(null to null)
        private set

    /** What the pictures, shapes and text boxes of a Word document show, by embed; nothing for hidden ones. */
    var drawings by mutableStateOf<Map<Int, List<LayoutItem>>>(emptyMap())
        private set

    /** Draws the shapes among them. */
    internal var painter: Drawings? = null
        private set

    fun currentDocument(): TextDocument = model.toDocument(embeds = embeds)

    private val undoStack = RichTextHistory<TextRange>()
    private val redoStack = RichTextHistory<TextRange>()
    private var lastTypingAt = 0L
    var canUndo by mutableStateOf(false)
        private set
    var canRedo by mutableStateOf(false)
        private set

    val supportsRichFormatting get() = kind == FileKind.DOCUMENT

    /** The document is OpenDocument text (.odt) rather than Word; it is saved in the same format. */
    var isOdf by mutableStateOf(info?.name?.substringAfterLast('.', "")?.lowercase() == "odt")
        private set

    /** Rich Text Format files are edited and saved as RTF. */
    var isRtf by mutableStateOf(info?.name?.substringAfterLast('.', "")?.lowercase() == "rtf")
        private set

    /**
     * The file is a Word 97-2003 (.doc) document. It is never overwritten: saving writes a .docx copy.
     * Stays set after restoring a draft, since the draft itself is stored as .docx.
     */
    var isLegacy by mutableStateOf(info?.name?.substringAfterLast('.', "")?.lowercase() == "doc")
        private set

    /** Inserting and editing tables and pictures works on Word documents (RTF keeps tables but not pictures). */
    val supportsBlockEditing get() = kind == FileKind.DOCUMENT && !isOdf && !isRtf
    val supportsMarkdownFormatting get() = kind == FileKind.MARKDOWN

    /** Keeps an unsaved copy in app storage a few seconds after each change. */
    val autosaver = DraftAutosaver(
        scope = container.appScope,
        store = container.drafts,
        settings = container.settings,
        key = draftKey ?: initialUri?.let(DraftStore::keyFor) ?: DraftStore.newKey(),
        describe = { Triple(uri, fileName ?: "Untitled.${kind.primaryExtension}", kind) },
        writeDraft = { f -> f.writeBytes(serialize()) },
        saveToFile = {
            val target = uri
            if (target == null || lossyImport || isLegacy || container.files.needsNewPlace(target)) false
            else {
                val version = withContext(Dispatchers.Main) { changes }
                container.files.writeBytes(target, serialize(extension = extensionOf(fileName)))
                withContext(Dispatchers.Main) { if (version == changes) { dirty = false; true } else false }
            }
        },
    )

    /** A draft with unsaved changes found when opening the file; the user decides whether to restore it. */
    var recoverableDraft by mutableStateOf<Draft?>(null)
        private set

    init {
        when {
            initialUri != null -> load(initialUri)
            draftKey != null -> container.drafts.get(draftKey)?.let { restore(it) }
        }
    }

    private class Opened(
        val doc: TextDocument,
        val pkg: ZipPackage? = null,
        val legacy: Boolean = false,
        val odf: Boolean = false,
        val rtf: ByteArray? = null,
        val formatting: DocxFormatting? = null,
        val layout: DocxLayout? = null,
        val headerFooter: Pair<List<LayoutItem>?, List<LayoutItem>?> = null to null,
        val drawings: Map<Int, List<LayoutItem>> = emptyMap(),
        val painter: Drawings? = null,
        val format: TextFormat = TextFormat(),
    )

    private fun parse(bytes: ByteArray): Opened = when (kind) {
        FileKind.DOCUMENT -> {
            val pkg = OfficeReaders.documentPackage(bytes)
            if (pkg == null) Rtf.isRtf(bytes).let { rich -> Opened(OfficeReaders.document(bytes), legacy = !rich, rtf = bytes.takeIf { rich }) }
            else if (Odf.isOdf(pkg)) Opened(OdtReader.read(pkg), pkg, odf = true)
            else {
                val look = runCatching { DocxFormatting(pkg) }.getOrNull()
                val layout = look?.let { DocxLayout(pkg, it) }
                val doc = DocxReader.read(pkg)
                val drawings = layout?.let { runCatching { it.drawings(doc) }.getOrNull() }.orEmpty()
                val painter = look?.let { Drawings(it::spaceBetween) }?.also { p -> drawings.values.forEach(p::prepare) }
                Opened(
                    doc, pkg, drawings = drawings, painter = painter, legacy = OfficeReaders.isLegacy(bytes), formatting = look, layout = layout,
                    headerFooter = layout?.let { runCatching { it.headerFooter() }.getOrNull() } ?: (null to null),
                )
            }
        }
        else -> {
            val (text, format) = TextFormat.read(bytes)
            Opened(if (kind == FileKind.MARKDOWN) MarkdownCodec.read(text) else PlainTextCodec.read(text), format = format)
        }
    }

    private fun apply(file: Opened) {
        model = RichText.fromDocument(file.doc)
        lossyImport = file.doc.lossyImport
        originalPackage = file.pkg
        textFormat = file.format
        isLegacy = file.legacy
        isOdf = file.odf
        isRtf = file.rtf != null
        originalRtf = file.rtf
        bitmaps.clear()
        // Other formats look the way new Word documents do.
        if (file.formatting != null) formatting = file.formatting
        layout = file.layout
        headerFooter = file.headerFooter
        painter = file.painter
        drawings = file.drawings
        embeds = file.doc.embeds
        value = TextFieldValue(model.text, TextRange(0))
        pendingStyle = null
        undoStack.clear(); redoStack.clear(); canUndo = false; canRedo = false
    }

    private fun load(uri: Uri) {
        startLoading {
            loadState = LoadState.Loading
            runCatching {
                val bytes = container.files.readBytes(uri)
                withContext(Dispatchers.Default) { parse(bytes) }
            }.onSuccess { file ->
                apply(file)
                recoverableDraft = container.drafts.get(autosaver.key)
                loadState = LoadState.Ready
            }.onFailure {
                loadState = LoadState.Failed(if (it is EncryptedFileException) container.appContext.getString(R.string.error_password_legacy) else it.message)
            }
        }
    }

    /** Replaces the content with the saved draft; the document stays unsaved until the user saves. */
    fun restoreDraft() {
        recoverableDraft?.let { restore(it) }
    }

    private fun restore(draft: Draft) {
        startLoading {
            loadState = LoadState.Loading
            // The draft of a .doc file is a .docx one, but the file itself still must not be written to.
            val legacy = isLegacy
            runCatching { withContext(Dispatchers.IO) { parse(draft.file.readBytes()) } }.onSuccess { file ->
                apply(file)
                if (draft.uri != null) isLegacy = legacy
                dirty = true
                changes++
                // New documents from a template keep the template's name.
                if (fileName == null) fileName = draft.name.takeIf { draft.uri != null || !it.startsWith("Untitled.") }
                recoverableDraft = null
                loadState = LoadState.Ready
            }.onFailure {
                // The draft stays where it is; a file that is open already stays open.
                loadState = if (uri == null) LoadState.Failed(it.message) else LoadState.Ready
            }
        }
    }

    fun discardDraft() {
        recoverableDraft = null
        autosaver.discard()
    }

    /** Writes any pending draft right away (when the app goes to the background). */
    fun flushDraft() {
        container.appScope.launch { autosaver.flush() }
    }

    /** Counts changes, so that one made while the file is being written is not taken for a saved one. */
    private var changes = 0

    private fun markDirty() {
        changes++
        dirty = true
        autosaver.changed()
    }

    override fun onCleared() {
        flushDraft()
    }

    // --- editing ----------------------------------------------------------------------

    fun onValueChange(new: TextFieldValue) {
        val old = value
        if (new.text == old.text) {
            if (new.selection != old.selection) pendingStyle = null
            value = new
            return
        }
        val typing = pendingStyle ?: if (old.selection.collapsed) model.typingStyleAt(old.selection.start, formatting)
        else model.styleAt(old.selection.min).forTyping
        val cursor = new.selection.end
        val change = model.changeTo(new.text, cursor)
        val visible = if (old.selection.collapsed) visibleInstead(change, old.selection.start) else change.start
        val next = when {
            visible == change.start -> model.applyEdit(new.text, typing, cursor)
            // There is nothing but marks that nobody sees between here and the edge of the text.
            visible < 0 -> model
            else -> model.applyEdit(model.text.removeRange(visible, visible + 1), typing, visible)
        }
        if (next == model) { value = old.copy(composition = null); return }
        val now = System.currentTimeMillis()
        if (now - lastTypingAt > 900) pushUndo()
        lastTypingAt = now
        val before = model.text.length
        model = next
        value = when {
            next.text == new.text -> new
            // It was taken as a command, such as the end of a list.
            next.text.length == before -> TextFieldValue(next.text, old.selection)
            visible != change.start -> TextFieldValue(next.text, TextRange(visible))
            else -> TextFieldValue(next.text, TextRange((change.end + next.text.length - before).coerceIn(0, next.text.length)))
        }
        markDirty()
    }

    /** Whether the character at [offset] is a mark that nobody sees, such as the start of a bookmark. */
    private fun unseen(offset: Int): Boolean {
        val style = model.styles.getOrNull(offset) ?: return false
        style.embedId?.let { return embeds[it]?.label == DocxReader.MARKER_LABEL }
        return style.extraXml?.contains("vanish") == true && formatting?.runLook(model.paras[model.lineIndexAt(offset)], style)?.hidden == true
    }

    /** Backspace and Delete take the next character that can be seen: its place, or -1 when there is none. */
    private fun visibleInstead(change: RichText.Change, cursor: Int): Int {
        if (change.inserted.isNotEmpty() || change.end - change.start != 1 || !unseen(change.start)) return change.start
        val step = if (cursor > change.start) -1 else 1
        var i = change.start + step
        while (unseen(i)) i += step
        return if (i in model.text.indices) i else -1
    }

    private fun pushUndo() {
        undoStack.push(model, value.selection)
        redoStack.clear()
        canUndo = true
        canRedo = false
    }

    private fun commit(next: RichText, selection: TextRange = value.selection) {
        if (next == model) return
        pushUndo()
        lastTypingAt = 0
        model = next
        value = TextFieldValue(next.text, selection)
        markDirty()
    }

    fun undo() = step(undoStack, redoStack)

    fun redo() = step(redoStack, undoStack)

    private fun step(from: RichTextHistory<TextRange>, to: RichTextHistory<TextRange>) {
        val (then, selection) = from.pop() ?: return
        to.push(model, value.selection)
        model = then
        value = TextFieldValue(then.text, selection)
        pendingStyle = null
        markDirty()
        canUndo = !undoStack.isEmpty
        canRedo = !redoStack.isEmpty
        lastTypingAt = 0
    }

    // --- tables and images -------------------------------------------------------------

    /** The picture behind image embed [id], decoded at most [maxPx] wide; null when it cannot be shown. */
    suspend fun imageBitmap(id: Int, maxPx: Int = 1600): ImageBitmap? {
        if (bitmaps.containsKey(id)) return bitmaps[id]
        val embed = embeds[id] ?: return null
        val bmp = withContext(Dispatchers.Default) {
            runCatching {
                val own = drawings[id]?.singleOrNull() as? LayoutItem.Picture
                val bytes = own?.bytes ?: DocxImages.bytes(embed, originalPackage) ?: return@runCatching null
                Pictures.decode(bytes, maxPx, own?.view ?: DocxImages.view(embed))?.asImageBitmap()
            }.getOrNull()
        }
        bitmaps[id] = bmp
        return bmp
    }

    private fun addEmbed(e: Embed): Int {
        val id = (embeds.keys.maxOrNull() ?: 0) + 1
        embeds = embeds + (id to e)
        return id
    }

    /** Swaps the embed at [offset] for [updated], keeping the old one so undo can bring it back. */
    fun replaceEmbed(offset: Int, updated: Embed) {
        commit(model.withEmbedId(offset, addEmbed(updated)))
    }

    fun removeEmbed(offset: Int) {
        val next = model.removeEmbedParagraph(offset)
        commit(next, TextRange(offset.coerceAtMost(next.text.length)))
    }

    /** Inserts [embed] as its own paragraph at the cursor; returns the offset of its character. */
    fun insertBlock(embed: Embed): Int {
        val id = addEmbed(embed)
        val (next, at) = model.insertEmbedParagraph(value.selection.max, id)
        commit(next, TextRange((at + 2).coerceAtMost(next.text.length)))
        return at
    }

    fun insertTable(rows: Int, cols: Int): Int = insertBlock(DocxTable.embed(DocxTable.create(rows, cols)))

    /** Changes the table at [offset] with [transform] on its XML, as one undoable step. */
    fun tableChange(offset: Int, transform: (String) -> String) {
        val id = model.styles.getOrNull(offset)?.embedId ?: return
        val e = embeds[id] ?: return
        if (e.kind != EmbedKind.TABLE) return
        val xml = runCatching { transform(e.xml) }.getOrNull() ?: return
        if (xml != e.xml) replaceEmbed(offset, DocxTable.embed(xml))
    }

    /** The XML of the table at [offset], or null. */
    fun tableXml(offset: Int): String? =
        model.styles.getOrNull(offset)?.embedId?.let { embeds[it] }?.takeIf { it.kind == EmbedKind.TABLE }?.xml

    fun insertImage(source: Uri, onDone: (Throwable?) -> Unit) {
        viewModelScope.launch {
            val result = runCatching {
                val bytes = container.files.readBytes(source)
                withContext(Dispatchers.Default) { pictureEmbed(bytes) }
            }
            result.onSuccess { insertBlock(it) }
            onDone(result.exceptionOrNull())
        }
    }

    /** Keeps PNG/JPEG/GIF as they are unless very large; anything else is re-encoded. */
    private fun pictureEmbed(bytes: ByteArray): Embed {
        if (Pictures.needsConversion(bytes)) {
            // TIFF and the like: stored as PNG so every app can show it.
            val bmp = Pictures.decode(bytes, 2400) ?: error("Cannot decode image")
            val out = ByteArrayOutputStream()
            bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
            return DocxImages.newImage(out.toByteArray(), "png", bmp.width, bmp.height)
        }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        require(bounds.outWidth > 0 && bounds.outHeight > 0) { "Not an image" }
        val type = bounds.outMimeType.orEmpty()
        // Other programs do not turn a photo that lies on its side.
        val turn = Pictures.turn(bytes)
        val keep = turn == null && type in setOf("image/png", "image/jpeg", "image/gif") && maxOf(bounds.outWidth, bounds.outHeight) <= 2400
        if (keep) return DocxImages.newImage(bytes, type.substringAfter('/'), bounds.outWidth, bounds.outHeight)
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 2400) sample *= 2
        val raw = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
            ?: error("Cannot decode image")
        val bmp = if (turn != null) Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, turn, true) else raw
        val png = type == "image/png" || bmp.hasAlpha()
        val out = ByteArrayOutputStream()
        bmp.compress(if (png) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG, 88, out)
        return DocxImages.newImage(out.toByteArray(), if (png) "png" else "jpeg", bmp.width, bmp.height)
    }

    // --- formatting -------------------------------------------------------------------

    /** Effective style at the caret, for highlighting toolbar buttons. */
    val caretStyle: CharStyle
        get() {
            pendingStyle?.let { return it }
            val sel = value.selection
            if (sel.collapsed) return model.typingStyleAt(sel.start, formatting)
            val first = (sel.min until sel.max).firstOrNull { model.text[it] != '\n' && model.styles[it].embedId == null }
            return model.styleAt(first ?: sel.min).forTyping
        }

    val caretParagraph get() = model.paras.getOrNull(model.lineIndexAt(value.selection.min))

    /** What the styles of a Word document say can be switched off in its text; other formats have no way to write that. */
    private val rules get() = formatting.takeIf { !isOdf && !isRtf }

    /** Whether the text at the caret looks like this, be it by itself or by the style of its paragraph. */
    fun shows(attr: InlineAttr): Boolean {
        val style = caretStyle
        val paragraph = caretParagraph ?: return style.has(attr)
        return rules?.shows(paragraph, style, attr) ?: style.has(attr)
    }

    val caretAlignment: Alignment
        get() {
            val paragraph = caretParagraph ?: return Alignment.START
            return if (paragraph.alignment != Alignment.START) paragraph.alignment else formatting?.paraLook(paragraph)?.alignment ?: Alignment.START
        }

    fun toggleInline(attr: InlineAttr) {
        val sel = value.selection
        if (sel.collapsed) {
            val current = caretStyle
            val on = !shows(attr)
            val paragraph = caretParagraph
            pendingStyle = if (paragraph == null) current.with(attr, on) else rules?.switched(paragraph, current, attr, on) ?: current.with(attr, on)
        } else {
            commit(model.toggleInline(sel.min, sel.max, attr, rules))
        }
    }

    /** Gives the paragraphs this style; with [toggle] they go back to body text when they have it already. */
    fun setParagraphStyle(style: ParagraphStyle, toggle: Boolean = false) {
        val sel = value.selection
        commit(model.setParagraphStyle(sel.min, sel.max, style, toggle))
    }

    fun toggleList(type: ListType) {
        val sel = value.selection
        commit(model.toggleList(sel.min, sel.max, type))
    }

    fun setAlignment(alignment: Alignment) {
        val sel = value.selection
        commit(model.setAlignment(sel.min, sel.max, alignment, rules))
    }

    fun setFontSize(sizePt: Float?) {
        val sel = value.selection
        if (sel.collapsed) pendingStyle = caretStyle.copy(sizePt = sizePt)
        else commit(model.setSize(sel.min, sel.max, sizePt))
    }

    fun clearFormatting() {
        val sel = value.selection
        if (sel.collapsed) {
            pendingStyle = CharStyle.PLAIN
            val line = model.lineIndexAt(sel.start)
            commit(model.withParas(line..line) { it.cleared() })
        } else {
            commit(model.clearFormatting(sel.min, sel.max).withParas(model.paragraphsIn(sel.min, sel.max)) { it.cleared() })
        }
    }

    // --- find & replace ------------------------------------------------------------------

    /** Counts the selections made for the user, who has to see them. */
    var reveals by mutableIntStateOf(0)
        private set

    fun select(range: IntRange) {
        value = TextFieldValue(value.text, TextRange(range.first, range.last + 1))
        pendingStyle = null
        reveals++
    }

    fun replaceSelection(replacement: String) {
        val sel = value.selection
        if (sel.collapsed) return
        val next = model.replace(sel.min, sel.max, replacement, model.styleAt(sel.min))
        commit(next, TextRange(sel.min + replacement.length))
    }

    fun replaceAll(query: String, replacement: String): Int {
        val (next, count) = model.replaceAll(query, replacement)
        if (count > 0) commit(next, TextRange(0))
        return count
    }

    // --- saving ---------------------------------------------------------------------------

    val mimeType: String get() = FileKind.mimeOf(fileName.orEmpty())?.takeIf { !isLegacy } ?: if (isOdf) Odf.ODT_MIME else if (isRtf) Rtf.MIME else kind.primaryMime

    /** The type of what is handed over: of the file itself as long as nothing is changed, then of the copy. */
    val sharedType: String get() = if (dirty || uri == null) mimeType else FileKind.mimeOf(fileName.orEmpty()) ?: mimeType

    fun suggestedName(base: String): String {
        val stem = fileName?.substringBeforeLast('.') ?: base
        return "$stem.${if (isOdf) "odt" else if (isRtf) "rtf" else kind.primaryExtension}"
    }

    private fun extensionOf(name: String?): String? = name?.substringAfterLast('.', "")?.lowercase()

    /** The file as it is to be written. What goes into it is taken in one moment, however long the writing lasts. */
    private suspend fun serialize(extension: String? = null): ByteArray {
        val (text, parts) = withContext(Dispatchers.Main.immediate) { model to embeds }
        return withContext(Dispatchers.Default) {
            val doc = text.toDocument(embeds = parts)
            when {
                kind == FileKind.MARKDOWN -> MarkdownCodec.write(doc, textFormat)
                kind != FileKind.DOCUMENT -> PlainTextCodec.write(doc, textFormat)
                isRtf -> Rtf.write(doc, originalRtf)
                else -> ByteArrayOutputStream().also {
                    if (isOdf) OdtWriter.write(doc, it, originalPackage)
                    else DocxWriter.write(doc, it, originalPackage, extension?.takeIf { e -> e in WORD }, Locale.getDefault().toLanguageTag())
                }.toByteArray()
            }
        }
    }

    /** Saves to the current file. Returns null on success or an error message. */
    fun save(onDone: (Throwable?) -> Unit) {
        val target = uri ?: return onDone(IllegalStateException("No target"))
        saveTo(target, onDone)
    }

    fun saveTo(target: Uri, onDone: (Throwable?) -> Unit) {
        viewModelScope.launch {
            saving = true
            val version = changes
            val result = runCatching {
                val name = if (target == uri) fileName else runCatching { container.files.info(target).name }.getOrNull()
                container.files.writeBytes(target, serialize(extensionOf(name)))
            }
            saving = false
            result.onSuccess {
                if (uri != target) {
                    uri = target
                    container.files.takePersistablePermission(target)
                    runCatching { container.files.info(target) }.onSuccess { info ->
                        fileName = info.name
                        container.recents.record(info.copy(kind = kind))
                    }
                    autosaver.moveTo(DraftStore.keyFor(target))
                    if (version != changes) autosaver.changed()
                }
                lossyImport = false
                if (isLegacy && target != initialLegacyUri) isLegacy = false
                // What was changed while the file was being written is still to be saved.
                if (version == changes) {
                    dirty = false
                    autosaver.discard()
                }
            }
            onDone(result.exceptionOrNull())
        }
    }

    fun exportPdf(target: Uri, title: String, onDone: (Throwable?) -> Unit) {
        viewModelScope.launch {
            onDone(runCatching { container.files.writeFile(target, exportPdfToCache(title)) }.exceptionOrNull())
        }
    }

    suspend fun exportPdfToCache(title: String): File {
        val file = container.files.exportFile(title, "pdf")
        val (text, parts) = withContext(Dispatchers.Main.immediate) { model to embeds }
        withContext(Dispatchers.Default) {
            file.outputStream().use { PdfExporter.document(text.toDocument(embeds = parts), it, originalPackage, lines = kind != FileKind.DOCUMENT) }
        }
        return file
    }

    /** What is on the screen as a file to share: also what has not been saved yet. */
    suspend fun copyToShare(name: String): File {
        val file = container.files.exportFile(name)
        val bytes = serialize(extensionOf(name))
        withContext(Dispatchers.IO) { file.writeBytes(bytes) }
        return file
    }

    val stats: Triple<Int, Int, Int>
        get() {
            val doc = currentDocument()
            return Triple(doc.wordCount, doc.characterCount, doc.paragraphCount)
        }

    private companion object {
        val WORD = setOf("docx", "docm", "dotx", "dotm")
    }
}
