package com.office.app.ui.slides

import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.office.app.AppContainer
import com.office.app.R
import com.office.app.data.Draft
import com.office.app.data.DraftAutosaver
import com.office.app.data.DraftStore
import com.office.app.ui.common.startLoading
import com.office.core.doc.EncryptedFileException
import com.office.core.FileKind
import com.office.core.odf.Odf
import com.office.core.odf.OdpReader
import com.office.core.ole.Cfb
import com.office.core.ppt.PptReader
import com.office.core.pptx.PptxEditor
import com.office.core.pptx.PptxReader
import com.office.core.pptx.PptxSlides
import com.office.core.pptx.Presentation
import com.office.core.pptx.Slide
import com.office.core.pptx.SlideShape
import com.office.core.zip.ZipPackage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.OutputStream

class PresentationViewModel(private val container: AppContainer, initialUri: Uri, name: String) : ViewModel() {
    /** Where the slides are saved; after "Save as" the new file. */
    var uri by mutableStateOf(initialUri)
        private set
    var fileName by mutableStateOf(name)
        private set
    var presentation by mutableStateOf<Presentation?>(null)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    var dirty by mutableStateOf(false)
        private set
    var busy by mutableStateOf(false)
        private set
    private val images = HashMap<String, ImageBitmap?>()

    /** The package as currently edited; text edits rewrite only the affected slide parts. */
    private var pkg: ZipPackage? = null

    /** The slides before a change, and the number of that state. */
    private class Step(val pkg: ZipPackage, val state: Int)

    private val undo = ArrayDeque<Step>()
    private var state = 0
    private var nextState = 1
    private var savedState = 0
    var canUndo by mutableStateOf(false)
        private set

    /** Changes are made one after another, each to what the one before it left. */
    private val edits = Mutex()

    /** PowerPoint 97-2003 files are converted on open; saving writes a .pptx copy. */
    var isLegacy by mutableStateOf(false)
        private set

    /** OpenDocument presentations are shown but not edited. */
    var readOnly by mutableStateOf(false)
        private set

    /** Keeps an unsaved copy in app storage a few seconds after each change. */
    private val autosaver = DraftAutosaver(
        scope = container.appScope,
        store = container.drafts,
        settings = container.settings,
        key = DraftStore.keyFor(initialUri),
        describe = { Triple(uri, fileName, FileKind.PRESENTATION) },
        writeDraft = { f -> val p = now().first; f.outputStream().use { write(p, it) } },
        saveToFile = {
            val target = uri
            if (isLegacy || !container.files.canWrite(target)) false
            else {
                val (p, written) = now()
                container.files.writeBytes(target, bytes(p, fileName))
                withContext(Dispatchers.Main) { saved(written); !dirty }
            }
        },
    )

    /** A draft with unsaved changes found when opening the file; the user decides whether to restore it. */
    var recoverableDraft by mutableStateOf<Draft?>(null)
        private set

    private class Opened(val pkg: ZipPackage, val slides: Presentation, val legacy: Boolean = false, val readOnly: Boolean = false)

    init {
        startLoading {
            runCatching {
                val bytes = container.files.readBytes(initialUri)
                withContext(Dispatchers.Default) { open(bytes) }
            }.onSuccess {
                pkg = it.pkg
                isLegacy = it.legacy
                readOnly = it.readOnly
                recoverableDraft = container.drafts.get(autosaver.key)
                presentation = it.slides
            }.onFailure {
                error = if (it is EncryptedFileException) container.appContext.getString(R.string.error_password_legacy) else it.message ?: it.javaClass.simpleName
            }
        }
    }

    private fun open(bytes: ByteArray): Opened {
        if (Cfb.isCfb(bytes)) {
            val p = ZipPackage.read(PptxSlides.fromPresentation(PptReader.read(bytes)))
            return Opened(p, PptxReader.read(p), legacy = true)
        }
        val p = ZipPackage.read(bytes)
        return if (Odf.isOdf(p)) Opened(p, OdpReader.read(p), readOnly = true) else Opened(p, PptxReader.read(p))
    }

    // --- editing --------------------------------------------------------------------------------

    fun editText(slide: Slide, box: SlideShape.TextBox, paragraphs: List<String>) {
        val id = box.shapeId ?: return
        change { PptxEditor.replaceText(it, slide.path, id, paragraphs) }
    }

    /** Applies a slide operation (add, duplicate, delete, move) with undo; [onDone] is called when the slides are there. */
    fun changeSlides(op: (ZipPackage) -> ZipPackage, onDone: () -> Unit = {}) = change(onDone, op)

    private fun change(onDone: () -> Unit = {}, op: (ZipPackage) -> ZipPackage) {
        viewModelScope.launch {
            edits.withLock {
                val current = pkg ?: return@withLock
                val (updated, slides) = withContext(Dispatchers.Default) {
                    runCatching { op(current).takeIf { it !== current }?.let { it to PptxReader.read(it) } }.getOrNull()
                } ?: return@withLock
                undo.addLast(Step(current, state))
                while (undo.size > MAX_HISTORY) undo.removeFirst()
                show(updated, slides, nextState++)
                onDone()
            }
        }
    }

