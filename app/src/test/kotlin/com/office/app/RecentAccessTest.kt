package com.office.app

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Intent
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.annotation.Config
import java.io.File
import java.io.FileNotFoundException

/** The recent list: files shared for a short time stay readable from Inkwell's copy, and files that are gone leave it. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class RecentAccessTest {

    @get:Rule
    val rule = createEmptyComposeRule()

    /** Another app's files; [open] is false once Android has ended Inkwell's access. */
    class Chat : ContentProvider() {
        var open = true
        lateinit var file: File
        override fun onCreate() = true
        override fun query(uri: Uri, p: Array<String>?, s: String?, a: Array<String>?, o: String?) = check().let {
            MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)).apply { addRow(arrayOf<Any>("notes.txt", file.length())) }
        }
        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
            check()
            if (!file.exists()) throw FileNotFoundException()
            return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        }
        private fun check() { if (!open) throw SecurityException("Permission Denial") }
        override fun getType(uri: Uri) = "text/plain"
        override fun insert(uri: Uri, v: ContentValues?) = null
        override fun delete(uri: Uri, s: String?, a: Array<String>?) = 0
        override fun update(uri: Uri, v: ContentValues?, s: String?, a: Array<String>?) = 0
    }

    private val app = ApplicationProvider.getApplicationContext<OfficeApp>()
    private val c get() = app.container
    private val shared = Uri.parse("content://com.example.chat/notes/1")
    private lateinit var chat: Chat

    @Before
    fun setUp(): Unit = runBlocking {
        c.recents.files.first().forEach { c.recents.remove(it.uri) }
        chat = Robolectric.buildContentProvider(Chat::class.java).create("com.example.chat").get()
        chat.file = File(app.cacheDir, "chat.txt").apply { writeText("hello") }
    }

    private suspend fun listed() = c.recents.files.first().map { it.uri }

    @Test
    fun sharedFileOpensFromTheCopyAfterItsAccessEnded(): Unit = runBlocking {
        val info = c.files.info(shared)
        assertFalse(info.fromCopy)
        c.recents.record(info)
        c.files.keepCopy(info)
        chat.open = false

        c.checkRecents()
        assertEquals(listOf(shared), listed())
        val later = c.files.info(shared)
        assertTrue(later.fromCopy)
        assertEquals("notes.txt", later.name)
        assertArrayEquals("hello".toByteArray(), c.files.readBytes(shared))
        assertFalse(c.files.canWrite(shared))

        c.recents.remove(shared)
        assertNull("the copy goes with its entry", c.files.copies.get(shared))
    }

    @Test
    fun entryWithoutAccessOrCopyLeavesTheList(): Unit = runBlocking {
        c.recents.record(c.files.info(shared))
        chat.open = false
        c.checkRecents()
        assertTrue(listed().isEmpty())
    }

    @Test
    fun deletedAndRenamedFilesLeaveTheList(): Unit = runBlocking {
        val dir = File(app.filesDir, "docs").apply { mkdirs() }
        val files = listOf("keep.txt", "deleted.txt", "renamed.txt").map { n -> File(dir, n).apply { writeText(n) } }
        files.forEach { c.recents.record(c.files.info(Uri.fromFile(it))) }
        files[1].delete()
        files[2].renameTo(File(dir, "other.txt"))
        c.checkRecents()
        assertEquals(listOf(Uri.fromFile(files[0])), listed())
    }

    @Test
    fun openingADeletedFileTakesItOffTheListInsteadOfShowingAnError() {
        val file = File(app.filesDir, "gone.txt").apply { writeText("x") }
        val uri = Uri.fromFile(file)
        runBlocking {
            c.settings.setTourSeen(true)
            c.recents.record(c.files.info(uri))
        }
        file.delete()
        val intent = Intent(Intent.ACTION_VIEW, uri).setClassName(app, MainActivity::class.java.name)
        ActivityScenario.launch<MainActivity>(intent).use {
            rule.waitUntil(20_000) { rule.onAllNodes(hasTestTag("new_button")).fetchSemanticsNodes().isNotEmpty() }
            assertTrue(rule.onAllNodes(hasTestTag("access_lost")).fetchSemanticsNodes().isEmpty())
            assertTrue(runBlocking { listed() }.isEmpty())
        }
    }
}
