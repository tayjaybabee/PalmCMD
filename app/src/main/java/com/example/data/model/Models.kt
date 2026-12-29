package com.example.data.model

import com.squareup.moshi.Json
import com.squareup.moshi.JsonClass

enum class ThemeMode(val label: String) {
    SYSTEM("System"),
    LIGHT("Light"),
    DARK("Dark"),
}

enum class ConnectionState {
    ACTIVE,
    SOFT_OFF,
    HARD_OFF;

    companion object {
        fun fromRaw(raw: String?): ConnectionState = when (raw?.uppercase()) {
            "SOFT_OFF" -> SOFT_OFF
            "HARD_OFF" -> HARD_OFF
            else -> ACTIVE
        }
    }
}

enum class StopSource {
    NONE,
    PHONE,
    LOCAL;

    companion object {
        fun fromRaw(raw: String?): StopSource = when (raw?.lowercase()) {
            "phone" -> PHONE
            "local" -> LOCAL
            else -> NONE
        }
    }
}

enum class EntryCategory(val label: String) {
    SCRIPT("Script"),
    COMMAND("Command"),
}

@JsonClass(generateAdapter = true)
data class TargetAddress(
    val id: String,
    val label: String,
    val url: String,
) {
    val normalizedUrl: String
        get() = normalizeBaseUrl(url)

    val networkBadge: String
        get() = when {
            label.isNotBlank() -> label.trim()
            isTailscaleAddress(url) -> "Tailscale"
            isLoopbackAddress(url) -> "Local"
            else -> "LAN"
        }
}

data class ComputerConfig(
    val displayName: String = "",
    val addresses: List<TargetAddress> = emptyList(),
    val pairingToken: String = "",
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
) {
    val isConfigured: Boolean
        get() = addresses.any { it.url.isNotBlank() } && pairingToken.isNotBlank()
}

@JsonClass(generateAdapter = true)
data class ShellOptionDto(
    val id: String,
    val label: String,
)

@JsonClass(generateAdapter = true)
data class ProcessChainNodeDto(
    val pid: Int,
    val ppid: Int = 0,
    val name: String = "",
    val cmdline: String = "",
    val depth: Int = 0,
    val alive: Boolean = false,
    val orphaned: Boolean = false,
) {
    fun toDomain(): ProcessChainNode = ProcessChainNode(
        pid = pid,
        ppid = ppid,
        name = name.ifBlank { pid.toString() },
        cmdline = cmdline,
        depth = depth.coerceAtLeast(0),
        alive = alive,
        orphaned = orphaned,
    )
}

data class ProcessChainNode(
    val pid: Int,
    val ppid: Int,
    val name: String,
    val cmdline: String,
    val depth: Int,
    val alive: Boolean,
    val orphaned: Boolean,
)

@JsonClass(generateAdapter = true)
data class PidHistoryDto(
    val pid: Int? = null,
    @Json(name = "started_at") val startedAt: String? = null,
    @Json(name = "ended_at") val endedAt: String? = null,
    @Json(name = "exit_code") val exitCode: Int? = null,
    val status: String = "stopped",
    val trigger: String? = null,
    @Json(name = "child_pids") val childPids: List<Int> = emptyList(),
    val chain: List<ProcessChainNodeDto> = emptyList(),
) {
    fun toDomain(): PidHistoryRecord = PidHistoryRecord(
        pid = pid,
        startedAt = startedAt,
        endedAt = endedAt,
        exitCode = exitCode,
        status = status,
        trigger = trigger ?: "—",
        childPids = childPids,
        chain = chain.map { it.toDomain() },
    )
}

data class PidHistoryRecord(
    val pid: Int?,
    val startedAt: String?,
    val endedAt: String?,
    val exitCode: Int?,
    val status: String,
    val trigger: String,
    val childPids: List<Int> = emptyList(),
    val chain: List<ProcessChainNode> = emptyList(),
)

