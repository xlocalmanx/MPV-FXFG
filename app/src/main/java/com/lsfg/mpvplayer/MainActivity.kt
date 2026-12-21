package com.lsfg.mpvplayer

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import com.lsfg.mpvplayer.ui.AppRoot
import com.lsfg.mpvplayer.ui.ThemeState
import com.lsfg.mpvplayer.ui.theme.LsfgTheme
import com.lsfg.mpvplayer.util.DiagLog

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val dynamic by ThemeState.dynamic.collectAsState()
            val darkMode by ThemeState.darkMode.collectAsState()
            val dark = when (darkMode) {
                1 -> true
                2 -> false
                else -> isSystemInDarkTheme()
            }
            LsfgTheme(darkTheme = dark, dynamicColor = dynamic) {
                AppRoot()
            }
        }
    }

    override fun onStart() {
        super.onStart()
        DiagLog.onForeground()
    }

    override fun onStop() {
        DiagLog.markClean()
        super.onStop()
    }
}
