package com.office.app.ui.tour

import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.FormatSize
import androidx.compose.material.icons.outlined.Handyman
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.PictureAsPdf
import androidx.compose.material.icons.outlined.Save
import androidx.compose.material.icons.outlined.Slideshow
import androidx.compose.material.icons.outlined.Tab
import androidx.compose.material.icons.outlined.TableChart
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.office.app.AppContainer
import com.office.app.R
import com.office.app.data.Settings
import com.office.app.data.ThemeMode
import com.office.app.ui.design.CardDivider
import com.office.app.ui.design.CardGroup
import com.office.app.ui.design.IconTile
import com.office.app.ui.design.ListRow
import com.office.app.ui.design.PrimaryPillButton
import com.office.app.ui.settings.SettingKey
import com.office.app.ui.settings.currentLanguageName
import kotlinx.coroutines.launch

/** A feature page of the tour: an icon, a title and a few short lines (one per line of [body]). */
private class FeaturePage(val icon: ImageVector, val title: Int, val body: Int)

private val FEATURES = listOf(
    FeaturePage(Icons.Outlined.Description, R.string.tour_word_title, R.string.tour_word_body),
    FeaturePage(Icons.Outlined.TableChart, R.string.tour_sheet_title, R.string.tour_sheet_body),
    FeaturePage(Icons.Outlined.PictureAsPdf, R.string.tour_pdf_title, R.string.tour_pdf_body),
    FeaturePage(Icons.Outlined.Slideshow, R.string.tour_slides_title, R.string.tour_slides_body),
    FeaturePage(Icons.Outlined.Handyman, R.string.tour_tools_title, R.string.tour_tools_body),
    FeaturePage(Icons.Outlined.History, R.string.tour_safe_title, R.string.tour_safe_body),
)

/**
 * Shown once to new users (and again from Settings): first the main settings, each with a button that opens
 * it in Settings, then a page per kind of file and the tools. [onDone] runs when it is finished or skipped.
 */
@Composable
fun WelcomeTour(container: AppContainer, onChangeSetting: (SettingKey) -> Unit, onDone: () -> Unit) {
    val pages = 1 + FEATURES.size
    val pager = rememberPagerState { pages }
    val scope = rememberCoroutineScope()
    val last = pager.currentPage == pages - 1
    // Back walks back through the pages; on the first one it leaves the tour.
    BackHandler { if (pager.currentPage > 0) scope.launch { pager.animateScrollToPage(pager.currentPage - 1) } else onDone() }

    Surface(color = MaterialTheme.colorScheme.background, modifier = Modifier.fillMaxSize().testTag("tour")) {
        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
            Row(
                // Same height with or without Skip, so the last page does not move up.
                Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(start = 24.dp, end = 8.dp, top = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    stringResource(R.string.app_name),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.weight(1f),
                )
                if (!last) {
                    TextButton(onClick = onDone, modifier = Modifier.testTag("tour_skip")) { Text(stringResource(R.string.tour_skip)) }
                }
            }
            HorizontalPager(state = pager, modifier = Modifier.weight(1f).fillMaxWidth(), verticalAlignment = Alignment.Top) { page ->
                Column(
                    Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 16.dp).testTag("tour_page_$page"),
                ) {
                    if (page == 0) SettingsPage(container, onChangeSetting) else FeatureContent(FEATURES[page - 1])
                }
            }
            Row(
                Modifier.fillMaxWidth().padding(start = 24.dp, end = 16.dp, top = 8.dp, bottom = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Dots(count = pages, current = pager.currentPage, modifier = Modifier.weight(1f))
                if (last) {
                    PrimaryPillButton(stringResource(R.string.tour_start), onClick = onDone, modifier = Modifier.testTag("tour_start"))
                } else {
                    PrimaryPillButton(
                        stringResource(R.string.tour_next),
                        onClick = { scope.launch { pager.animateScrollToPage(pager.currentPage + 1) } },
                        modifier = Modifier.testTag("tour_next"),
                    )
                }
            }
        }
    }
}