@JsonClass(generateAdapter = true)
data class RunnerEntryDto(
    val id: String,
    val name: String,
    val category: String,
    val filename: String? = null,
    @Json(name = "command_text") val commandText: String? = null,
    val shell: String? = "auto",
    val status: String = "stopped",
    val pid: Int? = null,
    @Json(name = "last_pid") val lastPid: Int? = null,
    @Json(name = "child_pids") val childPids: List<Int> = emptyList(),
    @Json(name = "process_chain") val processChain: List<ProcessChainNodeDto> = emptyList(),
    @Json(name = "active_children_count") val activeChildrenCount: Int = 0,
    @Json(name = "orphaned_children_count") val orphanedChildrenCount: Int = 0,
    @Json(name = "last_exit_code") val lastExitCode: Int? = null,
    @Json(name = "uptime_seconds") val uptimeSeconds: Long? = null,
    @Json(name = "pid_history") val pidHistory: List<PidHistoryDto> = emptyList(),
    @Json(name = "last_started_at") val lastStartedAt: String? = null,
    @Json(name = "last_check_result") val lastCheckResult: String? = null,
    val autostart: Boolean = false,
    @Json(name = "stop_source") val stopSource: String = "none",
    @Json(name = "desired_state") val desiredState: String = "stopped",
    @Json(name = "created_by") val createdBy: String = "phone",
    @Json(name = "created_at") val createdAt: String? = null,
) {
    fun toDomain(): RunnerEntry = RunnerEntry(
        id = id,
        name = name,
        category = if (category == "command") EntryCategory.COMMAND else EntryCategory.SCRIPT,
        filename = filename,
        commandText = commandText,
        shell = shell?.takeIf { it.isNotBlank() } ?: "auto",
        isRunning = status.equals("running", ignoreCase = true),
        pid = pid,
        lastPid = lastPid,
        childPids = childPids,
        processChain = processChain.map { it.toDomain() },
        activeChildrenCount = if (activeChildrenCount > 0) activeChildrenCount else childPids.size,
        orphanedChildrenCount = orphanedChildrenCount,
        lastExitCode = lastExitCode,
        uptimeSeconds = uptimeSeconds,
        pidHistory = pidHistory.map { it.toDomain() },
        lastStartedAt = lastStartedAt,
        lastCheckResult = lastCheckResult ?: "never started",
        autostart = autostart,
        stopSource = StopSource.fromRaw(stopSource),
        createdBy = createdBy,
    )
}

data class RunnerEntry(
    val id: String,
    val name: String,
    val category: EntryCategory,
    val filename: String?,
    val commandText: String?,
    val shell: String = "auto",
    val isRunning: Boolean,
    val pid: Int?,
    val lastPid: Int? = null,
    val childPids: List<Int> = emptyList(),
    val processChain: List<ProcessChainNode> = emptyList(),
    val activeChildrenCount: Int = 0,
    val orphanedChildrenCount: Int = 0,
    val lastExitCode: Int? = null,
    val uptimeSeconds: Long? = null,
    val pidHistory: List<PidHistoryRecord> = emptyList(),
    val lastStartedAt: String?,
    val lastCheckResult: String,
    val autostart: Boolean,
    val stopSource: StopSource,
    val createdBy: String,
) {
    val isHardOff: Boolean get() = stopSource == StopSource.LOCAL
    val isSoftOff: Boolean get() = !isRunning && stopSource == StopSource.PHONE
    val hasActiveChain: Boolean get() = isRunning || activeChildrenCount > 0 || childPids.isNotEmpty()
}

@JsonClass(generateAdapter = true)
data class HelperStatusDto(
    @Json(name = "api_version") val apiVersion: String = "1.0",
    val hostname: String = "",
    val platform: String = "",
    @Json(name = "helper_started_at") val helperStartedAt: String = "",
    @Json(name = "connection_state") val connectionState: String = "ACTIVE",
    @Json(name = "connection_changed_by") val connectionChangedBy: String = "computer",
    @Json(name = "connection_changed_at") val connectionChangedAt: String = "",
    @Json(name = "watchdog_active") val watchdogActive: Boolean = true,
    @Json(name = "running_count") val runningCount: Int = 0,
    @Json(name = "available_shells") val availableShells: List<ShellOptionDto> = emptyList(),
    val scripts: List<RunnerEntryDto> = emptyList(),
    val commands: List<RunnerEntryDto> = emptyList(),
) {
    fun toDomain(connectedAddress: TargetAddress): HelperStatus = HelperStatus(
        apiVersion = apiVersion,
        hostname = hostname,
        platform = platform,
        helperStartedAt = helperStartedAt,
        connectionState = ConnectionState.fromRaw(connectionState),
        connectionChangedBy = connectionChangedBy,
        watchdogActive = watchdogActive,
        runningCount = runningCount,
        availableShells = availableShells.ifEmpty {
            listOf(
                ShellOptionDto("auto", "Default"),
                ShellOptionDto("pwsh", "PowerShell 7"),
                ShellOptionDto("powershell", "PowerShell"),
                ShellOptionDto("cmd", "CMD"),
                ShellOptionDto("bash", "Bash"),
                ShellOptionDto("sh", "sh"),
            )
        },
        scripts = scripts.map { it.toDomain() },
        commands = commands.map { it.toDomain() },
        connectedAddress = connectedAddress,
    )
}

