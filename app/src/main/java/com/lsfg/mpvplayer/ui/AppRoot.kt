package com.lsfg.mpvplayer.ui

import android.app.Activity
import android.content.pm.ActivityInfo
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.VideoLibrary
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import com.lsfg.mpvplayer.player.PlayerRequest

@Composable
fun AppRoot() {
    var tab by rememberSaveable { mutableStateOf(0) }
    var player by rememberSaveable(stateSaver = PlayerRequestSaver) {
        mutableStateOf<PlayerRequest?>(null)
    }
    val context = LocalContext.current

    // Home/library/settings stay upright: ignore device rotation tilt there.
    LaunchedEffect(player) {
        if (player == null) {
            val activity = context as? Activity ?: return@LaunchedEffect
            if (activity.requestedOrientation != ActivityInfo.SCREEN_ORIENTATION_PORTRAIT) {
                activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            }
        }
    }

    val current = player
    if (current != null) {
        PlayerScreen(current, onBack = { player = null })
        return
    }

    Scaffold(
        bottomBar = {
            NavigationBar {
                NavigationBarItem(
                    selected = tab == 0,
                    onClick = { tab = 0 },
                    icon = { Icon(Icons.Filled.VideoLibrary, contentDescription = null) },
                    label = { Text("媒体库") },
                )
                NavigationBarItem(
                    selected = tab == 1,
                    onClick = { tab = 1 },
                    icon = { Icon(Icons.Filled.History, contentDescription = null) },
                    label = { Text("历史") },
                )
                NavigationBarItem(
                    selected = tab == 2,
                    onClick = { tab = 2 },
                    icon = { Icon(Icons.Filled.Settings, contentDescription = null) },
                    label = { Text("设置") },
                )
            }
        },
    ) { padding ->
        Box(Modifier.padding(padding)) {
            when (tab) {
                0 -> LibraryScreen(onPlay = { player = it }, onOpenSettings = { tab = 2 })
                1 -> HistoryScreen(onPlay = { player = it }, onOpenSettings = { tab = 2 })
                else -> SettingsScreen(onBack = { tab = 0 })
            }
        }
    }
}
