package com.office.app.ui.settings

import kotlin.math.roundToInt
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Wallpaper
import androidx.compose.material3.Icon
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.office.app.data.Accent
import com.office.app.ui.theme.LocalAppearance
import com.office.app.ui.theme.accentSwatch
import androidx.appcompat.app.AppCompatDelegate
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Draw
import androidx.compose.material.icons.outlined.Explore
import androidx.compose.material.icons.outlined.FormatSize
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.ManageSearch
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.Save
import androidx.compose.material.icons.outlined.Tab
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Password
import androidx.compose.material.icons.outlined.Fingerprint
import androidx.compose.material.icons.outlined.Timer
import com.office.app.ui.common.toast
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.os.LocaleListCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.office.app.ui.home.FindFilesSheet
import com.office.app.ui.home.rememberFindFilesRequest
import com.office.app.ui.home.rememberFindFilesSettings
import com.office.app.AppContainer
import com.office.app.R
import com.office.app.data.Settings
import com.office.app.data.ThemeMode
import com.office.app.ui.design.CardDivider
import com.office.app.ui.design.CardGroup
import com.office.app.ui.design.ChoiceRow
import com.office.app.ui.design.IconTile
import com.office.app.ui.design.ListRow
import com.office.app.ui.design.PageScaffold
import com.office.app.ui.design.SectionHeader
import com.office.app.ui.design.SegmentedPills
import com.office.app.ui.design.SwitchRow
import com.office.app.ui.ink.FingerUse
import com.office.app.ui.ink.InkSettings
import com.office.app.ui.ink.PenButton
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** The groups the settings page is split into; each opens its own page. */
internal enum class SettingsGroup { APPEARANCE, LANGUAGE, DOCUMENTS, PEN, SECURITY, ABOUT }

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun SettingsScreen(container: AppContainer, onBack: (() -> Unit)?, focus: String? = null, onTour: () -> Unit = {}) {
    val settings by container.settings.settings.collectAsStateWithLifecycle(initialValue = container.settings.last)
    val focusKey = remember(focus) { focus?.let(SettingKey::of) }
    // Opened for one setting (from the welcome tour): go straight to its group.
    var groupName by rememberSaveable(focus) { mutableStateOf(focusKey?.group?.name) }
    val group = groupName?.let { SettingsGroup.valueOf(it) }
    BackHandler(enabled = group != null && focusKey == null) { groupName = null }

    val anchors = remember { SettingKey.entries.associateWith { BringIntoViewRequester() } }
    var highlighted by remember { mutableStateOf(focusKey) }
    LaunchedEffect(focusKey) {
        val key = focusKey ?: return@LaunchedEffect
        delay(250)
        runCatching { anchors.getValue(key).bringIntoView() }
        delay(1600)
        highlighted = null
    }
    val glow = MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)

    @Composable
    fun Modifier.anchor(key: SettingKey): Modifier {
        val bg by animateColorAsState(if (highlighted == key) glow else Color.Transparent, label = "settingGlow")
        return bringIntoViewRequester(anchors.getValue(key)).background(bg)
    }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current

    val title = when (group) {
        null -> R.string.settings_title
        SettingsGroup.APPEARANCE -> R.string.settings_appearance
        SettingsGroup.LANGUAGE -> R.string.settings_language
        SettingsGroup.DOCUMENTS -> R.string.settings_documents
        SettingsGroup.PEN -> R.string.pen_settings
        SettingsGroup.SECURITY -> R.string.settings_security
        SettingsGroup.ABOUT -> R.string.settings_about
    }
    // From the tour, Back returns to the tour; otherwise a group page goes back to the group list.
    val back: (() -> Unit)? = if (group != null && focusKey == null) ({ groupName = null }) else onBack
    PageScaffold(title = stringResource(title), onBack = back) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(top = 8.dp, bottom = 24.dp),
        ) {
            when (group) {
                null -> GroupList(container, settings) { groupName = it.name }
                SettingsGroup.APPEARANCE -> {
                    SectionHeader(stringResource(R.string.settings_theme))
                    val modes = ThemeMode.entries
                    CardGroup(Modifier.anchor(SettingKey.THEME)) {
                        modes.forEachIndexed { i, mode ->
                            if (i > 0) CardDivider(inset = 16.dp)
                            ChoiceRow(
                                title = stringResource(themeName(mode)),
                                selected = settings.theme == mode,
                                onClick = { scope.launch { container.settings.setTheme(mode) } },
                                modifier = Modifier.testTag("theme_${mode.name.lowercase()}"),
                            )
                        }
                    }
                    SectionHeader(stringResource(R.string.settings_accent))
                    CardGroup {
                        AccentPicker(settings.accent) { a -> scope.launch { container.settings.setAccent(a) } }
                    }
                    Spacer(Modifier.height(12.dp))
                    CardGroup {
                        SwitchRow(
                            title = stringResource(R.string.settings_white_paper),
                            subtitle = stringResource(R.string.settings_white_paper_desc),
                            checked = settings.whitePaper,
                            icon = Icons.Outlined.Description,
                            onChange = { v -> scope.launch { container.settings.setWhitePaper(v) } },
                            modifier = Modifier.anchor(SettingKey.WHITE_PAPER).testTag("setting_white_paper"),
                        )
                    }
                }
                SettingsGroup.LANGUAGE -> {
                    val current = AppCompatDelegate.getApplicationLocales().toLanguageTags()
                    CardGroup(Modifier.anchor(SettingKey.LANGUAGE)) {
                        ChoiceRow(
                            title = stringResource(R.string.language_system),
                            selected = current.isEmpty(),
                            onClick = { AppCompatDelegate.setApplicationLocales(LocaleListCompat.getEmptyLocaleList()) },
                        )
                        // Each language is listed by its own name so people can find theirs whatever the current language is.
                        LANGUAGES.forEach { (tags, name) ->
                            CardDivider(inset = 16.dp)
                            ChoiceRow(
                                title = name,
                                selected = tags.any { current.startsWith(it) },
                                onClick = { AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags(tags.first())) },
                            )
                        }
                    }
                }
                SettingsGroup.DOCUMENTS -> {
                    var scale by remember(settings.editorTextScale) { mutableFloatStateOf(settings.editorTextScale) }
                    CardGroup {
                        Column(Modifier.anchor(SettingKey.TEXT_SIZE).padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 10.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                IconTile(Icons.Outlined.FormatSize)
                                Spacer(Modifier.width(14.dp))
                                Text(stringResource(R.string.settings_text_size), Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                                Text(
                                    "${(scale * 100).roundToInt()}%",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            }
                            Slider(
                                value = scale,
                                onValueChange = { scale = it },
                                onValueChangeFinished = { scope.launch { container.settings.setEditorTextScale(scale) } },
                                valueRange = 0.8f..1.6f,
                                steps = 7,
                                colors = SliderDefaults.colors(inactiveTrackColor = MaterialTheme.colorScheme.surfaceVariant),
                            )
                            Text(
                                stringResource(R.string.settings_text_preview),
                                style = MaterialTheme.typography.bodyLarge.copy(fontSize = MaterialTheme.typography.bodyLarge.fontSize * scale),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                    CardGroup {
                        SwitchRow(
                            title = stringResource(R.string.settings_keep_files_open),
                            subtitle = stringResource(R.string.settings_keep_files_open_desc),
                            checked = settings.keepFilesOpen,
                            icon = Icons.Outlined.Tab,
                            onChange = { v -> scope.launch { container.settings.setKeepFilesOpen(v) } },
                            modifier = Modifier.anchor(SettingKey.KEEP_FILES_OPEN).testTag("setting_keep_files_open"),
                        )
                        CardDivider()
                        SwitchRow(
                            title = stringResource(R.string.settings_autosave),
                            subtitle = stringResource(R.string.settings_autosave_desc),
                            checked = settings.autoSaveToFile,
                            icon = Icons.Outlined.Save,
                            onChange = { v -> scope.launch { container.settings.setAutoSaveToFile(v) } },
                            modifier = Modifier.anchor(SettingKey.AUTOSAVE).testTag("setting_autosave"),
                        )
                        CardDivider()
                        FindFilesRow(container)
                    }
                }
                SettingsGroup.PEN -> PenSection(container.ink)
                SettingsGroup.SECURITY -> SecuritySection(container)
                SettingsGroup.ABOUT -> {
                    val version = appVersion()
                    CardGroup {
                        ListRow(
                            title = stringResource(R.string.app_name),
                            subtitle = stringResource(R.string.settings_version, version),
                            leading = { IconTile(Icons.Outlined.Info) },
                        )
                        CardDivider()
                        ListRow(
                            title = stringResource(R.string.settings_show_tour),
                            leading = { IconTile(Icons.Outlined.Explore) },
                            onClick = onTour,
                            modifier = Modifier.testTag("settings_tour"),
                        )
                    }
                    Spacer(Modifier.height(12.dp))
                    CardGroup {
                        listOf(R.string.settings_formats, R.string.settings_licenses, R.string.settings_font_license, R.string.settings_ocr_license)
                            .forEachIndexed { i, res ->
                                Text(
                                    stringResource(res),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = if (i == 0) 14.dp else 6.dp, bottom = if (i == 3) 14.dp else 0.dp),
                                )
                            }
                    }
                }
            }
        }
    }
}

