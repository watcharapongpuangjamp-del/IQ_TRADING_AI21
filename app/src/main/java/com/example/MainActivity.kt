package com.example

import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import com.example.BuildConfig
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.example.terminal.ExternalTerminalCommandBus
import com.example.ui.AppNavigation
import com.example.ui.theme.IQTradingTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        submitExternalCommand(intent)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT)
        )
        setContent {
            IQTradingTheme {
                AppNavigation()
            }
        }
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        submitExternalCommand(intent)
    }

    private fun submitExternalCommand(intent: android.content.Intent?) {
        // External command injection is available only in developer/debug builds.
        // Release builds ignore the extra even though MainActivity is the launcher.
        if (!BuildConfig.DEBUG) return
        val command = intent?.getStringExtra("iqta_command") ?: return
        ExternalTerminalCommandBus.submit(command)
    }
}