/** The first page: the settings that change how Inkwell behaves, with their current values. */
@Composable
private fun SettingsPage(container: AppContainer, onChangeSetting: (SettingKey) -> Unit) {
    val settings by container.settings.settings.collectAsStateWithLifecycle(initialValue = Settings())
    val on = stringResource(R.string.tour_on)
    val off = stringResource(R.string.tour_off)
    PageHeader(Icons.Outlined.Tune, R.string.tour_settings_title)
    Text(
        stringResource(R.string.tour_settings_body),
        style = MaterialTheme.typography.bodyLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 28.dp),
    )
    Spacer(Modifier.height(16.dp))
    CardGroup {
        SettingRow(
            SettingKey.KEEP_FILES_OPEN, Icons.Outlined.Tab, stringResource(R.string.settings_keep_files_open),
            stringResource(if (settings.keepFilesOpen) R.string.tour_keep_open_on else R.string.tour_keep_open_off),
            onChangeSetting,
        )
        CardDivider()
        SettingRow(
            SettingKey.THEME, Icons.Outlined.Palette, stringResource(R.string.tour_theme),
            stringResource(
                when (settings.theme) {
                    ThemeMode.SYSTEM -> R.string.theme_system
                    ThemeMode.LIGHT -> R.string.theme_light
                    ThemeMode.DARK -> R.string.theme_dark
                    ThemeMode.BLACK -> R.string.theme_black
                },
            ),
            onChangeSetting,
        )
        CardDivider()
        SettingRow(
            SettingKey.WHITE_PAPER, Icons.Outlined.Description, stringResource(R.string.settings_white_paper),
            if (settings.whitePaper) on else off, onChangeSetting,
        )
        CardDivider()
        SettingRow(
            SettingKey.AUTOSAVE, Icons.Outlined.Save, stringResource(R.string.settings_autosave),
            if (settings.autoSaveToFile) on else off, onChangeSetting,
        )
        CardDivider()
        SettingRow(
            SettingKey.TEXT_SIZE, Icons.Outlined.FormatSize, stringResource(R.string.settings_text_size),
            "${(settings.editorTextScale * 100).toInt()}%", onChangeSetting,
        )
        CardDivider()
        SettingRow(
            SettingKey.LANGUAGE, Icons.Outlined.Language, stringResource(R.string.settings_language),
            currentLanguageName() ?: stringResource(R.string.language_system), onChangeSetting,
        )
    }
}

@Composable
private fun SettingRow(key: SettingKey, icon: ImageVector, title: String, value: String, onChange: (SettingKey) -> Unit) {
    ListRow(
        title = title,
        subtitle = value,
        subtitleColor = MaterialTheme.colorScheme.primary,
        titleMaxLines = 2,
        subtitleMaxLines = 3,
        leading = { IconTile(icon) },
        trailing = {
            TextButton(onClick = { onChange(key) }, modifier = Modifier.testTag("tour_change_${key.id}")) {
                Text(stringResource(R.string.tour_change))
            }
        },
        onClick = { onChange(key) },
        modifier = Modifier.testTag("tour_setting_${key.id}"),
    )
}

@Composable
private fun FeatureContent(page: FeaturePage) {
    PageHeader(page.icon, page.title)
    val lines = stringResource(page.body).lines().map { it.trim() }.filter { it.isNotEmpty() }
    CardGroup {
        lines.forEachIndexed { i, line ->
            if (i > 0) CardDivider(inset = 54.dp)
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp), verticalAlignment = Alignment.Top) {
                Box(
                    Modifier.size(24.dp).background(MaterialTheme.colorScheme.primary.copy(alpha = 0.12f), CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Rounded.Check, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(16.dp))
                }
                Spacer(Modifier.width(14.dp))
                Text(line, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun PageHeader(icon: ImageVector, title: Int) {
    Column(Modifier.fillMaxWidth().padding(start = 28.dp, end = 28.dp, top = 24.dp, bottom = 12.dp)) {
        IconTile(icon, selected = true, size = 64.dp)
        Spacer(Modifier.height(20.dp))
        Text(stringResource(title), style = MaterialTheme.typography.headlineMedium)
    }
}

/** Page dots; the current one is a longer pill. */
@Composable
private fun Dots(count: Int, current: Int, modifier: Modifier = Modifier) {
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        repeat(count) { i ->
            val selected = i == current
            val width by animateDpAsState(if (selected) 22.dp else 8.dp, label = "dot")
            val color by animateColorAsState(
                if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                label = "dotColor",
            )
            Box(Modifier.height(8.dp).width(width).background(color, CircleShape))
        }
    }
}
