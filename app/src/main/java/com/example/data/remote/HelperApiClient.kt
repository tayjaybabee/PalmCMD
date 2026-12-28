package com.example.data.remote

import com.example.data.model.AddressProbeResult
import com.example.data.model.AutostartRequestDto
import com.example.data.model.CommandCreateRequestDto
import com.example.data.model.ComputerConfig
import com.example.data.model.ConnectionActionResponseDto
import com.example.data.model.ErrorResponseDto
import com.example.data.model.HealthDto
import com.example.data.model.HelperStatus
import com.example.data.model.HelperStatusDto
import com.example.data.model.RunnerEntry
import com.example.data.model.ScriptUploadRequestDto
import com.example.data.model.TargetAddress
import com.example.data.model.EntryOutput
import com.example.data.model.EntryOutputDto
import com.example.data.model.EntryResponseDto
import com.squareup.moshi.Moshi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit

sealed class ApiResult<out T> {
    data class Success<T>(val data: T, val message: String = "") : ApiResult<T>()
    data class Error(
        val message: String,
        val httpCode: Int? = null,
        val isAuthorityBlock: Boolean = false,
        val isUnauthorized: Boolean = false,
    ) : ApiResult<Nothing>()
}

class HelperApiClient {

    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()
    private val moshi = Moshi.Builder().build()

    private val statusAdapter = moshi.adapter(HelperStatusDto::class.java)
    private val entryRespAdapter = moshi.adapter(EntryResponseDto::class.java)
    private val outputAdapter = moshi.adapter(EntryOutputDto::class.java)
    private val connRespAdapter = moshi.adapter(ConnectionActionResponseDto::class.java)
    private val errorAdapter = moshi.adapter(ErrorResponseDto::class.java)
    private val healthAdapter = moshi.adapter(HealthDto::class.java)
    private val uploadAdapter = moshi.adapter(ScriptUploadRequestDto::class.java)
    private val cmdAdapter = moshi.adapter(CommandCreateRequestDto::class.java)
    private val autoAdapter = moshi.adapter(AutostartRequestDto::class.java)

    private val probeClient = OkHttpClient.Builder()
        .connectTimeout(2500, TimeUnit.MILLISECONDS)
        .readTimeout(2500, TimeUnit.MILLISECONDS)
        .writeTimeout(2500, TimeUnit.MILLISECONDS)
        .build()

    private val actionClient = OkHttpClient.Builder()
        .connectTimeout(3000, TimeUnit.MILLISECONDS)
        .readTimeout(15000, TimeUnit.MILLISECONDS) // Allows helper's PID check delay
        .writeTimeout(10000, TimeUnit.MILLISECONDS)
        .build()

    private fun parseErrorMessage(body: String, fallback: String): String {
        val parsed = runCatching { errorAdapter.fromJson(body) }.getOrNull()
        return parsed?.message?.takeIf { it.isNotBlank() } ?: fallback
    }

    /**
     * Tries each configured address in order until one responds to an HTTP call.
     * Auth/authority errors (401/403/400/409) stop failover immediately because the helper IS reachable.
     */
    private suspend fun <T> executeWithFailover(
        config: ComputerConfig,
        path: String,
        method: String = "GET",
        jsonBody: String? = null,
        client: OkHttpClient = actionClient,
        onSuccess: (TargetAddress, Int, String) -> ApiResult<T>,
    ): ApiResult<T> = withContext(Dispatchers.IO) {
        val addresses = config.addresses.filter { it.normalizedUrl.isNotBlank() }
        if (addresses.isEmpty()) {
            return@withContext ApiResult.Error("Add at least one LAN or Tailscale address in Target Computer settings.")
        }
        if (config.pairingToken.isBlank()) {
            return@withContext ApiResult.Error("Enter the pairing token shown on the target computer.")
        }

        val failures = mutableListOf<String>()
        for (addr in addresses) {
            val base = addr.normalizedUrl
            val url = "$base$path"
            val reqBuilder = Request.Builder()
                .url(url)
                .header("Authorization", "Bearer ${config.pairingToken.trim()}")
            when (method) {
                "POST" -> reqBuilder.post((jsonBody ?: "{}").toRequestBody(jsonMediaType))
                "DELETE" -> reqBuilder.delete()
                else -> reqBuilder.get()
            }

            try {
                client.newCall(reqBuilder.build()).execute().use { response ->
                    val body = response.body?.string().orEmpty()
                    if (response.isSuccessful) {
                        return@withContext onSuccess(addr, response.code, body)
                    }
                    val msg = parseErrorMessage(body, "Helper returned HTTP ${response.code}.")
                    return@withContext ApiResult.Error(
                        message = msg,
                        httpCode = response.code,
                        isAuthorityBlock = response.code == 403,
                        isUnauthorized = response.code == 401,
                    )
                }
            } catch (e: IOException) {
                failures.add("${addr.networkBadge} (${addr.normalizedUrl}): ${e.message ?: "unreachable"}")
            } catch (e: IllegalArgumentException) {
                failures.add("${addr.networkBadge}: invalid address format")
            }
        }

        val failureBlock = failures.joinToString("\n")
        val hint = if (hasLikelySubnetMismatch(failureBlock)) {
            "\n\nTip: Your phone and target IP appear to be on different subnets. Pick the computer's matching LAN IP (same first 3 numbers) or its Tailscale IP, and verify Windows Firewall allows inbound TCP on that port."
        } else {
            "\n\nTip: Check that your phone and computer share the same Wi-Fi/Tailscale network and that the computer's firewall allows inbound TCP on that port."
        }
        ApiResult.Error(
            message = "Could not reach target computer. Tried:\n$failureBlock$hint",
        )
    }

