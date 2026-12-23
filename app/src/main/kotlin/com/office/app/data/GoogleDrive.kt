package com.office.app.data

import android.content.ClipData
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri

/**
 * Google Drive, by way of its app on the phone: its files are chosen in Android's file picker, which shows the user's Drive,
 * and new ones are handed to Drive's own "Save to Drive" page. Inkwell needs neither an account nor the internet for that.
 */
object GoogleDrive {
    const val NAME = "Google Drive"
    private const val APP = "com.google.android.apps.docs"

    /** Whether [uri] is a file in Google Drive. */
    fun isFrom(uri: Uri): Boolean = uri.scheme == ContentResolver.SCHEME_CONTENT && uri.authority.orEmpty().startsWith("$APP.storage")

    /** Whether the Drive app is on the phone and turned on. */
    fun installed(context: Context): Boolean = runCatching { context.packageManager.getApplicationInfo(APP, 0).enabled }.getOrDefault(false)

    fun launch(context: Context): Boolean {
        val intent = context.packageManager.getLaunchIntentForPackage(APP) ?: return false
        return runCatching { context.startActivity(intent) }.isSuccess
    }

    /** Shows the Drive app in the store, where it can also be turned on again. */
    fun showInStore(context: Context): Boolean = listOf("market://details?id=$APP", "https://play.google.com/store/apps/details?id=$APP")
        .any { runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(it))) }.isSuccess }

    /** Opens Drive's page that stores [files]; the user chooses the name and the folder there. False when that is not possible. */
    fun save(context: Context, files: List<Uri>, mime: String): Boolean {
        val intent = Intent(if (files.size == 1) Intent.ACTION_SEND else Intent.ACTION_SEND_MULTIPLE)
            .setPackage(APP)
            .setType(mime)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        if (files.size == 1) intent.putExtra(Intent.EXTRA_STREAM, files.first()) else intent.putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(files))
        intent.clipData = ClipData.newRawUri("", files.first()).apply { files.drop(1).forEach { addItem(ClipData.Item(it)) } }
        // Drive has more pages that take text, such as one that copies it.
        val pages = context.packageManager.queryIntentActivities(intent, 0).map { it.activityInfo }
        pages.firstOrNull { it.name.contains("upload", ignoreCase = true) }?.let { intent.setClassName(it.packageName, it.name) }
        return runCatching { context.startActivity(intent) }.isSuccess
    }
}
