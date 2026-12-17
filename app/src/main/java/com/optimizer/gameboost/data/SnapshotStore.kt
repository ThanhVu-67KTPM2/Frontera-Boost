package com.optimizer.gameboost.data

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.snapshotDataStore by preferencesDataStore(name = "snapshots")

/** Original values captured before a gaming profile changes a package. */
data class PackageSnapshot(
    val packageName: String,
    val downscale: String? = null,
    val backgroundMode: String? = null,
    val standbyBucket: String? = null
)

class SnapshotStore(private val context: Context) {
    private val snapshotsKey = stringPreferencesKey("package_snapshots")

    val snapshots: Flow<List<PackageSnapshot>> = context.snapshotDataStore.data
        .map { decode(it[snapshotsKey]) }

    suspend fun save(snapshot: PackageSnapshot) {
        context.snapshotDataStore.edit { preferences ->
            val values = decode(preferences[snapshotsKey]).associateBy { it.packageName }
                .toMutableMap()
            values[snapshot.packageName] = snapshot
            preferences[snapshotsKey] = encode(values.values)
        }
    }

    suspend fun saveAll(values: Collection<PackageSnapshot>) {
        context.snapshotDataStore.edit { preferences ->
            preferences[snapshotsKey] = encode(values)
        }
    }

    suspend fun get(packageName: String): PackageSnapshot? = snapshots
        .map { list -> list.firstOrNull { it.packageName == packageName } }
        .first()

    suspend fun remove(packageName: String) {
        context.snapshotDataStore.edit { preferences ->
            preferences[snapshotsKey] = encode(decode(preferences[snapshotsKey])
                .filterNot { it.packageName == packageName })
        }
    }

    suspend fun clear() = context.snapshotDataStore.edit { it.remove(snapshotsKey) }

    private fun encode(values: Collection<PackageSnapshot>): String = values.joinToString("\n") {
        listOf(it.packageName, it.downscale, it.backgroundMode, it.standbyBucket)
            .joinToString("|") { field -> field.orEmpty().replace("|", "%7C") }
    }

    private fun decode(value: String?): List<PackageSnapshot> = value.orEmpty()
        .lineSequence()
        .mapNotNull { line ->
            val fields = line.split('|').map { it.replace("%7C", "|") }
            if (fields.isEmpty() || fields[0].isBlank()) null else PackageSnapshot(
                packageName = fields[0],
                downscale = fields.getOrNull(1)?.ifBlank { null },
                backgroundMode = fields.getOrNull(2)?.ifBlank { null },
                standbyBucket = fields.getOrNull(3)?.ifBlank { null }
            )
        }.toList()
}
