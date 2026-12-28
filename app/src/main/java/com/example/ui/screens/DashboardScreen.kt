package com.example.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.HelpOutline
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CheckCircleOutline
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.Computer
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.LinkOff
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.example.R
import com.example.data.model.ConnectionState
import com.example.data.model.EntryCategory
import com.example.data.model.RunnerEntry
import com.example.ui.components.AddCommandDialog
import com.example.ui.components.AddScriptDialog
import com.example.ui.components.ConsoleOutputSheet
import com.example.ui.components.EntryCard
import com.example.ui.components.SetupGuideSheet
import com.example.ui.components.StatusPill
import com.example.ui.components.LocalNetworkPermissionCard
import com.example.ui.theme.JetBrainsMonoFamily
import com.example.ui.theme.LocalRelayColors
import com.example.ui.viewmodel.BannerTone
import com.example.ui.viewmodel.FeedbackBanner
import com.example.ui.viewmodel.RelayUiState

@Composable
fun DashboardScreen(
    state: RelayUiState,
    needsLocalNetworkPermission: Boolean = false,
    onRequestLocalNetworkPermission: () -> Unit = {},
    onOpenAppPermissionSettings: () -> Unit = {},
    onOpenSettings: () -> Unit,
    onRefresh: () -> Unit,
    onSelectCategory: (EntryCategory) -> Unit,
    onToggleExpand: (String) -> Unit,
    onStart: (String) -> Unit,
    onRestart: (String) -> Unit,
    onStop: (String) -> Unit,
    onToggleAutostart: (String, Boolean) -> Unit,
    onOpenConsole: (String) -> Unit,
    onRefreshConsole: () -> Unit,
    onClearConsole: () -> Unit,
    onCloseConsole: () -> Unit,
    onKillConnection: () -> Unit,
    onReconnect: () -> Unit,
    onUploadScript: (String, String, String, Boolean, () -> Unit) -> Unit,
    onCreateCommand: (String, String, String, Boolean, () -> Unit) -> Unit,
    onDeleteEntry: (String) -> Unit,
    onDismissBanner: () -> Unit,
    onClearEntryFormError: () -> Unit,
) {
    val ext = LocalRelayColors.current
    var showGuide by remember { mutableStateOf(false) }
    var showAddScript by remember { mutableStateOf(false) }
    var showAddCommand by remember { mutableStateOf(false) }
    var pendingDelete by remember { mutableStateOf<RunnerEntry?>(null) }

    val status = state.status
    val connectionState = status?.connectionState ?: ConnectionState.ACTIVE
    val isConnected = state.config.isConfigured && status != null
    val canAddEntries = isConnected && connectionState != ConnectionState.HARD_OFF

    Scaffold(
        contentWindowInsets = WindowInsets.safeDrawing,
        containerColor = MaterialTheme.colorScheme.background,
        floatingActionButton = {
            if (canAddEntries) {
                ExtendedFloatingActionButton(
                    onClick = {
                        onClearEntryFormError()
                        if (state.activeCategory == EntryCategory.SCRIPT) {
                            showAddScript = true
                        } else {
                            showAddCommand = true
                        }
                    },
                    icon = { Icon(Icons.Rounded.Add, contentDescription = null) },
                    text = {
                        Text(
                            if (state.activeCategory == EntryCategory.SCRIPT) {
                                stringResource(R.string.action_add_script)
                            } else {
                                stringResource(R.string.action_add_command)
                            },
                        )
                    },
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                    modifier = Modifier
                        .navigationBarsPadding()
                        .testTag("add_entry_fab"),
                )
            }
        },
    ) { innerPadding ->
        Box(
            contentAlignment = Alignment.TopCenter,
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            LazyColumn(
                contentPadding = PaddingValues(
                    start = 16.dp,
                    end = 16.dp,
                    top = 8.dp,
                    bottom = 104.dp,
                ),
                verticalArrangement = Arrangement.spacedBy(14.dp),
                modifier = Modifier
                    .fillMaxSize()
                    .widthIn(max = 720.dp),
            ) {
                // Header
                item {
                    DashboardHeader(
                        isConfigured = state.config.isConfigured,
                        isRefreshing = state.isRefreshing,
                        onOpenGuide = { showGuide = true },
                        onRefresh = onRefresh,
                        onOpenSettings = onOpenSettings,
                    )
                }

                // Transient feedback banner (PID check result, Rule One authority warning, etc.)
                item {
                    AnimatedVisibility(
                        visible = state.banner != null,
                        enter = slideInVertically { -it / 2 } + fadeIn(),
                        exit = slideOutVertically { -it / 2 } + fadeOut(),
                    ) {
                        state.banner?.let { banner ->
                            BannerCard(banner = banner, onDismiss = onDismissBanner)
                        }
                    }
                }

                // Local network permission prompt card (Android 17 / API 37+)
                if (needsLocalNetworkPermission) {
                    item {
                        LocalNetworkPermissionCard(
                            onAllowClick = onRequestLocalNetworkPermission,
                            onOpenSettingsClick = onOpenAppPermissionSettings,
                        )
                    }
                }

                // Unconfigured onboarding hero card
                if (state.configLoaded && !state.config.isConfigured) {
                    item {
                        UnpairedHeroCard(
                            onConfigure = onOpenSettings,
                            onOpenGuide = { showGuide = true },
                        )
                    }
                } else {
                    // Target computer status + Kill Connection / Reconnect hero
                    item {
                        TargetHeroCard(
                            displayName = state.config.displayName.ifBlank {
                                status?.hostname ?: "Target computer"
                            },
                            status = status,
                            connectionError = state.connectionError,
                            isRefreshing = state.isRefreshing,
                            isConnectionBusy = state.isConnectionBusy,
                            onKillConnection = onKillConnection,
                            onReconnect = onReconnect,
                            onRetry = onRefresh,
                            onOpenSettings = onOpenSettings,
                        )
                    }

                    // Separate categories: Scripts vs Commands
                    if (status != null) {
                        item {
                            val scriptsCount = status.scripts.size
                            val commandsCount = status.commands.size
                            SingleChoiceSegmentedButtonRow(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("category_switcher"),
                            ) {
                                SegmentedButton(
                                    selected = state.activeCategory == EntryCategory.SCRIPT,
                                    onClick = { onSelectCategory(EntryCategory.SCRIPT) },
                                    shape = SegmentedButtonDefaults.itemShape(index = 0, count = 2),
                                    icon = {
                                        Icon(
                                            Icons.Rounded.Code,
                                            contentDescription = null,
                                            modifier = Modifier.size(18.dp),
                                        )
                                    },
                                    modifier = Modifier
                                        .heightIn(min = 48.dp)
                                        .testTag("tab_scripts"),
                                ) {
                                    Text("${stringResource(R.string.tab_scripts)} ($scriptsCount)")
                                }
                                SegmentedButton(
                                    selected = state.activeCategory == EntryCategory.COMMAND,
                                    onClick = { onSelectCategory(EntryCategory.COMMAND) },
                                    shape = SegmentedButtonDefaults.itemShape(index = 1, count = 2),
                                    icon = {
                                        Icon(
                                            Icons.Rounded.Terminal,
                                            contentDescription = null,
                                            modifier = Modifier.size(18.dp),
                                        )
                                    },
                                    modifier = Modifier
                                        .heightIn(min = 48.dp)
                                        .testTag("tab_commands"),
                                ) {
                                    Text("${stringResource(R.string.tab_commands)} ($commandsCount)")
                                }
                            }
                        }

                        val displayed = if (state.activeCategory == EntryCategory.SCRIPT) {
                            status.scripts
                        } else {
                            status.commands
                        }

                        if (displayed.isEmpty()) {
                            item {
                                EmptyCategoryCard(
                                    category = state.activeCategory,
                                    canAdd = canAddEntries,
                                    onAdd = {
                                        onClearEntryFormError()
                                        if (state.activeCategory == EntryCategory.SCRIPT) {
                                            showAddScript = true
                                        } else {
                                            showAddCommand = true
                                        }
                                    },
                                )
                            }
                        } else {
                            items(displayed, key = { it.id }) { entry ->
                                EntryCard(
                                    entry = entry,
                                    connectionState = connectionState,
                                    isExpanded = entry.id in state.expandedEntryIds,
                                    isBusy = entry.id in state.busyEntryIds,
                                    onToggleExpand = { onToggleExpand(entry.id) },
                                    onStart = { onStart(entry.id) },
                                    onRestart = { onRestart(entry.id) },
                                    onStop = { onStop(entry.id) },
                                    onToggleAutostart = { checked -> onToggleAutostart(entry.id, checked) },
                                    onOpenConsole = { onOpenConsole(entry.id) },
                                    onRequestDelete = { pendingDelete = entry },
                                )
                            }
                        }
                    } else if (state.connectionError == null && state.isRefreshing) {
                        item {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 48.dp),
                            ) {
                                CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
                            }
                        }
                    }
                }
            }
        }
    }

    if (showGuide) {
        SetupGuideSheet(onDismiss = { showGuide = false })
    }

    if (showAddScript) {
        AddScriptDialog(
            isSubmitting = state.isSubmittingEntry,
            serverError = state.entryFormError,
            onDismiss = { showAddScript = false },
            onClearError = onClearEntryFormError,
            onSubmit = { name, filename, content, autostart ->
                onUploadScript(name, filename, content, autostart) {
                    showAddScript = false
                }
            },
        )
    }

    if (showAddCommand) {
        AddCommandDialog(
            availableShells = status?.availableShells.orEmpty(),
            isSubmitting = state.isSubmittingEntry,
            serverError = state.entryFormError,
            onDismiss = { showAddCommand = false },
            onClearError = onClearEntryFormError,
            onSubmit = { name, cmdText, shell, autostart ->
                onCreateCommand(name, cmdText, shell, autostart) {
                    showAddCommand = false
                }
            },
        )
    }

    state.consoleEntryId?.let { consoleId ->
        val fallbackEntry = remember(status, consoleId) {
            status?.scripts?.firstOrNull { it.id == consoleId }
                ?: status?.commands?.firstOrNull { it.id == consoleId }
        }
        ConsoleOutputSheet(
            fallbackEntry = fallbackEntry,
            outputData = state.consoleOutput,
            isLoading = state.isLoadingConsole,
            error = state.consoleError,
            onRefresh = onRefreshConsole,
            onClear = onClearConsole,
            onDismiss = onCloseConsole,
        )
    }

    pendingDelete?.let { entry ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text("Delete \"${entry.name}\"?") },
            text = {
                Text("This removes the entry from the helper and stops it if currently running.")
            },
            confirmButton = {
                Button(
                    onClick = {
                        onDeleteEntry(entry.id)
                        pendingDelete = null
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = ext.hardOff,
                        contentColor = MaterialTheme.colorScheme.onError,
                    ),
                ) {
                    Text(stringResource(R.string.action_delete))
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }) {
                    Text(stringResource(R.string.action_cancel))
                }
            },
        )
    }
}

