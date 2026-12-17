package com.optimizer.gameboost.data

import kotlinx.serialization.Serializable

enum class RefreshRateMode(val id: String, val label: String) {
    DEFAULT("default", "Mặc định"),
    HZ_60("60", "60Hz"),
    MAX("max", "Max Hz");

    companion object {
        fun fromId(id: String?): RefreshRateMode =
            entries.firstOrNull { it.id == id } ?: DEFAULT
    }
}

/** Per-game optimization preset overrides stored in SettingsStore. */
@Serializable
data class GameProfilePreset(
    val dndEnabled: Boolean? = null,
    val clearBgRam: Boolean = true,
    val blockNetworkScan: Boolean = true,
    val performanceGameMode: Boolean = true,
    val refreshRateMode: String = RefreshRateMode.DEFAULT.id
)
