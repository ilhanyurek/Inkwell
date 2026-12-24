package com.office.app

import android.content.Intent
import android.net.Uri
import android.os.Looper
import androidx.core.content.FileProvider
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.office.app.data.AppLock
import com.office.app.data.DraftStore
import com.office.app.data.FileInfo
import com.office.app.data.OpenTabs
import com.office.app.data.RecentFile
import com.office.app.data.Settings
import com.office.app.data.ThemeMode
import com.office.app.data.withEnding
import com.office.core.FileKind
import java.io.File
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** What the app keeps about files, and how it reads, writes, renames and lists them. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class FilesTest {
    private val app = ApplicationProvider.getApplicationContext<OfficeApp>()
    private val c get() = app.container
    private val dir = File(app.cacheDir, "phone").apply { mkdirs() }
    private val fixtures = File(System.getProperty("user.dir"), "../core/src/test/resources/fixtures")

    private fun until(what: String, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + 10_000
        while (!condition()) {
            assertTrue(what, System.currentTimeMillis() < end)
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }
    }

    private fun info(n: Int) = FileInfo(Uri.parse("content://x/$n"), "f$n.txt", 1, "text/plain", FileKind.TEXT)

    @Test
    fun pinnedFilesStayInTheList() = runBlocking {
        c.recents.record(info(0))
        c.recents.setPinned(info(0).uri, true)
        for (n in 1..70) c.recents.record(info(n))
        val list = c.recents.files.first()
        assertEquals(61, list.size)
        assertTrue(list.last().pinned && list.last().name == "f0.txt")
    }

    @Test
    fun shorterFilesDoNotKeepTheOldEnd() = runBlocking {
        val place = StandInDocuments.start(dir)
        for (modes in listOf(setOf("r", "wt"), setOf("r", "rwt"), setOf("r", "w"))) {
            place.modes = modes
            File(dir, "a.txt").writeText("a long text that was there")
            c.files.writeBytes(StandInDocuments.document("a.txt"), "short".toByteArray())
            assertEquals("$modes", "short", File(dir, "a.txt").readText())
        }
    }

    @Test
    fun aFailedSaveKeepsTheOldFile() = runBlocking {
        val f = File(dir, "b.docx").apply { writeText("old") }
        val big = File(dir, "missing.bin")
        val saved = runCatching { c.files.writeFile(Uri.fromFile(f), big) }
        assertTrue(saved.isFailure)
        assertEquals("old", f.readText())
        assertEquals(listOf("b.docx"), dir.list()!!.filter { it.contains("b.docx") })
        c.files.writeBytes(Uri.fromFile(f), "new".toByteArray())
        assertEquals("new", f.readText())
        assertEquals(1, dir.list()!!.count { it.contains("b.docx") })
    }

    @Test
    fun savingUpdatesTheRecentEntry() = runBlocking {
        val f = File(dir, "c.txt").apply { writeText("1") }
        c.recents.record(c.files.info(Uri.fromFile(f)))
        c.files.writeBytes(Uri.fromFile(f), ByteArray(500) { 'x'.code.toByte() })
        until("the size") { runBlocking { c.recents.files.first().first { it.name == "c.txt" }.size == 500L } }
    }

    @Test
    fun filesAreOpenedByTheirContent() = runBlocking {
        for ((name, kind) in listOf("budget.xlsx" to FileKind.SPREADSHEET, "form.pdf" to FileKind.PDF, "report.doc" to FileKind.DOCUMENT, "book.epub" to FileKind.EBOOK)) {
            val f = File(dir, "download_${name.substringBefore('.')}").apply { delete() }
            File(fixtures, name).copyTo(f)
            assertNull(c.files.info(Uri.fromFile(f)).kind)
            assertEquals(name, kind, c.files.checked(c.files.info(Uri.fromFile(f))).kind)
        }
    }

    @Test
    fun oldPicturesOfAFileAreDeleted() = runBlocking {
        val thumbs = File(app.cacheDir, "thumbs")
        val f = File(dir, "d.txt").apply { writeText("one") }
        fun entry(saved: Long) = RecentFile(Uri.fromFile(f), "d.txt", FileKind.TEXT, f.length(), 1, false, saved)
        assertNotNull(c.thumbnails.get(entry(0)))
        val first = thumbs.list()!!.toSet()
        assertEquals(1, first.size)
        assertNotNull(c.thumbnails.get(entry(5)))
        val second = thumbs.list()!!.toSet()
        assertEquals(1, second.size)
        assertTrue(first != second)
        assertNull(c.thumbnails.get(RecentFile(Uri.fromFile(File(dir, "none.docx")), "none.docx", FileKind.DOCUMENT, 5, 1)))
        assertEquals(second, thumbs.list()!!.toSet())
    }

    @Test
    fun foldersAreListedWithOneQuestion() = runBlocking {
        val place = StandInDocuments.start(dir)
        dir.listFiles()!!.forEach { it.deleteRecursively() }
        File(dir, "%C3%87izim.docx").writeText("x")
        File(dir, "budget.xlsx").writeText("12345")
        File(dir, "zebra.jpg").writeText("x")
        File(dir, ".hidden").writeText("x")
        File(dir, "Sub").mkdirs()
        File(dir, "Sub/inner.txt").writeText("x")
        val list = c.folders.list(StandInDocuments.tree())
        assertEquals(1, place.queries)
        assertEquals(listOf("Sub", "budget.xlsx", "Çizim.docx", "zebra.jpg"), list.map { it.name })
        assertTrue(list[0].isDirectory && list[1].canRename && list[1].canDelete)
        assertEquals(5L, list[1].size)
        assertEquals(FileKind.SPREADSHEET, list[1].kind)
        assertNull(list[3].kind)
        assertEquals("image/jpeg", list[3].mime)
        assertEquals(listOf("inner.txt"), c.folders.list(list[0].uri).map { it.name })
        assertEquals(1L, c.files.info(c.folders.list(list[0].uri)[0].uri).size)
        place.broken = true
        assertTrue(runCatching { c.folders.list(StandInDocuments.tree()) }.isFailure)
    }

    @Test
    fun renamedFilesKeepTheirEnding() {
        assertEquals("yeni.docx", withEnding("eski.docx", "yeni"))
        assertEquals("yeni.DOCX", withEnding("eski.docx", "yeni.DOCX"))
        assertEquals("yeni.md", withEnding("eski.txt", "yeni.md"))
        assertEquals("v1.2.pdf", withEnding("a.pdf", "v1.2"))
        assertEquals("b", withEnding("a", "b"))
    }

    @Test
    fun aRenamedFileStaysOpen() = runBlocking {
        val f = File(dir, "e.txt").apply { writeText("x") }
        val uri = Uri.fromFile(f)
        c.recents.record(c.files.info(uri))
        c.tabs.open(uri)
        val id = c.tabs.selectedId!!
        assertTrue(com.office.app.ui.folders.renameFile(app, c, uri, "e.txt", "g"))
        val new = Uri.fromFile(File(dir, "g.txt"))
        assertEquals(new, c.tabs.tabs.first { it.id == id }.uri)
        assertEquals("g.txt", c.tabs.title(id))
        assertEquals(listOf(new), c.recents.files.first().filter { it.name == "g.txt" }.map { it.uri })
        c.tabs.setDirty(id, true)
        assertFalse(com.office.app.ui.folders.renameFile(app, c, new, "g.txt", "h"))
        assertTrue(File(dir, "g.txt").exists())
        c.tabs.close(id)
        Unit
    }

    @Test
    fun namesOfPrivateFilesAreNotWrittenDown() {
        val private = Uri.fromFile(File(c.privateFiles.dir, "Salary.xlsx"))
        c.tabs.open(private)
        c.tabs.setTitle(c.tabs.selectedId!!, "Salary.xlsx")
        c.tabs.open(Uri.parse("content://x/1"))
        val again = OpenTabs(app)
        assertEquals(listOf(Uri.parse("content://x/1")), again.tabs.map { it.uri })
        assertFalse(File(app.dataDir, "shared_prefs/open_tabs.xml").let { it.exists() && "Salary" in it.readText() })
        c.tabs.tabs.toList().forEach { c.tabs.close(it.id) }
    }

    @Test
    fun aNewDocumentKeepsItsTabAfterItWasSaved() {
        val tabs = c.tabs
        tabs.tabs.toList().forEach { tabs.close(it.id) }
        tabs.openNew(FileKind.DOCUMENT)
        val id = tabs.selectedId!!
        val file = Uri.parse("content://x/saved.docx")
        assertEquals("a restart brings the draft back", listOf(tabs.tabs[0].draftKey), OpenTabs(app).tabs.map { it.draftKey })
        tabs.setFile(id, file)
        assertEquals("the editor goes on as it was", null, tabs.tabs[0].uri)
        tabs.open(file)
        assertEquals("the file is open already", listOf(id), tabs.tabs.map { it.id })
        val again = OpenTabs(app).tabs.single()
        assertEquals(file, again.uri)
        assertNull(again.newKind)
        // Saved under another name: the old file is not open any more.
        val other = Uri.parse("content://x/other.docx")
        tabs.setFile(id, other)
        tabs.setDirty(id, true)
        assertTrue(tabs.canMove(file))
        assertFalse(tabs.canMove(other))
        tabs.open(file)
        assertEquals(2, tabs.tabs.size)
        assertEquals(listOf(other, file), OpenTabs(app).tabs.map { it.file })
        tabs.tabs.toList().forEach { tabs.close(it.id) }
    }

    @Test
    fun aDraftThatCannotBeWrittenLeavesTheOldOne() = runBlocking {
        val store = DraftStore(app)
        store.save("k", null, "a.txt", FileKind.TEXT) { it.writeText("first") }
        runCatching { store.save("k", null, "b.txt", FileKind.TEXT) { it.writeText("sec"); error("disk full") } }
        val draft = DraftStore(app).get("k")!!
        assertEquals("first", draft.file.readText())
        assertEquals("a.txt", draft.name)
        assertEquals(setOf("content.bin", "meta.json"), draft.file.parentFile!!.list()!!.toSet())
        store.delete("k")
    }

    @Test
    fun wrongPinsCountAlsoAfterARestart() {
        AppLock(app).setPin("2468")
        repeat(5) { assertFalse(AppLock(app).check("1111")) }
        val lock = AppLock(app)
        assertTrue(lock.waitMillis() in 1..30_000)
        assertFalse("not even the right one yet", lock.check("2468"))
        lock.disable()
        lock.setPin("2468")
        assertEquals(0L, lock.waitMillis())
        assertTrue(lock.check("2468"))
        lock.disable()
    }

    @Test
    fun theThemeIsKnownAtOnce() = runBlocking {
        c.settings.setTheme(ThemeMode.LIGHT)
        c.settings.settings.first { it.theme == ThemeMode.LIGHT }
        assertEquals(ThemeMode.LIGHT, app.getSharedPreferences("look", 0).getString("theme", null)?.let(ThemeMode::valueOf))
        c.settings.setTheme(Settings().theme)
        Unit
    }

    @Test
    fun oldCopiesAreTidiedUp() = runBlocking {
        val open = File(app.cacheDir, "open").apply { mkdirs() }
        val old = File(open, "old.pdf").apply { writeText("x"); setLastModified(System.currentTimeMillis() - 3 * 86_400_000L) }
        val f = File(dir, "t.txt").apply { writeText("eins") }
        val copy = c.files.copyToCache(Uri.fromFile(f), "t.txt")
        val reader = copy.inputStream()
        f.writeText("zwei und mehr")
        assertEquals(copy, c.files.copyToCache(Uri.fromFile(f), "t.txt"))
        assertArrayEquals("a copy in use keeps its content", "eins".toByteArray(), reader.readBytes())
        c.files.tidyCache()
        assertFalse(old.exists())
        assertTrue(copy.exists())
    }

    @Test
    fun theLauncherDoesNotNamePrivateFiles() {
        val manager = app.getSystemService(android.content.pm.ShortcutManager::class.java)
        com.office.app.data.LastFileShortcut.update(app, info(1))
        assertEquals(listOf("f1.txt"), manager.dynamicShortcuts.map { it.shortLabel.toString() })
        com.office.app.data.LastFileShortcut.update(app, FileInfo(Uri.fromFile(File(c.privateFiles.dir, "Salary.xlsx")), "Salary.xlsx", 1, null, FileKind.SPREADSHEET))
        assertEquals(0, manager.dynamicShortcuts.size)
    }

    @Test
    fun theShortcutGoesWithItsFile(): Unit = runBlocking {
        val manager = app.getSystemService(android.content.pm.ShortcutManager::class.java)
        c.recents.record(info(1))
        com.office.app.data.LastFileShortcut.update(app, info(1))
        // Android starts nothing that hands on an access Inkwell does not have any more.
        assertEquals(0, manager.dynamicShortcuts.single().intent!!.flags and (Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION))
        c.recents.record(info(2))
        c.recents.remove(info(2).uri)
        assertEquals(1, manager.dynamicShortcuts.size)
        c.recents.remove(info(1).uri)
        assertEquals(0, manager.dynamicShortcuts.size)
    }

    @Test
    fun aRenamedFileKeepsItsPlaceInTheBookAndWhatWasNotSaved() = runBlocking {
        val old = Uri.fromFile(File(dir, "book.pdf").apply { writeText("x") })
        val gone = Uri.fromFile(File(dir, "novel.pdf"))
        // There was a file of that name before, and it is still in the list.
        c.recents.record(FileInfo(gone, "novel.pdf", 1, null, FileKind.PDF))
        c.recents.record(FileInfo(old, "book.pdf", 1, null, FileKind.PDF))
        c.reading.setPage(old, 41)
        c.reading.setBookmarks(old, listOf(7))
        c.drafts.save(DraftStore.keyFor(old), old, "book.pdf", FileKind.PDF) { it.writeText("unsaved") }
        assertTrue(com.office.app.ui.folders.renameFile(app, c, old, "book.pdf", "novel"))
        assertEquals(listOf(gone), c.recents.files.first().filter { it.kind == FileKind.PDF }.map { it.uri })
        assertEquals(41, c.reading.get(gone).page)
        assertEquals(listOf(7), c.reading.get(gone).bookmarks)
        assertEquals(0, c.reading.get(old).page)
        assertNull(c.drafts.get(DraftStore.keyFor(old)))
        val draft = c.drafts.get(DraftStore.keyFor(gone))!!
        assertEquals("novel.pdf" to "unsaved", draft.name to draft.file.readText())
        assertEquals(gone, draft.uri)
        c.drafts.delete(draft.key)
        c.recents.remove(gone)
    }

    @Test
    fun aPrivateFileTakesEverythingAlong() {
        val file = File(dir, "diary.txt").apply { writeText("today") }
        val uri = Uri.fromFile(file)
        c.reading.setPage(uri, 3)
        runBlocking {
            c.recents.record(FileInfo(uri, "diary.txt", 5, null, FileKind.TEXT))
            c.drafts.save(DraftStore.keyFor(uri), uri, "diary.txt", FileKind.TEXT) { it.writeText("tomorrow") }
        }
        // One that is not there and one that is open with unsaved changes stay where they are.
        val open = File(dir, "open.txt").apply { writeText("x") }
        c.tabs.open(Uri.fromFile(open))
        c.tabs.setDirty(c.tabs.selectedId!!, true)
        // Tabs are asked on the main thread, so that one must be free meanwhile.
        val adding = c.appScope.async { c.privateFiles.add(listOf(uri, Uri.fromFile(File(dir, "none.txt")), Uri.fromFile(open)), move = true) }
        until("the files") { adding.isCompleted }
        val done = runBlocking { adding.await() }
        assertEquals(1 to 1, done.failed to done.stayed)
        assertTrue(!file.exists() && open.exists())
        assertEquals(setOf("diary.txt", "open.txt"), c.privateFiles.files.value.map { it.name }.toSet())
        val private = Uri.fromFile(File(c.privateFiles.dir, "diary.txt"))
        assertEquals(3, c.reading.get(private).page)
        assertEquals("tomorrow", c.drafts.get(DraftStore.keyFor(private))!!.file.readText())
        assertNull(c.drafts.get(DraftStore.keyFor(uri)))
        assertTrue(runBlocking { c.recents.files.first() }.none { it.uri == uri })
        c.tabs.close(c.tabs.selectedId!!)
        c.drafts.delete(DraftStore.keyFor(private))
        c.privateFiles.dir.listFiles()!!.forEach { it.delete() }
    }

    @Test
    fun aNewFileThatCouldNotBeFilledGoesAgain() = runBlocking {
        StandInDocuments.start(dir)
        File(dir, "new.pdf").writeBytes(ByteArray(0))
        File(dir, "old.pdf").writeText("old")
        for (name in listOf("new.pdf", "old.pdf")) {
            val failed = runCatching { c.files.filling(StandInDocuments.document(name)) { error("full") } }
            assertEquals("full", failed.exceptionOrNull()!!.message)
        }
        assertFalse(File(dir, "new.pdf").exists())
        assertEquals("old", File(dir, "old.pdf").readText())
    }

    @Test
    fun whatOtherAppsAreGivenIsACopyTheyCanRead() = runBlocking {
        // It keeps the folders of the app, which are others in every test.
        FileProvider::class.java.getDeclaredField("sCache").apply { isAccessible = true }.let { (it.get(null) as MutableMap<*, *>).clear() }
        val private = Uri.fromFile(File(c.privateFiles.dir, "Diary 1.txt").apply { writeText("dear diary") })
        val unpacked = Uri.fromFile(c.files.unpacked(Uri.parse("content://x/a.zip"), "2026/Diary 1.txt").apply { writeText("from the archive") })
        for ((uri, text) in listOf(private to "dear diary", unpacked to "from the archive")) {
            val out = com.office.app.ui.common.shareableUri(app, c.files.toHandOver(uri))
            assertEquals("content", out.scheme)
            assertEquals(text, app.contentResolver.openInputStream(out)!!.use { it.readBytes().decodeToString() })
            assertEquals("Diary 1.txt", out.lastPathSegment)
        }
        // A file that others can read is handed over as it is.
        val open = Uri.parse("content://x/open.txt")
        assertEquals(open, c.files.toHandOver(open))
        c.privateFiles.dir.listFiles()!!.forEach { it.delete() }
    }
}