@Composable
private fun DashboardHeader(
    isConfigured: Boolean,
    isRefreshing: Boolean,
    onOpenGuide: () -> Unit,
    onRefresh: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 6.dp, bottom = 2.dp),
    ) {
        Surface(
            shape = RoundedCornerShape(13.dp),
            color = MaterialTheme.colorScheme.primaryContainer,
            contentColor = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(40.dp),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Text(
                    text = ">_",
                    style = MaterialTheme.typography.titleSmall.copy(
                        fontFamily = JetBrainsMonoFamily,
                        fontWeight = FontWeight.Bold,
                    ),
                )
            }
        }
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = stringResource(R.string.app_name),
                style = MaterialTheme.typography.headlineSmall,
                color = MaterialTheme.colorScheme.onBackground,
            )
            Text(
                text = stringResource(R.string.tagline),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        IconButton(
            onClick = onOpenGuide,
            modifier = Modifier.testTag("guide_button"),
        ) {
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.HelpOutline,
                contentDescription = stringResource(R.string.cd_guide),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (isConfigured) {
            IconButton(
                onClick = onRefresh,
                enabled = !isRefreshing,
                modifier = Modifier.testTag("refresh_button"),
            ) {
                if (isRefreshing) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                    )
                } else {
                    Icon(
                        imageVector = Icons.Rounded.Refresh,
                        contentDescription = stringResource(R.string.cd_refresh),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        IconButton(
            onClick = onOpenSettings,
            modifier = Modifier.testTag("settings_button"),
        ) {
            Icon(
                imageVector = Icons.Rounded.Settings,
                contentDescription = stringResource(R.string.cd_settings),
                tint = MaterialTheme.colorScheme.onSurface,
            )
        }
    }
}

@Composable
private fun UnpairedHeroCard(
    onConfigure: () -> Unit,
    onOpenGuide: () -> Unit,
) {
    val previewPainter = if (LocalInspectionMode.current) {
        painterResource(R.drawable.img_pairing_hero_1798355416771)
    } else {
        null
    }

    Surface(
        shape = MaterialTheme.shapes.extraLarge,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        tonalElevation = 1.dp,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column {
            AsyncImage(
                model = R.drawable.img_pairing_hero_1798355416771,
                contentDescription = stringResource(R.string.cd_pairing_hero),
                placeholder = previewPainter,
                error = previewPainter,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(16f / 9f)
                    .clip(RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)),
            )

            Column(
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.padding(22.dp),
            ) {
                Text(
                    text = stringResource(R.string.empty_target_title),
                    style = MaterialTheme.typography.headlineSmall,
                )
                Text(
                    text = stringResource(R.string.empty_target_subtitle),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(4.dp))
                Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Button(
                        onClick = onConfigure,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 50.dp)
                            .testTag("pair_computer_button"),
                    ) {
                        Icon(Icons.Rounded.Link, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.action_settings))
                    }
                    OutlinedButton(
                        onClick = onOpenGuide,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier
                            .heightIn(min = 50.dp)
                            .testTag("open_setup_guide_button"),
                    ) {
                        Text(stringResource(R.string.action_guide))
                    }
                }
            }
        }
    }
}

