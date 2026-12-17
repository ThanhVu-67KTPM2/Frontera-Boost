package com.optimizer.gameboost.data

import android.content.Context
import android.util.Log
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.core.Preferences
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.json.Json

class ProfileRepositoryImpl(private val context: Context) : ProfileRepository {

    private val json = Json { ignoreUnknownKeys = true }

    private companion object {
        const val TAG = "ProfileRepositoryImpl"
        val SNAPSHOT_KEY = stringPreferencesKey("active_snapshot")
        val RESTRICT_KEY = stringSetPreferencesKey("restrict_list")

        val DEFAULT_RESTRICT_PACKAGES: Set<String> = setOf(
            "com.ss.android.ugc.trill", // TikTok
            "com.facebook.katana",      // Facebook
            "com.instagram.android",    // Instagram
            "com.lemon.lvoverseas",     // CapCut
            "com.shopee.vn"             // Shopee
        )
    }

    override fun restrictList(): Flow<Set<String>> =
        context.profileDataStore.data.map { it[RESTRICT_KEY] ?: DEFAULT_RESTRICT_PACKAGES }

    override suspend fun setRestrictList(packages: Set<String>) {
        context.profileDataStore.edit { it[RESTRICT_KEY] = packages }
    }

    override suspend fun loadSnapshot(): Snapshot? {
        val raw = try {
            context.profileDataStore.data.first()[SNAPSHOT_KEY]
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            runCatching { Log.w(TAG, "Không đọc được DataStore snapshot: ${t.message}", t) }
            return null
        } ?: return null

        return try {
            json.decodeFromString(Snapshot.serializer(), raw)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            // Không xóa raw: giữ nguyên dữ liệu gốc để chẩn đoán/khôi phục. Snapshot sẽ được ghi đè
            // ở lần saveSnapshot kế tiếp nên không gây kẹt vĩnh viễn.
            runCatching {
                Log.w(TAG, "Snapshot hỏng hoặc sai schema (rawLength=${raw.length}), giữ nguyên dữ liệu: ${t.message}", t)
            }
            null
        }
    }

    override suspend fun saveSnapshot(snapshot: Snapshot) {
        val raw = json.encodeToString(Snapshot.serializer(), snapshot)
        context.profileDataStore.edit { it[SNAPSHOT_KEY] = raw }
    }

    override suspend fun clearSnapshot() {
        context.profileDataStore.edit { it.remove(SNAPSHOT_KEY) }
    }
}
