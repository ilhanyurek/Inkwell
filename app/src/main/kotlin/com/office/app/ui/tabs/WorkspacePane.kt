package com.office.app.ui.tabs

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.office.app.AppContainer
import com.office.app.R
import com.office.app.ui.design.SectionHeader
import com.office.app.ui.home.KindLabel
import com.office.app.ui.home.Wordmark
import com.office.app.ui.theme.LocalAppearance

/** Width from which open files get a side pane with the open and recent files. */
const val WorkspacePaneMinWidthDp = 840

/** The side pane of the workspace on wide screens: open files first, then recent ones to open beside them. */
@Composable
fun WorkspacePane(container: AppContainer, onHome: () -> Unit, onOpenFile: () -> Unit) {
    val tabs = container.tabs
    val recents by container.recents.files.collectAsStateWithLifecycle(initialValue = emptyList())
    val openUris = tabs.tabs.mapNotNull { it.file }.toSet()
    val line = MaterialTheme.colorScheme.outlineVariant
    Column(
        Modifier
            .width(300.dp)
            .fillMaxHeight()
            .background(LocalAppearance.current.chrome)
            .drawBehind { drawLine(line, Offset(size.width, 0f), Offset(size.width, size.height), 1.dp.toPx()) }
            .statusBarsPadding()
            .navigationBarsPadding()
            .testTag("workspace_pane"),
    ) {
        Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Wordmark(Modifier.weight(1f), size = 21)
            IconButton(onClick = onHome) { Icon(Icons.Outlined.Home, contentDescription = stringResource(R.string.nav_home)) }
        }
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(bottom = 12.dp)) {
            item { SectionHeader(stringResource(R.string.home_open_tabs, tabs.tabs.size)) }
            items(tabs.tabs.toList(), key = { "t" + it.id }) { tab ->
                val selected = tab.id == tabs.selected?.id
                val title = tabTitle(tabs, tab)
                PaneRow(
                    name = title,
                    label = { KindLabel(tabs.kindOf(tab), Modifier.width(44.dp), name = title) },
                    selected = selected,
                    dirty = tabs.isDirty(tab.id),
                    onClick = { tabs.select(tab.id) },
                    trailing = {
                        IconButton(onClick = { tabs.requestClose(tab.id) }, modifier = Modifier.size(36.dp)) {
                            Icon(Icons.Rounded.Close, stringResource(R.string.tab_close), tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
                        }
                    },
                )
            }
            val others = recents.filter { it.uri !in openUris }.take(30)
            if (others.isNotEmpty()) {
                item { SectionHeader(stringResource(R.string.home_recent)) }
                items(others, key = { "r" + it.uri }) { f ->
                    PaneRow(
                        name = f.name,
                        label = { KindLabel(f.kind, Modifier.width(44.dp), name = f.name) },
                        selected = false,
                        dirty = false,
                        onClick = { tabs.open(f.uri) },
                    )
                }
            }
        }
        OutlinedButton(
            onClick = onOpenFile,
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.fillMaxWidth().padding(16.dp),
        ) {
            Icon(Icons.Outlined.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
            Text(stringResource(R.string.action_open_file), modifier = Modifier.padding(start = 8.dp))
        }
    }
}

@Composable
private fun PaneRow(
    name: String,
    label: @Composable () -> Unit,
    selected: Boolean,
    dirty: Boolean,
    onClick: () -> Unit,
    trailing: (@Composable () -> Unit)? = null,
) {
    Row(
        Modifier
            .padding(horizontal = 8.dp, vertical = 1.dp)
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface.copy(alpha = 0f))
            .clickable(onClick = onClick)
            .heightIn(min = 46.dp)
            .padding(start = 12.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        label()
        Text(
            name,
            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium),
            color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (dirty) {
            Spacer(Modifier.width(6.dp))
            Box(Modifier.size(7.dp).background(MaterialTheme.colorScheme.primary, CircleShape))
        }
        if (trailing != null) trailing() else Spacer(Modifier.width(8.dp))
    }
}
