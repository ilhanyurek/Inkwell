package com.office.app.ui

import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.office.app.AppContainer
import com.office.app.data.Settings
import com.office.app.ui.home.HomeScreen
import com.office.app.ui.settings.SettingsScreen
import com.office.core.FileKind
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

object Routes {
    const val HOME = "home"
    const val SETTINGS = "settings?focus={focus}"
    const val WELCOME = "welcome"
    const val OPEN = "open?uri={uri}&tool={tool}"
    const val TOOL = "tool/{id}"
    const val NEW = "new/{kind}"
    const val DRAFT = "draft/{key}"
    const val FOLDER = "folder?uri={uri}&name={name}"
    const val WORKSPACE = "workspace"
    const val SCAN = "scan"
    const val TEMPLATES = "templates"
    const val PRIVATE = "private"
    const val DRIVE = "drive"
    const val NOTE = "note/{id}"

    fun settings(focus: String? = null) = "settings" + (focus?.let { "?focus=$it" } ?: "")
    fun open(uri: Uri, tool: String? = null) = "open?uri=" + Uri.encode(uri.toString()) + (tool?.let { "&tool=$it" } ?: "")
    /** The scanner has its own screen; every other tool runs in the tool screen. */
    fun tool(id: com.office.app.ui.tools.ToolId) = if (id == com.office.app.ui.tools.ToolId.SCAN) SCAN else "tool/${id.name}"
    fun new(kind: FileKind) = "new/${kind.name}"
    fun draft(key: String) = "draft/$key"
    fun note(id: String) = "note/$id"
    fun folder(uri: Uri, name: String) = "folder?uri=" + Uri.encode(uri.toString()) + "&name=" + Uri.encode(name)
}

