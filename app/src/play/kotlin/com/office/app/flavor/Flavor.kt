package com.office.app.flavor

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.IntentSender
import android.net.Uri
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import com.google.android.play.core.review.ReviewManagerFactory
import com.google.mlkit.vision.documentscanner.GmsDocumentScannerOptions
import com.google.mlkit.vision.documentscanner.GmsDocumentScanning
import com.google.mlkit.vision.documentscanner.GmsDocumentScanningResult
import com.office.app.scan.TextRecognizer
import kotlinx.coroutines.tasks.await

/** The Google Play build: Google's document scanner and text recognition, which run in Google Play services. */
object Flavor : FlavorServices {
    override val id = "play"

    override fun requestReview(activity: Activity) {
        val manager = ReviewManagerFactory.create(activity)
        manager.requestReviewFlow().addOnCompleteListener { request ->
            if (request.isSuccessful && !activity.isFinishing) manager.launchReviewFlow(activity, request.result)
        }
    }

    fun hasPlayServices(context: Context): Boolean = runCatching {
        GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(context) == ConnectionResult.SUCCESS
    }.getOrDefault(false)

    /** Without Google Play services, Inkwell's own scanner is used. */
    override fun systemScanner(context: Context): SystemScanner? = if (hasPlayServices(context)) GmsScanner else null

    override fun textRecognizer(context: Context): TextRecognizer = MlKitRecognizer(context.applicationContext)
}

/** ML Kit's document scanner: finds the edges, straightens and cleans up the pages by itself. */
private object GmsScanner : SystemScanner {
    override suspend fun startIntent(activity: Activity): IntentSender {
        val options = GmsDocumentScannerOptions.Builder()
            .setGalleryImportAllowed(true)
            .setPageLimit(40)
            .setResultFormats(GmsDocumentScannerOptions.RESULT_FORMAT_JPEG)
            .setScannerMode(GmsDocumentScannerOptions.SCANNER_MODE_FULL)
            .build()
        return GmsDocumentScanning.getClient(options).getStartScanIntent(activity).await()
    }

    override fun pages(data: Intent?): List<Uri> =
        GmsDocumentScanningResult.fromActivityResultIntent(data)?.pages?.map { it.imageUri }.orEmpty()
}
