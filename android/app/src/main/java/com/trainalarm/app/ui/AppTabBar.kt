package com.trainalarm.app.ui

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.vector.ImageVector
import com.trainalarm.app.AppTab
import com.trainalarm.app.theme.LocalColors

private fun AppTab.icon(): ImageVector = when (this) {
    AppTab.PLAN -> Icons.Default.Search
    AppTab.JOURNEY -> Icons.Default.Place
    AppTab.SETTINGS -> Icons.Default.Settings
}

/** The bottom bar: Plan, Journey, Settings. */
@Composable
fun AppTabBar(selected: AppTab, onSelect: (AppTab) -> Unit) {
    val c = LocalColors.current
    NavigationBar(containerColor = c.bg, contentColor = c.muted) {
        AppTab.values().forEach { tab ->
            NavigationBarItem(
                selected = tab == selected,
                onClick = { onSelect(tab) },
                icon = { Icon(tab.icon(), contentDescription = null) },
                label = { Text(tab.title) },
                colors = NavigationBarItemDefaults.colors(
                    selectedIconColor = c.head, selectedTextColor = c.head, indicatorColor = c.surface,
                    unselectedIconColor = c.muted, unselectedTextColor = c.muted,
                ),
            )
        }
    }
}
