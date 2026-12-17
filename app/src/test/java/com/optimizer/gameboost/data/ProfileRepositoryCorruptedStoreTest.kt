package com.optimizer.gameboost.data

import android.content.Context
import android.content.ContextWrapper
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** Tách riêng JVM (forkEvery=1) để không làm hỏng singleton profileDataStore của test khác. */
class ProfileRepositoryCorruptedStoreTest {

    private class TempFilesContext(private val dir: File) : ContextWrapper(null) {
        override fun getApplicationContext(): Context = this
        override fun getFilesDir(): File = dir
    }

    @Test
    fun loadSnapshot_whenDataStoreFileCorrupted_returnsNullWithoutThrowing(): Unit = kotlinx.coroutines.runBlocking {
        val filesDir = Files.createTempDirectory("profile-repo-corrupt-test-").toFile().apply { deleteOnExit() }
        val datastoreDir = File(filesDir, "datastore").apply { mkdirs() }
        File(datastoreDir, "gameboost_profile.preferences_pb").writeBytes(byteArrayOf(0x7f, 0x00, 0x13, 0x55))

        val repo = ProfileRepositoryImpl(TempFilesContext(filesDir))

        assertNull(repo.loadSnapshot())
    }
}
