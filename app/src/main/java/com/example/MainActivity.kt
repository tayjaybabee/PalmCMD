package com.example

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.Crossfade
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.data.model.ThemeMode
import com.example.ui.components.rememberLocalNetworkPermissionController
import com.example.ui.screens.DashboardScreen
import com.example.ui.screens.TargetSettingsScreen
import com.example.ui.theme.RelayTheme
import com.example.ui.viewmodel.RelayScreen
import com.example.ui.viewmodel.RelayViewModel

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val viewModel: RelayViewModel = viewModel()
            val state by viewModel.uiState.collectAsStateWithLifecycle()
            val localNetworkPermission = rememberLocalNetworkPermissionController(
                onGranted = { viewModel.refreshStatus() },
            )

            LaunchedEffect(localNetworkPermission.isRequiredOnDevice, localNetworkPermission.isGranted) {
                if (localNetworkPermission.isRequiredOnDevice && !localNetworkPermission.isGranted) {
                    localNetworkPermission.requestPermission()
                }
            }

            val useDarkTheme = when (state.config.themeMode) {
                ThemeMode.SYSTEM -> isSystemInDarkTheme()
                ThemeMode.LIGHT -> false
                ThemeMode.DARK -> true
            }

            RelayTheme(darkTheme = useDarkTheme) {
                Crossfade(targetState = state.screen, label = "screen_crossfade") { screen ->
                    when (screen) {
                        RelayScreen.DASHBOARD -> DashboardScreen(
                            state = state,
                            needsLocalNetworkPermission = localNetworkPermission.isRequiredOnDevice && !localNetworkPermission.isGranted,
                            onRequestLocalNetworkPermission = localNetworkPermission.requestPermission,
                            onOpenAppPermissionSettings = localNetworkPermission.openSettings,
                            onOpenSettings = viewModel::openSettings,
                            onRefresh = { viewModel.refreshStatus() },
                            onSelectCategory = viewModel::selectCategory,
                            onToggleExpand = viewModel::toggleExpanded,
                            onStart = { viewModel.startEntry(it, restart = false) },
                            onRestart = { viewModel.startEntry(it, restart = true) },
                            onStop = viewModel::stopEntry,
                            onToggleAutostart = viewModel::toggleAutostart,
                            onOpenConsole = viewModel::openConsole,
                            onRefreshConsole = viewModel::refreshConsole,
                            onClearConsole = viewModel::clearConsole,
                            onCloseConsole = viewModel::closeConsole,
                            onKillConnection = viewModel::killConnection,
                            onReconnect = viewModel::reconnect,
                            onUploadScript = viewModel::uploadScript,
                            onCreateCommand = viewModel::createCommand,
                            onDeleteEntry = viewModel::deleteEntry,
                            onDismissBanner = viewModel::dismissBanner,
                            onClearEntryFormError = viewModel::clearEntryFormError,
                        )
                        RelayScreen.SETTINGS -> TargetSettingsScreen(
                            state = state,
                            needsLocalNetworkPermission = localNetworkPermission.isRequiredOnDevice && !localNetworkPermission.isGranted,
                            onRequestLocalNetworkPermission = localNetworkPermission.requestPermission,
                            onOpenAppPermissionSettings = localNetworkPermission.openSettings,
                            onBack = viewModel::backToDashboard,
                            onTestAddresses = viewModel::testAddresses,
                            onSave = viewModel::saveTargetComputer,
                            onSetThemeMode = viewModel::setThemeMode,
                        )
                    }
                }
            }
        }
    }
}
