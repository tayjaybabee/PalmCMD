package com.example.data.prefs

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.data.model.ComputerConfig
import com.example.data.model.TargetAddress
import com.example.data.model.ThemeMode
import com.squareup.moshi.Moshi
import com.squareup.moshi.Types
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.relayDataStore: DataStore<Preferences> by preferencesDataStore(name = "relay_config")

class ConfigRepository(private val context: Context) {

    private val moshi = Moshi.Builder().build()
    private val addressListType = Types.newParameterizedType(List::class.java, TargetAddress::class.java)
    private val addressListAdapter = moshi.adapter<List<TargetAddress>>(addressListType)

    private object Keys {
        val DISPLAY_NAME = stringPreferencesKey("display_name")
        val ADDRESSES_JSON = stringPreferencesKey("addresses_json")
        val PAIRING_TOKEN = stringPreferencesKey("pairing_token")
        val THEME_MODE = stringPreferencesKey("theme_mode")
    }

    val configFlow: Flow<ComputerConfig> = context.relayDataStore.data.map { prefs ->
        val rawJson = prefs[Keys.ADDRESSES_JSON]
        val addresses = if (rawJson.isNullOrBlank()) {
            emptyList()
        } else {
            runCatching { addressListAdapter.fromJson(rawJson) ?: emptyList() }.getOrDefault(emptyList())
        }
        val themeRaw = prefs[Keys.THEME_MODE]
        val themeMode = ThemeMode.entries.firstOrNull { it.name == themeRaw } ?: ThemeMode.SYSTEM
        ComputerConfig(
            displayName = prefs[Keys.DISPLAY_NAME].orEmpty(),
            addresses = addresses,
            pairingToken = prefs[Keys.PAIRING_TOKEN].orEmpty(),
            themeMode = themeMode,
        )
    }

    suspend fun saveTargetComputer(
        displayName: String,
        addresses: List<TargetAddress>,
        pairingToken: String,
    ) {
        val cleaned = addresses
            .filter { it.url.isNotBlank() }
            .map { it.copy(url = it.url.trim(), label = it.label.trim()) }
        context.relayDataStore.edit { prefs ->
            prefs[Keys.DISPLAY_NAME] = displayName.trim()
            prefs[Keys.ADDRESSES_JSON] = addressListAdapter.toJson(cleaned)
            prefs[Keys.PAIRING_TOKEN] = pairingToken.trim()
        }
    }

    suspend fun saveThemeMode(mode: ThemeMode) {
        context.relayDataStore.edit { prefs ->
            prefs[Keys.THEME_MODE] = mode.name
        }
    }
}
