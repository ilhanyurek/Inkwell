package com.office.app.data

import android.app.Activity
import android.content.Context
import com.office.app.flavor.Flavor

/**
 * When to ask Google Play for its rating card (the open-source build does nothing): only after the app
 * has been useful several times (files saved), not in the first days, at most once in 90 days and three
 * times in all, and only on the home screen, never in the middle of work.
 */
class ReviewPrompt(context: Context, private val now: () -> Long = System::currentTimeMillis) {
    private val prefs = context.getSharedPreferences("review", Context.MODE_PRIVATE)

    init {
        if (!prefs.contains(FIRST)) prefs.edit().putLong(FIRST, now()).apply()
    }

    /** Something went well, e.g. a file was saved. */
    fun positiveMoment() {
        prefs.edit().putInt(MOMENTS, prefs.getInt(MOMENTS, 0) + 1).apply()
    }

    fun due(): Boolean {
        val t = now()
        return prefs.getInt(MOMENTS, 0) >= MIN_MOMENTS &&
            t - prefs.getLong(FIRST, t) >= MIN_AGE &&
            t - prefs.getLong(LAST, 0L) >= GAP &&
            prefs.getInt(ASKS, 0) < MAX_ASKS
    }

    fun maybeAsk(activity: Activity) {
        if (!due()) return
        prefs.edit().putLong(LAST, now()).putInt(ASKS, prefs.getInt(ASKS, 0) + 1).putInt(MOMENTS, 0).apply()
        runCatching { Flavor.requestReview(activity) }
    }

    companion object {
        private const val FIRST = "first_seen"
        private const val MOMENTS = "moments"
        private const val LAST = "last_asked"
        private const val ASKS = "asks"
        const val MIN_MOMENTS = 5
        const val MIN_AGE = 3L * 24 * 60 * 60 * 1000
        const val GAP = 90L * 24 * 60 * 60 * 1000
        const val MAX_ASKS = 3
    }
}
