package com.optimizer.gameboost.engine

/** OEM-specific performance controls. Generic devices intentionally perform no vendor writes. */
interface OemPerformanceAdapter {
    val id: String
    val displayName: String
    suspend fun readOriginalState(): Result<Map<String, String>>
    suspend fun applyPerformanceMode(): Result<Boolean>
    suspend fun restoreState(original: Map<String, String>): Result<Unit>
}

class XiaomiPerformanceAdapter(
    private val shell: ProfileEngineImpl.ShellGateway
) : OemPerformanceAdapter {
    override val id = ID
    override val displayName = "Xiaomi / HyperOS"

    override suspend fun readOriginalState(): Result<Map<String, String>> {
        val state = linkedMapOf<String, String>()
        for (key in KEYS) {
            val value = shell.readMiuiPerfSetting(key).getOrElse { return Result.failure(it) }
            state[key] = value
        }
        return Result.success(state)
    }

    override suspend fun applyPerformanceMode(): Result<Boolean> {
        shell.setMiuiPerformanceMode(true).getOrElse { return Result.failure(it) }
        val verifiedSpeed = shell.readMiuiPerfSetting("speed_mode").getOrNull()
        val verifiedPerf = shell.readMiuiPerfSetting("POWER_PERFORMANCE_MODE_OPEN").getOrNull()
        return Result.success(verifiedSpeed == "1" || verifiedPerf == "1")
    }

    override suspend fun restoreState(original: Map<String, String>): Result<Unit> =
        shell.restoreMiuiPerformanceMode(
            original["POWER_BALANCED_MODE_OPEN"],
            original["POWER_PERFORMANCE_MODE_OPEN"],
            original["speed_mode"]
        ).map { Unit }

    companion object {
        const val ID = "xiaomi_hyperos"
        val KEYS = listOf("POWER_BALANCED_MODE_OPEN", "POWER_PERFORMANCE_MODE_OPEN", "speed_mode")
    }
}

class GenericNoOpAdapter : OemPerformanceAdapter {
    override val id = ID
    override val displayName = "Generic Android"

    override suspend fun readOriginalState(): Result<Map<String, String>> = Result.success(emptyMap())
    override suspend fun applyPerformanceMode(): Result<Boolean> = Result.success(false)
    override suspend fun restoreState(original: Map<String, String>): Result<Unit> = Result.success(Unit)

    companion object {
        const val ID = "generic_android"
    }
}
