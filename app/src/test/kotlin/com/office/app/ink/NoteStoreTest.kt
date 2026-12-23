package com.office.app.ink

import com.office.core.util.Finder
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.office.app.OfficeApp
import com.office.app.data.NoteStore
import com.office.app.ui.ink.InkPage
import com.office.app.ui.ink.PdfRef
import com.office.core.ink.ImageItem
import com.office.core.ink.InkItem
import com.office.core.ink.Paper
import com.office.core.ink.PaperStyle
import com.office.core.ink.Pen
import com.office.core.ink.Stroke
import com.office.core.ink.TextItem
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Notes on the device: what is written stays, the trash gives back, a backup brings everything back. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class NoteStoreTest {

    private val app get() = ApplicationProvider.getApplicationContext<OfficeApp>()
    private val root get() = File(app.filesDir, "notes")
    private lateinit var store: NoteStore

    @Before
    fun fresh() { root.deleteRecursively(); store = NoteStore(app) }

    /** The app was closed and started again. */
    private suspend fun restarted() = NoteStore(app).also { it.load() }

    private fun sheet(style: PaperStyle = PaperStyle.RULED) = InkPage(NoteStore.newId(), 420f, 595f, Paper(style, Paper.CREAM, Paper.WIDE))
    private fun line(y: Float) = Stroke(Pen.FOUNTAIN, 0x1E3A8A, 1.5f, floatArrayOf(10f, y, 1f, 60f, y + 2, 1.6f, 120f, y, 1.1f))
    private fun text(t: String) = TextItem(t, 30f, 40f, 200f, 20f, 16f, 0x1A1D23)

    private fun same(expected: List<InkItem>, actual: List<InkItem>) {
        assertEquals("number of things on the page", expected.size, actual.size)
        expected.zip(actual).forEach { (e, a) ->
            assertEquals(e::class, a::class)
            assertEquals("place", e.bounds.left, a.bounds.left, 0.05f)
            assertEquals("place", e.bounds.bottom, a.bounds.bottom, 0.05f)
        }
    }

    @Test
    fun whatIsWrittenIsThereAfterARestart() = runBlocking {
        val page = sheet()
        val second = sheet(PaperStyle.GRID).copy(bookmarked = true)
        val note = store.create("", listOf(page))
        store.save(note.id, listOf(page, second), 1, mapOf(page.id to listOf(line(20f), line(50f)), second.id to listOf(text("Fotosentez"))))
        store.rename(note.id, "  Biyoloji  ")
        store.setFavourite(note.id, true)

        val again = restarted()
        val n = again.get(note.id)!!
        assertEquals("Biyoloji", n.title)
        assertTrue(n.favourite)
        assertEquals(1, n.lastPage)
        assertEquals(listOf(page, second), n.pages)
        same(listOf(line(20f), line(50f)), again.readPage(n.id, page.id))
        same(listOf(text("Fotosentez")), again.readPage(n.id, second.id))
        assertTrue("typed text is found", Finder.search("fotosen")(n.words))
        assertTrue("the name is found", Finder.search("biyo")(n.words))
        assertFalse(Finder.search("kimya")(n.words))

        // Emptied and shortened again.
        again.save(n.id, listOf(page), 0, mapOf(page.id to emptyList()))
        val last = restarted()
        assertEquals(emptyList<InkItem>(), last.readPage(n.id, page.id))
        assertFalse("text of a page that is gone is not found any more", Finder.search("fotosen")(last.get(n.id)!!.words))
    }

    @Test
    fun trashGivesNotesBackUntilTheirTimeIsUp() = runBlocking {
        val keep = store.create("Keep", listOf(sheet()))
        val old = store.create("Old", listOf(sheet()))
        store.trash(keep.id)
        store.trash(old.id)
        // As if it had been put there 31 days ago.
        val json = File(root, "${old.id}/note.json")
        val then = System.currentTimeMillis() - 31L * 24 * 60 * 60 * 1000
        json.writeText(json.readText().replace(Regex("\"trashed\":\\d+"), "\"trashed\":$then"))

        val again = restarted()
        assertNull("too old", again.get(old.id))
        assertFalse(File(root, old.id).exists())
        assertNotNull(again.get(keep.id)!!.trashed)
        again.putBack(keep.id)
        assertNull(restarted().get(keep.id)!!.trashed)
        again.trash(keep.id)
        again.emptyTrash()
        assertEquals(emptyList<Any>(), restarted().notes.value)
    }

    @Test
    fun deletingAFolderKeepsItsNotes() = runBlocking {
        val folder = store.addFolder(" Okul ")
        val note = store.create("Tarih", listOf(sheet()), folder.id)
        store.renameFolder(folder.id, "Lise")
        var again = restarted()
        assertEquals("Lise", again.folders.value.single().name)
        assertEquals(folder.id, again.get(note.id)!!.folder)
        again.deleteFolder(folder.id)
        again = restarted()
        assertTrue(again.folders.value.isEmpty())
        assertNull(again.get(note.id)!!.folder)
    }

    @Test
    fun aCopyHasItsOwnPages() = runBlocking {
        val page = sheet()
        val note = store.create("Plan", listOf(page), contents = mapOf(page.id to listOf(line(20f))))
        val twin = store.duplicate(note.id, "Plan")!!
        store.save(note.id, listOf(page), 0, mapOf(page.id to emptyList()))
        val again = restarted()
        assertTrue(again.readPage(note.id, page.id).isEmpty())
        assertEquals(1, again.readPage(twin.id, page.id).size)
    }

    @Test
    fun aBackupBringsEverythingBack() = runBlocking {
        val folder = store.addFolder("Okul")
        val page = sheet()
        val note = store.create("Kimya", listOf(page), folder.id, mapOf(page.id to listOf(line(20f), ImageItem("a.png", 10f, 10f, 50f, 50f))))
        File(store.mediaDir(note.id).apply { mkdirs() }, "a.png").writeBytes(ByteArray(40) { it.toByte() })
        val gone = store.create("In the trash", listOf(sheet()))
        store.trash(gone.id)
        val zip = ByteArrayOutputStream()
        assertEquals("the trash stays out", 1, store.backup(zip))

        // Nothing changed: nothing comes twice.
        assertEquals(0, store.restore(ByteArrayInputStream(zip.toByteArray())))
        // Changed since: the backup comes back next to it.
        store.save(note.id, listOf(page), 0, mapOf(page.id to emptyList()))
        assertEquals(1, store.restore(ByteArrayInputStream(zip.toByteArray())))
        assertEquals(2, store.notes.value!!.count { it.title == "Kimya" })

        // A new phone.
        root.deleteRecursively()
        val other = NoteStore(app)
        assertEquals(1, other.restore(ByteArrayInputStream(zip.toByteArray())))
        val back = restarted().notes.value!!.single()
        assertEquals("Kimya", back.title)
        assertEquals(folder.id, back.folder)
        assertEquals("Okul", restarted().folders.value.single().name)
        assertEquals(2, other.readPage(back.id, page.id).size)
        assertEquals(40L, File(other.mediaDir(back.id), "a.png").length())
    }

    @Test
    fun foreignFilesAreNoBackup() = runBlocking {
        assertNull("not a ZIP", store.restore(ByteArrayInputStream("hello".toByteArray())))
        val zip = ByteArrayOutputStream()
        ZipOutputStream(zip).use { z ->
            for (name in listOf("../../evil.txt", "notes/../../evil.txt", "notes/x/pages/../../../evil.txt", "readme.txt")) { z.putNextEntry(ZipEntry(name)); z.write(1); z.closeEntry() }
        }
        assertNull("a ZIP with other things", store.restore(ByteArrayInputStream(zip.toByteArray())))
        assertTrue("nothing was written anywhere else", app.filesDir.walk().none { it.name == "evil.txt" } && app.cacheDir.walk().none { it.name == "evil.txt" })
    }

    @Test
    fun filesNobodyNeedsGo() = runBlocking {
        val page = sheet()
        val other = sheet()
        val note = store.create("", listOf(page, other), contents = mapOf(page.id to listOf(ImageItem("used.png", 0f, 0f, 9f, 9f)), other.id to listOf(line(9f))))
        val media = store.mediaDir(note.id).apply { mkdirs() }
        File(media, "used.png").writeText("x")
        File(media, "unused.png").writeText("x")
        val pdf = File(store.dir(note.id), "pdf").apply { mkdirs() }
        File(pdf, "old.pdf").writeText("x")
        File(pdf, "new.pdf").writeText("x")
        store.save(note.id, listOf(page.copy(pdf = PdfRef("new.pdf", 0))), 0, emptyMap())
        store.tidy(note.id)
        assertEquals(listOf("used.png"), media.list()!!.toList())
        assertEquals(listOf("new.pdf"), pdf.list()!!.toList())
        assertEquals(listOf(page.id + ".ink"), File(store.dir(note.id), "pages").list()!!.toList())
    }

    @Test
    fun onlyNotesWithNothingInThemAreDropped() = runBlocking {
        val page = sheet()
        val empty = store.create("", listOf(page))
        val named = store.create("Fikirler", listOf(sheet()))
        val two = store.create("", listOf(sheet(), sheet()))
        val written = store.create("", listOf(page), contents = mapOf(page.id to listOf(line(3f))))
        val onPdf = store.create("", listOf(sheet().copy(pdf = PdfRef("a.pdf", 0))))
        assertTrue(store.dropIfEmpty(empty.id))
        for (n in listOf(named, two, written, onPdf)) assertFalse(store.dropIfEmpty(n.id))
        assertEquals(4, restarted().notes.value!!.size)
        assertFalse(File(root, empty.id).exists())
    }

    @Test
    fun aHalfCopiedNoteIsClearedAway() = runBlocking {
        val note = store.create("Good", listOf(sheet()))
        File(root, "half/pdf").mkdirs()
        File(root, "half/pdf/a.pdf").writeText("x")
        // A note this version cannot read stays: a newer one may.
        File(root, "strange").mkdirs()
        File(root, "strange/note.json").writeText("{}")
        assertEquals(listOf(note.id), restarted().notes.value!!.map { it.id })
        assertFalse(File(root, "half").exists())
        assertTrue(File(root, "strange/note.json").exists())
    }
}
