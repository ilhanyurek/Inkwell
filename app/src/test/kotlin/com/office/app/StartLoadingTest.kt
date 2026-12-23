package com.office.app

import android.net.Uri
import android.os.Looper
import androidx.lifecycle.ViewModel
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.office.app.data.FileInfo
import com.office.app.ui.document.DocumentEditorViewModel
import com.office.app.ui.pdf.PdfViewerViewModel
import com.office.app.ui.sheet.SheetEditorViewModel
import com.office.app.ui.slides.PresentationViewModel
import com.office.core.FileKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.util.concurrent.atomic.AtomicInteger

/**
 * A screen reads its file only after it was built. When reading began in the constructor, a file that was read at once
 * met fields that did not exist yet, or had what it read set back to nothing by the rest of the constructor.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class StartLoadingTest {

    private val app get() = ApplicationProvider.getApplicationContext<OfficeApp>()

    private fun check(name: String, kind: FileKind, make: (Uri, FileInfo) -> ViewModel) {
        val uri = Uri.parse("content://files/$name")
        val opened = AtomicInteger()
        shadowOf(app.contentResolver).registerInputStreamSupplier(uri) { opened.incrementAndGet(); ByteArrayInputStream(ByteArray(0)) }
        make(uri, FileInfo(uri, name, 0, null, kind))
        // Long enough for another thread to begin, had it been asked to.
        Thread.sleep(200)
        assertEquals("$name was read while the screen was being built", 0, opened.get())
        val end = System.currentTimeMillis() + 5_000
        while (opened.get() == 0 && System.currentTimeMillis() < end) { shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(5) }
        assertTrue("$name is read afterwards", opened.get() > 0)
    }

    @Test fun pdf() = check("a.pdf", FileKind.PDF) { uri, info -> PdfViewerViewModel(app.container, uri, info) }
    @Test fun sheet() = check("a.xlsx", FileKind.SPREADSHEET) { uri, info -> SheetEditorViewModel(app.container, uri, info, FileKind.SPREADSHEET) }
    @Test fun document() = check("a.docx", FileKind.DOCUMENT) { uri, info -> DocumentEditorViewModel(app.container, uri, info, FileKind.DOCUMENT) }
    @Test fun slides() = check("a.pptx", FileKind.PRESENTATION) { uri, _ -> PresentationViewModel(app.container, uri, "a.pptx") }
}
