package com.office.app

import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import android.app.Application
import android.os.Build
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
        // Android 14 and later refuse a whole package for a part whose name begins with "/" or has ".." in it. Such documents
        // exist, and no file is ever written to a place taken from a name in a package.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) dalvik.system.ZipPathValidator.clearCallback()
        PDFBoxResourceLoader.init(applicationContext)
        com.office.app.ui.pdf.PdfText.bundledFont = { bold ->
            resources.openRawResource(if (bold) R.font.figtree_bold else R.font.figtree_regular)
        }
        com.office.app.ui.pdf.MarkFonts.loader = { bold ->
            androidx.core.content.res.ResourcesCompat.getFont(this, if (bold) R.font.figtree_bold else R.font.figtree_regular)
        }
        com.office.core.drawing.PictureSize.tone = com.office.app.ui.slides.SlidePictures::tone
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
    val thumbnails = com.office.app.data.ThumbnailStore(app, files)
    val reading = com.office.app.data.ReadingStore(app)
    val lock = com.office.app.data.AppLock(app)
    val privateFiles = com.office.app.data.PrivateFiles(app, files, delete = folders::delete)
    val tabs = com.office.app.data.OpenTabs(app, isPrivate = privateFiles::isPrivate)
    val review = com.office.app.data.ReviewPrompt(app)

    /** Handwritten notes, and how the pens are set. */
    val notes = com.office.app.data.NoteStore(app)
    val noteCovers = com.office.app.ui.notes.NoteCovers(notes)
    val ink by lazy { com.office.app.ui.ink.InkSettings(app) }

    /** Outlives screens, so drafts can still be written while an editor is closing. */
    val appScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Default)

    /** "Find all documents": the documents on the phone, when the user allowed it. */
    val deviceDocs = com.office.app.data.DeviceDocuments(app, appScope)

    /** The files opened before, then the other documents on the phone. A file is listed once, however it was opened. */
    val everyFile: kotlinx.coroutines.flow.Flow<List<com.office.app.data.RecentFile>> = combine(recents.files, deviceDocs.documents) { opened, found ->
        if (found.isNullOrEmpty()) return@combine opened
        val known = opened.mapNotNullTo(HashSet()) { com.office.app.data.DeviceDocuments.pathOf(app, it.uri) }
        opened + found.filter { it.path !in known }.map { com.office.app.data.RecentFile(it.uri, it.name, it.kind, it.size, it.modified) }
    }.flowOn(kotlinx.coroutines.Dispatchers.Default)

    /** Files whose kept copy was opened since the app started; the user is told once per file. */
    val copyNoticed: MutableSet<android.net.Uri> = java.util.Collections.synchronizedSet(HashSet())

    private val checking = kotlinx.coroutines.sync.Mutex()

    /**
     * Takes files that can no longer be opened off the recent list, so tapping an entry always opens something.
     * With All files access, a file that is still on the phone under the same name and size stays, at its real place.
     */
    suspend fun checkRecents() {
        if (!checking.tryLock()) return
        try {
            val list = recents.files.first()
            val gone = list.filter { files.isGone(it.uri) }
            if (gone.isNotEmpty()) {
                if (deviceDocs.hasAccess() && deviceDocs.documents.value == null) deviceDocs.refresh()
                val found = deviceDocs.documents.value.orEmpty()
                for (f in gone) {
                    val same = found.filter { it.name == f.name && it.size == f.size && it.uri != f.uri }.singleOrNull()
                    if (same != null && list.none { it.uri == same.uri }) {
                        recents.replace(f.uri, com.office.app.data.FileInfo(same.uri, same.name, same.size, null, same.kind))
                        moved(f.uri, same.uri, same.name)
                    } else {
                        recents.remove(f.uri)
                    }
                }
                appScope.launch(kotlinx.coroutines.Dispatchers.Main) { tabs.closeGone(gone.mapTo(HashSet()) { it.uri }) }
            }
            files.copies.retain(recents.files.first().map { it.uri } + drafts.drafts.value.mapNotNull { it.uri })
        } finally {
            checking.unlock()
        }
    }

    /** [from] is now [to], called [name]: its page, its bookmarks and what was not saved in it go along. */
    suspend fun moved(from: android.net.Uri, to: android.net.Uri, name: String) {
        reading.move(from, to)
        drafts.move(from, to, name)
        com.office.app.data.LastFileShortcut.forget(appContext, from)
        thumbnails.forget(from)
    }

    /** After saving into [target], a file the system had just made for it: when that did not work, the empty file goes as well. */
    fun tidy(target: android.net.Uri, e: Throwable?) {
        if (e != null) appScope.launch { files.dropEmpty(target) }
    }

    init {
        recents.onRemoved = { uri ->
            // An unsaved draft still needs the file it belongs to.
            if (drafts.get(com.office.app.data.DraftStore.keyFor(uri)) == null) files.copies.remove(uri)
            com.office.app.data.LastFileShortcut.forget(app, uri)
            thumbnails.forget(uri)
        }
        privateFiles.mayMove = { uri -> kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { tabs.canMove(uri) } }
        privateFiles.onMoved = { from, to ->
            reading.move(from, to)
            drafts.move(from, to, to.lastPathSegment.orEmpty())
            recents.remove(from)
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { tabs.deleted(from) }
        }
        files.onWritten = { uri, size ->
            review.positiveMoment()
            // A file found by "Find all documents": keep its size and date right in Android's media index.
            if (uri.scheme == "file" && !privateFiles.isPrivate(uri)) uri.path?.let { deviceDocs.notifyChanged(it) }
            appScope.launch { recents.written(uri, size) }
        }
        appScope.launch { files.tidyCache() }
        folders.onPathsChanged = { deviceDocs.notifyChanged(*it.toTypedArray()) }
        // The home-screen widget follows the recent files and the app lock.
        appScope.launch {
            combine(recents.files, lock.version) { files, _ -> files.take(4).map { it.uri to it.name } to lock.enabled }
                .distinctUntilChanged()
                .drop(1)
                .collect {
                    if (lock.enabled) com.office.app.data.LastFileShortcut.remove(app)
                    com.office.app.widget.InkwellWidget.refresh(app)
                }
        }
        // One file at a time unless the user keeps several open. Then the files open when the app was last
        // closed are not brought back.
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
