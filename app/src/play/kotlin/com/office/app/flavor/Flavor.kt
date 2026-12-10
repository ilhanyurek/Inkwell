package com.office.app.flavor

import android.app.Activity
import com.google.android.play.core.review.ReviewManagerFactory

/** The Google Play build. */
object Flavor : FlavorServices {
    override val id = "play"

    override fun requestReview(activity: Activity) {
        val manager = ReviewManagerFactory.create(activity)
        manager.requestReviewFlow().addOnCompleteListener { request ->
            if (request.isSuccessful && !activity.isFinishing) manager.launchReviewFlow(activity, request.result)
        }
    }
}
