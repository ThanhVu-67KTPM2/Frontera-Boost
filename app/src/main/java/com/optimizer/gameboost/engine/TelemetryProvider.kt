package com.optimizer.gameboost.engine

import kotlinx.coroutines.flow.Flow

data class Telemetry(
    val batteryPercent: Int?,
    val batteryTempC: Float?,
    val availRamMb: Long,
    val totalRamMb: Long,
    /** Chỉ có giá trị khi đang Gaming và đọc được gfxinfo; null = không có dữ liệu thật. */
    val jankPercent: Float?,
    val timestamp: Long
)

interface TelemetryProvider {
    /** Phát số liệu thật mỗi ~3 giây. */
    fun observe(): Flow<Telemetry>
}
