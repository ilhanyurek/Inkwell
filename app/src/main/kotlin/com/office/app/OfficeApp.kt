package com.office.app

import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import android.app.Application
import com.office.app.data.FileRepository
import com.office.app.data.RecentFilesStore
import com.office.app.data.SettingsStore
import kotlinx.coroutines.launch
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader

class OfficeApp : Application() {

    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        PDFBoxResourceLoader.init(applicationContext)
        com.office.app.ui.pdf.PdfText.bundledFont = { bold ->
            resources.openRawResource(if (bold) R.font.figtree_bold else R.font.figtree_regular)
        }
        com.office.app.ui.pdf.MarkFonts.loader = { bold ->
            androidx.core.content.res.ResourcesCompat.getFont(this, if (bold) R.font.figtree_bold else R.font.figtree_regular)
        }
        container = AppContainer(this)
    }
}

/** Hand-rolled dependency container; the app is small enough not to need a DI framework. */
class AppContainer(app: Application) {
    val appContext: android.content.Context = app
    val files = FileRepository(app)
    val recents = RecentFilesStore(app)
    val settings = SettingsStore(app)
    val drafts = com.office.app.data.DraftStore(app)
    val folders = com.office.app.data.FolderStore(app)
    val thumbnails = com.office.app.data.ThumbnailStore(app)
    val tabs = com.office.app.data.OpenTabs(app)
    val reading = com.office.app.data.ReadingStore(app)
    val lock = com.office.app.data.AppLock(app)
    val privateFiles = com.office.app.data.PrivateFiles(app)
    val review = com.office.app.data.ReviewPrompt(app)

    /** Outlives screens, so drafts can still be written while an editor is closing. */
    val appScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Default)

    /** "Find all documents": the documents on the phone, when the user allowed it. */
    val deviceDocs = com.office.app.data.DeviceDocuments(app, appScope)

    init {
        files.onFileWritten = { deviceDocs.notifyChanged(it); review.positiveMoment() }
        folders.onPathsChanged = { deviceDocs.notifyChanged(*it.toTypedArray()) }
        // One file at a time unless the user keeps several open. Then the files open when the app was last
        // closed are not brought back.
        // The home-screen widget follows the recent files and the app lock.
        appScope.launch {
            combine(recents.files, lock.version) { files, _ -> files.take(4).map { it.uri to it.name } to lock.enabled }
                .distinctUntilChanged()
                .drop(1)
                .collect { com.office.app.widget.InkwellWidget.refresh(app) }
        }
        appScope.launch {
            var first = true
            settings.settings.collect {
                tabs.singleFile = !it.keepFilesOpen
                if (first && tabs.singleFile) kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { tabs.dropRestored() }
                first = false
            }
        }
    }
}
