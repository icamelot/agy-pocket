package com.agymobile.app

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.viewmodel.compose.viewModel
import com.agymobile.app.data.SettingsStore
import com.agymobile.app.ui.ChatScreen
import com.agymobile.app.ui.ChatViewModel
import com.agymobile.app.ui.SettingsScreen
import com.agymobile.app.ui.theme.AgyMobileTheme

class MainActivity : ComponentActivity() {
    companion object {
        private const val CHANNEL_ID = "agy_pocket_completions"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        ensureNotificationChannel()

        val settingsStore = SettingsStore(applicationContext)

        setContent {
            val vm: ChatViewModel = viewModel(factory = ChatViewModel.Factory(settingsStore))
            val uiState by vm.uiState.collectAsState()

            LaunchedEffect(vm) {
                vm.completionEvents.collect { msg ->
                    postCompletionNotification(msg)
                }
            }

            AgyMobileTheme(
                themeMode = uiState.settings.themeMode,
                fontScalePreset = uiState.settings.fontScale,
            ) {
                if (uiState.showSettings) {
                    SettingsScreen(
                        settings = uiState.settings,
                        canNavigateBack = uiState.settings.isConfigured,
                        testState = uiState.testConnectionState,
                        onBack = vm::closeSettings,
                        onTestConnection = vm::testConnection,
                        onSave = vm::saveSettings,
                        onSelectProfile = vm::selectServerProfile,
                        onDeleteProfile = vm::deleteServerProfile,
                        onSaveAppearance = vm::saveAppearance,
                    )
                } else {
                    ChatScreen(uiState = uiState, vm = vm)
                }
            }
        }
    }

    private fun ensureNotificationChannel() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "任务完成提醒",
            NotificationManager.IMPORTANCE_DEFAULT,
        )
        manager.createNotificationChannel(channel)
    }

    private fun postCompletionNotification(message: String) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        runCatching {
            val notif = NotificationCompat.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.mipmap.ic_launcher)
                .setContentTitle("AGY Pocket")
                .setContentText(message)
                .setAutoCancel(true)
                .build()
            NotificationManagerCompat.from(this).notify((System.currentTimeMillis() % 100000).toInt(), notif)
        }
    }
}
