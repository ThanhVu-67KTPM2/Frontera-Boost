package com.optimizer.gameboost.data

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

private val Context.settingsDataStore by preferencesDataStore(name = "settings")

/** Persistent user preferences for the optimizer. */
class SettingsStore(private val context: Context) {
    companion object {
        val gamingProfileEnabled = booleanPreferencesKey("gaming_profile_enabled")
        val autoDetectEnabled = booleanPreferencesKey("auto_detect_enabled")
        val dndEnabled = booleanPreferencesKey("dnd_enabled")
        val forceStopEnabled = booleanPreferencesKey("force_stop_enabled")
        val selectedGame = stringPreferencesKey("selected_game")
        val customGames = stringSetPreferencesKey("custom_games")
        val removedGames = stringSetPreferencesKey("removed_games")
        val DEFAULT_GAMES = listOf("com.dts.freefireth", "com.garena.ffvn", "com.nexon.bluearchive", "com.garena.game.kgvn")
        val gameDownscales = stringPreferencesKey("game_downscales")
        val gamePresets = stringPreferencesKey("game_presets")
        const val DEFAULT_GAME = "com.dts.freefireth"
        private val presetJson = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    }

    val gamingProfileEnabledFlow: Flow<Boolean> = context.settingsDataStore.data
        .map { it[gamingProfileEnabled] ?: false }
    val autoDetectEnabledFlow: Flow<Boolean> = context.settingsDataStore.data
        .map { it[autoDetectEnabled] ?: true }
        .distinctUntilChanged()
    val dndEnabledFlow: Flow<Boolean> = context.settingsDataStore.data
        .map { it[dndEnabled] ?: true }
    val forceStopEnabledFlow: Flow<Boolean> = context.settingsDataStore.data
        .map { it[forceStopEnabled] ?: true }
    val selectedGameFlow: Flow<String> = context.settingsDataStore.data
        .map { it[selectedGame] ?: DEFAULT_GAME }
    val customGamesFlow: Flow<Set<String>> = context.settingsDataStore.data
        .map { it[customGames] ?: emptySet() }
    val removedGamesFlow: Flow<Set<String>> = context.settingsDataStore.data
        .map { it[removedGames] ?: emptySet() }
    val gameDownscalesFlow: Flow<Map<String, String>> = context.settingsDataStore.data
        .map { decodeMap(it[gameDownscales]) }
    val gamePresetsFlow: Flow<Map<String, GameProfilePreset>> = context.settingsDataStore.data
        .map { decodePresets(it[gamePresets]) }

    suspend fun setGamingProfileEnabled(enabled: Boolean) = context.settingsDataStore.edit {
        it[gamingProfileEnabled] = enabled
    }
    suspend fun setAutoDetectEnabled(enabled: Boolean) = context.settingsDataStore.edit {
        it[autoDetectEnabled] = enabled
    }
    suspend fun setDndEnabled(enabled: Boolean) = context.settingsDataStore.edit {
        it[dndEnabled] = enabled
    }
    suspend fun setForceStopEnabled(enabled: Boolean) = context.settingsDataStore.edit {
        it[forceStopEnabled] = enabled
    }
    suspend fun setSelectedGame(packageName: String) = context.settingsDataStore.edit {
        it[selectedGame] = packageName
    }
    suspend fun addCustomGame(packageName: String) = context.settingsDataStore.edit {
        if (packageName in DEFAULT_GAMES) {
            it[removedGames] = (it[removedGames] ?: emptySet()) - packageName
        } else {
            it[customGames] = (it[customGames] ?: emptySet()) + packageName
        }
        it[selectedGame] = packageName
    }
    suspend fun removeCustomGame(packageName: String) = context.settingsDataStore.edit {
        it[customGames] = (it[customGames] ?: emptySet()) - packageName
        if (packageName in DEFAULT_GAMES) it[removedGames] = (it[removedGames] ?: emptySet()) + packageName
        if ((it[selectedGame] ?: DEFAULT_GAME) == packageName) {
            val available = DEFAULT_GAMES.filter { game -> game !in (it[removedGames] ?: emptySet()) } +
                (it[customGames] ?: emptySet()).sorted()
            it[selectedGame] = available.firstOrNull() ?: ""
        }
    }
    suspend fun setGameDownscale(packageName: String, value: String) = context.settingsDataStore.edit {
        val values = decodeMap(it[gameDownscales]).toMutableMap()
        values[packageName] = value
        it[gameDownscales] = encodeMap(values)
    }

    suspend fun setGamePreset(packageName: String, preset: GameProfilePreset) = context.settingsDataStore.edit {
        val values = decodePresets(it[gamePresets]).toMutableMap()
        values[packageName] = preset
        it[gamePresets] = presetJson.encodeToString(values)
    }

    suspend fun updateGamePreset(
        packageName: String,
        transform: (GameProfilePreset) -> GameProfilePreset
    ) = context.settingsDataStore.edit {
        val values = decodePresets(it[gamePresets]).toMutableMap()
        val current = values[packageName] ?: GameProfilePreset()
        values[packageName] = transform(current)
        it[gamePresets] = presetJson.encodeToString(values)
    }

    private fun decodePresets(raw: String?): Map<String, GameProfilePreset> {
        if (raw.isNullOrBlank()) return emptyMap()
        return runCatching {
            presetJson.decodeFromString<Map<String, GameProfilePreset>>(raw)
        }.getOrDefault(emptyMap())
    }

    private fun encodeMap(values: Map<String, String>): String = values.entries.joinToString("\n") {
        "${it.key}=${it.value}"
    }
    private fun decodeMap(value: String?): Map<String, String> = value.orEmpty()
        .lineSequence()
        .mapNotNull { line ->
            val index = line.indexOf('=')
            if (index > 0) line.substring(0, index) to line.substring(index + 1) else null
        }.toMap()

}