    private fun hasLikelySubnetMismatch(errorText: String): Boolean {
        val pattern = Regex("""(\d{1,3}\.\d{1,3}\.\d{1,3})\.\d{1,3}""")
        val prefixes = pattern.findAll(errorText).map { it.groupValues[1] }.toSet()
        return prefixes.size >= 2
    }

    suspend fun probeAddresses(addresses: List<TargetAddress>): List<AddressProbeResult> =
        withContext(Dispatchers.IO) {
            addresses.filter { it.normalizedUrl.isNotBlank() }.map { addr ->
                val url = "${addr.normalizedUrl}/api/v1/health"
                val start = System.nanoTime()
                try {
                    val req = Request.Builder().url(url).get().build()
                    probeClient.newCall(req).execute().use { res ->
                        val ms = (System.nanoTime() - start) / 1_000_000L
                        val body = res.body?.string().orEmpty()
                        if (res.isSuccessful) {
                            val health = runCatching { healthAdapter.fromJson(body) }.getOrNull()
                            val host = health?.hostname?.takeIf { it.isNotBlank() } ?: "helper"
                            AddressProbeResult(addr, true, ms, "Reachable ($host · ${ms}ms)")
                        } else {
                            val err = parseErrorMessage(body, "HTTP ${res.code}")
                            AddressProbeResult(addr, false, ms, err)
                        }
                    }
                } catch (e: IOException) {
                    AddressProbeResult(addr, false, null, e.message ?: "Unreachable")
                } catch (e: IllegalArgumentException) {
                    AddressProbeResult(addr, false, null, "Invalid URL")
                }
            }
        }

    suspend fun fetchStatus(config: ComputerConfig): ApiResult<HelperStatus> =
        executeWithFailover(config, "/api/v1/status", client = probeClient) { addr, _, body ->
            val dto = statusAdapter.fromJson(body)
                ?: return@executeWithFailover ApiResult.Error("Invalid status response from helper.")
            ApiResult.Success(dto.toDomain(addr))
        }

    suspend fun killConnection(config: ComputerConfig): ApiResult<HelperStatus> =
        executeWithFailover(config, "/api/v1/connection/kill", method = "POST") { addr, _, body ->
            val dto = connRespAdapter.fromJson(body)
            val status = dto?.status?.toDomain(addr)
                ?: return@executeWithFailover ApiResult.Error("Unexpected response when killing connection.")
            ApiResult.Success(status, dto.message)
        }

    suspend fun reconnect(config: ComputerConfig): ApiResult<HelperStatus> =
        executeWithFailover(config, "/api/v1/connection/reconnect", method = "POST") { addr, _, body ->
            val dto = connRespAdapter.fromJson(body)
            val status = dto?.status?.toDomain(addr)
                ?: return@executeWithFailover ApiResult.Error("Unexpected response when reconnecting.")
            ApiResult.Success(status, dto.message)
        }

