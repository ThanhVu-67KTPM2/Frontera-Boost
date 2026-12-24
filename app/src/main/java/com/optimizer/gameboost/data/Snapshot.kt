package com.optimizer.gameboost.data

import kotlinx.serialization.Serializable

/** Trạng thái gốc của một app trước khi Gaming Profile siết nó. */
@Serializable
data class AppSnapshot(
    val pkg: String,
    /** Giá trị gốc của appops RUN_ANY_IN_BACKGROUND (allow/ignore/deny/default/...). */
    val appOpsMode: String,
    /** Standby bucket gốc (từ `am get-standby-bucket`), dùng nguyên văn để khôi phục. */
    val standbyBucket: String
)

/** Snapshot toàn bộ thay đổi của một phiên Gaming Profile. Được lưu TRƯỚC mọi lệnh thay đổi. */
@Serializable
data class Snapshot(
    val gamePkg: String,
    val createdAt: Long,
    val apps: List<AppSnapshot>,
    /** true = đã/sẽ đổi downscale của game, cần reset khi rollback. */
    val downscaleApplied: Boolean,
    /** Backend downscale đã dùng ("legacy_cmd", "game_overlay", "cmd_game_set"); null với Snapshot cũ. */
    val downscaleBackend: String? = null,
    /** Phiên bản schema để các snapshot cũ vẫn có thể được nâng cấp về sau. */
    val schemaVersion: Int = CURRENT_SCHEMA_VERSION,
    /** Giá trị zen_mode gốc trước khi bật DND; null nếu chưa đổi DND hoặc snapshot cũ. */
    val zenMode: Int? = null,
    /** Giá trị gốc `heads_up_notifications_enabled` (0/1) trước khi chặn thông báo nổi; null nếu chưa đổi. */
    val headsUpEnabled: Int? = null,
    /** Giá trị gốc `wifi_scan_always_enabled` (0/1) nếu đã tắt khi vào game; null nếu không đổi. */
    val wifiScanAlwaysEnabled: Int? = null,
    /** Giá trị gốc `ble_scan_always_enabled` (0/1) nếu đã tắt khi vào game; null nếu không đổi. */
    val bleScanAlwaysEnabled: Int? = null,
    /** true = đã chuyển game sang `cmd game mode performance`, cần trả về `standard` khi thoát. */
    val gameModeApplied: Boolean = false,
    /** true = đã khóa tần số quét qua `min_refresh_rate` / `peak_refresh_rate`. */
    val refreshRateApplied: Boolean = false,
    /** Giá trị gốc `min_refresh_rate` ("" = chưa từng đặt, cần xóa khi khôi phục; null = không đụng). */
    val origMinRefreshRate: String? = null,
    /** Giá trị gốc `peak_refresh_rate` ("" = chưa từng đặt, cần xóa khi khôi phục; null = không đụng). */
    val origPeakRefreshRate: String? = null,
    /** Giá trị gốc `user_refresh_rate` trên MIUI/HyperOS ("" = xóa khi khôi phục; null = không đụng). */
    val origUserRefreshRate: String? = null,
    /** true = đã đặt trần FPS qua `game_overlay` trên Android 13+. */
    val fpsCapApplied: Boolean = false,
    /** true = đã bật chế độ hiệu suất MIUI (`POWER_PERFORMANCE_MODE_OPEN` / `speed_mode`). */
    val miuiPerfApplied: Boolean = false,
    /** Original OEM state is keyed by adapter ID; defaults preserve decoding of existing snapshots. */
    val oemPerfAdapterId: String? = null,
    val oemPerfOriginalState: Map<String, String> = emptyMap(),
    /** Giá trị gốc `POWER_BALANCED_MODE_OPEN` ("" = xóa khi khôi phục; null = không đụng). */
    val origPowerBalancedMode: String? = null,
    /** Giá trị gốc `POWER_PERFORMANCE_MODE_OPEN` ("" = xóa khi khôi phục; null = không đụng). */
    val origPowerPerfMode: String? = null,
    /** Giá trị gốc `speed_mode` ("" = xóa khi khôi phục; null = không đụng). */
    val origSpeedMode: String? = null,
    /** true = đã tạm tắt làm mờ & hiệu ứng animation hệ thống. */
    val uiEffectsApplied: Boolean = false,
    val origDisableWindowBlurs: String? = null,
    val origWindowAnimScale: String? = null,
    val origTransitionAnimScale: String? = null,
    val origAnimatorScale: String? = null,
    /** Giá trị gốc Auto-Sync tổng (true = cần bật lại khi thoát game; null = không đổi). */
    val origAutoSyncEnabled: Boolean? = null
) {
    companion object {
        const val CURRENT_SCHEMA_VERSION: Int = 1
    }
}
