package com.office.app.ui.document

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.office.app.AppContainer
import com.office.app.R
import com.office.core.doc.EncryptedFileException
import com.office.app.data.Draft
import com.office.app.data.DraftAutosaver
import com.office.app.data.DraftStore
import com.office.app.data.FileInfo
import com.office.app.export.PdfExporter
import com.office.app.ui.common.startLoading
import com.office.core.FileKind
import com.office.core.docx.DocxFormatting
import com.office.core.docx.DocxLayout
import com.office.core.docx.LayoutItem
import com.office.core.docx.DocxImages
import com.office.core.text.TextFormatting
import com.office.core.docx.DocxReader
import com.office.core.docx.DocxTable
import com.office.core.docx.DocxWriter
import com.office.core.odf.Odf
import com.office.core.odf.OfficeReaders
import com.office.core.doc.DocReader
import com.office.core.rtf.Rtf
import com.office.core.odf.OdtReader
import com.office.core.odf.OdtWriter
import com.office.core.text.Embed
import com.office.core.text.EmbedKind
import com.office.core.text.TextDocument
import com.office.core.text.TextFormat
import com.office.core.zip.ZipPackage
import com.office.core.text.Alignment
import com.office.core.text.CharStyle
import com.office.core.text.InlineAttr
import com.office.core.text.ListType
import com.office.core.text.MarkdownCodec
import com.office.core.text.ParagraphStyle
import com.office.core.text.PlainTextCodec
import com.office.core.text.RichText
import com.office.core.text.has
import com.office.core.text.with
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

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

    /** The .doc file this editor was opened with, which saving must not overwrite. */
    private val initialLegacyUri: Uri? = initialUri

    /** The encoding and line ends of a text file; it is saved with the same ones. */
    private var textFormat = TextFormat()

    private val bitmaps = HashMap<Int, ImageBitmap?>()

    /** The document's own fonts, colours, indents and list numbers, for display; null for plain rendering. */
    var formatting by mutableStateOf<TextFormatting?>(null)
        private set
    private var parsedFormatting: TextFormatting? = null

    /** Draws tables, headers and footers of a Word document as they are laid out in the file. */
    var layout by mutableStateOf<DocxLayout?>(null)
        private set
    private var parsedLayout: DocxLayout? = null

    /** Header and footer of the first page, for display only. */
    var headerFooter by mutableStateOf<Pair<List<LayoutItem>?, List<LayoutItem>?>>(null to null)
        private set
    private var parsedHeaderFooter: Pair<List<LayoutItem>?, List<LayoutItem>?> = null to null

    fun currentDocument(): TextDocument = model.toDocument(embeds = embeds)

    private data class Snapshot(val model: RichText, val selection: TextRange)

    private val undoStack = ArrayDeque<Snapshot>()
    private val redoStack = ArrayDeque<Snapshot>()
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
        writeDraft = { f -> f.writeBytes(withContext(Dispatchers.Default) { serialize() }) },
        saveToFile = {
            val target = uri
            if (target == null || lossyImport || isLegacy) false
            else {
                container.files.writeBytes(target, withContext(Dispatchers.Default) { serialize() })
                dirty = false
                true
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

    private fun parse(bytes: ByteArray): TextDocument = when (kind) {
        FileKind.DOCUMENT -> if (OfficeReaders.isLegacy(bytes)) {
            originalPackage = null
            viewModelScope.launch { isLegacy = true }
            DocReader.read(bytes)
        } else if (Rtf.isRtf(bytes)) {
            originalPackage = null
            parsedFormatting = null
            parsedLayout = null
            parsedHeaderFooter = null to null
            viewModelScope.launch { isRtf = true }
            Rtf.read(bytes)
        } else ZipPackage.read(ByteArrayInputStream(bytes)).let { pkg ->
            originalPackage = pkg
            val odf = Odf.isOdf(pkg)
            val f = if (odf) null else runCatching { DocxFormatting(pkg) }.getOrNull()
            parsedFormatting = f
            parsedLayout = f?.let { DocxLayout(pkg, it) }
            parsedHeaderFooter = parsedLayout?.let { runCatching { it.headerFooter() }.getOrNull() } ?: (null to null)
            viewModelScope.launch { isOdf = odf }
            if (odf) OdtReader.read(pkg) else DocxReader.read(pkg)
        }
        else -> {
            val (text, format) = TextFormat.read(bytes)
            textFormat = format
            if (kind == FileKind.MARKDOWN) MarkdownCodec.read(text) else PlainTextCodec.read(text)
        }
    }

    private fun apply(doc: TextDocument) {
        model = RichText.fromDocument(doc)
        lossyImport = doc.lossyImport
        bitmaps.clear()
        formatting = if (kind == FileKind.DOCUMENT && originalPackage != null) parsedFormatting else null
        layout = if (formatting != null) parsedLayout else null
        headerFooter = if (formatting != null) parsedHeaderFooter else (null to null)
        embeds = doc.embeds
        value = TextFieldValue(model.text, TextRange(0))
    }

    private fun load(uri: Uri) {
        startLoading {
            loadState = LoadState.Loading
            runCatching {
                val bytes = container.files.readBytes(uri)
                withContext(Dispatchers.Default) { parse(bytes) }
            }.onSuccess { doc ->
                apply(doc)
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
            runCatching { withContext(Dispatchers.IO) { parse(draft.file.readBytes()) } }
                .onSuccess { doc ->
                    apply(doc)
                    undoStack.clear(); redoStack.clear(); canUndo = false; canRedo = false
                    dirty = true
                    // New documents from a template keep the template's name.
                    if (fileName == null) fileName = draft.name.takeIf { draft.uri != null || !it.startsWith("Untitled.") }
                }
            recoverableDraft = null
            loadState = LoadState.Ready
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

    private fun markDirty() {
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
        val typing = pendingStyle ?: if (old.selection.collapsed) model.typingStyleAt(old.selection.start)
        else model.styleAt(old.selection.min).forTyping
        val next = model.applyEdit(new.text, typing)
        val now = System.currentTimeMillis()
        if (now - lastTypingAt > 900) pushUndo()
        lastTypingAt = now
        model = next
        value = if (next.text == new.text) new else TextFieldValue(next.text, old.selection)
        markDirty()
    }

    private fun pushUndo() {
        undoStack.addLast(Snapshot(model, value.selection))
        if (undoStack.size > 200) undoStack.removeFirst()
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

    fun undo() {
        val snap = undoStack.removeLastOrNull() ?: return
        redoStack.addLast(Snapshot(model, value.selection))
        model = snap.model
        value = TextFieldValue(snap.model.text, snap.selection)
        markDirty()
        canUndo = undoStack.isNotEmpty()
        canRedo = true
        lastTypingAt = 0
    }

    fun redo() {
        val snap = redoStack.removeLastOrNull() ?: return
        undoStack.addLast(Snapshot(model, value.selection))
        model = snap.model
        value = TextFieldValue(snap.model.text, snap.selection)
        markDirty()
        canUndo = true
        canRedo = redoStack.isNotEmpty()
        lastTypingAt = 0
    }

    // --- tables and images -------------------------------------------------------------

    /** The picture behind image embed [id], decoded at most [maxPx] wide; null when it cannot be shown. */
    suspend fun imageBitmap(id: Int, maxPx: Int = 1600): ImageBitmap? {
        if (bitmaps.containsKey(id)) return bitmaps[id]
        val embed = embeds[id] ?: return null
        val bmp = withContext(Dispatchers.Default) {
            runCatching {
                val bytes = DocxImages.bytes(embed, originalPackage) ?: return@runCatching null
                com.office.app.ui.common.Pictures.decode(bytes, maxPx)?.asImageBitmap()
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
        if (com.office.app.ui.common.Pictures.needsConversion(bytes)) {
            // TIFF and the like: stored as PNG so every app can show it.
            val bmp = com.office.app.ui.common.Pictures.decode(bytes, 2400) ?: error("Cannot decode image")
            val out = ByteArrayOutputStream()
            bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
            return DocxImages.newImage(out.toByteArray(), "png", bmp.width, bmp.height)
        }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        require(bounds.outWidth > 0 && bounds.outHeight > 0) { "Not an image" }
        val type = bounds.outMimeType.orEmpty()
        val keep = type in setOf("image/png", "image/jpeg", "image/gif") && maxOf(bounds.outWidth, bounds.outHeight) <= 2400
        if (keep) return DocxImages.newImage(bytes, type.substringAfter('/'), bounds.outWidth, bounds.outHeight)
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 2400) sample *= 2
        val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
            ?: error("Cannot decode image")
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
            return if (sel.collapsed) model.typingStyleAt(sel.start) else model.styleAt(sel.min)
        }

    val caretParagraph get() = model.paras.getOrNull(model.lineIndexAt(value.selection.start))

    fun toggleInline(attr: InlineAttr) {
        val sel = value.selection
        if (sel.collapsed) {
            val current = caretStyle
            pendingStyle = current.with(attr, !current.has(attr))
        } else {
            commit(model.toggleInline(sel.min, sel.max, attr))
        }
    }

    fun setParagraphStyle(style: ParagraphStyle) {
        val sel = value.selection
        commit(model.setParagraphStyle(sel.min, sel.max, style))
    }

    fun toggleList(type: ListType) {
        val sel = value.selection
        commit(model.toggleList(sel.min, sel.max, type))
    }

    fun setAlignment(alignment: Alignment) {
        val sel = value.selection
        commit(model.setAlignment(sel.min, sel.max, alignment))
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
            commit(model.withParas(line..line) { com.office.core.text.ParaAttrs() })
        } else {
            commit(model.clearFormatting(sel.min, sel.max).withParas(model.paragraphsIn(sel.min, sel.max)) { com.office.core.text.ParaAttrs() })
        }
    }

    // --- find & replace ------------------------------------------------------------------

    fun select(range: IntRange) {
        value = value.copy(selection = TextRange(range.first, range.last + 1))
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

    val mimeType: String get() = if (isOdf) Odf.ODT_MIME else if (isRtf) Rtf.MIME else kind.primaryMime

    fun suggestedName(base: String): String {
        val stem = fileName?.substringBeforeLast('.') ?: base
        return "$stem.${if (isOdf) "odt" else if (isRtf) "rtf" else kind.primaryExtension}"
    }

    private fun serialize(targetKind: FileKind = kind): ByteArray {
        val doc = currentDocument()
        return when (targetKind) {
            FileKind.DOCUMENT -> if (isRtf) Rtf.write(doc) else ByteArrayOutputStream().also {
                if (isOdf) OdtWriter.write(doc, it, originalPackage) else DocxWriter.write(doc, it, originalPackage)
            }.toByteArray()
            FileKind.MARKDOWN -> MarkdownCodec.write(doc, textFormat)
            else -> PlainTextCodec.write(doc, textFormat)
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
            val result = runCatching {
                val bytes = withContext(Dispatchers.Default) { serialize() }
                container.files.writeBytes(target, bytes)
            }
            saving = false
            result.onSuccess {
                if (uri != target) {
                    uri = target
                    container.files.takePersistablePermission(target)
                    val info = container.files.info(target)
                    fileName = info.name
                    container.recents.record(info.copy(kind = kind))
                }
                dirty = false
                lossyImport = false
                if (isLegacy && target != initialLegacyUri) isLegacy = false
                autosaver.discard()
            }
            onDone(result.exceptionOrNull())
        }
    }

    fun exportPdf(target: Uri, title: String, onDone: (Throwable?) -> Unit) {
        viewModelScope.launch {
            val result = runCatching {
                val bytes = withContext(Dispatchers.Default) {
                    ByteArrayOutputStream().also { PdfExporter.document(currentDocument(), title, it) }.toByteArray()
                }
                container.files.writeBytes(target, bytes)
            }
            onDone(result.exceptionOrNull())
        }
    }

    suspend fun exportPdfToCache(title: String): java.io.File = withContext(Dispatchers.Default) {
        val file = java.io.File(container.files.exportsDir(), "${title.substringBeforeLast('.')}.pdf")
        file.outputStream().use { PdfExporter.document(currentDocument(), title, it) }
        file
    }

    val stats: Triple<Int, Int, Int>
        get() {
            val doc = currentDocument()
            return Triple(doc.wordCount, doc.characterCount, doc.paragraphs.count { it.text.isNotBlank() })
        }
}
