package com.office.app

import android.media.MediaScannerConnection
import android.os.Environment
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.FileInputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** "Find all documents": with All files access, a PDF saved on the phone is listed, opens and can be deleted. */
@RunWith(AndroidJUnit4::class)
class FindDocumentsTest {

    @get:Rule
    val rule = createAndroidComposeRule<MainActivity>()

    private fun shell(command: String) {
        InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(command).use { fd ->
            FileInputStream(fd.fileDescriptor).use { it.readBytes() }
        }
    }

    @Test
    fun documentOnThePhoneIsListedOpensAndCanBeDeleted() = rule.explainFailure {
        // The access stays on afterwards: Android ends the app when All files access is taken away.
        shell("appops set ${targetContext.packageName} MANAGE_EXTERNAL_STORAGE allow")
        val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS).apply { mkdirs() }
        val file = File(dir, "Inkwell found ${System.currentTimeMillis() % 100000}.pdf")
        Fixtures.pdf().copyTo(file, overwrite = true)
        val scanned = CountDownLatch(1)
        MediaScannerConnection.scanFile(targetContext, arrayOf(file.path), null) { _, _ -> scanned.countDown() }
        scanned.await(20, TimeUnit.SECONDS)
        try {
            rule.waitUntil(25_000) { rule.onAllNodes(hasTestTag("tab_files")).fetchSemanticsNodes().isNotEmpty() }
            rule.onNodeWithTag("tab_files").performClick()
            rule.waitUntil(30_000) { rule.onAllNodesWithText(file.name).fetchSemanticsNodes().isNotEmpty() }
            rule.screenshot("40_files_on_phone")

            rule.onNodeWithText(file.name).performClick()
            rule.waitUntil(20_000) { rule.onAllNodes(hasTestTag("pdf_page_0")).fetchSemanticsNodes().isNotEmpty() }
            // The viewer may take the first Back for itself (closing a bar), so press until Home shows.
            var presses = 0
            rule.waitUntil(30_000) {
                val home = rule.onAllNodes(hasTestTag("tab_files")).fetchSemanticsNodes().isNotEmpty()
                if (!home && presses < 3) { presses++; pressBack(); Thread.sleep(1500) }
                home
            }
            rule.onNodeWithTag("tab_files").performClick()
            rule.waitUntil(20_000) { rule.onAllNodesWithText(file.name).fetchSemanticsNodes().isNotEmpty() }

            rule.onNodeWithText(file.name).performTouchInput { longClick() }
            rule.waitUntil(10_000) { rule.onAllNodes(hasTestTag("file_delete")).fetchSemanticsNodes().isNotEmpty() }
            rule.onNodeWithTag("file_delete").performClick()
            rule.waitUntil(10_000) { rule.onAllNodes(hasTestTag("delete_confirm")).fetchSemanticsNodes().isNotEmpty() }
            rule.onNodeWithTag("delete_confirm").performClick()
            rule.waitUntil(20_000) { !file.exists() && rule.onAllNodesWithText(file.name).fetchSemanticsNodes().isEmpty() }
            assertFalse(file.exists())
        } finally {
            file.delete()
        }
    }
}
