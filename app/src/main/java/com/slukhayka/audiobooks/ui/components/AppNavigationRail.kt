package com.slukhayka.audiobooks.ui.components

import com.slukhayka.audiobooks.ui.theme.horizonPanel
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.unit.dp
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import com.slukhayka.audiobooks.R
import com.slukhayka.audiobooks.ui.SelectedTab
import com.slukhayka.audiobooks.ui.icons.PaperInkIcon
import com.slukhayka.audiobooks.ui.icons.PaperInkIconSizes
import com.slukhayka.audiobooks.ui.icons.PaperInkIcons

/** ADR-0065: same three destinations as the phone dock, with rail-specific test tags. */
@Composable
fun AppNavigationRail(
    selectedTab: SelectedTab,
    bookDetailOpen: Boolean = false,
    onSelect: (SelectedTab) -> Unit,
    modifier: Modifier = Modifier
) {
    NavigationRail(
        // MD3: the rail is a tonal container (surfaceContainer), the same step
        // above the screen surface the bottom bar uses.
        containerColor = androidx.compose.ui.graphics.Color.Transparent,
        contentColor = MaterialTheme.colorScheme.primary,
        modifier = modifier.horizonPanel(RoundedCornerShape(32.dp)).testTag("navigation_rail")
    ) {
        NavigationRailItem(
            selected = selectedTab == SelectedTab.LISTEN && !bookDetailOpen,
            onClick = { onSelect(SelectedTab.LISTEN) },
            icon = { PaperInkIcon(PaperInkIcons.Headphones, contentDescription = null, size = PaperInkIconSizes.Navigation) },
            label = { Text(stringResource(R.string.nav_listen)) },
            colors = railItemColors(),
            modifier = Modifier.testTag("rail_tab_listen")
        )

        NavigationRailItem(
            selected = selectedTab == SelectedTab.EXPLORE && !bookDetailOpen,
            onClick = { onSelect(SelectedTab.EXPLORE) },
            icon = { PaperInkIcon(PaperInkIcons.Compass, contentDescription = null, size = PaperInkIconSizes.Navigation) },
            label = { Text(stringResource(R.string.nav_explore)) },
            colors = railItemColors(),
            modifier = Modifier.testTag("rail_tab_explore")
        )

        NavigationRailItem(
            selected = selectedTab == SelectedTab.LIBRARY && !bookDetailOpen,
            onClick = { onSelect(SelectedTab.LIBRARY) },
            icon = { PaperInkIcon(PaperInkIcons.Library, contentDescription = null, size = PaperInkIconSizes.Navigation) },
            label = { Text(stringResource(R.string.nav_library)) },
            colors = railItemColors(),
            modifier = Modifier.testTag("rail_tab_library")
        )

    }
}

@Composable
private fun railItemColors() = NavigationRailItemDefaults.colors(
    selectedIconColor = MaterialTheme.colorScheme.primary,
    selectedTextColor = MaterialTheme.colorScheme.primary,
    indicatorColor = MaterialTheme.colorScheme.outlineVariant
)
