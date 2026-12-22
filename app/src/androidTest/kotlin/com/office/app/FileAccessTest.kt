package com.office.app

import android.content.Intent
import android.net.Uri
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.office.app.data.FileAccessException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A file Inkwell has no permission for any more, as happens to files shared for a short time by another app:
 * Inkwell says so and offers to choose it again, instead of calling the file type unsupported.
 */
@RunWith(AndroidJUnit4::class)
class FileAccessTest {

    @get:Rule
    val rule = createEmptyComposeRule()

    // A document of the device's storage that Inkwell was never given access to.
    private val noAccess = Uri.parse("content://com.android.externalstorage.documents/document/primary%3ADownload%2Finkwell-no-access.docx")

    @Test
    fun lostPermissionIsReported(): Unit = runBlocking {
        val files = (targetContext.applicationContext as OfficeApp).container.files
        try {
            files.info(noAccess)
            fail("expected no access")
        } catch (e: FileAccessException) {
            assertTrue(e.noPermission)
        }
    }

    /** With a copy kept from when it could be read, the same file still opens, and saving asks for a new place. */
    @Test
    fun keptCopyOpensAfterThePermissionIsLost(): Unit = runBlocking {
        val files = (targetContext.applicationContext as OfficeApp).container.files
        files.copies.keep(noAccess, "notes.txt", "text/plain") { "hello".byteInputStream() }
        try {
            assertTrue(files.grantEnded(noAccess))
            val info = files.info(noAccess)
            assertTrue(info.fromCopy)
            assertEquals("notes.txt", info.name)
            assertEquals("hello", String(files.readBytes(noAccess)))
        } finally {
            files.copies.remove(noAccess)
        }
        assertTrue("without a copy the entry can go", files.isGone(noAccess))
    }

    @Test
    fun recentFileWithoutAccessOffersToChooseItAgain() = rule.explainFailure {
        val intent = Intent(Intent.ACTION_VIEW)
            .setDataAndType(noAccess, "application/vnd.openxmlformats-officedocument.wordprocessingml.document")
            .setClassName(targetContext, MainActivity::class.java.name)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ActivityScenario.launch<MainActivity>(intent).use {
            rule.waitUntil(15_000) { rule.onAllNodes(hasTestTag("access_lost")).fetchSemanticsNodes().isNotEmpty() }
            rule.waitForText(str(R.string.error_access_title))
            assertTrue(rule.onAllNodes(hasTestTag("access_pick")).fetchSemanticsNodes().isNotEmpty())
            rule.screenshot("36_file_access_lost")
            rule.onNodeWithTag("access_remove").performClick()
            rule.waitUntil(10_000) { rule.onAllNodes(hasTestTag("new_button")).fetchSemanticsNodes().isNotEmpty() }
        }
    }
}
