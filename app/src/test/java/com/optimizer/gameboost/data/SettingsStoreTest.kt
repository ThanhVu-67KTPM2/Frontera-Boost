package com.optimizer.gameboost.data

import android.content.Context
import android.content.ContextWrapper
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.FixMethodOrder
import org.junit.Test
import org.junit.runners.MethodSorters
import java.io.File
import java.nio.file.Files
import java.util.Collections

@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class SettingsStoreTest {

    private class FakeContext : ContextWrapper(null) {
        lateinit var testFilesDir: File

        override fun getApplicationContext(): Context = this

        override fun getFilesDir(): File = testFilesDir
    }

    companion object {
        private val tempDir: File by lazy {
            Files.createTempDirectory("settings-store-test-").toFile().apply { deleteOnExit() }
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

    private val store = SettingsStore(fakeContext)

    @Test
    fun t01_defaults_returnExpectedInitialValues(): Unit = runBlocking {
        assertFalse(store.gamingProfileEnabledFlow.first())
        assertTrue(store.autoDetectEnabledFlow.first())
        assertTrue(store.dndEnabledFlow.first())
        assertTrue(store.forceStopEnabledFlow.first())
        assertEquals(SettingsStore.DEFAULT_GAME, store.selectedGameFlow.first())
        assertEquals(emptyMap<String, String>(), store.gameDownscalesFlow.first())
    }

    @Test
    fun t02_setters_persistPreferencesAndDownscales(): Unit = runBlocking {
        store.setGamingProfileEnabled(true)
        store.setAutoDetectEnabled(false)
        store.setDndEnabled(false)
        store.setForceStopEnabled(false)
        store.setSelectedGame("com.nexon.bluearchive")
        store.setGameDownscale("com.dts.freefireth", "0.8")
        store.setGameDownscale("com.nexon.bluearchive", "0.7")

        assertTrue(store.gamingProfileEnabledFlow.first())
        assertFalse(store.autoDetectEnabledFlow.first())
        assertFalse(store.dndEnabledFlow.first())
        assertFalse(store.forceStopEnabledFlow.first())
        assertEquals("com.nexon.bluearchive", store.selectedGameFlow.first())
        assertEquals(
            mapOf(
                "com.dts.freefireth" to "0.8",
                "com.nexon.bluearchive" to "0.7"
            ),
            store.gameDownscalesFlow.first()
        )
    }

    @Test
    fun t04_customGames_arePersistedAndSelectionFallsBackOnRemoval(): Unit = runBlocking {
        store.addCustomGame("com.example.gameone")
        store.addCustomGame("com.example.gametwo")
        assertEquals(setOf("com.example.gameone", "com.example.gametwo"), store.customGamesFlow.first())
        assertEquals("com.example.gametwo", store.selectedGameFlow.first())

        store.removeCustomGame("com.example.gameone")
        assertEquals("com.example.gametwo", store.selectedGameFlow.first())
        store.removeCustomGame("com.example.gametwo")
        assertEquals(emptySet<String>(), store.customGamesFlow.first())
        assertEquals(SettingsStore.DEFAULT_GAME, store.selectedGameFlow.first())
    }

    @Test
    fun t05_defaultGames_canBeRemovedAndAddedBack(): Unit = runBlocking {
        for (game in SettingsStore.DEFAULT_GAMES) store.removeCustomGame(game)
        assertEquals(SettingsStore.DEFAULT_GAMES.toSet(), store.removedGamesFlow.first())
        assertEquals("", store.selectedGameFlow.first())

        store.addCustomGame(SettingsStore.DEFAULT_GAME)
        assertFalse(SettingsStore.DEFAULT_GAME in store.removedGamesFlow.first())
        assertEquals(SettingsStore.DEFAULT_GAME, store.selectedGameFlow.first())
        assertEquals(emptySet<String>(), store.customGamesFlow.first())
    }

    @Test
    fun t03_autoDetectEnabledFlow_distinctUntilChangedSuppressesDuplicateEmissions(): Unit = runBlocking {
        store.setAutoDetectEnabled(true)
        store.setDndEnabled(true)
        store.setSelectedGame(SettingsStore.DEFAULT_GAME)

        val firstReceived = CompletableDeferred<Unit>()
        val secondReceived = CompletableDeferred<Unit>()
        val emissions = Collections.synchronizedList(mutableListOf<Boolean>())

        val collector = launch {
            store.autoDetectEnabledFlow.collect { value ->
                emissions.add(value)
                if (emissions.size == 1) firstReceived.complete(Unit)
                if (emissions.size == 2) secondReceived.complete(Unit)
            }
        }

        withTimeout(5_000) { firstReceived.await() }

        // Updating other keys or writing the same boolean value must not trigger re-emission.
        store.setSelectedGame("com.example.other")
        store.setDndEnabled(false)
        store.setAutoDetectEnabled(true)

        // Changing autoDetectEnabled emits the new distinct value.
        store.setAutoDetectEnabled(false)

        withTimeout(5_000) { secondReceived.await() }
        collector.cancelAndJoin()

        assertEquals(listOf(true, false), emissions.toList())
    }

    @Test
    fun t06_gamePresets_persistPerGameIndependently(): Unit = runBlocking {
        val ffPreset = GameProfilePreset(
            dndEnabled = true,
            clearBgRam = true,
            blockNetworkScan = true,
            performanceGameMode = true,
            refreshRateMode = RefreshRateMode.HZ_60.id
        )
        val baPreset = GameProfilePreset(
            dndEnabled = false,
            clearBgRam = false,
            blockNetworkScan = false,
            performanceGameMode = false,
            refreshRateMode = RefreshRateMode.MAX.id
        )

        store.setGamePreset("com.dts.freefireth", ffPreset)
        store.setGamePreset("com.nexon.bluearchive", baPreset)

        val loaded = store.gamePresetsFlow.first()
        assertEquals(ffPreset, loaded["com.dts.freefireth"])
        assertEquals(baPreset, loaded["com.nexon.bluearchive"])

        store.updateGamePreset("com.dts.freefireth") { it.copy(refreshRateMode = RefreshRateMode.MAX.id) }
        assertEquals(
            RefreshRateMode.MAX.id,
            store.gamePresetsFlow.first()["com.dts.freefireth"]?.refreshRateMode
        )
    }
}