    suspend fun startEntry(config: ComputerConfig, entryId: String): ApiResult<RunnerEntry> =
        executeWithFailover(config, "/api/v1/entries/$entryId/start", method = "POST") { _, _, body ->
            val dto = entryRespAdapter.fromJson(body)
            val entry = dto?.entry?.toDomain()
                ?: return@executeWithFailover ApiResult.Error("Unexpected response when starting entry.")
            ApiResult.Success(entry, dto.message)
        }

    suspend fun restartEntry(config: ComputerConfig, entryId: String): ApiResult<RunnerEntry> =
        executeWithFailover(config, "/api/v1/entries/$entryId/restart", method = "POST") { _, _, body ->
            val dto = entryRespAdapter.fromJson(body)
            val entry = dto?.entry?.toDomain()
                ?: return@executeWithFailover ApiResult.Error("Unexpected response when restarting entry.")
            ApiResult.Success(entry, dto.message)
        }

    suspend fun stopEntry(config: ComputerConfig, entryId: String): ApiResult<RunnerEntry> =
        executeWithFailover(config, "/api/v1/entries/$entryId/stop", method = "POST") { _, _, body ->
            val dto = entryRespAdapter.fromJson(body)
            val entry = dto?.entry?.toDomain()
                ?: return@executeWithFailover ApiResult.Error("Unexpected response when stopping entry.")
            ApiResult.Success(entry, dto.message)
        }

    suspend fun setAutostart(config: ComputerConfig, entryId: String, autostart: Boolean): ApiResult<RunnerEntry> =
        executeWithFailover(
            config = config,
            path = "/api/v1/entries/$entryId/autostart",
            method = "POST",
            jsonBody = autoAdapter.toJson(AutostartRequestDto(autostart)),
        ) { _, _, body ->
            val dto = entryRespAdapter.fromJson(body)
            val entry = dto?.entry?.toDomain()
                ?: return@executeWithFailover ApiResult.Error("Unexpected response updating autostart.")
            ApiResult.Success(entry, dto.message)
        }

    suspend fun uploadScript(
        config: ComputerConfig,
        name: String,
        filename: String,
        content: String,
        autostart: Boolean,
    ): ApiResult<RunnerEntry> = executeWithFailover(
        config = config,
        path = "/api/v1/scripts/upload",
        method = "POST",
        jsonBody = uploadAdapter.toJson(ScriptUploadRequestDto(name, filename, content, autostart)),
    ) { _, _, body ->
        val dto = entryRespAdapter.fromJson(body)
        val entry = dto?.entry?.toDomain()
            ?: return@executeWithFailover ApiResult.Error("Unexpected response uploading script.")
        ApiResult.Success(entry, dto.message)
    }

    suspend fun createCommand(
        config: ComputerConfig,
        name: String,
        commandText: String,
        autostart: Boolean,
        shell: String = "auto",
    ): ApiResult<RunnerEntry> = executeWithFailover(
        config = config,
        path = "/api/v1/commands",
        method = "POST",
        jsonBody = cmdAdapter.toJson(CommandCreateRequestDto(name, commandText, autostart, shell)),
    ) { _, _, body ->
        val dto = entryRespAdapter.fromJson(body)
        val entry = dto?.entry?.toDomain()
            ?: return@executeWithFailover ApiResult.Error("Unexpected response creating command.")
        ApiResult.Success(entry, dto.message)
    }

    suspend fun fetchEntryOutput(config: ComputerConfig, entryId: String): ApiResult<EntryOutput> =
        executeWithFailover(config, "/api/v1/entries/$entryId/output", client = probeClient) { _, _, body ->
            val dto = outputAdapter.fromJson(body)?.toDomain()
                ?: return@executeWithFailover ApiResult.Error("Unexpected response reading console output.")
            ApiResult.Success(dto)
        }

    suspend fun clearEntryOutput(config: ComputerConfig, entryId: String): ApiResult<Unit> =
        executeWithFailover(config, "/api/v1/entries/$entryId/output/clear", method = "POST") { _, _, _ ->
            ApiResult.Success(Unit, "Console output cleared.")
        }

    suspend fun deleteEntry(config: ComputerConfig, entryId: String): ApiResult<Unit> =
        executeWithFailover(config, "/api/v1/entries/$entryId", method = "DELETE") { _, _, _ ->
            ApiResult.Success(Unit, "Entry deleted.")
        }
}
