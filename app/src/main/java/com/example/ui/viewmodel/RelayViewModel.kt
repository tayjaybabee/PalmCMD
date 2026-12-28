package com.example.ui.viewmodel

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.model.AddressProbeResult
import com.example.data.model.ComputerConfig
import com.example.data.model.EntryCategory
import com.example.data.model.EntryOutput
import com.example.data.model.HelperStatus
import com.example.data.model.RunnerEntry
import com.example.data.model.TargetAddress
import com.example.data.model.ThemeMode
import com.example.data.model.isAllowedScriptExtension
import com.example.data.prefs.ConfigRepository
import com.example.data.remote.ApiResult
import com.example.data.remote.HelperApiClient
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class RelayScreen {
    DASHBOARD,
    SETTINGS,
}

enum class BannerTone {
    INFO,
    SUCCESS,
    WARNING,
    ERROR,
}

data class FeedbackBanner(
    val text: String,
    val tone: BannerTone,
    val id: Long = System.nanoTime(),
)

data class RelayUiState(
    val config: ComputerConfig = ComputerConfig(),
    val configLoaded: Boolean = false,
    val screen: RelayScreen = RelayScreen.DASHBOARD,
    val activeCategory: EntryCategory = EntryCategory.SCRIPT,
    val status: HelperStatus? = null,
    val isRefreshing: Boolean = false,
    val isConnectionBusy: Boolean = false,
    val busyEntryIds: Set<String> = emptySet(),
    val expandedEntryIds: Set<String> = emptySet(),
    val connectionError: String? = null,
    val banner: FeedbackBanner? = null,
    val probeResults: List<AddressProbeResult> = emptyList(),
    val isProbing: Boolean = false,
    val isSubmittingEntry: Boolean = false,
    val entryFormError: String? = null,
    val consoleEntryId: String? = null,
    val consoleOutput: EntryOutput? = null,
    val isLoadingConsole: Boolean = false,
    val consoleError: String? = null,
)

class RelayViewModel(application: Application) : AndroidViewModel(application) {

    private val repo = ConfigRepository(application.applicationContext)
    private val api = HelperApiClient()

