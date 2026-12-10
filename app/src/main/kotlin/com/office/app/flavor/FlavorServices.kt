package com.office.app.flavor

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.IntentSender
import android.net.Uri
import com.office.app.scan.TextRecognizer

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

    /** Google's document scanner when this build has it and it can run on this phone; null to use Inkwell's own. */
    fun systemScanner(context: Context): SystemScanner?

    /** Text recognition (OCR) for scans and images. */
    fun textRecognizer(context: Context): TextRecognizer
}

/** A scanner app or service that takes the photos, finds the page edges and straightens them by itself. */
interface SystemScanner {
    /** The screen to start; throws when the scanner cannot run after all. */
    suspend fun startIntent(activity: Activity): IntentSender

    /** The scanned pages, as images Inkwell can read, from the scanner's result. */
    fun pages(data: Intent?): List<Uri>
}
