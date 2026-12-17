package com.optimizer.gameboost.data

import kotlinx.coroutines.flow.Flow

interface ProfileRepository {
    /** Danh sách package sẽ bị siết khi vào game (đã loại bỏ PROTECTED ở tầng engine). */
    fun restrictList(): Flow<Set<String>>
    suspend fun setRestrictList(packages: Set<String>)

    suspend fun loadSnapshot(): Snapshot?
    suspend fun saveSnapshot(snapshot: Snapshot)
    suspend fun clearSnapshot()
}
