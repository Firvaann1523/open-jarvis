package com.openjarvis.ui

import androidx.compose.foundation.background
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.Chat
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.openjarvis.agent.AgentCore
import com.openjarvis.graphify.GraphifyRepository
import com.openjarvis.ui.apps.AppsScreen
import com.openjarvis.ui.chat.ChatScreen
import com.openjarvis.ui.dashboard.DashboardScreen
import com.openjarvis.ui.settings.SettingsScreen
import com.openjarvis.ui.theme.VoidColor
import com.openjarvis.voice.VoiceManager

@Composable
fun MainScaffold(
    agentCore: AgentCore,
    voiceManager: VoiceManager,
    graphifyRepo: GraphifyRepository,
    onStartOverlay: () -> Unit
) {
    var tab by rememberSaveable { mutableIntStateOf(0) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(listOf(VoidColor.Void950, Color(0xFF0E1124))))
            .imePadding()
    ) {
        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            when (tab) {
                0 -> DashboardScreen(
                    onStartOverlay = onStartOverlay,
                    onOpenSettings = { tab = 3 },
                    graphifyRepo = graphifyRepo,
                    modifier = Modifier.fillMaxSize()
                )
                1 -> ChatScreen(agentCore, voiceManager, Modifier.fillMaxSize())
                2 -> AppsScreen(Modifier.fillMaxSize())
                else -> SettingsScreen(
                    onNavigateBack = { tab = 0 },
                    onSaveProvider = { _, _, _, _ -> },
                    modifier = Modifier.fillMaxSize()
                )
            }
        }
        NavigationBar(containerColor = VoidColor.Void900) {
            val items = listOf(
                Triple("Inicio", Icons.Filled.Home, 0),
                Triple("Chat", Icons.Filled.Chat, 1),
                Triple("Apps", Icons.Filled.Apps, 2),
                Triple("Ajustes", Icons.Filled.Settings, 3)
            )
            items.forEach { (label, icon, idx) ->
                NavigationBarItem(
                    selected = tab == idx,
                    onClick = { tab = idx },
                    icon = { Icon(icon, contentDescription = label) },
                    label = { Text(label) },
                    colors = NavigationBarItemDefaults.colors(
                        selectedIconColor = VoidColor.Violet,
                        selectedTextColor = VoidColor.Violet,
                        unselectedIconColor = VoidColor.TextSecondary,
                        unselectedTextColor = VoidColor.TextSecondary,
                        indicatorColor = VoidColor.Void700
                    )
                )
            }
        }
    }
}
