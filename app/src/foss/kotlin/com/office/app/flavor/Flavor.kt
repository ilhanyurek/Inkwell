package com.office.app.flavor

import android.app.Activity

/** The open-source build: only open-source code, no Google libraries and no network access. */
object Flavor : FlavorServices {
    override val id = "foss"

    override fun requestReview(activity: Activity) = Unit
}
