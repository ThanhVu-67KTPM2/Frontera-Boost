package com.optimizer.gameboost.engine

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import com.optimizer.gameboost.shizuku.ShizukuShell
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn

internal data class BatteryReading(val percent: Int?, val tempC: Float?)

/** Đọc pin thật: mức % (BatteryManager) và nhiệt độ (ACTION_BATTERY_CHANGED, đơn vị 0.1°C). */
internal fun readBattery(context: Context): BatteryReading {
    val bm = context.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
    val cap = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
    val percent = if (cap in 0..100) cap else null
    val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
    val rawTemp = intent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE) ?: Int.MIN_VALUE
    val temp = if (rawTemp == Int.MIN_VALUE) null else rawTemp / 10f
    return BatteryReading(percent, temp)
}

class TelemetryProviderImpl(
    private val context: Context,
    private val engine: ProfileEngine
) : TelemetryProvider {

    companion object {
        private const val INTERVAL_MS = 3_000L
        private const val MB = 1024L * 1024L
    }

    override fun observe(): Flow<Telemetry> = flow {
        while (true) {
            emit(sample())
            delay(INTERVAL_MS)
        }
    }.flowOn(Dispatchers.IO)

    private suspend fun sample(): Telemetry {
        val battery = readBattery(context)

        val am = context.getSystemService(ActivityManager::class.java)
        val mi = ActivityManager.MemoryInfo()
        am.getMemoryInfo(mi)

        // Jank chỉ đọc khi đang Gaming, để không tốn tài nguyên lúc thường.
        val jank = if (engine.isGaming.value) {
            engine.activeGame.value?.let { pkg ->
                ShizukuShell.exec("dumpsys gfxinfo $pkg").getOrNull()
                    ?.let { GfxInfoParser.parseJankPercent(it) }
            }
        } else null

        return Telemetry(
            batteryPercent = battery.percent,
            batteryTempC = battery.tempC,
            availRamMb = mi.availMem / MB,
            totalRamMb = mi.totalMem / MB,
            jankPercent = jank,
            timestamp = System.currentTimeMillis()
        )
    }
}
