package com.office.app

import android.net.Uri
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.office.app.data.DraftStore
import com.office.app.ui.slides.PresentationViewModel
import com.office.core.pptx.PptxReader
import com.office.core.pptx.PptxSlides
import com.office.core.pptx.SlideShape
import com.office.core.zip.ZipPackage
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File

/** Changing slides, taking changes back, saving and the drafts of what was not saved. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class SlidesEditorTest {

    private val app = ApplicationProvider.getApplicationContext<OfficeApp>()
    private val c get() = app.container
    private val fixtures = File(System.getProperty("user.dir"), "../core/src/test/resources/fixtures")
    private val main get() = shadowOf(Looper.getMainLooper())

    private fun until(what: String, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + 10_000
        while (!condition()) {
            assertTrue("$what took too long", System.currentTimeMillis() < end)
            main.idle()
            Thread.sleep(5)
        }
    }

    private fun file(name: String, fixture: String = "deck.pptx") =
        File(app.cacheDir, "slides").apply { mkdirs() }.let { File(it, name) }.also { File(fixtures, fixture).copyTo(it, overwrite = true) }

    private fun open(f: File) = PresentationViewModel(c, Uri.fromFile(f), f.name).also { vm -> until("opening") { vm.presentation != null || vm.error != null } }

    private fun PresentationViewModel.box() = presentation!!.slides[0].shapes.filterIsInstance<SlideShape.TextBox>().first { it.shapeId != null }
    private fun PresentationViewModel.text() = text(presentation!!.slides[0].shapes)
    private fun text(shapes: List<SlideShape>) = shapes.filterIsInstance<SlideShape.TextBox>().first { it.shapeId != null }.paragraphs.joinToString("\n") { it.text }
    private fun saved(f: File) = PptxReader.read(ZipPackage.read(f.readBytes()))

    private fun PresentationViewModel.type(text: String) {
        editText(presentation!!.slides[0], box(), listOf(text))
        until(text) { text() == text }
    }

    private fun PresentationViewModel.saveNow(target: Uri = uri) {
        var done = false
        var error: Throwable? = null
        save(target) { error = it; done = true }
        until("saving") { done }
        assertNull(error)
    }

    @Test
    fun quickChangesAreAllKept() {
        val vm = open(file("a.pptx"))
        val count = vm.presentation!!.slides.size
        // The next change is asked for before the one before it is there.
        vm.editText(vm.presentation!!.slides[0], vm.box(), listOf("First"))
        vm.changeSlides({ PptxSlides.duplicate(it, 0) })
        vm.changeSlides({ PptxSlides.addSlide(it, 0) })
        until("three changes") { vm.presentation!!.slides.size == count + 2 }
        assertEquals("First", vm.text())
        assertTrue(vm.dirty)
        repeat(3) { vm.undoEdit() }
        until("going back") { !vm.canUndo }
        assertEquals(count, vm.presentation!!.slides.size)
        assertFalse("back at the file as it is", vm.dirty)
        vm.discardDraft()
    }

    @Test
    fun theDotSaysWhetherTheFileIsUpToDate() {
        val f = file("b.pptx")
        val vm = open(f)
        vm.type("One")
        vm.saveNow()
        assertFalse(vm.dirty)
        assertEquals("One", text(saved(f).slides[0].shapes))
        vm.type("Two")
        assertTrue(vm.dirty)
        vm.undoEdit()
        until("undo") { vm.text() == "One" }
        assertFalse("this is what was saved", vm.dirty)
        vm.undoEdit()
        until("undo") { !vm.canUndo }
        assertTrue("the file has a change that is taken back here", vm.dirty)
        // Changed while the file is being written: that change is still to be saved.
        vm.save { }
        vm.editText(vm.presentation!!.slides[0], vm.box(), listOf("Late"))
        until("both") { vm.text() == "Late" && !vm.busy }
        assertTrue(vm.dirty)
        vm.saveNow()
        assertEquals("Late", text(saved(f).slides[0].shapes))
        assertFalse(vm.dirty)
    }

    @Test
    fun anotherNameIsTheFileFromThenOn() {
        val f = file("c.pptx")
        val vm = open(f)
        vm.type("New name")
        val other = File(f.parentFile, "d.pptx")
        vm.saveNow(Uri.fromFile(other))
        assertEquals(Uri.fromFile(other), vm.uri)
        assertEquals("d.pptx", vm.fileName)
        assertFalse(vm.dirty)
        vm.type("Second")
        vm.saveNow()
        assertEquals("Second", text(saved(other).slides[0].shapes))
        assertTrue("the old file is as it was", f.readBytes().contentEquals(File(fixtures, "deck.pptx").readBytes()))
    }

    @Test
    fun whatWasNotSavedComesBack() {
        val f = file("e.pptx")
        val key = DraftStore.keyFor(Uri.fromFile(f))
        val vm = open(f)
        assertNull(vm.recoverableDraft)
        vm.type("Not saved")
        vm.flushDraft()
        until("the draft") { c.drafts.get(key) != null }

        val again = open(f)
        assertFalse(again.dirty)
        assertNotNull(again.recoverableDraft)
        again.restoreDraft()
        until("the draft's text") { again.text() == "Not saved" }
        assertTrue(again.dirty)
        assertNull(again.recoverableDraft)
        again.undoEdit()
        until("the file") { !again.dirty }
        again.discardDraft()
        assertNull(c.drafts.get(key))
        vm.discardDraft()
    }

    @Test
    fun oldPresentationsAreSavedAsNewOnes() {
        val f = file("old.ppt", "legacy.ppt")
        val vm = open(f)
        assertTrue(vm.isLegacy)
        assertEquals("old.pptx", vm.suggestedName)
        assertEquals("application/vnd.ms-powerpoint", vm.sharedType)
        val new = File(f.parentFile, "old.pptx")
        vm.saveNow(Uri.fromFile(new))
        assertFalse("the new file is an ordinary one", vm.isLegacy)
        vm.changeSlides({ PptxSlides.duplicate(it, 0) })
        until("the copy") { vm.dirty }
        val shared = vm.copyToShareNow()
        assertEquals("old.pptx", shared.name)
        assertEquals(vm.presentation!!.slides.size, saved(shared).slides.size)
        assertEquals(vm.presentation!!.slides.size - 1, saved(new).slides.size)
        vm.discardDraft()
    }

    @Test
    fun openDocumentPresentationsAreEditedAsNewOnes() {
        val f = file("open.odp", "deck.odp")
        val vm = open(f)
        assertNull(vm.error)
        assertTrue(vm.isLegacy && vm.isOdf)
        assertEquals("open.pptx", vm.suggestedName)
        assertEquals("unchanged it is handed over as it is", "application/vnd.oasis.opendocument.presentation", vm.sharedType)
        vm.type("Changed")
        assertEquals("and then as a copy", vm.mimeType, vm.sharedType)
        assertTrue(vm.mimeType, vm.mimeType.endsWith("presentationml.presentation"))
        val new = File(f.parentFile, "open.pptx")
        vm.saveNow(Uri.fromFile(new))
        assertFalse(vm.isLegacy)
        assertEquals("Changed", text(saved(new).slides[0].shapes))
        assertEquals(vm.presentation!!.slides.size, saved(new).slides.size)
        assertTrue("the file itself is as it was", f.readBytes().contentEquals(File(fixtures, "deck.odp").readBytes()))
        assertEquals(vm.mimeType, vm.sharedType)
    }

    private fun PresentationViewModel.copyToShareNow(): File {
        var file: File? = null
        c.appScope.launch { file = copyToShare() }
        until("the copy to share") { file != null }
        return file!!
    }
}