    fun undoEdit() {
        viewModelScope.launch {
            edits.withLock {
                val step = undo.lastOrNull() ?: return@withLock
                val slides = withContext(Dispatchers.Default) { runCatching { PptxReader.read(step.pkg) }.getOrNull() } ?: return@withLock
                undo.removeLast()
                show(step.pkg, slides, step.state)
            }
        }
    }

    private fun show(p: ZipPackage, slides: Presentation, number: Int) {
        pkg = p
        presentation = slides
        state = number
        canUndo = undo.isNotEmpty()
        dirty = state != savedState
        if (dirty) autosaver.changed() else autosaver.discard()
    }

    // --- drafts ---------------------------------------------------------------------------------

    /** Replaces the slides with the saved draft; they stay unsaved until the user saves. */
    fun restoreDraft() {
        val draft = recoverableDraft ?: return
        viewModelScope.launch {
            edits.withLock {
                val current = pkg ?: return@withLock
                // One that cannot be read stays where it is.
                val found = withContext(Dispatchers.IO) { runCatching { open(draft.file.readBytes()) }.getOrNull() } ?: return@withLock
                recoverableDraft = null
                undo.addLast(Step(current, state))
                show(found.pkg, found.slides, nextState++)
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

    override fun onCleared() = flushDraft()

    // --- saving ---------------------------------------------------------------------------------

    /** The slides with the number of their state, once every change asked for before is made. */
    private suspend fun now(): Pair<ZipPackage, Int> = withContext(Dispatchers.Main.immediate) { edits.withLock { pkg!! to state } }

    private fun write(p: ZipPackage, out: OutputStream) = ZipPackage.write(out, p.entries.toList())

    /** The file as it is to be written under [name], whose ending says what kind of presentation it has to be. */
    private suspend fun bytes(p: ZipPackage, name: String): ByteArray = withContext(Dispatchers.Default) {
        val fitted = if (readOnly) p else PptxSlides.fitted(p, name.substringAfterLast('.', ""))
        ByteArrayOutputStream().also { write(fitted, it) }.toByteArray()
    }

    /** What was changed while the file was being written is still to be saved. */
    private fun saved(written: Int) {
        savedState = written
        dirty = state != written
        if (!dirty) autosaver.discard()
    }

    val suggestedName: String get() = if (isLegacy) fileName.substringBeforeLast('.') + ".pptx" else fileName

    val mimeType: String get() = FileKind.mimeOf(suggestedName) ?: FileKind.PRESENTATION.primaryMime

    fun save(target: Uri = uri, onDone: (Throwable?) -> Unit) {
        viewModelScope.launch {
            busy = true
            val result = runCatching {
                val (p, written) = now()
                val name = if (target == uri) fileName else runCatching { container.files.info(target).name }.getOrDefault(suggestedName)
                container.files.writeBytes(target, bytes(p, name))
                written
            }
            busy = false
            result.onSuccess { written ->
                if (target != uri) {
                    uri = target
                    isLegacy = false
                    container.files.takePersistablePermission(target)
                    runCatching { container.files.info(target) }.onSuccess { info ->
                        fileName = info.name
                        container.recents.record(info.copy(kind = FileKind.PRESENTATION))
                    }
                    autosaver.moveTo(DraftStore.keyFor(target))
                }
                saved(written)
                if (dirty) autosaver.changed()
            }
            onDone(result.exceptionOrNull())
        }
    }

    /** What is on the screen as a file to hand over: also what has not been saved yet. */
    suspend fun copyToShare(): File {
        val p = now().first
        val file = container.files.exportFile(suggestedName)
        withContext(Dispatchers.IO) { file.outputStream().use { write(p, it) } }
        return file
    }

    fun exportPdf(target: Uri, onDone: (Throwable?) -> Unit) {
        val slides = presentation ?: return
        viewModelScope.launch {
            busy = true
            val r = runCatching {
                val bytes = withContext(Dispatchers.Default) { ByteArrayOutputStream().also { SlideRenderer.exportPdf(slides, it) }.toByteArray() }
                container.files.writeBytes(target, bytes)
            }
            busy = false
            onDone(r.exceptionOrNull())
        }
    }

    /** Decodes slide pictures once, downsampled; unsupported formats (EMF/WMF) yield null. */
    fun image(pic: SlideShape.Picture): ImageBitmap? = synchronized(images) {
        images.getOrPut(pic.contentPath) {
            com.office.app.ui.common.Pictures.decode(pic.image, 1600)?.asImageBitmap()
        }
    }

    private companion object {
        const val MAX_HISTORY = 50
    }
}
