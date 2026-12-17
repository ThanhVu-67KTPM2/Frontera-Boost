package com.optimizer.gameboost.data

import kotlinx.coroutines.flow.Flow

sealed interface SnapshotLoadResult {
    data object Missing : SnapshotLoadResult
    data class Loaded(val snapshot: Snapshot) : SnapshotLoadResult
    data class Corrupted(val reason: String) : SnapshotLoadResult
}

interface ProfileRepository {
    /** Danh sách package sẽ bị siết khi vào game (đã loại bỏ PROTECTED ở tầng engine). */
    fun restrictList(): Flow<Set<String>>
    suspend fun setRestrictList(packages: Set<String>)

    suspend fun loadSnapshot(): Snapshot?
    suspend fun loadSnapshotResult(): SnapshotLoadResult =
        loadSnapshot()?.let { SnapshotLoadResult.Loaded(it) } ?: SnapshotLoadResult.Missing
    suspend fun saveSnapshot(snapshot: Snapshot)
    suspend fun clearSnapshot()
}
