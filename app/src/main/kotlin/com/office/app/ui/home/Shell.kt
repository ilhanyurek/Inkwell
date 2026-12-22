package com.office.app.ui.home

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Build
import androidx.compose.material.icons.outlined.Draw
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.Draw
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.office.app.R
import com.office.app.ui.theme.LocalAppearance

/** The places of the main screen. Phones have the first four around the create button; the way to the settings is on Home. */
enum class ShellTab(val label: Int, val icon: ImageVector, val selectedIcon: ImageVector, val tag: String) {
    HOME(R.string.nav_home, Icons.Outlined.Home, Icons.Rounded.Home, "tab_home"),
    FILES(R.string.home_title, Icons.Outlined.Folder, Icons.Rounded.Folder, "tab_files"),
    NOTES(R.string.notes_title, Icons.Outlined.Draw, Icons.Rounded.Draw, "tab_notes"),
    TOOLS(R.string.home_tools, Icons.Outlined.Build, Icons.Rounded.Build, "tab_tools"),
    SETTINGS(R.string.settings_title, Icons.Outlined.Settings, Icons.Rounded.Settings, "tab_settings"),
}

/** "inkwell." with the accent dot. */
@Composable
fun Wordmark(modifier: Modifier = Modifier, size: Int = 24) {
    val accent = MaterialTheme.colorScheme.primary
    Text(
        buildAnnotatedString {
            append("inkwell")
            withStyle(SpanStyle(color = accent)) { append(".") }
        },
        fontFamily = androidx.compose.ui.text.font.FontFamily.Default,
        fontWeight = androidx.compose.ui.text.font.FontWeight.Bold,
        fontSize = size.sp,
        letterSpacing = (-0.01 * size).sp,
        color = MaterialTheme.colorScheme.onBackground,
        modifier = modifier.semantics { contentDescription = "Inkwell" },
    )
}

/** The bottom bar of phones: two places, the create button, two places. */
@Composable
fun ShellBottomBar(selected: ShellTab, onSelect: (ShellTab) -> Unit, onCreate: () -> Unit) {
    val chrome = LocalAppearance.current.chrome
    val line = MaterialTheme.colorScheme.outlineVariant
    Box(
        Modifier
            .fillMaxWidth()
            .background(chrome)
            .drawBehind { drawLine(line, Offset(0f, 0f), Offset(size.width, 0f), 1.dp.toPx()) }
            .navigationBarsPadding(),
    ) {
        Row(
            Modifier.fillMaxWidth().height(68.dp).padding(horizontal = 6.dp),
            horizontalArrangement = Arrangement.SpaceAround,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            NavItem(ShellTab.HOME, selected, onSelect)
            NavItem(ShellTab.FILES, selected, onSelect)
            CreateButton(onCreate)
            NavItem(ShellTab.NOTES, selected, onSelect)
            NavItem(ShellTab.TOOLS, selected, onSelect)
        }
    }
}

/** The side rail of tablets and unfolded phones. */
@Composable
fun ShellRail(selected: ShellTab, onSelect: (ShellTab) -> Unit, onCreate: () -> Unit) {
    val chrome = LocalAppearance.current.chrome
    val line = MaterialTheme.colorScheme.outlineVariant
    // A phone on its side is hardly high enough.
    val low = LocalConfiguration.current.screenHeightDp < 480
    Column(
        Modifier
            .fillMaxHeight()
            .background(chrome)
            .drawBehind { drawLine(line, Offset(size.width, 0f), Offset(size.width, size.height), 1.dp.toPx()) }
            .windowInsetsPadding(WindowInsets.systemBars.union(WindowInsets.displayCutout).only(WindowInsetsSides.Vertical + WindowInsetsSides.Start))
            .width(88.dp)
            .verticalScroll(rememberScrollState())
            .padding(top = if (low) 6.dp else 16.dp, bottom = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(if (low) 2.dp else 14.dp),
    ) {
        CreateButton(onCreate)
        Spacer(Modifier.height(if (low) 2.dp else 6.dp))
        ShellTab.entries.forEach { NavItem(it, selected, onSelect) }
    }
}

@Composable
private fun NavItem(tab: ShellTab, selected: ShellTab, onSelect: (ShellTab) -> Unit) {
    val isSel = tab == selected
    val color = if (isSel) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
    Column(
        Modifier
            .width(72.dp)
            .heightIn(min = 52.dp)
            .clip(RoundedCornerShape(12.dp))
            .selectable(selected = isSel, role = Role.Tab, onClick = { onSelect(tab) })
            .testTag(tab.tag)
            .padding(vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(if (isSel) tab.selectedIcon else tab.icon, contentDescription = null, tint = color, modifier = Modifier.size(22.dp))
        Spacer(Modifier.height(5.dp))
        Text(
            stringResource(tab.label),
            style = MaterialTheme.typography.labelSmall,
            color = color,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun CreateButton(onCreate: () -> Unit) {
    val label = stringResource(R.string.action_new)
    Box(
        Modifier
            .size(52.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(MaterialTheme.colorScheme.primary)
            .clickable(role = Role.Button, onClickLabel = label, onClick = onCreate)
            .semantics { contentDescription = label }
            .testTag("new_button"),
        contentAlignment = Alignment.Center,
    ) {
        Icon(Icons.Rounded.Add, contentDescription = null, tint = MaterialTheme.colorScheme.onPrimary, modifier = Modifier.size(28.dp))
    }
}

/** A thin line under a row, as in the dense lists. */
fun Modifier.rowDivider(color: androidx.compose.ui.graphics.Color, startInset: androidx.compose.ui.unit.Dp = 0.dp) = drawBehind {
    val y = size.height - 1.dp.toPx() / 2
    drawLine(color, Offset(startInset.toPx(), y), Offset(size.width, y), 1.dp.toPx())
}

/** An outlined, rounded box with the card colour, as used by the search field and the quick actions. */
@Composable
fun Modifier.outlinedField(radius: Int = 12): Modifier {
    val shape = RoundedCornerShape(radius.dp)
    return this
        .clip(shape)
        .background(MaterialTheme.colorScheme.surfaceContainerLow)
        .border(1.dp, MaterialTheme.colorScheme.outlineVariant, shape)
}
