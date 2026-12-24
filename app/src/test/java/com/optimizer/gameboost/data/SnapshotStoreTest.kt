package com.optimizer.gameboost.data

import android.content.Context
import android.content.ContextWrapper
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

class SnapshotStoreTest {

    private class FakeContext : ContextWrapper(null) {
        lateinit var testFilesDir: File

        override fun getApplicationContext(): Context = this

        override fun getFilesDir(): File = testFilesDir
    }

    companion object {
        private val tempDir: File by lazy {
            Files.createTempDirectory("snapshot-store-test-").toFile().apply { deleteOnExit() }
        }

        private val fakeContext: Context by lazy {
            val unsafeClass = Class.forName("sun.misc.Unsafe")
            val field = unsafeClass.getDeclaredField("theUnsafe")
            field.isAccessible = true
            val unsafe = field.get(null)
            // Khớp minSdk = 30 để DataStore trên Windows JVM dùng Files.move (API 26+) thay vì File.renameTo.
            val sdkIntField = android.os.Build.VERSION::class.java.getField("SDK_INT")
            val staticFieldBase = unsafeClass.getMethod("staticFieldBase", java.lang.reflect.Field::class.java).invoke(unsafe, sdkIntField)
            val staticFieldOffset = unsafeClass.getMethod("staticFieldOffset", java.lang.reflect.Field::class.java).invoke(unsafe, sdkIntField) as Long
            unsafeClass.getMethod("putInt", Any::class.java, Long::class.javaPrimitiveType, Int::class.javaPrimitiveType)
                .invoke(unsafe, staticFieldBase, staticFieldOffset, 30)
            val allocateInstance = unsafeClass.getMethod("allocateInstance", Class::class.java)
            val ctx = allocateInstance.invoke(unsafe, FakeContext::class.java) as FakeContext
            ctx.testFilesDir = tempDir
            ctx
        }
    }

    private val store = SnapshotStore(fakeContext)

    @Before
    fun setUp(): Unit = runBlocking {
        store.clear()
        Unit
    }

    @Test
    fun emptyStore_returnsEmptyListAndNullGet(): Unit = runBlocking {
        assertEquals(emptyList<PackageSnapshot>(), store.snapshots.first())
        assertNull(store.get("com.dts.freefireth"))
    }

    @Test
    fun save_persistsAndOverwritesByPackageName(): Unit = runBlocking {
        val first = PackageSnapshot("com.dts.freefireth", "1.0", "allow", "active")
        val updated = PackageSnapshot("com.dts.freefireth", "0.8", "ignore", "rare")
        val second = PackageSnapshot("com.ss.android.ugc.trill", null, "default", "working_set")

        store.save(first)
        store.save(second)
        store.save(updated)

        assertEquals(updated, store.get("com.dts.freefireth"))
        assertEquals(second, store.get("com.ss.android.ugc.trill"))
        assertEquals(2, store.snapshots.first().size)
    }

    @Test
    fun save_handlesNullableFieldsAndPipeEscaping(): Unit = runBlocking {
        val snapshot = PackageSnapshot(
            packageName = "com.example.game",
            downscale = null,
            backgroundMode = "allow|custom",
            standbyBucket = null
        )

        store.save(snapshot)

        assertEquals(snapshot, store.get("com.example.game"))
    }

    @Test
    fun saveAll_replacesExistingSnapshots(): Unit = runBlocking {
        store.save(PackageSnapshot("com.old.app", "1.0", "allow", "active"))

        val replacement = listOf(
            PackageSnapshot("com.one.app", "0.8", "ignore", "rare"),
            PackageSnapshot("com.two.app", null, "default", "frequent")
        )
        store.saveAll(replacement)

        assertEquals(replacement, store.snapshots.first())
        assertNull(store.get("com.old.app"))
    }

    @Test
    fun remove_deletesOnlyTargetPackage(): Unit = runBlocking {
        val keep = PackageSnapshot("com.keep.app", "1.0", "allow", "active")
        val target = PackageSnapshot("com.remove.app", "0.8", "ignore", "rare")
        store.saveAll(listOf(keep, target))

        store.remove("com.remove.app")

        assertEquals(listOf(keep), store.snapshots.first())
        assertNull(store.get("com.remove.app"))
    }

    @Test
    fun clear_removesAllSnapshots(): Unit = runBlocking {
        store.save(PackageSnapshot("com.dts.freefireth", "0.8", "allow", "active"))

        store.clear()

        assertEquals(emptyList<PackageSnapshot>(), store.snapshots.first())
        assertNull(store.get("com.dts.freefireth"))
    }
}