@Composable
private fun TargetHeroCard(
    displayName: String,
    status: com.example.data.model.HelperStatus?,
    connectionError: String?,
    isRefreshing: Boolean,
    isConnectionBusy: Boolean,
    onKillConnection: () -> Unit,
    onReconnect: () -> Unit,
    onRetry: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    val ext = LocalRelayColors.current
    val gradient = Brush.linearGradient(
        colors = listOf(ext.heroGlowStart, ext.heroGlowEnd),
    )

    Surface(
        shape = MaterialTheme.shapes.extraLarge,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(
            1.dp,
            when {
                connectionError != null -> ext.hardOff.copy(alpha = 0.35f)
                status?.connectionState == ConnectionState.HARD_OFF -> ext.hardOff.copy(alpha = 0.4f)
                status?.connectionState == ConnectionState.SOFT_OFF -> ext.softOff.copy(alpha = 0.4f)
                status != null -> MaterialTheme.colorScheme.primary.copy(alpha = 0.28f)
                else -> MaterialTheme.colorScheme.outlineVariant
            },
        ),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("target_hero_card"),
    ) {
        Column(
            modifier = Modifier
                .background(gradient)
                .padding(20.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surface.copy(alpha = 0.65f),
                    modifier = Modifier.size(40.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Rounded.Computer,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(22.dp),
                        )
                    }
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = displayName,
                        style = MaterialTheme.typography.titleLarge,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val subtitle = when {
                        status != null -> "${status.connectedAddress.networkBadge} · ${status.connectedAddress.normalizedUrl}"
                        connectionError != null -> "Offline / unreachable"
                        else -> "Connecting…"
                    }
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            Spacer(Modifier.height(14.dp))

            if (connectionError != null && status == null) {
                Text(
                    text = connectionError,
                    style = MaterialTheme.typography.bodySmall,
                    color = ext.hardOff,
                )
                Spacer(Modifier.height(14.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(
                        onClick = onRetry,
                        enabled = !isRefreshing,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag("retry_connect_button"),
                    ) {
                        Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Retry")
                    }
                    OutlinedButton(
                        onClick = onOpenSettings,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp),
                    ) {
                        Text("Edit target")
                    }
                }
            } else if (status != null) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    when (status.connectionState) {
                        ConnectionState.ACTIVE -> StatusPill(
                            label = stringResource(R.string.state_active),
                            containerColor = ext.runningBg,
                            contentColor = ext.running,
                            showDot = true,
                            pulseDot = true,
                        )
                        ConnectionState.SOFT_OFF -> StatusPill(
                            label = stringResource(R.string.state_soft_off),
                            containerColor = ext.softOffBg,
                            contentColor = ext.softOff,
                        )
                        ConnectionState.HARD_OFF -> StatusPill(
                            label = stringResource(R.string.state_hard_off),
                            containerColor = ext.hardOffBg,
                            contentColor = ext.hardOff,
                            showLock = true,
                        )
                    }
                    StatusPill(
                        label = "${status.runningCount} running",
                        containerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.65f),
                        contentColor = MaterialTheme.colorScheme.onSurface,
                    )
                }

                Spacer(Modifier.height(10.dp))

                Text(
                    text = when (status.connectionState) {
                        ConnectionState.ACTIVE -> "Watchdog active · auto-starts and restarts enabled entries."
                        ConnectionState.SOFT_OFF -> stringResource(R.string.soft_off_connection_note)
                        ConnectionState.HARD_OFF -> stringResource(R.string.hard_off_connection_note)
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = when (status.connectionState) {
                        ConnectionState.HARD_OFF -> ext.hardOff
                        ConnectionState.SOFT_OFF -> ext.softOff
                        ConnectionState.ACTIVE -> MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )

                Spacer(Modifier.height(14.dp))

                when (status.connectionState) {
                    ConnectionState.ACTIVE -> {
                        OutlinedButton(
                            onClick = onKillConnection,
                            enabled = !isConnectionBusy,
                            shape = RoundedCornerShape(12.dp),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = ext.hardOff),
                            border = BorderStroke(1.dp, ext.hardOff.copy(alpha = 0.45f)),
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .testTag("kill_connection_button"),
                        ) {
                            if (isConnectionBusy) {
                                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                            } else {
                                Icon(Icons.Rounded.LinkOff, contentDescription = null, modifier = Modifier.size(18.dp))
                            }
                            Spacer(Modifier.width(8.dp))
                            Text(stringResource(R.string.action_kill_connection))
                        }
                    }
                    ConnectionState.SOFT_OFF -> {
                        Button(
                            onClick = onReconnect,
                            enabled = !isConnectionBusy,
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .testTag("reconnect_button"),
                        ) {
                            if (isConnectionBusy) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    strokeWidth = 2.dp,
                                    color = MaterialTheme.colorScheme.onPrimary,
                                )
                            } else {
                                Icon(Icons.Rounded.Link, contentDescription = null, modifier = Modifier.size(18.dp))
                            }
                            Spacer(Modifier.width(8.dp))
                            Text(stringResource(R.string.action_reconnect))
                        }
                    }
                    ConnectionState.HARD_OFF -> {
                        FilledTonalButton(
                            onClick = {},
                            enabled = false,
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .testTag("hard_off_locked_button"),
                        ) {
                            Icon(Icons.Rounded.Lock, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("Locked on target computer")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun EmptyCategoryCard(
    category: EntryCategory,
    canAdd: Boolean,
    onAdd: () -> Unit,
) {
    Surface(
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.padding(28.dp),
        ) {
            Icon(
                imageVector = if (category == EntryCategory.SCRIPT) Icons.Rounded.Code else Icons.Rounded.Terminal,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(34.dp),
            )
            Text(
                text = if (category == EntryCategory.SCRIPT) {
                    stringResource(R.string.empty_scripts_title)
                } else {
                    stringResource(R.string.empty_commands_title)
                },
                style = MaterialTheme.typography.titleMedium,
            )
            Text(
                text = if (category == EntryCategory.SCRIPT) {
                    stringResource(R.string.empty_scripts_subtitle)
                } else {
                    stringResource(R.string.empty_commands_subtitle)
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (canAdd) {
                Spacer(Modifier.height(6.dp))
                FilledTonalButton(
                    onClick = onAdd,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(
                        if (category == EntryCategory.SCRIPT) {
                            stringResource(R.string.action_add_script)
                        } else {
                            stringResource(R.string.action_add_command)
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun BannerCard(
    banner: FeedbackBanner,
    onDismiss: () -> Unit,
) {
    val ext = LocalRelayColors.current
    val (bg, fg, icon) = when (banner.tone) {
        BannerTone.SUCCESS -> Triple(ext.runningBg, ext.running, Icons.Rounded.CheckCircleOutline)
        BannerTone.WARNING -> Triple(ext.softOffBg, ext.softOff, Icons.Rounded.WarningAmber)
        BannerTone.ERROR -> Triple(ext.hardOffBg, ext.hardOff, Icons.Rounded.ErrorOutline)
        BannerTone.INFO -> Triple(
            MaterialTheme.colorScheme.primaryContainer,
            MaterialTheme.colorScheme.onPrimaryContainer,
            Icons.Rounded.CheckCircleOutline,
        )
    }
    Surface(
        color = bg,
        contentColor = fg,
        shape = MaterialTheme.shapes.medium,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("feedback_banner"),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(start = 14.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
        ) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(10.dp))
            Text(
                text = banner.text,
                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                modifier = Modifier.weight(1f),
            )
            IconButton(onClick = onDismiss) {
                Icon(Icons.Rounded.Close, contentDescription = "Dismiss", modifier = Modifier.size(18.dp))
            }
        }
    }
}
