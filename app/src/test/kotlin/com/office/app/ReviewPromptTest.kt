package com.office.app

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.office.app.data.ReviewPrompt
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class ReviewPromptTest {
    @Test
    fun asksOnlyWhenEarnedAndRarely() {
        val ctx = ApplicationProvider.getApplicationContext<OfficeApp>()
        ctx.getSharedPreferences("review", 0).edit().clear().commit()
        var t = 1_000_000_000_000L
        val day = 24 * 60 * 60 * 1000L
        val p = ReviewPrompt(ctx) { t }
        repeat(ReviewPrompt.MIN_MOMENTS) { p.positiveMoment() }
        assertFalse("not in the first days", p.due())
        t += 3 * day
        assertTrue(p.due())
        val activity = Robolectric.buildActivity(android.app.Activity::class.java).setup().get()
        p.maybeAsk(activity)
        repeat(10) { p.positiveMoment() }
        t += 30 * day
        assertFalse("not again within 90 days", p.due())
        t += 60 * day
        assertTrue(p.due())
        p.maybeAsk(activity)
        repeat(10) { p.positiveMoment() }
        t += 91 * day
        p.maybeAsk(activity)
        repeat(10) { p.positiveMoment() }
        t += 91 * day
        assertFalse("three times at most", p.due())
    }
}
