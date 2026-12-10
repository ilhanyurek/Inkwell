package com.office.app.flavor

import android.app.Activity

/**
 * The parts of Inkwell that differ between the two builds. Each build has an object named `Flavor`
 * in its own source folder that implements this:
 * - app/src/foss: the open-source build for GitHub and Zapstore, with no Google libraries.
 * - app/src/play: the Google Play build.
 */
interface FlavorServices {
    /** "foss" or "play". */
    val id: String

    /**
     * Asks Google Play to show its rating card. Play decides whether the card appears and limits how
     * often; the open-source build does nothing.
     */
    fun requestReview(activity: Activity)
}
