package com.office.app

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.office.app.data.FileInfo
import com.office.app.data.ThemeMode
import com.office.core.FileKind
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * Renders the main screens in each theme into app/build/screens/ so the design can be looked at without a
 * device. Not an assertion test: it only fails when a screen cannot be shown at all.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w400dp-h860dp-xxhdpi")
class ScreensPreview {

    @get:Rule
    val rule = createEmptyComposeRule()

    private val app get() = ApplicationProvider.getApplicationContext<OfficeApp>()
    private val out = File(System.getProperty("user.dir"), "build/screens").apply { mkdirs() }
    private val showcase = File(System.getProperty("user.dir"), "src/androidTest/assets/showcase")

    private var scenario: ActivityScenario<MainActivity>? = null

    /** Draws the whole window (dialogs and sheets included) into a PNG. */
    private fun shot(name: String) {
        rule.waitForIdle()
        scenario!!.onActivity { activity ->
            val roots = WindowManagerGlobalRoots.views()
            val decor = activity.window.decorView
            val bmp = Bitmap.createBitmap(decor.width, decor.height, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            decor.draw(canvas)
            // Popups (sheets, menus, dialogs) live in their own windows on top.
            roots.filter { it !== decor && it.isShown }.forEach { v ->
                val loc = IntArray(2)
                v.getLocationOnScreen(loc)
                canvas.save()
                canvas.translate(loc[0].toFloat(), loc[1].toFloat())
                v.draw(canvas)
                canvas.restore()
            }
            File(out, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }

    private fun sample(name: String): Uri {
        val dir = File(app.cacheDir, "samples").apply { mkdirs() }
        val f = File(dir, name)
        File(showcase, name).copyTo(f, overwrite = true)
        return Uri.fromFile(f)
    }

    private fun seed(theme: ThemeMode) = runBlocking {
        val c = app.container
        c.settings.setTheme(theme)
        c.settings.setTourSeen(true)
        c.settings.setFindFilesHidden(false)
        // Data stores outlive a single test in this JVM.
        c.recents.files.first().forEach { c.recents.remove(it.uri) }
        for ((i, n) in listOf("Service Agreement.pdf", "Product Launch.pptx", "Budget 2026.xlsx", "Quarterly Report.docx").withIndex()) {
            val uri = sample(n)
            val f = File(uri.path!!)
            c.recents.record(FileInfo(uri, n, f.length(), null, FileKind.detect(n, null)))
            if (i == 1) c.recents.setPinned(uri, true)
        }
    }

    private fun ComposeTestRule.waitForTag(tag: String) =
        waitUntil(15_000) { onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty() }

    private fun ComposeTestRule.waitForText(text: String) =
        waitUntil(15_000) { onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty() }

    private fun homeScreens(prefix: String) {
        ActivityScenario.launch(MainActivity::class.java).also { scenario = it }.use {
            rule.waitForTag("new_button")
            rule.waitForText("Quarterly Report")
            shot("${prefix}_1_home")
            rule.onNodeWithTag("tab_files").performClick()
            rule.waitForTag("files_filter_all")
            shot("${prefix}_2_files")
            rule.onNodeWithTag("tab_tools").performClick()
            rule.waitForTag("tool_SPLIT")
            shot("${prefix}_2_tools")
            rule.onNodeWithTag("tab_settings").performClick()
            rule.waitForTag("theme_system")
            shot("${prefix}_3_settings")
            rule.onNodeWithTag("tab_home").performClick()
            rule.onNodeWithTag("new_button").performClick()
            rule.waitForText(app.getString(R.string.new_presentation_desc))
            Thread.sleep(400)
            shot("${prefix}_3_create")
        }
    }

    private fun documentScreens(prefix: String) {
        val doc = sample("Quarterly Report.docx")
        val sheet = sample("Budget 2026.xlsx")
        app.container.tabs.open(sheet)
        app.container.tabs.open(doc)
        val intent = Intent(Intent.ACTION_VIEW, doc).setClassName(app, MainActivity::class.java.name)
        ActivityScenario.launch<MainActivity>(intent).also { scenario = it }.use {
            rule.waitForTag("tab_count")
            rule.waitForText("Quarterly")
            Thread.sleep(500)
            shot("${prefix}_4_document_tabs")
            rule.onNodeWithTag("tab_count").performClick()
            rule.waitForTag("tab_overview")
            shot("${prefix}_5_tab_overview")
            // Back closes the list, then goes Home with the files still open.
            scenario!!.onActivity { it.onBackPressedDispatcher.onBackPressed() }
            rule.waitUntil(10_000) { rule.onAllNodes(hasTestTag("tab_overview")).fetchSemanticsNodes().isEmpty() }
            scenario!!.onActivity { it.onBackPressedDispatcher.onBackPressed() }
            rule.waitForTag("open_tabs")
            shot("${prefix}_6_home_open_files")
        }
    }

    /** A Word file with a TIFF logo in its header; also any file named by -PscreensExtra (never committed). */
    private fun headerLogo(prefix: String) {
        val files = listOf(File(System.getProperty("user.dir"), "../core/src/test/resources/fixtures/logo-header.docx")) +
            System.getProperty("screens.extra").orEmpty().split(java.io.File.pathSeparator).filter { it.isNotBlank() }.map(::File)
        for ((i, src) in files.withIndex()) {
            val dir = File(app.cacheDir, "samples").apply { mkdirs() }
            val f = File(dir, "logo$i.docx").also { src.copyTo(it, overwrite = true) }
            val uri = Uri.fromFile(f)
            val intent = Intent(Intent.ACTION_VIEW, uri).setClassName(app, MainActivity::class.java.name)
            ActivityScenario.launch<MainActivity>(intent).also { scenario = it }.use {
                rule.waitForTag("tab_count")
                Thread.sleep(1500)
                rule.waitForIdle()
                shot("${prefix}_7_header_logo_$i")
            }
        }
    }

    @Test fun light() { seed(ThemeMode.LIGHT); homeScreens("light"); documentScreens("light"); headerLogo("light") }

    @Test fun dark() { seed(ThemeMode.DARK); homeScreens("dark"); documentScreens("dark") }

    /** The other file types, a tool page and the welcome tour. */
    private fun moreScreens(prefix: String) {
        for ((i, name) in listOf("Service Agreement.pdf", "Budget 2026.xlsx", "Product Launch.pptx").withIndex()) {
            app.container.tabs.tabs.toList().forEach { app.container.tabs.close(it.id) }
            val uri = sample(name)
            val intent = Intent(Intent.ACTION_VIEW, uri).setClassName(app, MainActivity::class.java.name)
            ActivityScenario.launch<MainActivity>(intent).also { scenario = it }.use {
                rule.waitForTag("tab_count")
                Thread.sleep(1500)
                rule.waitForIdle()
                shot("${prefix}_8_file_$i")
            }
        }
        app.container.tabs.tabs.toList().forEach { app.container.tabs.close(it.id) }
        ActivityScenario.launch(MainActivity::class.java).also { scenario = it }.use {
            rule.waitForTag("new_button")
            rule.onNodeWithTag("tab_tools").performClick()
            rule.waitForTag("tool_SPLIT")
            rule.onNodeWithTag("tool_SPLIT").performClick()
            rule.waitForTag("tool_pick")
            shot("${prefix}_9_tool")
        }
        runBlocking { app.container.settings.setTourSeen(false) }
        ActivityScenario.launch(MainActivity::class.java).also { scenario = it }.use {
            rule.waitForTag("tour_next")
            Thread.sleep(300)
            shot("${prefix}_10_tour")
        }
        runBlocking { app.container.settings.setTourSeen(true) }
    }

    /** "Find all documents": the invitation, the explanation and the list of the phone's documents. */
    private fun findFilesScreens(prefix: String) {
        ActivityScenario.launch(MainActivity::class.java).also { scenario = it }.use {
            rule.waitForTag("new_button")
            rule.onNodeWithTag("tab_files").performClick()
            rule.waitForTag("find_files_card")
            shot("${prefix}_4_files_card")
            rule.onNodeWithTag("find_files_turn_on").performClick()
            rule.waitForTag("find_files_continue")
            Thread.sleep(400)
            shot("${prefix}_4_find_sheet")
            rule.onNodeWithTag("find_files_sheet_not_now").performClick()
            rule.waitForIdle()
            val root = "/storage/emulated/0"
            val day = 86_400_000L
            val now = System.currentTimeMillis()
            app.container.deviceDocs.showForPreview(
                listOf(
                    "Download/Lease agreement.pdf" to 482_133L,
                    "Documents/Thesis draft v3.docx" to 1_204_551L,
                    "Download/Invoice 0042.pdf" to 88_210L,
                    "Documents/Household budget.xlsx" to 46_870L,
                    "WhatsApp/Media/WhatsApp Documents/Team offsite.pptx" to 6_120_334L,
                    "Download/Boarding pass.pdf" to 152_998L,
                    "Documents/Meeting notes.md" to 3_412L,
                    "Download/Price list.csv" to 12_877L,
                    "Documents/Resume 2026.docx" to 64_310L,
                    "Download/Tax return 2025.pdf" to 2_331_870L,
                ).mapIndexed { i, (path, size) ->
                    com.office.app.data.DeviceDocument("$root/$path", FileKind.detect(path, null)!!, size, now - (i * 2 + 1) * day / 3)
                },
            )
            rule.waitForText("Lease agreement")
            shot("${prefix}_4_files_phone")
            rule.onNodeWithTag("files_sort_name").performClick()
            rule.waitForIdle()
            shot("${prefix}_4_files_by_name")
        }
    }

    @Test fun findFilesDark() { seed(ThemeMode.DARK); findFilesScreens("dark") }

    @Test fun findFilesLight() { seed(ThemeMode.LIGHT); findFilesScreens("light") }

    @Test fun moreDark() { seed(ThemeMode.DARK); moreScreens("dark") }

    @Test fun moreLight() { seed(ThemeMode.LIGHT); moreScreens("light") }

    /** A landscape tablet: the side rail on Home, and the open files beside the document. */
    @Test
    @Config(sdk = [34], qualifiers = "w1280dp-h800dp-xhdpi")
    fun tablet() {
        seed(ThemeMode.DARK)
        ActivityScenario.launch(MainActivity::class.java).also { scenario = it }.use {
            rule.waitForTag("new_button")
            rule.waitForText("Quarterly Report")
            shot("tablet_1_home")
        }
        documentScreens("tablet")
    }

    @Test fun black() { seed(ThemeMode.BLACK); homeScreens("black"); documentScreens("black"); headerLogo("black") }
}

/** The root views of all windows of the app (activity, dialogs, popups). */
private object WindowManagerGlobalRoots {
    @Suppress("UNCHECKED_CAST")
    fun views(): List<android.view.View> = runCatching {
        val cls = Class.forName("android.view.WindowManagerGlobal")
        val global = cls.getMethod("getInstance").invoke(null)
        val field = cls.getDeclaredField("mViews").apply { isAccessible = true }
        (field.get(global) as List<android.view.View>).toList()
    }.getOrDefault(emptyList())
}
