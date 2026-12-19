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
    val disableAutoSync: Boolean = true,
    val reduceUiEffects: Boolean = true,
    val refreshRateMode: String = REFRESH_DEFAULT,
    val targetFps: Int? = null
) {
    companion object {
        const val REFRESH_DEFAULT = "default"
        const val REFRESH_MAX = "max"
        val FPS_OPTIONS = listOf(30, 45, 60, 90, 120)

        fun parseCustomHz(mode: String?): Int? {
            val hz = mode?.trim()?.toIntOrNull() ?: return null
            return if (hz in 30..240) hz else null
        }

        fun resolveRefreshRateHz(mode: String?, supportedRates: List<Int>): Int? {
            if (mode.isNullOrBlank() || mode == REFRESH_DEFAULT) return null
            if (supportedRates.size <= 1) return null
            if (mode == REFRESH_MAX) return supportedRates.maxOrNull()
            return parseCustomHz(mode)
        }

        /** Builds selectable Hz buttons from device modes, adding 90Hz option on >=120Hz panels when missing. */
        fun buildRefreshRateChoices(supportedRates: List<Int>): List<Int> {
            val clean = supportedRates.filter { it in 30..240 }.distinct().sorted()
            val maxHz = clean.maxOrNull() ?: 60
            return if (maxHz >= 120 && 90 !in clean) {
                (clean + 90).sorted()
            } else {
                clean
            }
        }
    }
}
