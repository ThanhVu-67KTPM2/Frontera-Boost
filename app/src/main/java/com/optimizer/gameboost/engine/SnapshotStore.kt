package com.optimizer.gameboost.engine

import com.optimizer.gameboost.data.ProfileRepository
import com.optimizer.gameboost.data.Snapshot
import com.optimizer.gameboost.data.SnapshotLoadResult

/** Lớp mỏng bọc việc lưu/đọc/xóa Snapshot trong DataStore. */
class SnapshotStore(private val repo: ProfileRepository) {
    suspend fun save(snapshot: Snapshot) = repo.saveSnapshot(snapshot)
    suspend fun load(): Snapshot? = repo.loadSnapshot()
    suspend fun loadResult(): SnapshotLoadResult = repo.loadSnapshotResult()
    suspend fun clear() = repo.clearSnapshot()
}
