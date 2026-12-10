package com.office.app.flavor

import android.app.Activity
import android.content.Context
import com.office.app.scan.TextRecognizer

/** The open-source build: only open-source code, no Google libraries and no network access. */
object Flavor : FlavorServices {
    override val id = "foss"

    override fun requestReview(activity: Activity) = Unit

    /** Inkwell's own scanner is used. */
    override fun systemScanner(context: Context): SystemScanner? = null

    override fun textRecognizer(context: Context): TextRecognizer = TesseractRecognizer(context.applicationContext)
}