    private val _uiState = MutableStateFlow(RelayUiState())
    val uiState: StateFlow<RelayUiState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch {
            repo.configFlow.collect { cfg ->
                val wasLoaded = _uiState.value.configLoaded
                _uiState.update { it.copy(config = cfg, configLoaded = true) }
                if (!wasLoaded && cfg.isConfigured) {
                    refreshStatus()
                }
            }
        }
    }

    fun openSettings() {
        _uiState.update { it.copy(screen = RelayScreen.SETTINGS, probeResults = emptyList()) }
    }

    fun backToDashboard() {
        _uiState.update { it.copy(screen = RelayScreen.DASHBOARD) }
    }

    fun selectCategory(category: EntryCategory) {
        _uiState.update { it.copy(activeCategory = category) }
    }

    fun toggleExpanded(entryId: String) {
        _uiState.update { state ->
            val next = if (entryId in state.expandedEntryIds) {
                state.expandedEntryIds - entryId
            } else {
                state.expandedEntryIds + entryId
            }
            state.copy(expandedEntryIds = next)
        }
    }

    fun dismissBanner() {
        _uiState.update { it.copy(banner = null) }
    }

    fun clearEntryFormError() {
        _uiState.update { it.copy(entryFormError = null) }
    }

    fun setThemeMode(mode: ThemeMode) {
        viewModelScope.launch {
            repo.saveThemeMode(mode)
        }
    }

    fun saveTargetComputer(
        displayName: String,
        addresses: List<TargetAddress>,
        pairingToken: String,
    ) {
        val cleaned = addresses.filter { it.url.isNotBlank() }
        if (cleaned.isEmpty()) {
            showBanner("Add at least one LAN or Tailscale address.", BannerTone.ERROR)
            return
        }
        if (pairingToken.isBlank()) {
            showBanner("Enter the pairing token shown on the target computer.", BannerTone.ERROR)
            return
        }
        viewModelScope.launch {
            repo.saveTargetComputer(displayName, cleaned, pairingToken)
            val updated = _uiState.value.config.copy(
                displayName = displayName.trim(),
                addresses = cleaned,
                pairingToken = pairingToken.trim(),
            )
            _uiState.update {
                it.copy(
                    config = updated,
                    screen = RelayScreen.DASHBOARD,
                    status = null,
                    connectionError = null,
                )
            }
            refreshStatus(updated)
        }
    }

    fun testAddresses(addresses: List<TargetAddress>) {
        val nonEmpty = addresses.filter { it.url.isNotBlank() }
        if (nonEmpty.isEmpty()) {
            showBanner("Add at least one address to test.", BannerTone.WARNING)
            return
        }
        viewModelScope.launch {
            _uiState.update { it.copy(isProbing = true, probeResults = emptyList()) }
            val results = api.probeAddresses(nonEmpty)
            _uiState.update { it.copy(isProbing = false, probeResults = results) }
        }
    }

    fun refreshStatus(overrideConfig: ComputerConfig? = null) {
        val cfg = overrideConfig ?: _uiState.value.config
        if (!cfg.isConfigured) return
        viewModelScope.launch {
            _uiState.update { it.copy(isRefreshing = true, connectionError = null) }
            when (val res = api.fetchStatus(cfg)) {
                is ApiResult.Success -> _uiState.update {
                    it.copy(isRefreshing = false, status = res.data, connectionError = null)
                }
                is ApiResult.Error -> _uiState.update {
                    it.copy(isRefreshing = false, connectionError = res.message)
                }
            }
        }
    }

    fun killConnection() {
        val cfg = _uiState.value.config
        if (!cfg.isConfigured) return
        viewModelScope.launch {
            _uiState.update { it.copy(isConnectionBusy = true) }
            when (val res = api.killConnection(cfg)) {
                is ApiResult.Success -> _uiState.update {
                    it.copy(
                        isConnectionBusy = false,
                        status = res.data,
                        banner = FeedbackBanner(
                            res.message.ifBlank { "Connection paused (soft off). Running processes keep running unmanaged." },
                            BannerTone.WARNING,
                        ),
                    )
                }
                is ApiResult.Error -> _uiState.update {
                    it.copy(
                        isConnectionBusy = false,
                        banner = FeedbackBanner(
                            res.message,
                            if (res.isAuthorityBlock) BannerTone.ERROR else BannerTone.WARNING,
                        ),
                    )
                }
            }
        }
    }

    fun reconnect() {
        val cfg = _uiState.value.config
        if (!cfg.isConfigured) return
        viewModelScope.launch {
            _uiState.update { it.copy(isConnectionBusy = true) }
            when (val res = api.reconnect(cfg)) {
                is ApiResult.Success -> _uiState.update {
                    it.copy(
                        isConnectionBusy = false,
                        status = res.data,
                        banner = FeedbackBanner(
                            res.message.ifBlank { "Connection and watchdog are active." },
                            BannerTone.SUCCESS,
                        ),
                    )
                }
                is ApiResult.Error -> _uiState.update {
                    it.copy(
                        isConnectionBusy = false,
                        banner = FeedbackBanner(
                            res.message,
                            if (res.isAuthorityBlock) BannerTone.ERROR else BannerTone.WARNING,
                        ),
                    )
                }
            }
        }
    }

    fun startEntry(entryId: String, restart: Boolean = false) {
        val cfg = _uiState.value.config
        if (!cfg.isConfigured) return
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    busyEntryIds = it.busyEntryIds + entryId,
                    banner = FeedbackBanner("Starting and verifying PID…", BannerTone.INFO),
                )
            }
            val res = if (restart) api.restartEntry(cfg, entryId) else api.startEntry(cfg, entryId)
            when (res) {
                is ApiResult.Success -> {
                    val tone = if (res.data.isRunning) BannerTone.SUCCESS else BannerTone.WARNING
                    applyUpdatedEntry(res.data)
                    _uiState.update {
                        it.copy(
                            busyEntryIds = it.busyEntryIds - entryId,
                            banner = FeedbackBanner(res.message.ifBlank { res.data.lastCheckResult }, tone),
                        )
                    }
                }
                is ApiResult.Error -> {
                    _uiState.update {
                        it.copy(
                            busyEntryIds = it.busyEntryIds - entryId,
                            banner = FeedbackBanner(res.message, BannerTone.ERROR),
                        )
                    }
                }
            }
        }
    }

    fun stopEntry(entryId: String) {
        val cfg = _uiState.value.config
        if (!cfg.isConfigured) return
        viewModelScope.launch {
            _uiState.update { it.copy(busyEntryIds = it.busyEntryIds + entryId) }
            when (val res = api.stopEntry(cfg, entryId)) {
                is ApiResult.Success -> {
                    applyUpdatedEntry(res.data)
                    _uiState.update {
                        it.copy(
                            busyEntryIds = it.busyEntryIds - entryId,
                            banner = FeedbackBanner("Stopped by phone (soft off). Tap Start to re-enable.", BannerTone.WARNING),
                        )
                    }
                }
                is ApiResult.Error -> {
                    _uiState.update {
                        it.copy(
                            busyEntryIds = it.busyEntryIds - entryId,
                            banner = FeedbackBanner(res.message, BannerTone.ERROR),
                        )
                    }
                }
            }
        }
    }

    fun toggleAutostart(entryId: String, autostart: Boolean) {
        val cfg = _uiState.value.config
        if (!cfg.isConfigured) return
        viewModelScope.launch {
            _uiState.update { it.copy(busyEntryIds = it.busyEntryIds + entryId) }
            when (val res = api.setAutostart(cfg, entryId, autostart)) {
                is ApiResult.Success -> {
                    applyUpdatedEntry(res.data)
                    _uiState.update {
                        it.copy(
                            busyEntryIds = it.busyEntryIds - entryId,
                            banner = FeedbackBanner(
                                if (autostart) "Will start when helper starts." else "Autostart turned off.",
                                BannerTone.INFO,
                            ),
                        )
                    }
                }
                is ApiResult.Error -> {
                    _uiState.update {
                        it.copy(
                            busyEntryIds = it.busyEntryIds - entryId,
                            banner = FeedbackBanner(res.message, BannerTone.ERROR),
                        )
                    }
                }
            }
        }
    }

    fun uploadScript(
        name: String,
        filename: String,
        content: String,
        autostart: Boolean,
        onDone: () -> Unit,
    ) {
        if (name.isBlank()) {
            _uiState.update { it.copy(entryFormError = "Enter a display name for the script.") }
            return
        }
        if (filename.isBlank()) {
            _uiState.update { it.copy(entryFormError = "Pick a supported script file first.") }
            return
        }
        if (!isAllowedScriptExtension(filename)) {
            _uiState.update { it.copy(entryFormError = "Unsupported script type. Allowed: .py, .sh, .bash, .zsh, .fish, .ps1, .bat, .cmd.") }
            return
        }
        val cfg = _uiState.value.config
        viewModelScope.launch {
            _uiState.update { it.copy(isSubmittingEntry = true, entryFormError = null) }
            when (val res = api.uploadScript(cfg, name.trim(), filename.trim(), content, autostart)) {
                is ApiResult.Success -> {
                    _uiState.update {
                        it.copy(
                            isSubmittingEntry = false,
                            activeCategory = EntryCategory.SCRIPT,
                            expandedEntryIds = it.expandedEntryIds + res.data.id,
                            banner = FeedbackBanner(res.message.ifBlank { "Script uploaded." }, BannerTone.SUCCESS),
                        )
                    }
                    refreshStatus(cfg)
                    onDone()
                }
                is ApiResult.Error -> {
                    _uiState.update { it.copy(isSubmittingEntry = false, entryFormError = res.message) }
                }
            }
        }
    }

    fun createCommand(
        name: String,
        commandText: String,
        shell: String,
        autostart: Boolean,
        onDone: () -> Unit,
    ) {
        if (name.isBlank()) {
            _uiState.update { it.copy(entryFormError = "Enter a display name for the command.") }
            return
        }
        if (commandText.isBlank()) {
            _uiState.update { it.copy(entryFormError = "Enter a shell command to run.") }
            return
        }
        val cfg = _uiState.value.config
        viewModelScope.launch {
            _uiState.update { it.copy(isSubmittingEntry = true, entryFormError = null) }
            when (val res = api.createCommand(cfg, name.trim(), commandText.trim(), autostart, shell)) {
                is ApiResult.Success -> {
                    _uiState.update {
                        it.copy(
                            isSubmittingEntry = false,
                            activeCategory = EntryCategory.COMMAND,
                            expandedEntryIds = it.expandedEntryIds + res.data.id,
                            banner = FeedbackBanner(res.message.ifBlank { "Command added." }, BannerTone.SUCCESS),
                        )
                    }
                    refreshStatus(cfg)
                    onDone()
                }
                is ApiResult.Error -> {
                    _uiState.update { it.copy(isSubmittingEntry = false, entryFormError = res.message) }
                }
            }
        }
    }

    fun openConsole(entryId: String) {
        _uiState.update {
            it.copy(
                consoleEntryId = entryId,
                consoleOutput = null,
                consoleError = null,
                isLoadingConsole = true,
            )
        }
        refreshConsole(entryId)
    }

    fun refreshConsole(overrideEntryId: String? = null) {
        val entryId = overrideEntryId ?: _uiState.value.consoleEntryId ?: return
        val cfg = _uiState.value.config
        if (!cfg.isConfigured) return
        viewModelScope.launch {
            _uiState.update { it.copy(isLoadingConsole = true, consoleError = null) }
            when (val res = api.fetchEntryOutput(cfg, entryId)) {
                is ApiResult.Success -> {
                    applyUpdatedEntry(res.data.entry)
                    _uiState.update {
                        it.copy(
                            isLoadingConsole = false,
                            consoleOutput = res.data,
                            consoleError = null,
                        )
                    }
                }
                is ApiResult.Error -> {
                    _uiState.update {
                        it.copy(
                            isLoadingConsole = false,
                            consoleError = res.message,
                        )
                    }
                }
            }
        }
    }

    fun clearConsole() {
        val entryId = _uiState.value.consoleEntryId ?: return
        val cfg = _uiState.value.config
        if (!cfg.isConfigured) return
        viewModelScope.launch {
            _uiState.update { it.copy(isLoadingConsole = true) }
            when (val res = api.clearEntryOutput(cfg, entryId)) {
                is ApiResult.Success -> refreshConsole(entryId)
                is ApiResult.Error -> _uiState.update {
                    it.copy(isLoadingConsole = false, consoleError = res.message)
                }
            }
        }
    }

    fun closeConsole() {
        _uiState.update {
            it.copy(
                consoleEntryId = null,
                consoleOutput = null,
                consoleError = null,
                isLoadingConsole = false,
            )
        }
    }

    fun deleteEntry(entryId: String) {
        val cfg = _uiState.value.config
        if (!cfg.isConfigured) return
        viewModelScope.launch {
            _uiState.update { it.copy(busyEntryIds = it.busyEntryIds + entryId) }
            when (val res = api.deleteEntry(cfg, entryId)) {
                is ApiResult.Success -> {
                    _uiState.update {
                        it.copy(
                            busyEntryIds = it.busyEntryIds - entryId,
                            expandedEntryIds = it.expandedEntryIds - entryId,
                            banner = FeedbackBanner("Entry deleted.", BannerTone.INFO),
                        )
                    }
                    refreshStatus(cfg)
                }
                is ApiResult.Error -> {
                    _uiState.update {
                        it.copy(
                            busyEntryIds = it.busyEntryIds - entryId,
                            banner = FeedbackBanner(res.message, BannerTone.ERROR),
                        )
                    }
                }
            }
        }
    }

    private fun applyUpdatedEntry(updated: RunnerEntry) {
        _uiState.update { state ->
            val current = state.status ?: return@update state
            val scripts = if (updated.category == EntryCategory.SCRIPT) {
                current.scripts.map { if (it.id == updated.id) updated else it }
            } else {
                current.scripts
            }
            val commands = if (updated.category == EntryCategory.COMMAND) {
                current.commands.map { if (it.id == updated.id) updated else it }
            } else {
                current.commands
            }
            val runningCount = (scripts + commands).count { it.isRunning }
            state.copy(status = current.copy(scripts = scripts, commands = commands, runningCount = runningCount))
        }
    }

    private fun showBanner(text: String, tone: BannerTone) {
        _uiState.update { it.copy(banner = FeedbackBanner(text, tone)) }
    }
}
