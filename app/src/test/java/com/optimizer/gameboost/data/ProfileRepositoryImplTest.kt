package com.optimizer.gameboost.data

import android.content.Context
import android.content.ContextWrapper
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.flow.first
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File
import java.nio.file.Files

class ProfileRepositoryImplTest {

    private class TempFilesContext(private val dir: File) : ContextWrapper(null) {
        override fun getApplicationContext(): Context = this
        override fun getFilesDir(): File = dir
    }

    // (d) Snapshot hỏng (JSON sai): decode lỗi phải trả null và KHÔNG xóa raw gốc.
    //     (Test CorruptionException được tách sang ProfileRepositoryCorruptedStoreTest vì DataStore là singleton theo JVM).
    @Test
    fun loadSnapshot_whenSnapshotJsonInvalid_returnsNullAndKeepsRaw(): Unit = kotlinx.coroutines.runBlocking {
        val filesDir = Files.createTempDirectory("profile-repo-test-").toFile().apply { deleteOnExit() }
        val repo = ProfileRepositoryImpl(TempFilesContext(filesDir))
        val rawKey = stringPreferencesKey("active_snapshot")
        val corrupt = "{not-valid-snapshot"
        val ctx = TempFilesContext(filesDir)
        ctx.profileDataStore.edit { it[rawKey] = corrupt }

        assertNull(repo.loadSnapshot())
        assertEquals(corrupt, ctx.profileDataStore.data.first()[rawKey])
    }
}
