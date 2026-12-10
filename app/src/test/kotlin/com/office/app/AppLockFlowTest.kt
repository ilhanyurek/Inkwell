package com.office.app

import android.graphics.Bitmap
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Turning the app lock on in Settings, locking after the app was away, a wrong PIN, then the right one. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w400dp-h860dp-xxhdpi")
class AppLockFlowTest {
    @get:Rule
    val rule = createEmptyComposeRule()

    private fun type(pin: String) {
        pin.forEach { rule.onNodeWithTag("pin_key_$it").performClick() }
        rule.onNodeWithTag("pin_key_ok").performClick()
    }

    private fun wait(tag: String) = rule.waitUntil(10_000) { rule.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty() }

    @Test
    fun lockAndUnlock() {
        val ctx = ApplicationProvider.getApplicationContext<OfficeApp>()
        val lock = ctx.container.lock
        runBlocking { ctx.container.settings.setTourSeen(true) }
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        wait("tab_settings")
        rule.onNodeWithTag("tab_settings").performClick()
        wait("settings_group_security")
        rule.onNodeWithTag("settings_group_security").performClick()
        wait("setting_app_lock")
        rule.onNodeWithTag("setting_app_lock").performScrollTo().performClick()
        wait("pin_dialog")
        type("2468")
        type("1357")
        rule.waitUntil(5_000) { rule.onAllNodes(hasText(ctx.getString(R.string.pin_mismatch))).fetchSemanticsNodes().isNotEmpty() }
        type("2468")
        type("2468")
        rule.waitUntil(5_000) { lock.enabled }
        assertFalse(lock.locked.value)
        wait("setting_change_pin")

        // Away and back: locked at once with the default timeout.
        scenario.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
        scenario.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
        assertTrue(lock.locked.value)
        wait("lock_screen")
        type("1111")
        rule.waitUntil(5_000) { rule.onAllNodes(hasText(ctx.getString(R.string.pin_wrong))).fetchSemanticsNodes().isNotEmpty() }
        scenario.onActivity { a ->
            val view = a.window.decorView
            val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also { view.draw(android.graphics.Canvas(it)) }
            File(System.getProperty("user.dir"), "build/screens").apply { mkdirs() }.resolve("dark_17_lock.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        type("2468")
        rule.waitUntil(5_000) { !lock.locked.value }
        rule.waitUntil(5_000) { rule.onAllNodes(hasTestTag("lock_screen")).fetchSemanticsNodes().isEmpty() }

        // Turning it off asks for the PIN.
        rule.onNodeWithTag("setting_app_lock").performScrollTo().performClick()
        wait("pin_dialog")
        type("2468")
        rule.waitUntil(5_000) { !lock.enabled }
        scenario.close()
    }
}
