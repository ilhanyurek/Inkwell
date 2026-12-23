package com.office.app.widget

import android.content.Context
import android.content.Intent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.LocalSize
import androidx.glance.appwidget.SizeMode
import com.office.app.ui.common.badgeLabel
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.appwidget.updateAll
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.width
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import com.office.app.MainActivity
import com.office.app.OfficeApp
import com.office.app.R
import com.office.app.data.RecentFile
import kotlinx.coroutines.flow.first

/**
 * Home-screen widget: scan and new-file buttons, and the latest files. With the app lock on, file names
 * are not shown on the home screen.
 */
class InkwellWidget : GlanceAppWidget() {

    override val sizeMode = SizeMode.Exact

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val container = (context.applicationContext as OfficeApp).container
        val known = container.recents.files.first()
        provideContent {
            // An update soon after another one does not start this function again, so the list is followed from here.
            val files by container.recents.files.collectAsState(known)
            val lock by container.lock.version.collectAsState()
            val hidden = remember(lock) { container.lock.enabled }
            GlanceTheme { Content(context, if (hidden) emptyList() else files.take(MAX_FILES), hidden) }
        }
    }

    @Composable
    private fun Content(context: Context, recents: List<RecentFile>, hidden: Boolean) {
        Column(
            GlanceModifier.fillMaxSize().background(GlanceTheme.colors.widgetBackground).cornerRadius(24.dp).padding(14.dp),
        ) {
            Row(GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    context.getString(R.string.app_name),
                    style = TextStyle(fontWeight = FontWeight.Bold, fontSize = 18.sp, color = GlanceTheme.colors.onSurface),
                    modifier = GlanceModifier.defaultWeight().clickable(actionStartActivity(Intent(context, MainActivity::class.java))),
                )
                Action(context, R.drawable.ic_shortcut_scan, R.string.widget_scan, "scan")
                Spacer(GlanceModifier.width(8.dp))
                Action(context, R.drawable.ic_shortcut_document, R.string.new_document, "new_document")
                Spacer(GlanceModifier.width(8.dp))
                Action(context, R.drawable.ic_shortcut_sheet, R.string.new_sheet, "new_sheet")
            }
            Spacer(GlanceModifier.height(10.dp))
            val note = when {
                hidden -> R.string.widget_hidden
                recents.isEmpty() -> R.string.widget_empty
                else -> null
            }
            if (note != null) {
                Text(context.getString(note), style = TextStyle(fontSize = 13.sp, color = GlanceTheme.colors.onSurfaceVariant))
            } else {
                // As many files as fit under the buttons.
                val fits = ((LocalSize.current.height.value - 74f) / 44f).toInt().coerceIn(1, MAX_FILES)
                Column {
                    recents.take(fits).forEach { file ->
                        // Nothing is granted along with it: Android would refuse to start it for a file whose own access has ended.
                        val open = Intent(Intent.ACTION_VIEW, file.uri, context, MainActivity::class.java)
                        Column(GlanceModifier.fillMaxWidth().padding(vertical = 3.dp)) {
                            Row(
                                GlanceModifier.fillMaxWidth().background(GlanceTheme.colors.surfaceVariant).cornerRadius(12.dp)
                                    .padding(horizontal = 12.dp, vertical = 8.dp).clickable(actionStartActivity(open)),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    file.kind.badgeLabel(),
                                    style = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.Bold, color = GlanceTheme.colors.primary),
                                    modifier = GlanceModifier.width(34.dp),
                                )
                                Text(file.name, style = TextStyle(fontSize = 14.sp, color = GlanceTheme.colors.onSurface), maxLines = 1)
                            }
                        }
                    }
                }
            }
        }
    }

    @Composable
    private fun Action(context: Context, icon: Int, label: Int, target: String) {
        val intent = Intent(context, MainActivity::class.java)
            .setAction(MainActivity.SHORTCUT_ACTION)
            .putExtra("target", target)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        Image(
            ImageProvider(icon),
            contentDescription = context.getString(label),
            modifier = GlanceModifier.size(36.dp).clickable(actionStartActivity(intent)),
        )
    }

    companion object {
        private const val MAX_FILES = 4

        /** Redraws every placed widget, e.g. after the recent files or the app lock changed. */
        suspend fun refresh(context: Context) {
            runCatching { InkwellWidget().updateAll(context) }
        }
    }
}

class InkwellWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = InkwellWidget()
}