/** The settings start page: one card of groups, each with a short summary of what is set. */
@Composable
private fun GroupList(container: AppContainer, settings: Settings, open: (SettingsGroup) -> Unit) {
    val lockVersion by container.lock.version.collectAsStateWithLifecycle()
    val lockOn = remember(lockVersion) { container.lock.enabled }
    val chevron: @Composable () -> Unit = {
        Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    @Composable
    fun row(group: SettingsGroup, icon: ImageVector, title: Int, subtitle: String) = ListRow(
        title = stringResource(title),
        subtitle = subtitle,
        subtitleMaxLines = 1,
        leading = { IconTile(icon) },
        trailing = chevron,
        onClick = { open(group) },
        modifier = Modifier.testTag("settings_group_${group.name.lowercase()}"),
    )
    CardGroup {
        row(
            SettingsGroup.APPEARANCE, Icons.Outlined.Palette, R.string.settings_appearance,
            stringResource(themeName(settings.theme)) + " · " + stringResource(accentName(settings.accent)),
        )
        CardDivider()
        row(SettingsGroup.LANGUAGE, Icons.Outlined.Language, R.string.settings_language, currentLanguageName() ?: stringResource(R.string.language_system))
        CardDivider()
        row(SettingsGroup.DOCUMENTS, Icons.Outlined.Description, R.string.settings_documents, stringResource(R.string.settings_documents_desc))
        CardDivider()
        row(
            SettingsGroup.PEN, Icons.Outlined.Draw, R.string.pen_settings,
            stringResource(R.string.pen_finger) + " · " + stringResource(FingerUse.entries.first { it.draws == container.ink.prefs.fingerDraws }.title),
        )
        CardDivider()
        row(
            SettingsGroup.SECURITY, Icons.Outlined.Lock, R.string.settings_security,
            stringResource(R.string.app_lock) + " · " + stringResource(if (lockOn) R.string.settings_on else R.string.settings_off),
        )
        CardDivider()
        row(SettingsGroup.ABOUT, Icons.Outlined.Info, R.string.settings_about, stringResource(R.string.settings_version, appVersion()))
    }
}

@Composable
private fun appVersion(): String {
    val context = LocalContext.current
    return remember {
        runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull().orEmpty()
    }
}

private fun themeName(mode: ThemeMode) = when (mode) {
    ThemeMode.SYSTEM -> R.string.theme_system
    ThemeMode.LIGHT -> R.string.theme_light
    ThemeMode.DARK -> R.string.theme_dark
    ThemeMode.BLACK -> R.string.theme_black
}

private fun accentName(accent: Accent) = when (accent) {
    Accent.TURQUOISE -> R.string.accent_turquoise
    Accent.BLUE -> R.string.accent_blue
    Accent.VIOLET -> R.string.accent_violet
    Accent.PINK -> R.string.accent_pink
    Accent.ORANGE -> R.string.accent_orange
    Accent.GREEN -> R.string.accent_green
    Accent.WALLPAPER -> R.string.settings_dynamic_color
}

@OptIn(ExperimentalLayoutApi::class)
/** A row of colour dots; the wallpaper option only exists on Android 12 and later. */
@Composable
private fun AccentPicker(selected: Accent, onSelect: (Accent) -> Unit) {
    val dark = LocalAppearance.current.dark
    val options = Accent.entries.filter { it != Accent.WALLPAPER || Build.VERSION.SDK_INT >= Build.VERSION_CODES.S }
    Column(Modifier.padding(16.dp)) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            options.forEach { a ->
                val name = stringResource(accentName(a))
                val swatch = accentSwatch(a, dark)
                val on = a == selected
                Box(
                    Modifier
                        .size(38.dp)
                        .clip(CircleShape)
                        .background(swatch ?: MaterialTheme.colorScheme.surfaceVariant)
                        .border(if (on) 3.dp else 0.dp, MaterialTheme.colorScheme.onSurface, CircleShape)
                        .selectable(selected = on, role = Role.RadioButton, onClick = { onSelect(a) })
                        .semantics { contentDescription = name }
                        .testTag("accent_${a.name.lowercase()}"),
                    contentAlignment = Alignment.Center,
                ) {
                    when {
                        on -> Icon(Icons.Outlined.Check, null, tint = if (swatch != null) MaterialTheme.colorScheme.surface else MaterialTheme.colorScheme.onSurface)
                        swatch == null -> Icon(Icons.Outlined.Wallpaper, null, tint = MaterialTheme.colorScheme.primary)
                    }
                }
            }
        }
        Spacer(Modifier.height(10.dp))
        Text(stringResource(accentName(selected)), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** "Find all documents": Android owns this access, so turning it off happens on its page. */
@Composable
private fun FindFilesRow(container: AppContainer) {
    val scope = rememberCoroutineScope()
    val findAccess by container.deviceDocs.access.collectAsStateWithLifecycle()
    var explainFind by remember { mutableStateOf(false) }
    val requestFind = rememberFindFilesRequest(container)
    val findSettings = rememberFindFilesSettings(container)
    LifecycleResumeEffect(Unit) {
        val job = scope.launch { container.deviceDocs.refresh(minAgeMs = 10_000) }
        onPauseOrDispose { job.cancel() }
    }
    SwitchRow(
        title = stringResource(R.string.settings_find_files),
        subtitle = stringResource(if (findAccess) R.string.settings_find_files_on else R.string.settings_find_files_off),
        checked = findAccess,
        icon = Icons.Outlined.ManageSearch,
        onChange = { on -> if (on) explainFind = true else findSettings() },
        modifier = Modifier.testTag("setting_find_files"),
    )
    if (explainFind) {
        FindFilesSheet(onContinue = { explainFind = false; requestFind() }, onDismiss = { explainFind = false })
    }
}

/** Settings the welcome tour can point to; [id] is used in the settings route. */
enum class SettingKey(val id: String, private val groupName: String) {
    KEEP_FILES_OPEN("keep_files_open", "DOCUMENTS"),
    THEME("theme", "APPEARANCE"),
    WHITE_PAPER("white_paper", "APPEARANCE"),
    AUTOSAVE("autosave", "DOCUMENTS"),
    TEXT_SIZE("text_size", "DOCUMENTS"),
    LANGUAGE("language", "LANGUAGE");

    internal val group: SettingsGroup get() = SettingsGroup.valueOf(groupName)

    companion object {
        fun of(id: String): SettingKey? = entries.firstOrNull { it.id == id }
    }
}

/** The interface language as the language list names it, or null when the app follows the system. */
fun currentLanguageName(): String? {
    val current = AppCompatDelegate.getApplicationLocales().toLanguageTags()
    if (current.isEmpty()) return null
    return LANGUAGES.firstOrNull { (tags, _) -> tags.any { current.startsWith(it) } }?.second
}

/** Interface languages: language tags (first one is applied) and the language's own name. */
private val LANGUAGES = listOf(
    listOf("tr") to "Türkçe",
    listOf("en") to "English",
    listOf("zh") to "中文（简体）",
    listOf("hi") to "हिन्दी",
    listOf("es") to "Español",
    listOf("fr") to "Français",
    listOf("ar") to "العربية",
    listOf("bn") to "বাংলা",
    listOf("pt") to "Português",
    listOf("ru") to "Русский",
    listOf("ur") to "اردو",
    listOf("id", "in") to "Bahasa Indonesia",
    listOf("de") to "Deutsch",
    listOf("ja") to "日本語",
    listOf("mr") to "मराठी",
    listOf("te") to "తెలుగు",
    listOf("ta") to "தமிழ்",
    listOf("vi") to "Tiếng Việt",
    listOf("tl", "fil") to "Filipino",
    listOf("ko") to "한국어",
    listOf("fa") to "فارسی",
    listOf("sw") to "Kiswahili",
)

/** Who draws on notes and PDFs, the finger or only the pen, and what the button on the pen does. */
@Composable
private fun PenSection(ink: InkSettings) {
    Text(
        stringResource(R.string.pen_palm_note),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 28.dp, end = 28.dp, bottom = 12.dp),
    )
    CardGroup {
        SwitchRow(
            title = stringResource(R.string.pen_guard),
            subtitle = stringResource(R.string.pen_guard_desc),
            subtitleMaxLines = 9,
            checked = ink.prefs.guardEdges,
            onChange = { ink.update { copy(guardEdges = it) } },
            modifier = Modifier.testTag("setting_pen_guard"),
        )
    }
    SectionHeader(stringResource(R.string.pen_finger))
    CardGroup {
        FingerUse.entries.forEachIndexed { i, use ->
            if (i > 0) CardDivider(inset = 16.dp)
            ChoiceRow(
                title = stringResource(use.title),
                subtitle = stringResource(use.detail),
                subtitleMaxLines = 5,
                selected = ink.prefs.fingerDraws == use.draws,
                onClick = { ink.update { copy(fingerDraws = use.draws) } },
                modifier = Modifier.testTag("setting_finger_${use.name.lowercase()}"),
            )
        }
    }
    SectionHeader(stringResource(R.string.pen_button))
    CardGroup {
        SwitchRow(
            title = stringResource(R.string.pen_quick_menu),
            subtitle = stringResource(R.string.pen_quick_menu_desc),
            subtitleMaxLines = 9,
            checked = ink.prefs.quickMenu,
            onChange = { ink.update { copy(quickMenu = it) } },
            modifier = Modifier.testTag("setting_pen_quick_menu"),
        )
    }
    if (ink.prefs.quickMenu) Text(
        stringResource(R.string.pen_quick_menu_note),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 28.dp, end = 28.dp, top = 8.dp),
    )
    SectionHeader(stringResource(R.string.pen_button_held))
    CardGroup {
        PenButton.entries.forEachIndexed { i, does ->
            if (i > 0) CardDivider(inset = 16.dp)
            ChoiceRow(
                title = stringResource(does.title),
                selected = ink.prefs.button == does,
                onClick = { ink.update { copy(button = does) } },
                modifier = Modifier.testTag("setting_pen_button_${does.name.lowercase()}"),
            )
        }
    }
}

