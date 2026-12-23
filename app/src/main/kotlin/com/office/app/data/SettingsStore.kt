package com.office.app.data

import android.content.Context
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

enum class ThemeMode { SYSTEM, LIGHT, DARK, BLACK }

/** The app's accent colour; turquoise is the brand colour, WALLPAPER follows the wallpaper (Android 12+). */
enum class Accent { TURQUOISE, BLUE, VIOLET, PINK, ORANGE, GREEN, WALLPAPER }

data class Settings(
    val theme: ThemeMode = ThemeMode.DARK,
    val accent: Accent = Accent.TURQUOISE,
    /** Multiplier applied to editor text, 0.8–1.6. */
    val editorTextScale: Float = 1f,
    /** Also write autosaved changes straight to the file (drafts are always kept). */
    val autoSaveToFile: Boolean = false,
    /** Show documents as a white sheet with their own colours, also in the dark theme. */
    val whitePaper: Boolean = true,
    /** Several files stay open (Back goes Home); off: one file at a time and Back closes it. */
    val keepFilesOpen: Boolean = true,
    /** The welcome tour was finished or skipped; it is shown once until then. */
    val tourSeen: Boolean = false,
    /** The user answered "Not now" to "Find all documents" in the Files tab. */
    val findFilesHidden: Boolean = false,
    /** Scans are saved with hidden recognised text, so they can be searched. */
    val scanSearchable: Boolean = true,
)

private val Context.settingsStore by preferencesDataStore("settings", ReplaceFileCorruptionHandler { emptyPreferences() })

class SettingsStore(private val context: Context) {
    private val themeKey = stringPreferencesKey("theme")
    private val dynamicKey = booleanPreferencesKey("dynamic_color")
    private val accentKey = stringPreferencesKey("accent")
    private val scaleKey = floatPreferencesKey("editor_scale")
    private val autoSaveKey = booleanPreferencesKey("autosave_to_file")
    private val paperKey = booleanPreferencesKey("white_paper")
    private val keepOpenKey = booleanPreferencesKey("keep_files_open")
    private val tourKey = booleanPreferencesKey("tour_seen")
    private val findFilesHiddenKey = booleanPreferencesKey("find_files_hidden")
    private val scanSearchableKey = booleanPreferencesKey("scan_searchable")

    private val look = context.getSharedPreferences("look", Context.MODE_PRIVATE)

    /**
     * The settings as far as they are known at once. The first frame is drawn before the settings are read from disk;
     * what it depends on is also kept where it can be read right away, so the app does not start in another theme.
     */
    @Volatile var last: Settings = Settings(
        theme = look.getString("theme", null)?.let { runCatching { ThemeMode.valueOf(it) }.getOrNull() } ?: ThemeMode.DARK,
        accent = look.getString("accent", null)?.let { runCatching { Accent.valueOf(it) }.getOrNull() } ?: Accent.TURQUOISE,
        whitePaper = look.getBoolean("paper", true),
        keepFilesOpen = look.getBoolean("keep_open", true),
        editorTextScale = look.getFloat("scale", 1f),
    )
        private set

    /** How the Files tab was last left: as a grid, and in which order ("NAME", "SIZE" or "DATE"; a "-" in front of it turns it round). */
    var filesGrid: Boolean
        get() = look.getBoolean("files_grid", false)
        set(value) = look.edit().putBoolean("files_grid", value).apply()
    var filesOrder: String
        get() = look.getString("files_order", null) ?: "-DATE"
        set(value) = look.edit().putString("files_order", value).apply()

    /** Folders show only the files Inkwell can open. */
    var supportedOnly: Boolean
        get() = look.getBoolean("folders_supported", false)
        set(value) = look.edit().putBoolean("folders_supported", value).apply()

    private fun known(s: Settings) {
        val old = last
        last = s
        if (old.copy(autoSaveToFile = s.autoSaveToFile, tourSeen = s.tourSeen, findFilesHidden = s.findFilesHidden, scanSearchable = s.scanSearchable) == s && look.contains("theme")) return
        look.edit().putString("theme", s.theme.name).putString("accent", s.accent.name).putBoolean("paper", s.whitePaper)
            .putBoolean("keep_open", s.keepFilesOpen).putFloat("scale", s.editorTextScale).apply()
    }

    val settings: Flow<Settings> = context.settingsStore.data.map { p ->
        Settings(
            theme = p[themeKey]?.let { runCatching { ThemeMode.valueOf(it) }.getOrNull() } ?: ThemeMode.DARK,
            accent = p[accentKey]?.let { runCatching { Accent.valueOf(it) }.getOrNull() }
                ?: if (p[dynamicKey] == true) Accent.WALLPAPER else Accent.TURQUOISE,
            editorTextScale = p[scaleKey] ?: 1f,
            autoSaveToFile = p[autoSaveKey] ?: false,
            whitePaper = p[paperKey] ?: true,
            keepFilesOpen = p[keepOpenKey] ?: true,
            tourSeen = p[tourKey] ?: false,
            findFilesHidden = p[findFilesHiddenKey] ?: false,
            scanSearchable = p[scanSearchableKey] ?: true,
        ).also(::known)
    }

    suspend fun setTheme(mode: ThemeMode) = context.settingsStore.edit { it[themeKey] = mode.name }
    suspend fun setAccent(accent: Accent) = context.settingsStore.edit { it[accentKey] = accent.name; it.remove(dynamicKey) }
    suspend fun setWhitePaper(enabled: Boolean) = context.settingsStore.edit { it[paperKey] = enabled }
    suspend fun setKeepFilesOpen(enabled: Boolean) = context.settingsStore.edit { it[keepOpenKey] = enabled }
    suspend fun setTourSeen(seen: Boolean) = context.settingsStore.edit { it[tourKey] = seen }
    suspend fun setFindFilesHidden(hidden: Boolean) = context.settingsStore.edit { it[findFilesHiddenKey] = hidden }
    suspend fun setScanSearchable(enabled: Boolean) = context.settingsStore.edit { it[scanSearchableKey] = enabled }
    suspend fun setAutoSaveToFile(enabled: Boolean) = context.settingsStore.edit { it[autoSaveKey] = enabled }
    suspend fun setEditorTextScale(scale: Float) = context.settingsStore.edit { it[scaleKey] = scale.coerceIn(0.8f, 1.6f) }
}
