package com.optimizer.gameboost.engine

import android.os.Build
import rikka.shizuku.Shizuku

/** Single source of truth for SDK 30..37 and OEM runtime capabilities. */
data class DeviceCapabilities(
    val sdkInt: Int,
    val oemFamily: OemFamily,
    val supportsCmdGameSet: Boolean = false
) {
    val isXiaomi: Boolean get() = oemFamily == OemFamily.XIAOMI
    val supportsGameMode: Boolean get() = sdkInt >= 31
    val supportsLegacyDownscale: Boolean get() = sdkInt in 31..32
    val supportsGameOverlay: Boolean get() = sdkInt >= 33
    val supportsDownscale: Boolean get() = supportsLegacyDownscale || supportsGameOverlay || supportsCmdGameSet
    val supportsFpsCap: Boolean get() = sdkInt >= 33
    val supportsPostNotificationsRuntime: Boolean get() = sdkInt >= 33
    val supportsWindowBlurSetting: Boolean get() = sdkInt >= 31

    enum class OemFamily {
        XIAOMI,
        SAMSUNG,
        OPPO_ONEPLUS_REALME,
        VIVO,
        PIXEL_AOSP,
        OTHER
    }

    companion object {
        fun detectOemFamily(manufacturer: String?, brand: String?): OemFamily {
            val combined = "${manufacturer.orEmpty()} ${brand.orEmpty()}".lowercase()
            return when {
                combined.contains("xiaomi") || combined.contains("redmi") || combined.contains("poco") ->
                    OemFamily.XIAOMI
                combined.contains("samsung") ->
                    OemFamily.SAMSUNG
                combined.contains("oppo") || combined.contains("oneplus") || combined.contains("realme") ->
                    OemFamily.OPPO_ONEPLUS_REALME
                combined.contains("vivo") || combined.contains("iqoo") ->
                    OemFamily.VIVO
                combined.contains("google") || combined.contains("pixel") ->
                    OemFamily.PIXEL_AOSP
                else -> OemFamily.OTHER
            }
        }

        /** Returns true when `cmd game --help` advertises the `set` subcommand with supported flags. */
        fun detectCmdGameSetSupport(helpOutput: String): Boolean {
            if (helpOutput.isBlank()) return false
            val hasSet = Regex("""(?m)^\s*set\b""").containsMatchIn(helpOutput)
            if (!hasSet) return false
            return helpOutput.contains("--downscale") ||
                helpOutput.contains("--fps") ||
                helpOutput.contains("--mode")
        }

        fun current(supportsCmdGameSet: Boolean = false): DeviceCapabilities = DeviceCapabilities(
            sdkInt = Build.VERSION.SDK_INT,
            oemFamily = detectOemFamily(Build.MANUFACTURER, Build.BRAND),
            supportsCmdGameSet = supportsCmdGameSet
        )

        fun shizukuVersionOrNull(): Int? = runCatching {
            if (Shizuku.pingBinder()) Shizuku.getVersion() else null
        }.getOrNull()
    }
}
