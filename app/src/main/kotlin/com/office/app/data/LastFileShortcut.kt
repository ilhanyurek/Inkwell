package com.office.app.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import com.office.app.MainActivity
import com.office.app.R

/** Keeps a launcher shortcut that reopens the most recently opened file. */
object LastFileShortcut {

    private const val ID = "last_file"

    /** Private files, and any file while the app lock is on, stay off the launcher, where everyone can read their names. */
    fun update(context: Context, file: FileInfo) {
        val container = (context.applicationContext as? com.office.app.OfficeApp)?.container
        if (container != null && (container.lock.enabled || container.privateFiles.isPrivate(file.uri))) return remove(context)
        runCatching {
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setClassName(context, MainActivity::class.java.name)
                // Nothing is granted along with it: Android would refuse to start it for a file whose own access has ended.
                setDataAndType(file.uri, file.mimeType ?: "*/*")
            }
            val label = file.name.take(24).ifBlank { context.getString(R.string.untitled) }
            val shortcut = ShortcutInfoCompat.Builder(context, ID)
                .setShortLabel(label)
                .setLongLabel(file.name.take(48))
                .setIcon(IconCompat.createWithResource(context, R.drawable.ic_shortcut_file))
                .setIntent(intent)
                .build()
            ShortcutManagerCompat.pushDynamicShortcut(context, shortcut)
        }
    }

    /** Takes the shortcut away if it stands for [uri]. */
    fun forget(context: Context, uri: Uri) {
        val there = runCatching { ShortcutManagerCompat.getDynamicShortcuts(context) }.getOrDefault(emptyList())
        if (there.any { it.id == ID && it.intent.data == uri }) remove(context)
    }

    fun remove(context: Context) {
        runCatching { ShortcutManagerCompat.removeDynamicShortcuts(context, listOf(ID)) }
    }
}