@Composable
fun AppNavHost(
    container: AppContainer,
    incomingFiles: List<Uri>,
    onIncomingConsumed: () -> Unit,
    incomingText: Pair<String?, String>? = null,
    onTextConsumed: () -> Unit = {},
    incomingShortcut: String? = null,
    onShortcutConsumed: () -> Unit = {},
) {
    val nav = rememberNavController()
    // Home tab asked for by a launcher shortcut; HomeScreen consumes it.
    var requestedHomeTab by remember { mutableStateOf<com.office.app.ui.home.ShellTab?>(null) }

    LaunchedEffect(incomingShortcut) {
        when (incomingShortcut) {
            null -> return@LaunchedEffect
            // New files join the open files.
            "new_document" -> nav.navigate(Routes.new(FileKind.DOCUMENT))
            "new_sheet" -> nav.navigate(Routes.new(FileKind.SPREADSHEET))
            "scan" -> nav.navigate(Routes.SCAN)
            "tools" -> {
                // Open files stay open (they live with the open-files list), so Home can be shown directly.
                nav.popBackStack(Routes.HOME, inclusive = false)
                requestedHomeTab = com.office.app.ui.home.ShellTab.TOOLS
            }
        }
        onShortcutConsumed()
    }

    // The welcome tour, once: not when the app was started to show a file or by a shortcut. Settings are read
    // as state so the navigation happens on the main thread.
    val settings by remember { container.settings.settings.map<Settings, Settings?> { it } }.collectAsState(initial = null)
    var tourChecked by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(settings != null) {
        val s = settings ?: return@LaunchedEffect
        if (tourChecked) return@LaunchedEffect
        tourChecked = true
        val shown = runCatching { nav.getBackStackEntry(Routes.WELCOME) }.isSuccess
        if (!s.tourSeen && !shown && incomingFiles.isEmpty() && incomingText == null && incomingShortcut == null) nav.navigate(Routes.WELCOME)
    }

    LaunchedEffect(incomingFiles) {
        val first = incomingFiles.firstOrNull() ?: return@LaunchedEffect
        // The others wait among the open files, unless only one is to be open at a time.
        if (container.settings.last.keepFilesOpen) incomingFiles.drop(1).forEach { container.tabs.open(it) }
        nav.navigate(Routes.open(first)) { launchSingleTop = false }
        onIncomingConsumed()
    }

    LaunchedEffect(incomingText) {
        val (title, text) = incomingText ?: return@LaunchedEffect
        val key = com.office.app.data.DraftStore.newKey()
        val name = title?.replace(Regex("[/\\\\:*?\"<>|\\u0000-\\u001f]"), " ")?.trim()?.take(60)?.ifEmpty { null } ?: "Untitled"
        val doc = com.office.core.text.PlainTextCodec.read(com.office.core.text.TextFormat.normalized(text))
        container.drafts.save(key, null, "$name.docx", FileKind.DOCUMENT) { file ->
            file.outputStream().use { com.office.core.docx.DocxWriter.write(doc, it) }
        }
        nav.navigate(Routes.draft(key))
        onTextConsumed()
    }

    NavHost(navController = nav, startDestination = Routes.HOME) {
        composable(Routes.HOME) {
            HomeScreen(
                container = container,
                onOpen = { nav.navigate(Routes.open(it)) },
                onNew = { nav.navigate(Routes.new(it)) },
                onTour = { nav.navigate(Routes.WELCOME) },
                onOpenDraft = { nav.navigate(Routes.draft(it)) },
                onOpenFolder = { uri, name -> nav.navigate(Routes.folder(uri, name)) },
                onTool = { nav.navigate(Routes.tool(it)) },
                onOpenTabs = { toWorkspace(nav, null) },
                onTemplates = { nav.navigate(Routes.TEMPLATES) },
                onPrivate = { nav.navigate(Routes.PRIVATE) },
                onDrive = { nav.navigate(Routes.DRIVE) { launchSingleTop = true } },
                onOpenNote = { nav.navigate(Routes.note(it)) { launchSingleTop = true } },
                requestedTab = requestedHomeTab,
                onTabRequestHandled = { requestedHomeTab = null },
            )
        }
        composable(Routes.TOOL, arguments = listOf(navArgument("id") { type = NavType.StringType })) { entry ->
            val id = runCatching { com.office.app.ui.tools.ToolId.valueOf(entry.arguments?.getString("id").orEmpty()) }.getOrNull()
            if (id == null) LaunchedEffect(Unit) { nav.popBackStack() }
            else com.office.app.ui.tools.ToolScreen(
                container = container,
                tool = id,
                onBack = { nav.popBackStack() },
                onOpen = { nav.navigate(Routes.open(it)) },
                onOpenInViewer = { uri, t -> nav.navigate(Routes.open(uri, t)) { popUpTo(Routes.TOOL) { inclusive = true } } },
            )
        }
        composable(Routes.TEMPLATES) {
            com.office.app.ui.templates.TemplatesScreen(
                container = container,
                onBack = { nav.popBackStack() },
                onOpenDraft = { nav.navigate(Routes.draft(it)) { popUpTo(Routes.TEMPLATES) { inclusive = true } } },
                onOpen = { nav.navigate(Routes.open(it)) { popUpTo(Routes.TEMPLATES) { inclusive = true } } },
            )
        }
        composable(Routes.NOTE, arguments = listOf(navArgument("id") { type = NavType.StringType })) { entry ->
            com.office.app.ui.notes.NoteScreen(container = container, id = entry.arguments?.getString("id").orEmpty(), onBack = { nav.popBackStack() })
        }
        composable(Routes.PRIVATE) {
            com.office.app.ui.privatefiles.PrivateFilesScreen(
                container = container,
                onBack = { nav.popBackStack() },
                onOpen = { nav.navigate(Routes.open(it)) },
            )
        }
        composable(Routes.DRIVE) {
            com.office.app.ui.drive.DriveScreen(container = container, onBack = { nav.popBackStack() }, onOpen = { nav.navigate(Routes.open(it)) })
        }
        composable(Routes.SCAN) {
            com.office.app.ui.scan.ScanScreen(
                container = container,
                onBack = { nav.popBackStack() },
                onOpen = { nav.navigate(Routes.open(it)) { popUpTo(Routes.SCAN) { inclusive = true } } },
            )
        }
        composable(Routes.DRAFT, arguments = listOf(navArgument("key") { type = NavType.StringType })) { entry ->
            val key = entry.arguments?.getString("key").orEmpty()
            val draft = container.drafts.get(key)
            when {
                draft == null -> LaunchedEffect(key) { nav.popBackStack() }
                // Drafts of existing files open the file; the editor then offers to restore the draft.
                else -> LaunchedEffect(key) {
                    container.tabs.openDraft(key, draft.uri, draft.kind)
                    toWorkspace(nav, Routes.DRAFT)
                }
            }
        }
        composable(
            Routes.FOLDER,
            arguments = listOf(navArgument("uri") { type = NavType.StringType }, navArgument("name") { type = NavType.StringType; defaultValue = "" }),
        ) { entry ->
            com.office.app.ui.folders.FolderScreen(
                container = container,
                folder = Uri.parse(entry.arguments?.getString("uri").orEmpty()),
                title = entry.arguments?.getString("name").orEmpty(),
                onBack = { nav.popBackStack() },
                onOpenFile = { nav.navigate(Routes.open(it)) },
                onOpenFolder = { uri, name -> nav.navigate(Routes.folder(uri, name)) },
            )
        }
        composable(
            Routes.SETTINGS,
            arguments = listOf(navArgument("focus") { type = NavType.StringType; nullable = true; defaultValue = null }),
        ) { entry ->
            SettingsScreen(
                container = container,
                onBack = { nav.popBackStack() },
                focus = entry.arguments?.getString("focus"),
                onTour = { nav.navigate(Routes.WELCOME) },
            )
        }
        composable(Routes.WELCOME) {
            val scope = androidx.compose.runtime.rememberCoroutineScope()
            com.office.app.ui.tour.WelcomeTour(
                container = container,
                onChangeSetting = { key -> nav.navigate(Routes.settings(key.id)) },
                onDone = {
                    scope.launch { container.settings.setTourSeen(true) }
                    nav.popBackStack(Routes.WELCOME, inclusive = true)
                },
            )
        }
        composable(
            Routes.OPEN,
            arguments = listOf(
                navArgument("uri") { type = NavType.StringType },
                navArgument("tool") { type = NavType.StringType; nullable = true; defaultValue = null },
            ),
        ) { entry ->
            val uri = Uri.parse(entry.arguments?.getString("uri").orEmpty())
            val tool = entry.arguments?.getString("tool")
            LaunchedEffect(uri) {
                container.tabs.open(uri, tool)
                toWorkspace(nav, Routes.OPEN)
            }
        }
        composable(
            Routes.NEW,
            arguments = listOf(navArgument("kind") { type = NavType.StringType }),
        ) { entry ->
            val kind = runCatching { FileKind.valueOf(entry.arguments?.getString("kind").orEmpty()) }.getOrDefault(FileKind.DOCUMENT)
            LaunchedEffect(kind) {
                container.tabs.openNew(kind)
                toWorkspace(nav, Routes.NEW)
            }
        }
        composable(Routes.WORKSPACE) {
            com.office.app.ui.tabs.Workspace(
                container = container,
                onAllClosed = { nav.popBackStack(Routes.WORKSPACE, inclusive = true) },
                // The files stay open; their editors keep their state with the open-files list.
                onHome = { nav.popBackStack(Routes.WORKSPACE, inclusive = true) },
            )
        }
    }
}

/**
 * Shows the workspace in place of the route that asked for a file. The workspace entry is reused when it is
 * already on the back stack, so the other open files keep their state.
 */
private fun toWorkspace(nav: androidx.navigation.NavHostController, from: String?) {
    val inStack = runCatching { nav.getBackStackEntry(Routes.WORKSPACE) }.isSuccess
    if (inStack) {
        nav.popBackStack(Routes.WORKSPACE, inclusive = false)
    } else {
        nav.navigate(Routes.WORKSPACE) {
            if (from != null) popUpTo(from) { inclusive = true }
            launchSingleTop = true
        }
    }
}
