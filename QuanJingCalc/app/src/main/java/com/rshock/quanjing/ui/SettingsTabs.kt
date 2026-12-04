package com.rshock.quanjing.ui

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/**
 * 两个设置页互相切换：征才 / 战斗
 */
@Composable
fun SettingsTabs(
    current: String,
    onRecruit: () -> Unit,
    onBattle: () -> Unit
) {
    Row {
        FilterChip(
            selected = current == "recruit",
            onClick = onRecruit,
            label = { Text("征才设置") },
            modifier = Modifier.padding(end = 8.dp)
        )
        FilterChip(
            selected = current == "battle",
            onClick = onBattle,
            label = { Text("战斗设置") },
            modifier = Modifier.padding(end = 8.dp)
        )
    }
}
