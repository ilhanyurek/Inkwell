package com.office.app

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.net.Uri
import android.provider.MediaStore
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.intent.Intents
import androidx.test.espresso.intent.Intents.intending
import androidx.test.espresso.intent.matcher.IntentMatchers.hasAction
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.office.app.scan.ScanSession
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Inkwell's own scanner (open-source build): a photo from the camera app is straightened, reviewed and saved
 * as a PDF whose text can be searched. The camera app and the save dialog are stood in for.
 */
@RunWith(AndroidJUnit4::class)
class ScannerTest {

    @get:Rule
    val rule = createEmptyComposeRule()

    /** A sheet of paper lying a little turned on a dark table, with large printed words. */
    private fun photo(): Bitmap {
        val w = 1200
        val h = 1600
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawColor(Color.rgb(52, 46, 40))
        c.save()
        c.rotate(-6f, w / 2f, h / 2f)
        c.drawRect(RectF(200f, 220f, 1000f, 1380f), Paint().apply { color = Color.rgb(244, 242, 236) })
        val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(24, 24, 30); textSize = 64f; typeface = Typeface.DEFAULT_BOLD }
        c.drawText("INKWELL", 270f, 420f, ink)
        ink.textSize = 48f
        ink.typeface = Typeface.DEFAULT
        c.drawText("Scanner test page", 270f, 520f, ink)
        c.drawText("Searchable text", 270f, 600f, ink)
        c.restore()
        return bmp
    }

    private fun shortcut(target: String): Intent = Intent(MainActivity.SHORTCUT_ACTION).apply {
        setClassName(targetContext, MainActivity::class.java.name)
        putExtra("target", target)
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
    }

    private fun waitForTag(tag: String, timeoutMs: Long = 20_000) =
        rule.waitUntil(timeoutMs) { rule.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty() }

    @Before
    fun setUp() {
        ScanSession.folder(targetContext).deleteRecursively()
        Intents.init()
    }

    @After
    fun tearDown() {
        Intents.release()
        ScanSession.folder(targetContext).deleteRecursively()
    }

    @Test
    fun photoIsStraightenedAndSavedAsASearchablePdf() = rule.explainFailure {
        val photo = photo()
        intending(hasAction(MediaStore.ACTION_IMAGE_CAPTURE)).respondWithFunction { intent ->
            @Suppress("DEPRECATION")
            val out = intent.getParcelableExtra<Uri>(MediaStore.EXTRA_OUTPUT)!!
            targetContext.contentResolver.openOutputStream(out)!!.use { photo.compress(Bitmap.CompressFormat.JPEG, 92, it) }
            Instrumentation.ActivityResult(Activity.RESULT_OK, null)
        }
        val saved = File(File(targetContext.cacheDir, "exports").apply { mkdirs() }, "scanner-test.pdf").apply { delete() }
        intending(hasAction(Intent.ACTION_CREATE_DOCUMENT))
            .respondWith(Instrumentation.ActivityResult(Activity.RESULT_OK, Intent().setData(Fixtures.uriFor(saved))))

        ActivityScenario.launch<MainActivity>(shortcut("scan")).use {
            waitForTag("scan_take_photo")
            rule.onNodeWithTag("scan_take_photo").performClick()
            // The page was found: the hint asks to fine-tune, it does not say the edges are missing.
            waitForTag("scan_corner_canvas")
            rule.waitForText(str(R.string.scan_corners_hint))
            rule.screenshot("50_scan_corners")
            rule.onNodeWithTag("scan_corners_done").performClick()

            waitForTag("scan_review")
            rule.waitForText(str(R.string.scan_page_of, 1, 1))
            Thread.sleep(1500)
            rule.screenshot("51_scan_review")
            rule.onNodeWithTag("scan_save").performClick()
            waitForTag("scan_save_sheet")
            rule.onNodeWithTag("scan_searchable").assertIsOn()
            rule.onNodeWithTag("scan_save_confirm").performClick()

            // Saving recognises the text, then the PDF opens.
            waitForTag("pdf_page_0", 90_000)
        }

        PDDocument.load(saved).use { doc ->
            assertEquals(1, doc.numberOfPages)
            val text = PDFTextStripper().getText(doc)
            assertTrue("recognised: $text", text.contains("INKWELL", ignoreCase = true))
            assertTrue("recognised: $text", text.contains("Searchable", ignoreCase = true))
        }
        // The scan is finished: its photos are gone.
        assertFalse(File(ScanSession.folder(targetContext), "session.json").exists())
    }
}