data class HelperStatus(
    val apiVersion: String,
    val hostname: String,
    val platform: String,
    val helperStartedAt: String,
    val connectionState: ConnectionState,
    val connectionChangedBy: String,
    val watchdogActive: Boolean,
    val runningCount: Int,
    val availableShells: List<ShellOptionDto>,
    val scripts: List<RunnerEntry>,
    val commands: List<RunnerEntry>,
    val connectedAddress: TargetAddress,
)

@JsonClass(generateAdapter = true)
data class EntryOutputDto(
    val entry: RunnerEntryDto? = null,
    val output: String = "",
    val truncated: Boolean = false,
    @Json(name = "byte_size") val byteSize: Long = 0L,
    @Json(name = "updated_at") val updatedAt: String? = null,
) {
    fun toDomain(): EntryOutput? = entry?.let {
        EntryOutput(
            entry = it.toDomain(),
            output = output,
            truncated = truncated,
            byteSize = byteSize,
            updatedAt = updatedAt,
        )
    }
}

data class EntryOutput(
    val entry: RunnerEntry,
    val output: String,
    val truncated: Boolean,
    val byteSize: Long,
    val updatedAt: String?,
)

@JsonClass(generateAdapter = true)
data class EntryResponseDto(
    val message: String = "",
    val entry: RunnerEntryDto? = null,
)

@JsonClass(generateAdapter = true)
data class ConnectionActionResponseDto(
    val message: String = "",
    val status: HelperStatusDto? = null,
)

@JsonClass(generateAdapter = true)
data class ErrorResponseDto(
    val error: String = "",
    val message: String = "",
)

@JsonClass(generateAdapter = true)
data class HealthDto(
    val ok: Boolean = false,
    @Json(name = "api_version") val apiVersion: String = "",
    val hostname: String = "",
)

data class AddressProbeResult(
    val address: TargetAddress,
    val reachable: Boolean,
    val latencyMs: Long? = null,
    val detail: String,
)

@JsonClass(generateAdapter = true)
data class ScriptUploadRequestDto(
    val name: String,
    val filename: String,
    val content: String,
    val autostart: Boolean,
)

@JsonClass(generateAdapter = true)
data class CommandCreateRequestDto(
    val name: String,
    @Json(name = "command_text") val commandText: String,
    val autostart: Boolean,
    val shell: String = "auto",
)

@JsonClass(generateAdapter = true)
data class AutostartRequestDto(
    val autostart: Boolean,
)

fun normalizeBaseUrl(raw: String): String {
    val trimmed = raw.trim().trimEnd('/')
    if (trimmed.isEmpty()) return ""
    return if (trimmed.startsWith("http://", ignoreCase = true) ||
        trimmed.startsWith("https://", ignoreCase = true)
    ) {
        trimmed
    } else {
        "http://$trimmed"
    }
}

val ALLOWED_SCRIPT_EXTENSIONS = setOf(".py", ".sh", ".bash", ".zsh", ".fish", ".ps1", ".bat", ".cmd")

fun isAllowedScriptExtension(filename: String): Boolean {
    val lower = filename.trim().lowercase()
    return ALLOWED_SCRIPT_EXTENSIONS.any { lower.endsWith(it) }
}

private fun isTailscaleAddress(raw: String): Boolean {
    val lower = raw.lowercase()
    if (lower.contains(".ts.net")) return true
    val host = normalizeBaseUrl(raw).removePrefix("http://").removePrefix("https://").substringBefore("/").substringBefore(":")
    val parts = host.split(".")
    if (parts.size == 4) {
        val first = parts[0].toIntOrNull()
        val second = parts[1].toIntOrNull()
        if (first == 100 && second != null && second in 64..127) return true
    }
    return false
}

private fun isLoopbackAddress(raw: String): Boolean {
    val lower = raw.lowercase()
    return lower.contains("127.0.0.1") || lower.contains("localhost") || lower.contains("[::1]")
}