/** App lock: on/off with a PIN, change PIN, fingerprint or face, and when to lock again. */
@Composable
private fun SecuritySection(container: AppContainer) {
    val lock = container.lock
    val version by lock.version.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var dialog by remember { mutableStateOf<String?>(null) }
    val enabled = remember(version) { lock.enabled }
    CardGroup {
        SwitchRow(
            title = stringResource(R.string.app_lock),
            subtitle = stringResource(R.string.app_lock_desc),
            checked = enabled,
            icon = Icons.Outlined.Lock,
            onChange = { on -> dialog = if (on) "create" else "disable" },
            modifier = Modifier.testTag("setting_app_lock"),
        )
        if (enabled) {
            CardDivider()
            ListRow(
                title = stringResource(R.string.app_lock_change_pin),
                leading = { IconTile(Icons.Outlined.Password) },
                onClick = { dialog = "change" },
                modifier = Modifier.testTag("setting_change_pin"),
            )
            if (com.office.app.ui.lock.canUseBiometric(context)) {
                CardDivider()
                SwitchRow(
                    title = stringResource(R.string.app_lock_biometric),
                    checked = remember(version) { lock.biometric },
                    icon = Icons.Outlined.Fingerprint,
                    onChange = { lock.biometric = it },
                )
            }
            CardDivider(inset = 0.dp)
            Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconTile(Icons.Outlined.Timer)
                    Spacer(Modifier.width(14.dp))
                    Text(stringResource(R.string.app_lock_timeout), style = MaterialTheme.typography.bodyLarge)
                }
                Spacer(Modifier.height(10.dp))
                val timeouts = com.office.app.data.AppLock.Timeout.entries
                SegmentedPills(
                    options = timeouts.map {
                        stringResource(
                            when (it) {
                                com.office.app.data.AppLock.Timeout.IMMEDIATELY -> R.string.lock_now
                                com.office.app.data.AppLock.Timeout.ONE_MINUTE -> R.string.lock_1_min
                                com.office.app.data.AppLock.Timeout.FIVE_MINUTES -> R.string.lock_5_min
                                com.office.app.data.AppLock.Timeout.FIFTEEN_MINUTES -> R.string.lock_15_min
                            },
                        )
                    },
                    selected = timeouts.indexOf(remember(version) { lock.timeout }),
                    onSelect = { lock.timeout = timeouts[it] },
                    testTags = timeouts.map { "lock_timeout_${it.name.lowercase()}" },
                )
            }
        }
    }
    when (dialog) {
        "create" -> com.office.app.ui.lock.PinDialog(verify = null, onDismiss = { dialog = null }) { pin ->
            lock.setPin(pin)
            dialog = null
            toast(context, context.getString(R.string.app_lock_on))
        }
        "disable" -> com.office.app.ui.lock.PinDialog(verify = lock, onDismiss = { dialog = null }) {
            lock.disable()
            dialog = null
        }
        "change" -> com.office.app.ui.lock.PinDialog(verify = lock, onDismiss = { dialog = null }) { dialog = "create" }
    }
}
