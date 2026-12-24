package com.optimizer.gameboost.engine

import android.content.Context
import android.content.ContextWrapper
import com.optimizer.gameboost.data.AppSnapshot
import com.optimizer.gameboost.data.GameProfilePreset
import com.optimizer.gameboost.data.ProfileRepository
import com.optimizer.gameboost.data.RefreshRateMode
import com.optimizer.gameboost.data.SettingsStore
import com.optimizer.gameboost.data.Snapshot
import com.optimizer.gameboost.data.SnapshotLoadResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class ProfileEngineImplTest {

    companion object {
        private val testFilesDir: File by lazy {
            Files.createTempDirectory("profile-engine-test-").toFile().apply { deleteOnExit() }
        }
    }

    private class FakeContext : ContextWrapper(null) {
        override fun getApplicationContext(): Context = this
        override fun getFilesDir(): File = testFilesDir
    }

    private class FakeProfileRepository(
        initialRestrictList: Set<String> = emptySet(),
        initialSnapshot: Snapshot? = null,
        private val onSaveSnapshot: (Snapshot) -> Unit = {}
    ) : ProfileRepository {
        private val restrictFlow = MutableStateFlow(initialRestrictList)
        var snapshot: Snapshot? = initialSnapshot
        var corruptedReason: String? = null
        val savedSnapshots = mutableListOf<Snapshot>()
        var clearCalls = 0

        override fun restrictList(): Flow<Set<String>> = restrictFlow

        override suspend fun setRestrictList(packages: Set<String>) {
            restrictFlow.value = packages
        }

        override suspend fun loadSnapshot(): Snapshot? = snapshot

        override suspend fun loadSnapshotResult(): SnapshotLoadResult {
            corruptedReason?.let { return SnapshotLoadResult.Corrupted(it) }
            return super.loadSnapshotResult()
        }

        override suspend fun saveSnapshot(snapshot: Snapshot) {
            this.snapshot = snapshot
            savedSnapshots += snapshot
            onSaveSnapshot(snapshot)
        }

        override suspend fun clearSnapshot() {
            clearCalls++
            snapshot = null
            corruptedReason = null
        }
    }

    private class FakeShellGateway(
        var available: Boolean = true,
        var permission: Boolean = true,
        var zenMode: Int = 0,
        var readZenModeHandler: (() -> Result<Int>)? = null,
        var setZenModeHandler: ((Int) -> Result<String>)? = null,
        var readHeadsUpHandler: (() -> Result<Int>)? = null,
        var readRefreshRateHandler: ((String) -> Result<String>)? = null,
        var setRefreshRateHandler: ((Int) -> Result<String>)? = null,
        var overlayHandler: ((String, String?, Int?, Int) -> Result<String>)? = null,
        var readMiuiPerfHandler: ((String) -> Result<String>)? = null,
        var setMiuiPerfHandler: ((Boolean) -> Result<String>)? = null,
        var readUiEffectHandler: ((String) -> Result<String>)? = null,
        var applyUiEffectsHandler: (() -> Result<String>)? = null,
        var cmdGameSetSupported: Boolean = false,
        var cmdGameSetHandler: ((String, String?, Int?, Int) -> Result<String>)? = null,
        var cachedPackages: List<String> = emptyList(),
        var downscaleHandler: (String, String, Int) -> Result<String> = { _, _, _ -> Result.success("OK") },
        var downscaleStateHandler: ((String) -> Result<String>)? = null,
        var restrictHandler: (String) -> Result<String> = { Result.success("OK") },
        var execHandler: (String) -> Result<String> = { Result.success("") },
        var wifiScanState: Int? = null,
        var bleScanState: Int? = null,
        var origMinRr: String = "",
        var origPeakRr: String = "",
        var origUserRr: String = "",
        private val timeline: MutableList<String> = mutableListOf()
    ) : ProfileEngineImpl.ShellGateway {
        var readZenModeCalls = 0
        val setZenModeCalls = mutableListOf<Int>()
        val setHeadsUpCalls = mutableListOf<Boolean>()
        val downscaleCalls = mutableListOf<Triple<String, String, Int>>()
        val trimRamCalls = mutableListOf<String>()
        val gameModeCalls = mutableListOf<Triple<String, String, Int>>()
        val wifiScanCalls = mutableListOf<Boolean>()
        val bleScanCalls = mutableListOf<Boolean>()
        val setRefreshRateCalls = mutableListOf<Int>()
        val setUserRefreshRateIncluded = mutableListOf<Boolean>()
        val restoreRefreshRateCalls = mutableListOf<Pair<String?, String?>>()
        val restoreUserRefreshRateCalls = mutableListOf<String?>()
        val overlayCalls = mutableListOf<Triple<String?, Int?, Int>>()
        val cmdGameSetCalls = mutableListOf<Triple<String?, Int?, Int>>()
        var probeCmdGameSetCalls = 0
        val setMiuiPerfCalls = mutableListOf<Boolean>()
        val restoreMiuiPerfCalls = mutableListOf<Triple<String?, String?, String?>>()
        var applyUiEffectsCalls = 0
        val restoreUiEffectsCalls = mutableListOf<List<String?>>()
        val trimSafeCachedCalls = mutableListOf<List<String>>()
        private val appliedDownscales = mutableMapOf<String, String>()

        override fun isAvailable(): Boolean = available
        override fun hasPermission(): Boolean = permission
        override suspend fun exec(cmd: String): Result<String> = execHandler(cmd)

        override suspend fun downscale(pkg: String, ratio: String, sdkInt: Int): Result<String> {
            downscaleCalls += Triple(pkg, ratio, sdkInt)
            timeline += "downscale:$ratio"
            val result = downscaleHandler(pkg, ratio, sdkInt)
            if (result.isSuccess) {
                if (ratio == "disable") appliedDownscales.remove(pkg)
                else appliedDownscales[pkg] = ratio
            }
            return result
        }

        override suspend fun restrictBackground(pkg: String): Result<String> = restrictHandler(pkg)
        override suspend fun compileSpeedProfile(pkg: String): Result<String> = Result.success("Success")

        override suspend fun readZenMode(): Result<Int> {
            readZenModeCalls++
            timeline += "readZenMode"
            return readZenModeHandler?.invoke() ?: Result.success(zenMode)
        }

        override suspend fun setZenMode(mode: Int): Result<String> {
            setZenModeCalls += mode
            timeline += "setZenMode:$mode"
            val result = setZenModeHandler?.invoke(mode) ?: Result.success("OK")
            if (result.isSuccess) {
                zenMode = mode
            }
            return result
        }

        override suspend fun readHeadsUpEnabled(): Result<Int> =
            readHeadsUpHandler?.invoke() ?: Result.success(1)

        override suspend fun setHeadsUpEnabled(enabled: Boolean): Result<String> {
            setHeadsUpCalls += enabled
            return Result.success("OK")
        }

        override suspend fun trimBackgroundRam(pkg: String): Result<String> {
            trimRamCalls += pkg
            return Result.success("OK")
        }

        override suspend fun setGameMode(pkg: String, mode: String, sdkInt: Int): Result<String> {
            gameModeCalls += Triple(pkg, mode, sdkInt)
            return Result.success("OK")
        }

        override suspend fun readWifiScanAlwaysEnabled(): Result<Int?> = Result.success(wifiScanState)

        override suspend fun setWifiScanAlwaysEnabled(enabled: Boolean): Result<String> {
            wifiScanCalls += enabled
            return Result.success("OK")
        }

        override suspend fun readBleScanAlwaysEnabled(): Result<Int?> = Result.success(bleScanState)

        override suspend fun setBleScanAlwaysEnabled(enabled: Boolean): Result<String> {
            bleScanCalls += enabled
            return Result.success("OK")
        }

        override suspend fun readRefreshRateSetting(key: String): Result<String> {
            readRefreshRateHandler?.let { return it(key) }
            return when (key) {
                "min_refresh_rate" -> Result.success(origMinRr)
                "peak_refresh_rate" -> Result.success(origPeakRr)
                "user_refresh_rate" -> Result.success(origUserRr)
                else -> Result.success("")
            }
        }

        override suspend fun setRefreshRate(hz: Int): Result<String> {
            setRefreshRateCalls += hz
            return setRefreshRateHandler?.invoke(hz) ?: Result.success("OK")
        }

        override suspend fun setRefreshRate(hz: Int, includeUserRefreshRate: Boolean): Result<String> {
            setUserRefreshRateIncluded += includeUserRefreshRate
            return setRefreshRate(hz)
        }

        override suspend fun restoreRefreshRate(origMin: String?, origPeak: String?): Result<String> {
            restoreRefreshRateCalls += (origMin to origPeak)
            return Result.success("OK")
        }

        override suspend fun restoreRefreshRate(origMin: String?, origPeak: String?, origUser: String?): Result<String> {
            restoreUserRefreshRateCalls += origUser
            return restoreRefreshRate(origMin, origPeak)
        }

        override suspend fun applyGameOverlay(pkg: String, ratio: String?, fps: Int?, sdkInt: Int): Result<String> {
            overlayCalls += Triple(ratio, fps, sdkInt)
            return overlayHandler?.invoke(pkg, ratio, fps, sdkInt) ?: Result.success("OK")
        }

        override suspend fun probeCmdGameSetSupport(sdkInt: Int): Boolean {
            probeCmdGameSetCalls++
            return cmdGameSetSupported
        }

        override suspend fun applyCmdGameSet(pkg: String, ratio: String?, fps: Int?, sdkInt: Int): Result<String> {
            cmdGameSetCalls += Triple(ratio, fps, sdkInt)
            val result = cmdGameSetHandler?.invoke(pkg, ratio, fps, sdkInt) ?: Result.success("OK")
            if (result.isSuccess) {
                if (ratio == null || ratio == "disable") appliedDownscales.remove(pkg)
                else appliedDownscales[pkg] = ratio
            }
            return result
        }

        override suspend fun readDownscaleState(pkg: String): Result<String> {
            downscaleStateHandler?.let { return it(pkg) }
            val applied = appliedDownscales[pkg]
            return Result.success(if (applied != null) "APPLIED:$applied" else "NOT_APPLIED")
        }

        override suspend fun readMiuiPerfSetting(key: String): Result<String> =
            readMiuiPerfHandler?.invoke(key) ?: Result.failure(UnsupportedOperationException("not configured"))

        override suspend fun setMiuiPerformanceMode(enabled: Boolean): Result<String> {
            setMiuiPerfCalls += enabled
            return setMiuiPerfHandler?.invoke(enabled) ?: Result.success("OK")
        }

        override suspend fun restoreMiuiPerformanceMode(
            origPowerBalanced: String?,
            origPowerPerf: String?,
            origSpeed: String?
        ): Result<String> {
            restoreMiuiPerfCalls += Triple(origPowerBalanced, origPowerPerf, origSpeed)
            return Result.success("OK")
        }

        override suspend fun readUiEffectSetting(key: String): Result<String> =
            readUiEffectHandler?.invoke(key) ?: Result.failure(UnsupportedOperationException("not configured"))

        override suspend fun applyReducedUiEffects(): Result<String> {
            applyUiEffectsCalls++
            return applyUiEffectsHandler?.invoke() ?: Result.success("OK")
        }

        override suspend fun restoreUiEffects(
            origBlur: String?,
            origWindowAnim: String?,
            origTransitionAnim: String?,
            origAnimator: String?
        ): Result<String> {
            restoreUiEffectsCalls += listOf(origBlur, origWindowAnim, origTransitionAnim, origAnimator)
            return Result.success("OK")
        }

        override suspend fun queryCachedPackages(): Result<List<String>> = Result.success(cachedPackages)

        override suspend fun trimSafeCachedMemory(packages: List<String>, includeCacheTrim: Boolean): Result<String> {
            trimSafeCachedCalls += packages
            return Result.success("OK")
        }
    }

    private fun createFakeContext(): Context {
        val unsafeClass = Class.forName("sun.misc.Unsafe")
        val field = unsafeClass.getDeclaredField("theUnsafe")
        field.isAccessible = true
        val unsafe = field.get(null)
        val allocateInstance = unsafeClass.getMethod("allocateInstance", Class::class.java)
        return allocateInstance.invoke(unsafe, FakeContext::class.java) as Context
    }

    private fun createEngine(
        repo: FakeProfileRepository = FakeProfileRepository()
    ): ProfileEngineImpl {
        return ProfileEngineImpl(
            context = createFakeContext(),
            repo = repo,
            snapshots = SnapshotStore(repo),
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        )
    }

    private fun createEngineWithFakeShell(
        repo: FakeProfileRepository = FakeProfileRepository(),
        shell: FakeShellGateway = FakeShellGateway(),
        dndEnabled: Boolean = true,
        sdkInt: Int = 33,
        context: Context = createFakeContext()
    ): ProfileEngineImpl {
        return ProfileEngineImpl(
            context = context,
            repo = repo,
            snapshots = SnapshotStore(repo),
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
            shell = shell,
            dndEnabledProvider = { dndEnabled },
            sdkIntProvider = { sdkInt }
        )
    }

    @Suppress("UNCHECKED_CAST")
    private fun setEngineState(engine: ProfileEngineImpl, isGaming: Boolean, activeGame: String?) {
        val gamingField = ProfileEngineImpl::class.java.getDeclaredField("_isGaming")
        gamingField.isAccessible = true
        (gamingField.get(engine) as MutableStateFlow<Boolean>).value = isGaming

        val activeField = ProfileEngineImpl::class.java.getDeclaredField("_activeGame")
        activeField.isAccessible = true
        (activeField.get(engine) as MutableStateFlow<String?>).value = activeGame
    }

    @Suppress("UNCHECKED_CAST")
    private fun setEngineAppliedState(
        engine: ProfileEngineImpl,
        dndApplied: Boolean,
        downscaleApplied: Boolean
    ) {
        val dndField = ProfileEngineImpl::class.java.getDeclaredField("_dndApplied")
        dndField.isAccessible = true
        (dndField.get(engine) as MutableStateFlow<Boolean>).value = dndApplied

        val downscaleField = ProfileEngineImpl::class.java.getDeclaredField("_downscaleApplied")
        downscaleField.isAccessible = true
        (downscaleField.get(engine) as MutableStateFlow<Boolean>).value = downscaleApplied
    }

    private fun invokeParseAppOpMode(engine: ProfileEngineImpl, output: String): String {
        val method = ProfileEngineImpl::class.java.getDeclaredMethod("parseAppOpMode", String::class.java)
        method.isAccessible = true
        return method.invoke(engine, output) as String
    }

    @Test
    fun enterGame_rejectsBlankPackage(): Unit = runBlocking {
        val repo = FakeProfileRepository()
        val engine = createEngine(repo)

        val result = engine.enterGame("   ")

        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull() is IllegalArgumentException)
        assertFalse(engine.isGaming.value)
        assertNull(engine.activeGame.value)
        assertNull(repo.snapshot)
    }

    @Test
    fun enterGame_rejectsProtectedAndSensitivePackages(): Unit = runBlocking {
        val repo = FakeProfileRepository()
        val engine = createEngine(repo)

        val protectedResult = engine.enterGame("com.android.systemui")
        val sensitiveResult = engine.enterGame("com.mservice.momo")

        assertTrue(protectedResult.isFailure)
        assertTrue(protectedResult.exceptionOrNull() is SecurityException)
        assertTrue(sensitiveResult.isFailure)
        assertTrue(sensitiveResult.exceptionOrNull() is SecurityException)
        assertFalse(engine.isGaming.value)
        assertNull(repo.snapshot)
    }

    @Test
    fun enterGame_failsWithoutShizukuPermissionAndLeavesStateClean(): Unit = runBlocking {
        val repo = FakeProfileRepository(setOf("com.ss.android.ugc.trill"))
        val engine = createEngine(repo)

        val result = engine.enterGame("com.dts.freefireth")

        assertTrue(result.isFailure)
        val error = result.exceptionOrNull()
        assertTrue(error is IllegalStateException || error is SecurityException)
        assertFalse(engine.isGaming.value)
        assertNull(engine.activeGame.value)
        assertNull(repo.snapshot)
    }

    @Test
    fun enterGame_rejectsWhenAlreadyGaming(): Unit = runBlocking {
        val engine = createEngine()
        setEngineState(engine, isGaming = true, activeGame = "com.dts.freefireth")

        val result = engine.enterGame("com.nexon.bluearchive")

        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull() is IllegalStateException)
        assertEquals("com.dts.freefireth", engine.activeGame.value)
    }

    @Test
    fun parseAppOpMode_parsesValidAndFallbackOutputs() {
        val engine = createEngine()

        assertEquals("ignore", invokeParseAppOpMode(engine, "Uid mode: ignore"))
        assertEquals(
            "allow",
            invokeParseAppOpMode(engine, "RUN_ANY_IN_BACKGROUND: allow; time=+1d2h3m4s5ms ago")
        )
        assertEquals("deny", invokeParseAppOpMode(engine, "  Uid mode: DENY  "))
        assertEquals(
            "ignore",
            invokeParseAppOpMode(engine, "RUN_ANY_IN_BACKGROUND: ignore\nRUN_IN_BACKGROUND: allow")
        )
        assertEquals("default", invokeParseAppOpMode(engine, "No operations."))
        assertEquals("default", invokeParseAppOpMode(engine, "RUN_ANY_IN_BACKGROUND:   "))
        assertEquals("default", invokeParseAppOpMode(engine, ""))
        assertEquals(
            "ignore",
            invokeParseAppOpMode(engine, "Uid mode: allow\nRUN_ANY_IN_BACKGROUND: ignore; time=2026-12-12 10:15:30")
        )
    }

    @Test
    fun rollbackAll_keepsSnapshotAndGamingStateWhenCommandsFail(): Unit = runBlocking {
        val pendingSnapshot = Snapshot(
            gamePkg = "com.dts.freefireth",
            createdAt = 1234L,
            apps = listOf(AppSnapshot("com.ss.android.ugc.trill", "allow", "active")),
            downscaleApplied = false
        )
        val repo = FakeProfileRepository()
        val engine = createEngine(repo)
        repo.snapshot = pendingSnapshot
        setEngineState(engine, isGaming = true, activeGame = "com.dts.freefireth")

        val result = engine.rollbackAll()

        assertTrue(result.isFailure)
        assertNotNull(repo.snapshot)
        assertEquals(pendingSnapshot, repo.snapshot)
        assertEquals(0, repo.clearCalls)
        assertTrue(engine.isGaming.value)
        assertEquals("com.dts.freefireth", engine.activeGame.value)
        assertTrue(engine.logs.value.any { it.contains("giữ Snapshot để thử lại") })
    }

    @Test
    fun rollbackAll_keepsSnapshotWhenDownscaleResetFails(): Unit = runBlocking {
        val pendingSnapshot = Snapshot(
            gamePkg = "com.dts.freefireth",
            createdAt = 1234L,
            apps = emptyList(),
            downscaleApplied = true
        )
        val repo = FakeProfileRepository()
        val engine = createEngine(repo)
        repo.snapshot = pendingSnapshot
        setEngineState(engine, isGaming = true, activeGame = "com.dts.freefireth")

        val result = engine.rollbackAll()

        assertTrue(result.isFailure)
        assertEquals(pendingSnapshot, repo.snapshot)
        assertTrue(engine.isGaming.value)
    }

    @Test
    fun rollbackAll_clearsSnapshotAndResetsStateWhenNoCommandsFail(): Unit = runBlocking {
        val pendingSnapshot = Snapshot(
            gamePkg = "com.dts.freefireth",
            createdAt = 1234L,
            apps = emptyList(),
            downscaleApplied = true,
            zenMode = 2
        )
        val repo = FakeProfileRepository()
        val shell = FakeShellGateway()
        val engine = createEngineWithFakeShell(repo = repo, shell = shell)
        repo.snapshot = pendingSnapshot
        setEngineState(engine, isGaming = true, activeGame = "com.dts.freefireth")
        setEngineAppliedState(engine, dndApplied = true, downscaleApplied = true)

        val result = engine.rollbackAll()

        assertTrue(result.isSuccess)
        assertNull(repo.snapshot)
        assertEquals(1, repo.clearCalls)
        assertFalse(engine.isGaming.value)
        assertNull(engine.activeGame.value)
        assertFalse(engine.dndApplied.value)
        assertFalse(engine.downscaleApplied.value)
        assertEquals(listOf(2), shell.setZenModeCalls)
        assertTrue(shell.downscaleCalls.any { it.second == "disable" })
    }

    @Test
    fun rollbackAll_whenSnapshotMissing_succeedsIdempotently(): Unit = runBlocking {
        val repo = FakeProfileRepository()
        val engine = createEngine(repo)
        setEngineState(engine, isGaming = true, activeGame = "com.dts.freefireth")

        val result = engine.rollbackAll()

        assertTrue(result.isSuccess)
        assertFalse(engine.isGaming.value)
        assertNull(engine.activeGame.value)
    }

    @Test
    fun init_detectsPendingSnapshotAndKeepsItIfAutoRollbackFails() {
        val pendingSnapshot = Snapshot(
            gamePkg = "com.dts.freefireth",
            createdAt = 999L,
            apps = listOf(AppSnapshot("com.ss.android.ugc.trill", "default", "active")),
            downscaleApplied = false
        )
        val repo = FakeProfileRepository(initialSnapshot = pendingSnapshot)

        val engine = createEngine(repo)

        assertEquals(pendingSnapshot, repo.snapshot)
        assertTrue(engine.logs.value.any { it.contains("Phát hiện Snapshot dở từ lần trước") })
    }

    @Test
    fun enterGame_enablesDndAndSavesOriginalZenModeBeforeChanging(): Unit = runBlocking {
        val timeline = mutableListOf<String>()
        val repo = FakeProfileRepository(
            initialRestrictList = setOf("com.ss.android.ugc.trill"),
            onSaveSnapshot = { timeline += "save:zen=${it.zenMode}" }
        )
        val shell = FakeShellGateway(
            zenMode = 0,
            timeline = timeline
        )
        val engine = createEngineWithFakeShell(repo = repo, shell = shell, dndEnabled = true)

        val result = engine.enterGame("com.dts.freefireth")

        assertTrue(result.isSuccess)
        assertEquals(2, shell.readZenModeCalls)
        assertEquals(listOf(1), shell.setZenModeCalls)
        assertEquals(1, shell.zenMode)
        val saveIdx = timeline.indexOf("save:zen=0")
        val setIdx = timeline.indexOf("setZenMode:1")
        assertTrue(saveIdx >= 0)
        assertTrue(setIdx > saveIdx)
        assertEquals(0, repo.snapshot?.zenMode)
        assertEquals(true, repo.snapshot?.downscaleApplied)
        assertTrue(engine.dndApplied.value)
        assertTrue(engine.downscaleApplied.value)
        assertTrue(engine.logs.value.any { it.contains("DND bật") })
    }

    @Test
    fun enterGame_whenDndBlockedSilentlyBySystem_keepsDndAppliedFalse(): Unit = runBlocking {
        val repo = FakeProfileRepository()
        val shell = FakeShellGateway(
            zenMode = 0,
            readZenModeHandler = { Result.success(0) }
        )
        val engine = createEngineWithFakeShell(repo = repo, shell = shell, dndEnabled = true)

        val result = engine.enterGame("com.dts.freefireth")

        assertTrue(result.isSuccess)
        assertEquals(2, shell.readZenModeCalls)
        assertEquals(listOf(1), shell.setZenModeCalls)
        assertFalse(engine.dndApplied.value)
        assertFalse(engine.logs.value.any { it.contains("DND bật") })
    }

    @Test
    fun enterGame_whenSetZenModeFails_logsErrorAndDoesNotMarkDndApplied(): Unit = runBlocking {
        val timeline = mutableListOf<String>()
        val repo = FakeProfileRepository(
            onSaveSnapshot = { timeline += "save:zen=${it.zenMode}" }
        )
        val shell = FakeShellGateway(
            zenMode = 0,
            setZenModeHandler = { Result.failure(RuntimeException("MIUI chặn DND")) },
            timeline = timeline
        )
        val engine = createEngineWithFakeShell(repo = repo, shell = shell, dndEnabled = true)

        val result = engine.enterGame("com.dts.freefireth")

        assertTrue(result.isSuccess)
        assertEquals(1, shell.readZenModeCalls)
        val saveIdx = timeline.indexOf("save:zen=0")
        val setIdx = timeline.indexOf("setZenMode:1")
        assertTrue(saveIdx >= 0)
        assertTrue(setIdx > saveIdx)
        assertFalse(engine.dndApplied.value)
        assertNull(repo.snapshot?.zenMode)
        assertTrue(engine.logs.value.any { it.contains("LỖI") && it.contains("MIUI chặn DND") })
        assertFalse(engine.logs.value.any { it.contains("DND bật") })
    }

    @Test
    fun enterGame_whenReadAndSetZenModeFail_keepsZenModeNullAndRollbackSkipsDnd(): Unit = runBlocking {
        val repo = FakeProfileRepository()
        val shell = FakeShellGateway(
            readZenModeHandler = { Result.failure(RuntimeException("không đọc được zen_mode")) },
            setZenModeHandler = { Result.failure(RuntimeException("không bật được DND")) }
        )
        val engine = createEngineWithFakeShell(repo = repo, shell = shell, dndEnabled = true)

        val enterResult = engine.enterGame("com.dts.freefireth")

        assertTrue(enterResult.isSuccess)
        assertEquals(1, shell.readZenModeCalls)
        assertTrue(shell.setZenModeCalls.isEmpty())
        assertNull(repo.snapshot?.zenMode)
        assertTrue(repo.savedSnapshots.none { it.zenMode == 0 })
        assertFalse(engine.dndApplied.value)

        val rollbackResult = engine.rollbackAll()

        assertTrue(rollbackResult.isSuccess)
        assertTrue(shell.setZenModeCalls.isEmpty())
        assertNull(repo.snapshot)
    }

    @Test
    fun enterGame_whenSetZenModeFails_doesNotRecordZeroZenModeAndSkipsRollbackDnd(): Unit = runBlocking {
        val repo = FakeProfileRepository()
        val shell = FakeShellGateway(
            zenMode = 2,
            setZenModeHandler = { Result.failure(RuntimeException("MIUI chặn DND")) }
        )
        val engine = createEngineWithFakeShell(repo = repo, shell = shell, dndEnabled = true)

        val enterResult = engine.enterGame("com.dts.freefireth")

        assertTrue(enterResult.isSuccess)
        assertFalse(engine.dndApplied.value)
        assertNull(repo.snapshot?.zenMode)
        assertTrue(repo.savedSnapshots.none { it.zenMode == 0 })

        val rollbackResult = engine.rollbackAll()

        assertTrue(rollbackResult.isSuccess)
        assertEquals(listOf(1), shell.setZenModeCalls)
    }

    @Test
    fun enterGame_usesPerGameDownscaleRatioFromSettingsStore(): Unit = runBlocking {
        val context = createFakeContext()
        val settings = SettingsStore(context)
        settings.setGameDownscale("com.nexon.bluearchive", "0.75")

        val repo = FakeProfileRepository()
        val shell = FakeShellGateway()
        val engine = createEngineWithFakeShell(
            repo = repo,
            shell = shell,
            dndEnabled = false,
            sdkInt = 33,
            context = context
        )

        val customResult = engine.enterGame("com.nexon.bluearchive")

        assertTrue(customResult.isSuccess)
        assertEquals(listOf(Triple("com.nexon.bluearchive", "0.75", 33)), shell.downscaleCalls)
        assertTrue(engine.downscaleApplied.value)
        assertTrue(engine.logs.value.any { it.contains("0.75") })

        assertTrue(engine.rollbackAll().isSuccess)
        assertEquals(
            listOf(
                Triple("com.nexon.bluearchive", "0.75", 33),
                Triple("com.nexon.bluearchive", "disable", 33)
            ),
            shell.downscaleCalls
        )

        val defaultResult = engine.enterGame("com.garena.game.kgvn")

        assertTrue(defaultResult.isSuccess)
        assertEquals(Triple("com.garena.game.kgvn", "0.8", 33), shell.downscaleCalls.last())
        assertTrue(engine.downscaleApplied.value)
    }

    @Test
    fun enterGame_whenDndDisabled_skipsSetZenModeAndLeavesZenModeNull(): Unit = runBlocking {
        val repo = FakeProfileRepository()
        val shell = FakeShellGateway()
        val engine = createEngineWithFakeShell(repo = repo, shell = shell, dndEnabled = false)

        val result = engine.enterGame("com.dts.freefireth")

        assertTrue(result.isSuccess)
        assertEquals(0, shell.readZenModeCalls)
        assertTrue(shell.setZenModeCalls.isEmpty())
        assertNull(repo.snapshot?.zenMode)
        assertFalse(engine.dndApplied.value)
        assertFalse(engine.logs.value.any { it.contains("DND bật") })
    }

    @Test
    fun enterGame_whenDownscaleNotAppliedOnDevice_keepsDownscaleAppliedFalse(): Unit = runBlocking {
        val repo = FakeProfileRepository()
        val shell = FakeShellGateway(
            downscaleHandler = { _, _, _ -> Result.success("") },
            downscaleStateHandler = { Result.success("NOT_APPLIED") }
        )
        val engine = createEngineWithFakeShell(repo = repo, shell = shell, dndEnabled = false)

        val result = engine.enterGame("com.dts.freefireth")

        assertTrue(result.isSuccess)
        assertEquals(false, repo.snapshot?.downscaleApplied)
        assertFalse(engine.downscaleApplied.value)
        assertTrue(engine.logs.value.any { it.contains("NOT_APPLIED") })
    }

    @Test
    fun enterGame_whenDownscaleStateUnknown_keepsSnapshotDownscaleAppliedTrueForRollback(): Unit = runBlocking {
        val repo = FakeProfileRepository()
        val shell = FakeShellGateway(
            downscaleHandler = { _, _, _ -> Result.success("Enable downscaling ratio for com.dts.freefireth to 0.8") },
            downscaleStateHandler = { Result.success("UNKNOWN") }
        )
        val engine = createEngineWithFakeShell(repo = repo, shell = shell, dndEnabled = false, sdkInt = 31)

        val result = engine.enterGame("com.dts.freefireth")

        assertTrue(result.isSuccess)
        assertEquals(true, repo.snapshot?.downscaleApplied)
        assertFalse(engine.downscaleApplied.value)

        val rollback = engine.rollbackAll()
        assertTrue(rollback.isSuccess)
        assertTrue(shell.downscaleCalls.any { it == Triple("com.dts.freefireth", "disable", 31) })
        assertNull(repo.snapshot)
    }

    @Test
    fun rollbackAll_restoresOriginalZenModeWhenPresent(): Unit = runBlocking {
        val pendingSnapshot = Snapshot(
            gamePkg = "com.dts.freefireth",
            createdAt = 1234L,
            apps = emptyList(),
            downscaleApplied = true,
            zenMode = 0
        )
        val repo = FakeProfileRepository()
        val shell = FakeShellGateway(zenMode = 1)
        val engine = createEngineWithFakeShell(repo = repo, shell = shell)
        repo.snapshot = pendingSnapshot
        setEngineState(engine, isGaming = true, activeGame = "com.dts.freefireth")

        val result = engine.rollbackAll()

        assertTrue(result.isSuccess)
        assertEquals(listOf(0), shell.setZenModeCalls)
        assertEquals(0, shell.zenMode)
        assertTrue(shell.downscaleCalls.any { it.second == "disable" })
        assertNull(repo.snapshot)
        assertFalse(engine.isGaming.value)
        assertFalse(engine.dndApplied.value)
        assertFalse(engine.downscaleApplied.value)
    }

    @Test
    fun rollbackAll_keepsSnapshotWhenZenModeRestoreFails(): Unit = runBlocking {
        val pendingSnapshot = Snapshot(
            gamePkg = "com.dts.freefireth",
            createdAt = 1234L,
            apps = emptyList(),
            downscaleApplied = false,
            zenMode = 0
        )
        val repo = FakeProfileRepository()
        val shell = FakeShellGateway(
            setZenModeHandler = { Result.failure(RuntimeException("restore failed")) }
        )
        val engine = createEngineWithFakeShell(repo = repo, shell = shell)
        repo.snapshot = pendingSnapshot
        setEngineState(engine, isGaming = true, activeGame = "com.dts.freefireth")

        val result = engine.rollbackAll()

        assertTrue(result.isFailure)
        assertEquals(pendingSnapshot, repo.snapshot)
        assertTrue(engine.isGaming.value)
    }

    @Test
    fun snapshot_backwardCompatibleWhenZenModeMissingFromJson() {
        val legacyJson = """{"gamePkg":"com.dts.freefireth","createdAt":1234,"apps":[],"downscaleApplied":true,"schemaVersion":1}"""
        val json = Json { ignoreUnknownKeys = true }

        val decoded = json.decodeFromString(Snapshot.serializer(), legacyJson)

        assertEquals("com.dts.freefireth", decoded.gamePkg)
        assertEquals(1234L, decoded.createdAt)
        assertTrue(decoded.apps.isEmpty())
        assertTrue(decoded.downscaleApplied)
        assertEquals(1, decoded.schemaVersion)
        assertNull(decoded.zenMode)
    }

    // (a) Bug nghi ngờ: lỗi binder/reflection từ Shizuku ném exception ra ngoài engine (crash app)
    //     hoặc để lại Snapshot/state rác. Kỳ vọng: không lan exception, trả Result.failure, state sạch.
    @Test
    fun enterGame_whenShellThrowsBinderException_returnsFailureWithoutLeakingState(): Unit = runBlocking {
        val repo = FakeProfileRepository(setOf("com.ss.android.ugc.trill"))
        val shell = FakeShellGateway(
            execHandler = { throw RuntimeException("Binder died: DeadObjectException") }
        )
        val engine = createEngineWithFakeShell(repo = repo, shell = shell)

        val result = engine.enterGame("com.dts.freefireth")

        assertTrue(result.isFailure)
        assertFalse(engine.isGaming.value)
        assertNull(engine.activeGame.value)
        // Exception xảy ra trước khi lưu Snapshot → không được để lại Snapshot dở.
        assertNull(repo.snapshot)
        assertTrue(engine.logs.value.any { it.contains("LỖI bật Gaming Profile") })
    }

    // (a) Bug nghi ngờ: rollbackAll nuốt/lan exception khi shell lỗi binder giữa chừng,
    //     làm mất Snapshot hoặc đánh dấu đã khôi phục khi chưa xong. Kỳ vọng: giữ Snapshot, giữ isGaming.
    @Test
    fun rollbackAll_whenShellThrowsDuringRestore_keepsSnapshotForRetry(): Unit = runBlocking {
        val pendingSnapshot = Snapshot(
            gamePkg = "com.dts.freefireth",
            createdAt = 1L,
            apps = listOf(AppSnapshot("com.ss.android.ugc.trill", "default", "active")),
            downscaleApplied = false,
            zenMode = null
        )
        val repo = FakeProfileRepository(initialSnapshot = pendingSnapshot)
        val shell = FakeShellGateway(
            execHandler = { throw IllegalStateException("Shizuku reflection failed") }
        )
        val engine = createEngineWithFakeShell(repo = repo, shell = shell)
        setEngineState(engine, isGaming = true, activeGame = "com.dts.freefireth")

        val result = engine.rollbackAll()

        assertTrue(result.isFailure)
        assertEquals(pendingSnapshot, repo.snapshot)
        assertEquals(0, repo.clearCalls)
        assertTrue(engine.isGaming.value)
        assertEquals("com.dts.freefireth", engine.activeGame.value)
    }

    // (b) Bug nghi ngờ: zen_mode đi 0→2→0 (MIUI/hệ thống đặt priority=2 sau khi set 1).
    //     Kỳ vọng: enter lưu zen gốc=0 TRƯỚC khi đổi, exit khôi phục về 0 và XOÁ key active_snapshot.
    @Test
    fun dnd_zenModeZeroToTwoAndBack_savesThenClearsActiveSnapshot(): Unit = runBlocking {
        val repo = FakeProfileRepository(setOf("com.ss.android.ugc.trill"))
        val shell = FakeShellGateway(zenMode = 0)
        // Đọc gốc (lần đầu) = 0; sau khi set(1), hệ thống báo 2.
        shell.readZenModeHandler = {
            Result.success(if (shell.setZenModeCalls.isEmpty()) 0 else 2)
        }
        val engine = createEngineWithFakeShell(repo = repo, shell = shell, dndEnabled = true)

        val enterResult = engine.enterGame("com.dts.freefireth")

        assertTrue(enterResult.isSuccess)
        assertEquals(0, repo.savedSnapshots.first().zenMode)
        assertEquals(listOf(1), shell.setZenModeCalls)
        assertNotNull(repo.snapshot)

        val exitResult = engine.exitGame()

        assertTrue(exitResult.isSuccess)
        assertEquals(listOf(1, 0), shell.setZenModeCalls)
        assertEquals(0, shell.zenMode)
        assertNull(repo.snapshot)
        assertEquals(1, repo.clearCalls)
        assertFalse(engine.isGaming.value)
        assertFalse(engine.dndApplied.value)
    }

    @Test
    fun exitGame_preservesDownscaleWhileRestoringDndAndApps(): Unit = runBlocking {
        val repo = FakeProfileRepository(setOf("com.facebook.katana"))
        val shell = FakeShellGateway(zenMode = 0)
        val engine = ProfileEngineImpl(
            context = createFakeContext(),
            repo = repo,
            snapshots = SnapshotStore(repo),
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
            shell = shell,
            dndEnabledProvider = { true },
            sdkIntProvider = { 31 },
            downscaleRatioProvider = { "0.7" },
            forceStopEnabledProvider = { true }
        )

        assertTrue(engine.enterGame("com.dts.freefireth").isSuccess)
        assertEquals(listOf(Triple("com.dts.freefireth", "0.7", 31)), shell.downscaleCalls)

        assertTrue(engine.exitGame().isSuccess)
        // exitGame giữ nguyên downscale để lần mở game tiếp theo áp dụng đúng 0.7x.
        assertEquals(listOf(Triple("com.dts.freefireth", "0.7", 31)), shell.downscaleCalls)
        assertEquals(listOf(1, 0), shell.setZenModeCalls)
        assertNull(repo.snapshot)
        assertFalse(engine.isGaming.value)
    }

    @Test
    fun enterGame_skipsSnapshotForAlreadyRestrictedAppsAndStillForceStops(): Unit = runBlocking {
        val executed = mutableListOf<String>()
        val repo = FakeProfileRepository(setOf("com.ss.android.ugc.trill", "com.facebook.katana"))
        val shell = FakeShellGateway(
            execHandler = { cmd ->
                executed += cmd
                when {
                    cmd == "pm path android" -> Result.success("package:/system/framework/framework-res.apk")
                    cmd.startsWith("pm path ") -> Result.success("package:/data/app/base.apk")
                    cmd == "appops get com.ss.android.ugc.trill RUN_ANY_IN_BACKGROUND" ->
                        Result.success("RUN_ANY_IN_BACKGROUND: ignore; time=+17h ago")
                    cmd == "am get-standby-bucket com.ss.android.ugc.trill" -> Result.success("40")
                    cmd == "appops get com.facebook.katana RUN_ANY_IN_BACKGROUND" ->
                        Result.success("RUN_ANY_IN_BACKGROUND: allow")
                    cmd == "am get-standby-bucket com.facebook.katana" -> Result.success("10")
                    else -> Result.success("")
                }
            }
        )
        val engine = ProfileEngineImpl(
            context = createFakeContext(),
            repo = repo,
            snapshots = SnapshotStore(repo),
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
            shell = shell,
            dndEnabledProvider = { false },
            sdkIntProvider = { 31 },
            downscaleRatioProvider = { "0.7" },
            forceStopEnabledProvider = { true }
        )

        assertTrue(engine.enterGame("com.dts.freefireth").isSuccess)
        // TikTok đã ignore+rare từ trước -> KHÔNG đưa vào Snapshot để rollback không ghi đè; vẫn force-stop xả RAM.
        assertEquals(listOf("com.facebook.katana"), repo.snapshot?.apps?.map { it.pkg })
        assertTrue(executed.contains("am force-stop com.ss.android.ugc.trill"))
        assertTrue(executed.contains("am force-stop com.facebook.katana"))

        assertTrue(engine.exitGame().isSuccess)
        // Khi thoát game: chỉ khôi phục Facebook, không chạm lại TikTok.
        assertTrue(executed.none { it.contains("appops set com.ss.android.ugc.trill") })
        assertTrue(executed.any { it == "appops set com.facebook.katana RUN_ANY_IN_BACKGROUND allow" })
    }

    @Test
    fun enterGame_whenReadOriginalAppOpsFails_skipsFakeSnapshot(): Unit = runBlocking {
        val repo = FakeProfileRepository(setOf("com.ss.android.ugc.trill"))
        val shell = FakeShellGateway(
            execHandler = { cmd ->
                when {
                    cmd == "pm path android" -> Result.success("package:/system/framework/framework-res.apk")
                    cmd.startsWith("pm path ") -> Result.success("package:/data/app/base.apk")
                    cmd.startsWith("appops get ") -> Result.failure(RuntimeException("timeout reading appops"))
                    else -> Result.success("")
                }
            }
        )
        val engine = ProfileEngineImpl(
            context = createFakeContext(),
            repo = repo,
            snapshots = SnapshotStore(repo),
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
            shell = shell,
            dndEnabledProvider = { false },
            sdkIntProvider = { 31 },
            downscaleRatioProvider = { "0.7" },
            forceStopEnabledProvider = { false }
        )

        assertTrue(engine.enterGame("com.dts.freefireth").isSuccess)
        assertTrue(repo.snapshot?.apps.orEmpty().isEmpty())
    }

    @Test
    fun enterGame_blocksHeadsUpNotificationsAndRestoresOnExit(): Unit = runBlocking {
        val repo = FakeProfileRepository(emptySet())
        val shell = FakeShellGateway(zenMode = 0)
        val engine = createEngineWithFakeShell(repo = repo, shell = shell, dndEnabled = true)

        assertTrue(engine.enterGame("com.dts.freefireth").isSuccess)
        assertTrue(engine.headsUpBlocked.value)
        assertEquals(1, repo.snapshot?.headsUpEnabled)
        assertEquals(listOf(false), shell.setHeadsUpCalls)

        assertTrue(engine.exitGame().isSuccess)
        assertFalse(engine.headsUpBlocked.value)
        assertEquals(listOf(false, true), shell.setHeadsUpCalls)
    }

    @Test
    fun enterGame_appliesComboPresetAndRestoresEverythingOnExit(): Unit = runBlocking {
        val repo = FakeProfileRepository(setOf("com.facebook.katana"))
        val shell = FakeShellGateway(
            zenMode = 0,
            wifiScanState = 1,
            bleScanState = 1,
            origMinRr = "",
            origPeakRr = "120",
            execHandler = { cmd ->
                when {
                    cmd == "pm path android" -> Result.success("package:/system/framework/framework-res.apk")
                    cmd.startsWith("pm path ") -> Result.success("package:/data/app/base.apk")
                    cmd == "appops get com.facebook.katana RUN_ANY_IN_BACKGROUND" -> Result.success("RUN_ANY_IN_BACKGROUND: allow")
                    cmd == "am get-standby-bucket com.facebook.katana" -> Result.success("10")
                    else -> Result.success("")
                }
            }
        )
        val preset = GameProfilePreset(
            dndEnabled = true,
            clearBgRam = true,
            blockNetworkScan = true,
            performanceGameMode = true,
            refreshRateMode = RefreshRateMode.HZ_60.id
        )
        val engine = ProfileEngineImpl(
            context = createFakeContext(),
            repo = repo,
            snapshots = SnapshotStore(repo),
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
            shell = shell,
            dndEnabledProvider = { false },
            sdkIntProvider = { 33 },
            downscaleRatioProvider = { "0.8" },
            forceStopEnabledProvider = { false },
            presetProvider = { preset },
            supportedRefreshRatesProvider = { listOf(60, 120) }
        )

        assertTrue(engine.enterGame("com.dts.freefireth").isSuccess)
        assertTrue(engine.networkScanBlocked.value)
        assertTrue(engine.gameModeApplied.value)
        assertTrue(engine.refreshRateApplied.value)
        assertEquals(1, engine.ramTrimmedCount.value)

        // Snapshot saved before mutations has all originals
        val snap = repo.snapshot
        assertNotNull(snap)
        assertEquals(1, snap?.wifiScanAlwaysEnabled)
        assertEquals(1, snap?.bleScanAlwaysEnabled)
        assertTrue(snap?.gameModeApplied == true)
        assertTrue(snap?.refreshRateApplied == true)
        assertEquals("", snap?.origMinRefreshRate)
        assertEquals("120", snap?.origPeakRefreshRate)

        assertEquals(listOf(false), shell.wifiScanCalls)
        assertEquals(listOf(false), shell.bleScanCalls)
        assertEquals(listOf(Triple("com.dts.freefireth", "performance", 33)), shell.gameModeCalls)
        assertEquals(listOf(60), shell.setRefreshRateCalls)
        assertEquals(listOf("com.facebook.katana"), shell.trimRamCalls)

        assertTrue(engine.exitGame().isSuccess)
        assertFalse(engine.networkScanBlocked.value)
        assertFalse(engine.gameModeApplied.value)
        assertFalse(engine.refreshRateApplied.value)
        assertEquals(0, engine.ramTrimmedCount.value)
        assertEquals(listOf(false, true), shell.wifiScanCalls)
        assertEquals(listOf(false, true), shell.bleScanCalls)
        assertEquals(
            listOf(
                Triple("com.dts.freefireth", "performance", 33),
                Triple("com.dts.freefireth", "standard", 33)
            ),
            shell.gameModeCalls
        )
        assertEquals(listOf("" to "120"), shell.restoreRefreshRateCalls)
        assertNull(repo.snapshot)
    }

    @Test
    fun enterGame_singleHzDisplaySkipsRefreshRateLock(): Unit = runBlocking {
        val repo = FakeProfileRepository(emptySet())
        val shell = FakeShellGateway()
        val preset = GameProfilePreset(
            refreshRateMode = RefreshRateMode.MAX.id
        )
        val engine = ProfileEngineImpl(
            context = createFakeContext(),
            repo = repo,
            snapshots = SnapshotStore(repo),
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
            shell = shell,
            sdkIntProvider = { 31 },
            presetProvider = { preset },
            supportedRefreshRatesProvider = { listOf(60) }
        )

        assertTrue(engine.enterGame("com.dts.freefireth").isSuccess)
        assertFalse(engine.refreshRateApplied.value)
        assertTrue(shell.setRefreshRateCalls.isEmpty())
        assertFalse(repo.snapshot?.refreshRateApplied == true)
    }

    @Test
    fun enterGame_presetCanDisableAllOptionalTweaksPerGame(): Unit = runBlocking {
        val repo = FakeProfileRepository(setOf("com.facebook.katana"))
        val shell = FakeShellGateway(
            wifiScanState = 1,
            bleScanState = 1,
            execHandler = { cmd ->
                when {
                    cmd == "pm path android" -> Result.success("package:/system/framework/framework-res.apk")
                    cmd.startsWith("pm path ") -> Result.success("package:/data/app/base.apk")
                    cmd == "appops get com.facebook.katana RUN_ANY_IN_BACKGROUND" -> Result.success("RUN_ANY_IN_BACKGROUND: allow")
                    cmd == "am get-standby-bucket com.facebook.katana" -> Result.success("10")
                    else -> Result.success("")
                }
            }
        )
        val preset = GameProfilePreset(
            dndEnabled = false,
            clearBgRam = false,
            blockNetworkScan = false,
            performanceGameMode = false,
            refreshRateMode = RefreshRateMode.DEFAULT.id
        )
        val engine = ProfileEngineImpl(
            context = createFakeContext(),
            repo = repo,
            snapshots = SnapshotStore(repo),
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
            shell = shell,
            dndEnabledProvider = { true },
            sdkIntProvider = { 33 },
            forceStopEnabledProvider = { true },
            presetProvider = { preset },
            supportedRefreshRatesProvider = { listOf(60, 120) }
        )

        assertTrue(engine.enterGame("com.dts.freefireth").isSuccess)
        assertFalse(engine.dndApplied.value)
        assertFalse(engine.headsUpBlocked.value)
        assertFalse(engine.networkScanBlocked.value)
        assertFalse(engine.gameModeApplied.value)
        assertFalse(engine.refreshRateApplied.value)
        assertEquals(0, engine.ramTrimmedCount.value)
        assertTrue(shell.setZenModeCalls.isEmpty())
        assertTrue(shell.setHeadsUpCalls.isEmpty())
        assertTrue(shell.wifiScanCalls.isEmpty())
        assertTrue(shell.bleScanCalls.isEmpty())
        assertTrue(shell.gameModeCalls.isEmpty())
        assertTrue(shell.setRefreshRateCalls.isEmpty())
        assertTrue(shell.trimRamCalls.isEmpty())
    }

    @Test
    fun enterGame_skipsDownscaleCommandWhenAlreadyAppliedAtSameRatio(): Unit = runBlocking {
        val repo = FakeProfileRepository(emptySet())
        val shell = FakeShellGateway()
        val engine = ProfileEngineImpl(
            context = createFakeContext(),
            repo = repo,
            snapshots = SnapshotStore(repo),
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
            shell = shell,
            dndEnabledProvider = { false },
            sdkIntProvider = { 31 },
            downscaleRatioProvider = { "0.7" },
            forceStopEnabledProvider = { false },
            presetProvider = { GameProfilePreset() }
        )

        assertTrue(engine.enterGame("com.nexon.bluearchive").isSuccess)
        assertEquals(1, shell.downscaleCalls.size)
        assertTrue(engine.downscaleApplied.value)

        // Thoát phiên thường vẫn giữ downscale 0.7
        assertTrue(engine.exitGame().isSuccess)
        assertEquals(1, shell.downscaleCalls.size)

        // Vào lại game cùng tỉ lệ 0.7 -> KHÔNG chạy lại cmd game downscale để tránh PlatformCompat KILL UID
        assertTrue(engine.enterGame("com.nexon.bluearchive").isSuccess)
        assertEquals(1, shell.downscaleCalls.size)
        assertTrue(engine.downscaleApplied.value)
        assertEquals(true, repo.snapshot?.downscaleApplied)
    }

    @Test
    fun enterGame_whenApplyDownscaleFalse_neverCallsDownscaleOnRunningGame(): Unit = runBlocking {
        val repo = FakeProfileRepository(emptySet())
        val shell = FakeShellGateway(zenMode = 0)
        val engine = ProfileEngineImpl(
            context = createFakeContext(),
            repo = repo,
            snapshots = SnapshotStore(repo),
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
            shell = shell,
            dndEnabledProvider = { true },
            sdkIntProvider = { 31 },
            downscaleRatioProvider = { "0.7" },
            forceStopEnabledProvider = { false },
            presetProvider = { GameProfilePreset() }
        )

        assertTrue(engine.enterGame("com.nexon.bluearchive", applyDownscale = false).isSuccess)
        assertTrue(shell.downscaleCalls.isEmpty())
        assertFalse(engine.downscaleApplied.value)
        assertTrue(engine.dndApplied.value)
        assertTrue(engine.headsUpBlocked.value)
    }

    @Test
    fun enterGame_whenRatioIsDisableAndAlreadyNotApplied_skipsDownscaleCommand(): Unit = runBlocking {
        val repo = FakeProfileRepository(emptySet())
        val shell = FakeShellGateway(
            downscaleStateHandler = { Result.success("NOT_APPLIED") }
        )
        val engine = ProfileEngineImpl(
            context = createFakeContext(),
            repo = repo,
            snapshots = SnapshotStore(repo),
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
            shell = shell,
            dndEnabledProvider = { false },
            sdkIntProvider = { 31 },
            downscaleRatioProvider = { "disable" },
            forceStopEnabledProvider = { false },
            presetProvider = { GameProfilePreset() }
        )

        assertTrue(engine.enterGame("com.nexon.bluearchive").isSuccess)
        assertTrue(shell.downscaleCalls.isEmpty())
        assertFalse(engine.downscaleApplied.value)
    }

    @Test
    fun enterGame_neverRestrictsOtherTrackedGamesInRestrictList(): Unit = runBlocking {
        val repo = FakeProfileRepository(setOf("com.dts.freefireth", "com.facebook.katana"))
        val restricted = mutableListOf<String>()
        val shell = FakeShellGateway(
            restrictHandler = { pkg ->
                restricted += pkg
                Result.success("OK")
            },
            execHandler = { cmd ->
                when {
                    cmd == "pm path android" -> Result.success("package:/system/framework/framework-res.apk")
                    cmd.startsWith("pm path ") -> Result.success("package:/data/app/base.apk")
                    cmd.startsWith("appops get ") -> Result.success("RUN_ANY_IN_BACKGROUND: allow")
                    cmd.startsWith("am get-standby-bucket ") -> Result.success("10")
                    else -> Result.success("")
                }
            }
        )
        val engine = ProfileEngineImpl(
            context = createFakeContext(),
            repo = repo,
            snapshots = SnapshotStore(repo),
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
            shell = shell,
            dndEnabledProvider = { false },
            sdkIntProvider = { 31 },
            downscaleRatioProvider = { "0.7" },
            forceStopEnabledProvider = { false },
            presetProvider = { GameProfilePreset() },
            trackedGamesProvider = { setOf("com.dts.freefireth", "com.nexon.bluearchive") }
        )

        assertTrue(engine.enterGame("com.nexon.bluearchive").isSuccess)
        assertEquals(listOf("com.facebook.katana"), restricted)
        assertEquals(listOf("com.facebook.katana"), repo.snapshot?.apps?.map { it.pkg })
    }

    @Test
    fun init_recoversPendingSnapshotWithoutResettingDownscale(): Unit = runBlocking {
        val pendingSnapshot = Snapshot(
            gamePkg = "com.dts.freefireth",
            createdAt = 1234L,
            apps = listOf(AppSnapshot("com.facebook.katana", "allow", "active")),
            downscaleApplied = true,
            zenMode = 0
        )
        val repo = FakeProfileRepository(initialSnapshot = pendingSnapshot)
        val shell = FakeShellGateway(zenMode = 1)

        val initScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val engine = ProfileEngineImpl(
            context = createFakeContext(),
            repo = repo,
            snapshots = SnapshotStore(repo),
            scope = initScope,
            shell = shell,
            sdkIntProvider = { 31 }
        )
        initScope.coroutineContext[kotlinx.coroutines.Job]?.children?.forEach { it.join() }

        assertEquals(listOf(0), shell.setZenModeCalls)
        assertNull(repo.snapshot)
        assertTrue(shell.downscaleCalls.isEmpty())
        assertFalse(engine.isGaming.value)
    }

    @Test
    fun enterGame_custom90HzOn144HzXiaomiDeviceSetsAndRestoresUserRefreshRate(): Unit = runBlocking {
        assertEquals(listOf(60, 90, 120, 144), GameProfilePreset.buildRefreshRateChoices(listOf(60, 120, 144)))
        assertEquals(90, GameProfilePreset.resolveRefreshRateHz("90", listOf(60, 120, 144)))

        val repo = FakeProfileRepository(emptySet())
        val shell = FakeShellGateway(origMinRr = "", origPeakRr = "144", origUserRr = "120")
        val preset = GameProfilePreset(
            dndEnabled = false,
            clearBgRam = false,
            blockNetworkScan = false,
            performanceGameMode = false,
            refreshRateMode = "90"
        )
        val engine = ProfileEngineImpl(
            context = createFakeContext(),
            repo = repo,
            snapshots = SnapshotStore(repo),
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
            shell = shell,
            sdkIntProvider = { 33 },
            presetProvider = { preset },
            supportedRefreshRatesProvider = { listOf(60, 120, 144) },
            isXiaomiProvider = { true }
        )

        assertTrue(engine.enterGame("com.dts.freefireth").isSuccess)
        assertTrue(engine.refreshRateApplied.value)
        assertEquals(listOf(90), shell.setRefreshRateCalls)
        assertEquals(listOf(true), shell.setUserRefreshRateIncluded)
        assertEquals("120", repo.snapshot?.origUserRefreshRate)

        assertTrue(engine.exitGame().isSuccess)
        assertEquals(listOf("120"), shell.restoreUserRefreshRateCalls)
    }

    @Test
    fun enterGame_android13TargetFpsAppliesOverlayAndCleansUpOnExit(): Unit = runBlocking {
        val repo = FakeProfileRepository(emptySet())
        val shell = FakeShellGateway()
        val preset = GameProfilePreset(
            dndEnabled = false,
            clearBgRam = false,
            blockNetworkScan = false,
            performanceGameMode = true,
            targetFps = 90
        )
        val engine = ProfileEngineImpl(
            context = createFakeContext(),
            repo = repo,
            snapshots = SnapshotStore(repo),
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
            shell = shell,
            sdkIntProvider = { 33 },
            downscaleRatioProvider = { "0.8" },
            presetProvider = { preset }
        )

        assertTrue(engine.enterGame("com.dts.freefireth").isSuccess)
        assertEquals(90, engine.fpsCapApplied.value)
        assertTrue(repo.snapshot?.fpsCapApplied == true)
        assertEquals(listOf(Triple("0.8", 90, 33)), shell.overlayCalls)

        assertTrue(engine.exitGame().isSuccess)
        assertNull(engine.fpsCapApplied.value)
        assertEquals(listOf(Triple("0.8", 90, 33), Triple("0.8", null, 33)), shell.overlayCalls)
    }

    @Test
    fun enterGame_whenPendingSnapshotExists_blocksNewSessionWithoutOverwriting(): Unit = runBlocking {
        val pendingSnapshot = Snapshot(
            gamePkg = "com.dts.freefireth",
            createdAt = 5555L,
            apps = listOf(AppSnapshot("com.facebook.katana", "allow", "active")),
            downscaleApplied = true,
            zenMode = 0
        )
        val repo = FakeProfileRepository(
            initialRestrictList = setOf("com.instagram.android")
        )
        val shell = FakeShellGateway(zenMode = 0)
        val engine = createEngineWithFakeShell(repo = repo, shell = shell, dndEnabled = true)
        repo.snapshot = pendingSnapshot

        val res = engine.enterGame("com.nexon.bluearchive")

        assertTrue(res.isFailure)
        assertEquals(pendingSnapshot, repo.snapshot)
        assertEquals(0, repo.savedSnapshots.size)
        assertEquals(0, shell.readZenModeCalls)
        assertTrue(shell.setZenModeCalls.isEmpty())
        assertTrue(shell.downscaleCalls.isEmpty())
        assertFalse(engine.isGaming.value)
    }

    @Test
    fun enterGame_whenRefreshRateReadFails_skipsSetRefreshRate(): Unit = runBlocking {
        val repo = FakeProfileRepository(emptySet())
        val shell = FakeShellGateway(
            readRefreshRateHandler = { key ->
                if (key == "user_refresh_rate") Result.failure(RuntimeException("read error"))
                else Result.success("60")
            }
        )
        val engine = ProfileEngineImpl(
            context = createFakeContext(),
            repo = repo,
            snapshots = SnapshotStore(repo),
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
            shell = shell,
            dndEnabledProvider = { false },
            sdkIntProvider = { 33 },
            presetProvider = { GameProfilePreset(refreshRateMode = "90") },
            supportedRefreshRatesProvider = { listOf(60, 120, 144) },
            isXiaomiProvider = { true }
        )

        assertTrue(engine.enterGame("com.dts.freefireth").isSuccess)
        assertFalse(engine.refreshRateApplied.value)
        assertTrue(shell.setRefreshRateCalls.isEmpty())
        assertFalse(repo.snapshot?.refreshRateApplied == true)
        assertNull(repo.snapshot?.origMinRefreshRate)
        assertNull(repo.snapshot?.origPeakRefreshRate)
        assertNull(repo.snapshot?.origUserRefreshRate)
    }

    @Test
    fun enterGame_whenHeadsUpReadFails_skipsHeadsUpMutation(): Unit = runBlocking {
        val repo = FakeProfileRepository(emptySet())
        val shell = FakeShellGateway(
            zenMode = 0,
            readHeadsUpHandler = { Result.failure(RuntimeException("heads_up blocked")) }
        )
        val engine = createEngineWithFakeShell(repo = repo, shell = shell, dndEnabled = true)

        assertTrue(engine.enterGame("com.dts.freefireth").isSuccess)
        assertTrue(engine.dndApplied.value)
        assertFalse(engine.headsUpBlocked.value)
        assertTrue(shell.setHeadsUpCalls.isEmpty())
        assertNull(repo.snapshot?.headsUpEnabled)
    }

    @Test
    fun rollback_restoresExactDndModes2And3(): Unit = runBlocking {
        for (origMode in listOf(2, 3)) {
            val repo = FakeProfileRepository(emptySet())
            val shell = FakeShellGateway(zenMode = origMode)
            val engine = createEngineWithFakeShell(repo = repo, shell = shell, dndEnabled = true)

            assertTrue(engine.enterGame("com.dts.freefireth").isSuccess)
            assertEquals(origMode, repo.snapshot?.zenMode)
            assertTrue(engine.exitGame().isSuccess)
            assertEquals(listOf(1, origMode), shell.setZenModeCalls)
        }
    }

    @Test
    fun enterGame_android13PartialDownscaleFailureRetainsRollbackExceptNotApplied(): Unit = runBlocking {
        // Android 13+ partial failure with APPLIED/UNKNOWN keeps downscaleApplied = true
        val repo1 = FakeProfileRepository(emptySet())
        val shell1 = FakeShellGateway(
            downscaleHandler = { _, _, _ -> Result.failure(RuntimeException("cmd game mode failed")) },
            downscaleStateHandler = { Result.success("UNKNOWN") }
        )
        val engine1 = createEngineWithFakeShell(repo = repo1, shell = shell1, dndEnabled = false, sdkInt = 33)
        assertTrue(engine1.enterGame("com.dts.freefireth").isSuccess)
        assertTrue(repo1.snapshot?.downscaleApplied == true)

        // Android 13+ failure with confirmed NOT_APPLIED clears downscaleApplied = false
        val repo2 = FakeProfileRepository(emptySet())
        val shell2 = FakeShellGateway(
            downscaleHandler = { _, _, _ -> Result.failure(RuntimeException("device_config denied")) },
            downscaleStateHandler = { Result.success("NOT_APPLIED") }
        )
        val engine2 = createEngineWithFakeShell(repo = repo2, shell = shell2, dndEnabled = false, sdkInt = 33)
        assertTrue(engine2.enterGame("com.dts.freefireth").isSuccess)
        assertFalse(repo2.snapshot?.downscaleApplied == true)

        // Android 12 single command failure clears downscaleApplied = false
        val repo3 = FakeProfileRepository(emptySet())
        val shell3 = FakeShellGateway(
            downscaleHandler = { _, _, _ -> Result.failure(RuntimeException("downscale failed")) },
            downscaleStateHandler = { Result.success("UNKNOWN") }
        )
        val engine3 = createEngineWithFakeShell(repo = repo3, shell = shell3, dndEnabled = false, sdkInt = 31)
        assertTrue(engine3.enterGame("com.dts.freefireth").isSuccess)
        assertFalse(repo3.snapshot?.downscaleApplied == true)
    }

    @Test
    fun enterGame_neverRestrictsOpaqueBanksOrContactsEvenIfInRestrictList(): Unit = runBlocking {
        val repo = FakeProfileRepository(
            setOf("com.mbmobile", "com.VCB", "com.android.contacts", "com.google.android.youtube")
        )
        val restricted = mutableListOf<String>()
        val shell = FakeShellGateway(
            restrictHandler = { pkg ->
                restricted += pkg
                Result.success("OK")
            },
            execHandler = { cmd ->
                when {
                    cmd == "pm path android" -> Result.success("package:/system/framework/framework-res.apk")
                    cmd.startsWith("pm path ") -> Result.success("package:/data/app/base.apk")
                    cmd.startsWith("appops get ") -> Result.success("RUN_ANY_IN_BACKGROUND: allow")
                    cmd.startsWith("am get-standby-bucket ") -> Result.success("10")
                    else -> Result.success("")
                }
            }
        )
        val engine = createEngineWithFakeShell(repo = repo, shell = shell, dndEnabled = false, sdkInt = 31)

        assertTrue(engine.enterGame("com.dts.freefireth").isSuccess)
        assertEquals(listOf("com.google.android.youtube"), restricted)
        assertEquals(listOf("com.google.android.youtube"), repo.snapshot?.apps?.map { it.pkg })
    }

    @Test
    fun enterGame_whenCorruptedSnapshotExists_blocksEntry_andRollbackAllClearsIt(): Unit = runBlocking {
        val repo = FakeProfileRepository(emptySet())
        repo.corruptedReason = "Corrupted JSON in DataStore"
        val shell = FakeShellGateway()
        val engine = createEngineWithFakeShell(repo = repo, shell = shell, dndEnabled = false, sdkInt = 33)

        val enterRes = engine.enterGame("com.dts.freefireth")
        assertTrue(enterRes.isFailure)
        assertNotNull(repo.corruptedReason)
        assertTrue(repo.savedSnapshots.isEmpty())

        val exitRes = engine.exitGame()
        assertTrue(exitRes.isFailure)
        assertNotNull(repo.corruptedReason)

        val rollbackAllRes = engine.rollbackAll()
        assertTrue(rollbackAllRes.isSuccess)
        assertNull(repo.corruptedReason)
        assertEquals(1, repo.clearCalls)
    }

    @Test
    fun enterGame_skipsExemptedAndNeverStandbyBuckets(): Unit = runBlocking {
        val repo = FakeProfileRepository(
            setOf("com.zing.zalo", "com.never.app", "com.normal.app")
        )
        val restricted = mutableListOf<String>()
        val shell = FakeShellGateway(
            restrictHandler = { pkg ->
                restricted += pkg
                Result.success("OK")
            },
            execHandler = { cmd ->
                when {
                    cmd == "pm path android" -> Result.success("package:/system/framework/framework-res.apk")
                    cmd.startsWith("pm path ") -> Result.success("package:/data/app/base.apk")
                    cmd.startsWith("appops get ") -> Result.success("RUN_ANY_IN_BACKGROUND: allow")
                    cmd == "am get-standby-bucket com.zing.zalo" -> Result.success("5")
                    cmd == "am get-standby-bucket com.never.app" -> Result.success("never")
                    cmd == "am get-standby-bucket com.normal.app" -> Result.success("10")
                    else -> Result.success("")
                }
            }
        )
        val engine = createEngineWithFakeShell(repo = repo, shell = shell, dndEnabled = false, sdkInt = 31)

        assertTrue(engine.enterGame("com.dts.freefireth").isSuccess)
        assertEquals(listOf("com.normal.app"), restricted)
        assertEquals(listOf("com.normal.app"), repo.snapshot?.apps?.map { it.pkg })
    }

    @Test
    fun enterGame_whenSetRefreshRateFails_retainsAppliedFlagAndOriginalsForRollback(): Unit = runBlocking {
        val repo = FakeProfileRepository(emptySet())
        val shell = FakeShellGateway(
            origMinRr = "60",
            origPeakRr = "120",
            setRefreshRateHandler = { Result.failure(RuntimeException("peak_refresh_rate write failed")) }
        )
        val preset = GameProfilePreset(
            dndEnabled = false,
            clearBgRam = false,
            blockNetworkScan = false,
            performanceGameMode = false,
            refreshRateMode = "60"
        )
        val engine = ProfileEngineImpl(
            context = createFakeContext(),
            repo = repo,
            snapshots = SnapshotStore(repo),
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
            shell = shell,
            sdkIntProvider = { 33 },
            presetProvider = { preset },
            supportedRefreshRatesProvider = { listOf(60, 120) },
            isXiaomiProvider = { false }
        )

        assertTrue(engine.enterGame("com.dts.freefireth").isSuccess)
        assertFalse(engine.refreshRateApplied.value)
        assertTrue(repo.snapshot?.refreshRateApplied == true)
        assertEquals("60", repo.snapshot?.origMinRefreshRate)
        assertEquals("120", repo.snapshot?.origPeakRefreshRate)

        assertTrue(engine.exitGame().isSuccess)
        assertEquals(listOf("60" to "120"), shell.restoreRefreshRateCalls)
    }

    @Test
    fun enterGame_whenOverlayFails_keepsFpsCapRollbackWithoutMarkingGameModeApplied(): Unit = runBlocking {
        val repo = FakeProfileRepository(emptySet())
        val shell = FakeShellGateway(
            overlayHandler = { _, _, _, _ -> Result.failure(RuntimeException("cmd game mode failed")) }
        )
        val preset = GameProfilePreset(
            dndEnabled = false,
            clearBgRam = false,
            blockNetworkScan = false,
            performanceGameMode = false,
            targetFps = 90
        )
        val engine = ProfileEngineImpl(
            context = createFakeContext(),
            repo = repo,
            snapshots = SnapshotStore(repo),
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
            shell = shell,
            sdkIntProvider = { 33 },
            downscaleRatioProvider = { "0.8" },
            presetProvider = { preset }
        )

        assertTrue(engine.enterGame("com.dts.freefireth").isSuccess)
        assertTrue(repo.snapshot?.fpsCapApplied == true)
        assertFalse(repo.snapshot?.gameModeApplied == true)
        assertNull(engine.fpsCapApplied.value)
    }

    @Test
    fun enterGame_whenDndAppliesStrongerMode_marksDndNotAppliedButPreservesZenRollback(): Unit = runBlocking {
        val repo = FakeProfileRepository(emptySet())
        var currentZen = 0
        val shell = FakeShellGateway(
            readZenModeHandler = { Result.success(currentZen) },
            setZenModeHandler = { mode ->
                currentZen = if (mode == 1) 2 else mode
                Result.success("OK")
            }
        )
        val engine = createEngineWithFakeShell(repo = repo, shell = shell, dndEnabled = true, sdkInt = 33)

        assertTrue(engine.enterGame("com.dts.freefireth").isSuccess)
        assertFalse(engine.dndApplied.value)
        assertEquals(0, repo.snapshot?.zenMode)

        assertTrue(engine.exitGame().isSuccess)
        assertEquals(0, currentZen)
        assertEquals(listOf(1, 0), shell.setZenModeCalls)
    }

    @Test
    fun enterGame_xiaomiPerformanceMode_setsAndRestoresOriginals_andSkipsOnReadFailure(): Unit = runBlocking {
        val repo1 = FakeProfileRepository(emptySet())
        var balanced = "1"
        var perf = "0"
        var speed = "0"
        val shell1 = FakeShellGateway(
            readMiuiPerfHandler = { key ->
                when (key) {
                    "POWER_BALANCED_MODE_OPEN" -> Result.success(balanced)
                    "POWER_PERFORMANCE_MODE_OPEN" -> Result.success(perf)
                    "speed_mode" -> Result.success(speed)
                    else -> Result.success("")
                }
            },
            setMiuiPerfHandler = { enabled ->
                if (enabled) {
                    balanced = "0"
                    perf = "1"
                    speed = "1"
                }
                Result.success("OK")
            }
        )
        val engine1 = ProfileEngineImpl(
            context = createFakeContext(),
            repo = repo1,
            snapshots = SnapshotStore(repo1),
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
            shell = shell1,
            dndEnabledProvider = { false },
            sdkIntProvider = { 31 },
            isXiaomiProvider = { true }
        )

        assertTrue(engine1.enterGame("com.garena.ffvn").isSuccess)
        assertTrue(engine1.miuiPerfApplied.value)
        assertEquals(listOf(true), shell1.setMiuiPerfCalls)
        assertEquals("1", repo1.snapshot?.origPowerBalancedMode)
        assertEquals("0", repo1.snapshot?.origPowerPerfMode)
        assertEquals("0", repo1.snapshot?.origSpeedMode)

        assertTrue(engine1.exitGame().isSuccess)
        assertFalse(engine1.miuiPerfApplied.value)
        assertEquals(listOf(Triple("1", "0", "0")), shell1.restoreMiuiPerfCalls)

        // Read failure skips mutation completely
        val repo2 = FakeProfileRepository(emptySet())
        val shell2 = FakeShellGateway(
            readMiuiPerfHandler = { Result.failure(RuntimeException("read error")) }
        )
        val engine2 = ProfileEngineImpl(
            context = createFakeContext(),
            repo = repo2,
            snapshots = SnapshotStore(repo2),
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
            shell = shell2,
            dndEnabledProvider = { false },
            sdkIntProvider = { 31 },
            isXiaomiProvider = { true }
        )
        assertTrue(engine2.enterGame("com.garena.ffvn").isSuccess)
        assertFalse(engine2.miuiPerfApplied.value)
        assertTrue(shell2.setMiuiPerfCalls.isEmpty())
    }

    @Test
    fun enterGame_uiEffects_savesAndRestoresScales_andSkipsOnReadFailure(): Unit = runBlocking {
        val repo1 = FakeProfileRepository(emptySet())
        val shell1 = FakeShellGateway(
            readUiEffectHandler = { key ->
                when (key) {
                    "disable_window_blurs" -> Result.success("0")
                    "window_animation_scale" -> Result.success("0.5")
                    "transition_animation_scale" -> Result.success("0.5")
                    "animator_duration_scale" -> Result.success("0.5")
                    else -> Result.success("")
                }
            }
        )
        val engine1 = createEngineWithFakeShell(repo = repo1, shell = shell1, dndEnabled = false, sdkInt = 31)

        assertTrue(engine1.enterGame("com.garena.ffvn").isSuccess)
        assertTrue(engine1.uiEffectsApplied.value)
        assertEquals(1, shell1.applyUiEffectsCalls)
        assertEquals("0", repo1.snapshot?.origDisableWindowBlurs)
        assertEquals("0.5", repo1.snapshot?.origAnimatorScale)

        assertTrue(engine1.exitGame().isSuccess)
        assertFalse(engine1.uiEffectsApplied.value)
        assertEquals(listOf(listOf("0", "0.5", "0.5", "0.5")), shell1.restoreUiEffectsCalls)

        val repo2 = FakeProfileRepository(emptySet())
        val shell2 = FakeShellGateway(
            readUiEffectHandler = { Result.failure(RuntimeException("blur read error")) }
        )
        val engine2 = createEngineWithFakeShell(repo = repo2, shell = shell2, dndEnabled = false, sdkInt = 31)
        assertTrue(engine2.enterGame("com.garena.ffvn").isSuccess)
        assertFalse(engine2.uiEffectsApplied.value)
        assertEquals(0, shell2.applyUiEffectsCalls)
    }

    @Test
    fun enterGame_autoSync_pausesOnlyWhenOriginallyOnAndRestoresOnExit(): Unit = runBlocking {
        var masterSync = true
        val syncGateway = object : ProfileEngineImpl.AutoSyncGateway {
            override fun readMasterSync(): Boolean? = masterSync
            override fun setMasterSync(enabled: Boolean): Boolean {
                masterSync = enabled
                return true
            }
        }
        val repo1 = FakeProfileRepository(emptySet())
        val engine1 = ProfileEngineImpl(
            context = createFakeContext(),
            repo = repo1,
            snapshots = SnapshotStore(repo1),
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
            shell = FakeShellGateway(),
            dndEnabledProvider = { false },
            sdkIntProvider = { 31 },
            autoSyncGateway = syncGateway
        )

        assertTrue(engine1.enterGame("com.garena.ffvn").isSuccess)
        assertFalse(masterSync)
        assertTrue(engine1.autoSyncPaused.value)
        assertEquals(true, repo1.snapshot?.origAutoSyncEnabled)

        assertTrue(engine1.exitGame().isSuccess)
        assertTrue(masterSync)
        assertFalse(engine1.autoSyncPaused.value)

        // Already false -> leave untouched and don't force true on exit
        masterSync = false
        val repo2 = FakeProfileRepository(emptySet())
        val engine2 = ProfileEngineImpl(
            context = createFakeContext(),
            repo = repo2,
            snapshots = SnapshotStore(repo2),
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
            shell = FakeShellGateway(),
            dndEnabledProvider = { false },
            sdkIntProvider = { 31 },
            autoSyncGateway = syncGateway
        )
        assertTrue(engine2.enterGame("com.garena.ffvn").isSuccess)
        assertFalse(engine2.autoSyncPaused.value)
        assertNull(repo2.snapshot?.origAutoSyncEnabled)
        assertTrue(engine2.exitGame().isSuccess)
        assertFalse(masterSync)
    }

    @Test
    fun enterGame_clearBgRam_sweepsSafeCachedAppsAndProtectsChatAndGames(): Unit = runBlocking {
        val repo = FakeProfileRepository(emptySet())
        val shell = FakeShellGateway(
            cachedPackages = listOf(
                "com.openai.chatgpt",
                "com.android.camera",
                "tw.nekomimi.nekogram",
                "com.zing.zalo",
                "com.garena.ffvn",
                "com.dts.freefireth"
            )
        )
        val engine = ProfileEngineImpl(
            context = createFakeContext(),
            repo = repo,
            snapshots = SnapshotStore(repo),
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
            shell = shell,
            dndEnabledProvider = { false },
            sdkIntProvider = { 31 },
            trackedGamesProvider = { setOf("com.garena.ffvn", "com.dts.freefireth") }
        )

        assertTrue(engine.enterGame("com.garena.ffvn").isSuccess)
        assertEquals(
            listOf(listOf("com.openai.chatgpt", "com.android.camera")),
            shell.trimSafeCachedCalls
        )
        assertEquals(2, engine.ramTrimmedCount.value)
    }

    @Test
    fun enterGame_genericOemAdapter_performsNoMiuiCalls(): Unit = runBlocking {
        val repo = FakeProfileRepository(emptySet())
        val shell = FakeShellGateway(
            readMiuiPerfHandler = { Result.success("0") }
        )
        val engine = ProfileEngineImpl(
            context = createFakeContext(),
            repo = repo,
            snapshots = SnapshotStore(repo),
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
            shell = shell,
            dndEnabledProvider = { false },
            sdkIntProvider = { 34 },
            isXiaomiProvider = { false }
        )

        assertTrue(engine.enterGame("com.garena.ffvn").isSuccess)
        assertFalse(engine.miuiPerfApplied.value)
        assertTrue(shell.setMiuiPerfCalls.isEmpty())
        assertNull(repo.snapshot?.oemPerfAdapterId)
        assertTrue(repo.snapshot?.oemPerfOriginalState.orEmpty().isEmpty())
    }

    @Test
    fun enterGame_applyDownscaleFalse_skipsDownscaleOverlayAndCmdGameSet(): Unit = runBlocking {
        val repo = FakeProfileRepository(emptySet())
        val shell = FakeShellGateway(cmdGameSetSupported = true)
        val engine = ProfileEngineImpl(
            context = createFakeContext(),
            repo = repo,
            snapshots = SnapshotStore(repo),
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
            shell = shell,
            dndEnabledProvider = { false },
            sdkIntProvider = { 36 },
            presetProvider = { GameProfilePreset(targetFps = 90) }
        )

        assertTrue(engine.enterGame("com.garena.ffvn", applyDownscale = false).isSuccess)
        assertTrue(shell.downscaleCalls.isEmpty())
        assertTrue(shell.overlayCalls.isEmpty())
        assertTrue(shell.cmdGameSetCalls.isEmpty())
        assertEquals(0, shell.probeCmdGameSetCalls)
    }

    @Test
    fun snapshot_backwardCompatibleWithoutOemAndBackendFields() {
        val legacyJson = """{"gamePkg":"com.dts.freefireth","createdAt":1234,"apps":[],"downscaleApplied":true,"schemaVersion":1,"miuiPerfApplied":true,"origPowerBalancedMode":"1","origPowerPerfMode":"0","origSpeedMode":"0"}"""
        val json = Json { ignoreUnknownKeys = true }

        val decoded = json.decodeFromString(Snapshot.serializer(), legacyJson)

        assertNull(decoded.oemPerfAdapterId)
        assertTrue(decoded.oemPerfOriginalState.isEmpty())
        assertNull(decoded.downscaleBackend)
        assertTrue(decoded.miuiPerfApplied)
        assertEquals("1", decoded.origPowerBalancedMode)
    }

    @Test
    fun enterGame_android11_skipsDownscaleGameModeAndFpsCap(): Unit = runBlocking {
        val repo = FakeProfileRepository(setOf("com.facebook.katana"))
        val shell = FakeShellGateway(zenMode = 0)
        val engine = ProfileEngineImpl(
            context = createFakeContext(),
            repo = repo,
            snapshots = SnapshotStore(repo),
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
            shell = shell,
            dndEnabledProvider = { true },
            sdkIntProvider = { 30 },
            presetProvider = { GameProfilePreset(performanceGameMode = true, targetFps = 90) },
            isXiaomiProvider = { false }
        )

        assertTrue(engine.enterGame("com.garena.ffvn").isSuccess)
        assertTrue(shell.downscaleCalls.isEmpty())
        assertTrue(shell.gameModeCalls.isEmpty())
        assertTrue(shell.overlayCalls.isEmpty())
        assertTrue(shell.cmdGameSetCalls.isEmpty())
        assertTrue(engine.dndApplied.value)
        assertEquals(listOf("com.facebook.katana"), repo.snapshot?.apps?.map { it.pkg })
    }

    @Test
    fun enterGame_android14WithCmdGameSetSupport_usesCmdGameSetAndPersistsBackend(): Unit = runBlocking {
        val repo = FakeProfileRepository(emptySet())
        val shell = FakeShellGateway(cmdGameSetSupported = true)
        val engine = ProfileEngineImpl(
            context = createFakeContext(),
            repo = repo,
            snapshots = SnapshotStore(repo),
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
            shell = shell,
            dndEnabledProvider = { false },
            sdkIntProvider = { 34 },
            downscaleRatioProvider = { "0.75" },
            presetProvider = { GameProfilePreset(targetFps = 90) },
            isXiaomiProvider = { false }
        )

        assertTrue(engine.enterGame("com.garena.ffvn").isSuccess)
        assertEquals(1, shell.probeCmdGameSetCalls)
        assertEquals(listOf(Triple("0.75", 90, 34)), shell.cmdGameSetCalls)
        assertTrue(shell.downscaleCalls.isEmpty())
        assertEquals("cmd_game_set", repo.snapshot?.downscaleBackend)
        assertTrue(engine.downscaleApplied.value)
        assertEquals(90, engine.fpsCapApplied.value)

        assertTrue(engine.rollbackAll().isSuccess)
        assertEquals(Triple<String?, Int?, Int>(null, null, 34), shell.cmdGameSetCalls.last())
    }
}
