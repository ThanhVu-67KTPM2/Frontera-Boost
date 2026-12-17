package com.optimizer.gameboost.engine

import kotlinx.coroutines.flow.StateFlow

interface ProfileEngine {
    val isGaming: StateFlow<Boolean>
    val activeGame: StateFlow<String?>
    /** Nhật ký từng lệnh đã chạy (giới hạn số dòng gần nhất). */
    val logs: StateFlow<List<String>>

    suspend fun enterGame(gamePkg: String, applyDownscale: Boolean = true): Result<Unit>
    suspend fun exitGame(): Result<Unit>
    suspend fun rollbackAll(): Result<Unit>
    suspend fun compileGame(pkg: String): Result<String>
    suspend fun testDownscale(pkg: String): Boolean
}
