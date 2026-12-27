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
data class RunnerEntryDto(
    val id: String,
    val name: String,
    val category: String,
    val filename: String? = null,
    @Json(name = "command_text") val commandText: String? = null,
    val status: String = "stopped",
    val pid: Int? = null,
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
        isRunning = status.equals("running", ignoreCase = true),
        pid = pid,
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
    val isRunning: Boolean,
    val pid: Int?,
    val lastStartedAt: String?,
    val lastCheckResult: String,
    val autostart: Boolean,
    val stopSource: StopSource,
    val createdBy: String,
) {
    val isHardOff: Boolean get() = stopSource == StopSource.LOCAL
    val isSoftOff: Boolean get() = !isRunning && stopSource == StopSource.PHONE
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
    val scripts: List<RunnerEntry>,
    val commands: List<RunnerEntry>,
    val connectedAddress: TargetAddress,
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

fun isAllowedScriptExtension(filename: String): Boolean {
    val lower = filename.trim().lowercase()
    return lower.endsWith(".py") || lower.endsWith(".sh")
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
