package com.agymobile.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.lifecycle.viewmodel.compose.viewModel
import com.agymobile.app.data.SettingsStore
import com.agymobile.app.ui.ChatScreen
import com.agymobile.app.ui.ChatViewModel
import com.agymobile.app.ui.SettingsScreen
import com.agymobile.app.ui.theme.AgyMobileTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        val settingsStore = SettingsStore(applicationContext)

        setContent {
            AgyMobileTheme {
                val vm: ChatViewModel = viewModel(factory = ChatViewModel.Factory(settingsStore))
                val uiState by vm.uiState.collectAsState()

                if (uiState.showSettings) {
                    SettingsScreen(
                        settings = uiState.settings,
                        canNavigateBack = uiState.settings.isConfigured,
                        testState = uiState.testConnectionState,
                        onBack = vm::closeSettings,
                        onTestConnection = vm::testConnection,
                        onSave = vm::saveSettings,
                    )
                } else {
                    ChatScreen(
                        uiState = uiState,
                        onAppResumed = vm::onAppResumed,
                        onSelectSession = vm::selectSession,
                        onNewSession = vm::createNewSession,
                        onDeleteSession = vm::deleteSession,
                        onSendMessage = vm::sendMessage,
                        onStopGeneration = vm::stopGeneration,
                        onRefresh = vm::refreshNow,
                        onOpenSettings = vm::openSettings,
                        onDismissError = vm::dismissError,
                    )
                }
            }
        }
    }
}
