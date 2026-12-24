package com.optimizer.gameboost.engine

import android.content.ContentResolver
import android.content.Context
import android.hardware.display.DisplayManager
import android.os.Build
import android.view.Display
import com.optimizer.gameboost.data.AppSnapshot
import com.optimizer.gameboost.data.GameProfilePreset
import com.optimizer.gameboost.data.ProfileRepository
import com.optimizer.gameboost.data.SettingsStore
import com.optimizer.gameboost.data.Snapshot
import com.optimizer.gameboost.data.SnapshotLoadResult
import com.optimizer.gameboost.shizuku.ShizukuShell
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class ProfileEngineImpl(
    private val context: Context,
    private val repo: ProfileRepository,
    private val snapshots: SnapshotStore,
    scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val shell: ShellGateway = ShizukuShellGateway,
    private val dndEnabledProvider: suspend () -> Boolean = {
        SettingsStore(context.applicationContext).dndEnabledFlow.first()
    },
    private val sdkIntProvider: () -> Int = { Build.VERSION.SDK_INT },
    /** Tỉ lệ downscale theo package game (SettingsStore.gameDownscalesFlow); null/rỗng -> fallback "0.8". */
    private val downscaleRatioProvider: suspend (String) -> String? = { pkg ->
        SettingsStore(context.applicationContext).gameDownscalesFlow.first()[pkg]
    },
    private val forceStopEnabledProvider: suspend () -> Boolean = {
        SettingsStore(context.applicationContext).forceStopEnabledFlow.first()
    },
    private val presetProvider: suspend (String) -> GameProfilePreset = { pkg ->
        SettingsStore(context.applicationContext).gamePresetsFlow.first()[pkg] ?: GameProfilePreset()
    },
    private val supportedRefreshRatesProvider: () -> List<Int> = {
        readSupportedRefreshRates(context)
    },
    private val trackedGamesProvider: suspend () -> Set<String> = {
        val settings = SettingsStore(context.applicationContext)
        (SettingsStore.DEFAULT_GAMES.toSet() - settings.removedGamesFlow.first()) + settings.customGamesFlow.first()
    },
    private val isXiaomiProvider: () -> Boolean = { isXiaomiDevice() },
    private val autoSyncGateway: AutoSyncGateway = SystemAutoSyncGateway
) : ProfileEngine {

    interface AutoSyncGateway {
        fun readMasterSync(): Boolean?
        fun setMasterSync(enabled: Boolean): Boolean
    }

    private object SystemAutoSyncGateway : AutoSyncGateway {
        override fun readMasterSync(): Boolean? =
            runCatching { ContentResolver.getMasterSyncAutomatically() }.getOrNull()

        override fun setMasterSync(enabled: Boolean): Boolean =
            runCatching {
                ContentResolver.setMasterSyncAutomatically(enabled)
                true
            }.getOrDefault(false)
    }

    interface ShellGateway {
        fun isAvailable(): Boolean
        fun hasPermission(): Boolean
        suspend fun exec(cmd: String): Result<String>
        suspend fun downscale(pkg: String, ratio: String, sdkInt: Int): Result<String>
        suspend fun restrictBackground(pkg: String): Result<String>
        suspend fun restrictBackground(pkg: String, forceStop: Boolean): Result<String> =
            if (forceStop) restrictBackground(pkg).also { if (it.isSuccess) forceStop(pkg) }
            else restrictBackground(pkg)
        suspend fun forceStop(pkg: String): Result<String> = exec("am force-stop $pkg")
        suspend fun trimBackgroundRam(pkg: String): Result<String> = Result.success("OK")
        suspend fun compileSpeedProfile(pkg: String): Result<String>
        suspend fun setGameMode(pkg: String, mode: String, sdkInt: Int): Result<String> = Result.success("OK")
        suspend fun readZenMode(): Result<Int>
        suspend fun setZenMode(mode: Int): Result<String>
        suspend fun readHeadsUpEnabled(): Result<Int> = Result.success(1)
        suspend fun setHeadsUpEnabled(enabled: Boolean): Result<String> = Result.success("OK")
        suspend fun readWifiScanAlwaysEnabled(): Result<Int?> = Result.success(null)
        suspend fun setWifiScanAlwaysEnabled(enabled: Boolean): Result<String> = Result.success("OK")
        suspend fun readBleScanAlwaysEnabled(): Result<Int?> = Result.success(null)
        suspend fun setBleScanAlwaysEnabled(enabled: Boolean): Result<String> = Result.success("OK")
        suspend fun readRefreshRateSetting(key: String): Result<String> = Result.success("")
        suspend fun setRefreshRate(hz: Int): Result<String> = Result.success("OK")
        suspend fun setRefreshRate(hz: Int, includeUserRefreshRate: Boolean): Result<String> =
            setRefreshRate(hz)
        suspend fun restoreRefreshRate(origMin: String?, origPeak: String?): Result<String> = Result.success("OK")
        suspend fun restoreRefreshRate(origMin: String?, origPeak: String?, origUser: String?): Result<String> =
            restoreRefreshRate(origMin, origPeak)
        suspend fun applyGameOverlay(pkg: String, ratio: String?, fps: Int?, sdkInt: Int): Result<String> =
            Result.success("OK")
        suspend fun probeCmdGameSetSupport(sdkInt: Int): Boolean = false
        suspend fun applyCmdGameSet(pkg: String, ratio: String?, fps: Int?, sdkInt: Int): Result<String> =
            Result.failure(UnsupportedOperationException("cmd game set not configured"))
        suspend fun readDownscaleState(pkg: String): Result<String>
        suspend fun readMiuiPerfSetting(key: String): Result<String> =
            Result.failure(UnsupportedOperationException("MIUI perf not configured"))
        suspend fun setMiuiPerformanceMode(enabled: Boolean): Result<String> = Result.success("OK")
        suspend fun restoreMiuiPerformanceMode(origPowerPerf: String?, origSpeed: String?): Result<String> =
            restoreMiuiPerformanceMode(null, origPowerPerf, origSpeed)
        suspend fun restoreMiuiPerformanceMode(
            origPowerBalanced: String?,
            origPowerPerf: String?,
            origSpeed: String?
        ): Result<String> = Result.success("OK")
        suspend fun readUiEffectSetting(key: String): Result<String> =
            Result.failure(UnsupportedOperationException("UI effects not configured"))
        suspend fun applyReducedUiEffects(): Result<String> = Result.success("OK")
        suspend fun restoreUiEffects(
            origBlur: String?,
            origWindowAnim: String?,
            origTransitionAnim: String?,
            origAnimator: String?
        ): Result<String> = Result.success("OK")
        suspend fun queryCachedPackages(): Result<List<String>> = Result.success(emptyList())
        suspend fun trimSafeCachedMemory(packages: List<String>, includeCacheTrim: Boolean = true): Result<String> =
            Result.success("OK")
    }

    companion object {
        private const val MIN_BATTERY_PERCENT = 50
        private const val MAX_TEMP_C = 37f
        private const val DOWNSCALE_RATIO = "0.8"
        private const val MAX_LOG_LINES = 200
        private const val SDK_S = 31
        private const val SDK_TIRAMISU = 33
        private const val SDK_UPSIDE_DOWN_CAKE = 34

        fun isXiaomiDevice(): Boolean = DeviceCapabilities.current().isXiaomi

        fun readSupportedRefreshRates(context: Context): List<Int> = runCatching {
            val dm = context.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
            val display = dm?.getDisplay(Display.DEFAULT_DISPLAY)
            display?.supportedModes
                ?.flatMap { mode ->
                    buildList {
                        add(mode.refreshRate.roundToInt())
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                            mode.alternativeRefreshRates.forEach { add(it.roundToInt()) }
                        }
                    }
                }
                ?.filter { it in 30..240 }
                ?.distinct()
                ?.sorted()
                ?.takeIf { it.isNotEmpty() }
                ?: listOf(60)
        }.getOrDefault(listOf(60))

        // Mã bucket số của `am get-standby-bucket` -> tên để `am set-standby-bucket` nhận lại.
        private val BUCKET_BY_CODE = mapOf(
            "5" to "exempted", "10" to "active", "20" to "working_set",
            "30" to "frequent", "40" to "rare", "45" to "restricted", "50" to "never"
        )
        private val VALID_APP_OP_MODES = setOf("allow", "ignore", "deny", "default", "foreground")
        private val VALID_STANDBY_BUCKETS = BUCKET_BY_CODE.values.toSet()
    }

    private val mutex = Mutex()
    private val _isGaming = MutableStateFlow(false)
    private val _activeGame = MutableStateFlow<String?>(null)
    private val _logs = MutableStateFlow<List<String>>(emptyList())
    private val _dndApplied = MutableStateFlow(false)
    private val _headsUpBlocked = MutableStateFlow(false)
    private val _downscaleApplied = MutableStateFlow(false)
    private val _gameModeApplied = MutableStateFlow(false)
    private val _networkScanBlocked = MutableStateFlow(false)
    private val _refreshRateApplied = MutableStateFlow(false)
    private val _fpsCapApplied = MutableStateFlow<Int?>(null)
    private val _ramTrimmedCount = MutableStateFlow(0)
    private val _miuiPerfApplied = MutableStateFlow(false)
    private val _uiEffectsApplied = MutableStateFlow(false)
    private val _autoSyncPaused = MutableStateFlow(false)

    override val isGaming: StateFlow<Boolean> = _isGaming.asStateFlow()
    override val activeGame: StateFlow<String?> = _activeGame.asStateFlow()
    override val logs: StateFlow<List<String>> = _logs.asStateFlow()
    val dndApplied: StateFlow<Boolean> = _dndApplied.asStateFlow()
    val headsUpBlocked: StateFlow<Boolean> = _headsUpBlocked.asStateFlow()
    val downscaleApplied: StateFlow<Boolean> = _downscaleApplied.asStateFlow()
    val gameModeApplied: StateFlow<Boolean> = _gameModeApplied.asStateFlow()
    val networkScanBlocked: StateFlow<Boolean> = _networkScanBlocked.asStateFlow()
    val refreshRateApplied: StateFlow<Boolean> = _refreshRateApplied.asStateFlow()
    val fpsCapApplied: StateFlow<Int?> = _fpsCapApplied.asStateFlow()
    val ramTrimmedCount: StateFlow<Int> = _ramTrimmedCount.asStateFlow()
    val miuiPerfApplied: StateFlow<Boolean> = _miuiPerfApplied.asStateFlow()
    val uiEffectsApplied: StateFlow<Boolean> = _uiEffectsApplied.asStateFlow()
    val autoSyncPaused: StateFlow<Boolean> = _autoSyncPaused.asStateFlow()

    init {
        // Nếu app bị kill giữa chừng khi đang Gaming, khôi phục DND/app nền theo Snapshot nhưng vẫn giữ downscale cố định.
        scope.launch {
            try {
                when (val initSnap = snapshots.loadResult()) {
                    is SnapshotLoadResult.Loaded -> {
                        log("Phát hiện Snapshot dở từ lần trước, tự khôi phục (giữ downscale cố định)...")
                        exitGame()
                    }
                    is SnapshotLoadResult.Corrupted -> {
                        log("Cảnh báo: phát hiện Snapshot bị hỏng (${initSnap.reason}); bấm Khôi phục nguyên bản để dọn an toàn")
                    }
                    SnapshotLoadResult.Missing -> Unit
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                log("LỖI tự khôi phục Snapshot khi khởi động: ${t.message ?: t.javaClass.simpleName}")
            }
        }
    }

    override suspend fun enterGame(gamePkg: String, applyDownscale: Boolean): Result<Unit> = mutex.withLock {
        try {
        if (_isGaming.value) return@withLock Result.failure(IllegalStateException("Đang ở chế độ Gaming"))
        when (val existingSnap = snapshots.loadResult()) {
            is SnapshotLoadResult.Loaded -> {
                return@withLock Result.failure(IllegalStateException("Còn Snapshot chưa khôi phục từ phiên trước; hãy khôi phục trước khi bật phiên mới"))
            }
            is SnapshotLoadResult.Corrupted -> {
                return@withLock Result.failure(IllegalStateException("Snapshot cũ đang bị lỗi (${existingSnap.reason}); hãy bấm Khôi phục nguyên bản để dọn an toàn trước khi bật phiên mới"))
            }
            SnapshotLoadResult.Missing -> Unit
        }
        if (gamePkg.isBlank()) return@withLock Result.failure(IllegalArgumentException("Thiếu tên package game"))
        if (!ShizukuShell.isSafe(gamePkg)) {
            return@withLock Result.failure(SecurityException("Package game không an toàn hoặc không hợp lệ: $gamePkg"))
        }
        if (!shell.isAvailable()) {
            return@withLock Result.failure(IllegalStateException("Shizuku chưa sẵn sàng"))
        }
        if (!shell.hasPermission()) {
            return@withLock Result.failure(SecurityException("Chưa được cấp quyền Shizuku"))
        }

        // 1. Chọn danh sách app bị siết: kiểm tra đồng bộ qua isSafeToRestrict (kể cả FLAG_PERSISTENT) và loại bỏ toàn bộ game.
        val trackedGames = runCatching { trackedGamesProvider() }.getOrDefault(emptySet())
        val pm = runCatching { context.packageManager }.getOrNull()
        val candidates = repo.restrictList().first()
            .filter { it != gamePkg && it !in trackedGames && ShizukuShell.isSafeToRestrict(it, pm) }
            .sorted()
        val pmAvailable = if (candidates.isNotEmpty()) isPmAvailable() else false
        val targets = if (pmAvailable) {
            candidates.filter { pkg ->
                isPackageInstalledWithPm(pkg).also { installed ->
                    if (!installed) log("Bỏ qua $pkg (ứng dụng chưa cài đặt trên máy)")
                }
            }
        } else {
            candidates
        }

        // 2. Đọc trạng thái gốc (appops, standby-bucket, zen_mode).
        // Các app vốn đã ở trạng thái `ignore` + `rare`/`restricted` không đưa vào Snapshot để tránh rollback đè ngược cấu hình cố định.
        val toRestrict = mutableListOf<String>()
        val alreadyRestricted = mutableListOf<String>()
        val originals = targets.mapNotNull { pkg ->
            val appOpsRes = run("appops get $pkg RUN_ANY_IN_BACKGROUND")
            val bucketRes = run("am get-standby-bucket $pkg")
            if (isPackageMissingError(appOpsRes.exceptionOrNull()) ||
                isPackageMissingError(bucketRes.exceptionOrNull())
            ) {
                log("Bỏ qua $pkg (không tồn tại trên hệ thống)")
                return@mapNotNull null
            }
            if (appOpsRes.isFailure || bucketRes.isFailure) {
                log("Cảnh báo: không đọc được trạng thái gốc của $pkg — bỏ qua để tránh ghi Snapshot giả")
                return@mapNotNull null
            }
            val mode = appOpsRes.getOrNull()?.let(::parseAppOpMode) ?: "default"
            val bucket = bucketRes.getOrNull()?.let(::parseBucket) ?: "active"
            if (bucket == "exempted" || bucket == "never") {
                log("Giữ nguyên $pkg ở bucket $bucket (Android không cho shell đặt lại bucket đặc biệt này)")
                return@mapNotNull null
            }
            if (mode == "ignore" && (bucket == "rare" || bucket == "restricted")) {
                alreadyRestricted.add(pkg)
                log("Giữ nguyên cấu hình siết sẵn của $pkg (không ghi đè khi khôi phục)")
                return@mapNotNull null
            }
            toRestrict.add(pkg)
            AppSnapshot(pkg, mode, bucket)
        }
        val preset = runCatching { presetProvider(gamePkg) }.getOrDefault(GameProfilePreset())
        val dndEnabled = preset.dndEnabled ?: dndEnabledProvider()
        val originalZenMode: Int? = if (dndEnabled) {
            val zenRes = withContext(Dispatchers.IO) { shell.readZenMode() }
            if (zenRes.isFailure) {
                log("Cảnh báo: không đọc được zen_mode gốc: ${zenRes.exceptionOrNull()?.message}")
            }
            zenRes.getOrNull()
        } else {
            null
        }
        val originalHeadsUp: Int? = if (dndEnabled) {
            val huRes = withContext(Dispatchers.IO) { shell.readHeadsUpEnabled() }
            if (huRes.isFailure) {
                log("Cảnh báo: không đọc được heads_up gốc: ${huRes.exceptionOrNull()?.message}")
            }
            huRes.getOrNull()
        } else {
            null
        }
        val origWifiScan: Int? = if (preset.blockNetworkScan) {
            withContext(Dispatchers.IO) { shell.readWifiScanAlwaysEnabled() }.getOrNull()?.takeIf { it == 1 }
        } else {
            null
        }
        val origBleScan: Int? = if (preset.blockNetworkScan) {
            withContext(Dispatchers.IO) { shell.readBleScanAlwaysEnabled() }.getOrNull()?.takeIf { it == 1 }
        } else {
            null
        }
        val supportedRates = runCatching { supportedRefreshRatesProvider() }.getOrDefault(listOf(60))
        val targetRefreshHz = GameProfilePreset.resolveRefreshRateHz(preset.refreshRateMode, supportedRates)
        val currentSdk = sdkIntProvider()
        val isXiaomi = runCatching { isXiaomiProvider() }.getOrDefault(false)
        val supportsCmdGameSet = if (applyDownscale && currentSdk >= SDK_UPSIDE_DOWN_CAKE) {
            runCatching { withContext(Dispatchers.IO) { shell.probeCmdGameSetSupport(currentSdk) } }.getOrDefault(false)
        } else {
            false
        }
        val capabilities = DeviceCapabilities(
            sdkInt = currentSdk,
            oemFamily = if (isXiaomi) DeviceCapabilities.OemFamily.XIAOMI else DeviceCapabilities.OemFamily.OTHER,
            supportsCmdGameSet = supportsCmdGameSet
        )
        val minRrRes: Result<String>? = if (targetRefreshHz != null) {
            withContext(Dispatchers.IO) { shell.readRefreshRateSetting("min_refresh_rate") }
        } else {
            null
        }
        val peakRrRes: Result<String>? = if (targetRefreshHz != null) {
            withContext(Dispatchers.IO) { shell.readRefreshRateSetting("peak_refresh_rate") }
        } else {
            null
        }
        val userRrRes: Result<String>? = if (targetRefreshHz != null && isXiaomi) {
            withContext(Dispatchers.IO) { shell.readRefreshRateSetting("user_refresh_rate") }
        } else {
            null
        }
        val canChangeRefreshRate = targetRefreshHz != null &&
            minRrRes?.isSuccess == true &&
            peakRrRes?.isSuccess == true &&
            (!isXiaomi || userRrRes?.isSuccess == true)
        val readOrigMinRr: String? = if (canChangeRefreshRate) minRrRes?.getOrNull() else null
        val readOrigPeakRr: String? = if (canChangeRefreshRate) peakRrRes?.getOrNull() else null
        val readOrigUserRr: String? = if (canChangeRefreshRate && isXiaomi) userRrRes?.getOrNull() else null
        val oemPerfAdapter: OemPerformanceAdapter = if (capabilities.isXiaomi) {
            XiaomiPerformanceAdapter(shell)
        } else {
            GenericNoOpAdapter()
        }
        val oemPerfOriginal = if (preset.performanceGameMode && capabilities.isXiaomi) {
            withContext(Dispatchers.IO) { oemPerfAdapter.readOriginalState() }.getOrNull()
        } else null
        val canApplyMiuiPerf = oemPerfOriginal != null
        val readOrigPowerBalanced = oemPerfOriginal?.get("POWER_BALANCED_MODE_OPEN")
        val readOrigPowerPerf = oemPerfOriginal?.get("POWER_PERFORMANCE_MODE_OPEN")
        val readOrigSpeedMode = oemPerfOriginal?.get("speed_mode")
        val wantUiEffects = preset.reduceUiEffects
        val blurRes: Result<String>? = if (wantUiEffects) {
            withContext(Dispatchers.IO) { shell.readUiEffectSetting("disable_window_blurs") }
        } else {
            null
        }
        val winAnimRes: Result<String>? = if (wantUiEffects) {
            withContext(Dispatchers.IO) { shell.readUiEffectSetting("window_animation_scale") }
        } else {
            null
        }
        val transAnimRes: Result<String>? = if (wantUiEffects) {
            withContext(Dispatchers.IO) { shell.readUiEffectSetting("transition_animation_scale") }
        } else {
            null
        }
        val animatorRes: Result<String>? = if (wantUiEffects) {
            withContext(Dispatchers.IO) { shell.readUiEffectSetting("animator_duration_scale") }
        } else {
            null
        }
        val canApplyUiEffects = wantUiEffects &&
            blurRes?.isSuccess == true &&
            winAnimRes?.isSuccess == true &&
            transAnimRes?.isSuccess == true &&
            animatorRes?.isSuccess == true
        val origAutoSync: Boolean? = if (preset.disableAutoSync) {
            withContext(Dispatchers.IO) { autoSyncGateway.readMasterSync() }?.takeIf { it }
        } else {
            null
        }

        // 3. Ghi Snapshot TRƯỚC khi đổi bất cứ thứ gì. Các cờ applied được cập nhật theo kết quả thật.
        var snapshot = Snapshot(
            gamePkg = gamePkg,
            createdAt = System.currentTimeMillis(),
            apps = originals,
            downscaleApplied = false,
            // Lưu zen_mode & heads_up gốc TRƯỚC khi đổi DND (crash giữa chừng vẫn khôi phục được).
            zenMode = originalZenMode,
            headsUpEnabled = originalHeadsUp,
            wifiScanAlwaysEnabled = origWifiScan,
            bleScanAlwaysEnabled = origBleScan
        )
        snapshots.save(snapshot)
        log("Đã lưu Snapshot gốc (${originals.size} app, zen_mode gốc=${originalZenMode ?: "không rõ"}, heads_up gốc=${originalHeadsUp ?: "không rõ"}) trước khi thay đổi")

        // 4. Bật DND ưu tiên + tắt pop-up thông báo nổi CHỈ khi đã đọc được giá trị gốc hợp lệ.
        var dndOk = false
        var headsUpOk = false
        if (dndEnabled) {
            if (originalZenMode == null) {
                if (snapshot.zenMode != null) {
                    snapshot = snapshot.copy(zenMode = null)
                    snapshots.save(snapshot)
                }
                log("Bỏ qua bật DND: không đọc được zen_mode gốc nên giữ nguyên hiện trạng")
            } else {
                val dndRes = withContext(Dispatchers.IO) { shell.setZenMode(1) }
                if (dndRes.isFailure) {
                    snapshot = snapshot.copy(zenMode = null)
                    snapshots.save(snapshot)
                    log("LỖI bật DND: ${dndRes.exceptionOrNull()?.message}")
                } else {
                    val verify = withContext(Dispatchers.IO) { shell.readZenMode() }
                    val actual = verify.getOrNull()
                    if (actual == 1) {
                        dndOk = true
                        log("OK: DND bật (zen_mode thật=$actual, gốc=$originalZenMode)")
                    } else if (actual != null && actual != 0) {
                        log("Cảnh báo DND: hệ thống đặt zen_mode=$actual (mạnh hơn priority=1, gốc=$originalZenMode)")
                    } else {
                        val detail = actual?.toString() ?: "lỗi đọc: ${verify.exceptionOrNull()?.message}"
                        log("Cảnh báo DND: lệnh chạy OK nhưng zen_mode chưa đổi ($detail) — có thể bị MIUI chặn")
                    }
                }
            }

            if (originalHeadsUp == null) {
                if (snapshot.headsUpEnabled != null) {
                    snapshot = snapshot.copy(headsUpEnabled = null)
                    snapshots.save(snapshot)
                }
                log("Bỏ qua chặn thông báo nổi: không đọc được heads_up gốc nên giữ nguyên hiện trạng")
            } else {
                val huRes = withContext(Dispatchers.IO) { shell.setHeadsUpEnabled(false) }
                if (huRes.isSuccess) {
                    headsUpOk = true
                    log("OK: Đã chặn thông báo nổi (heads_up=0, gốc=$originalHeadsUp)")
                } else {
                    snapshot = snapshot.copy(headsUpEnabled = null)
                    snapshots.save(snapshot)
                    log("Cảnh báo chặn thông báo nổi: ${huRes.exceptionOrNull()?.message}")
                }
            }
        } else {
            log("Bỏ qua DND & chặn thông báo nổi (tắt trong cài đặt)")
        }
        _dndApplied.value = dndOk
        _headsUpBlocked.value = headsUpOk

        // 4b. Tạm tắt quét Wi-Fi / BLE nền nếu đang bật để giảm spike ping.
        var wifiBlocked = false
        var bleBlocked = false
        if (origWifiScan == 1) {
            val res = withContext(Dispatchers.IO) { shell.setWifiScanAlwaysEnabled(false) }
            if (res.isSuccess) {
                wifiBlocked = true
                log("OK: Tạm tắt quét Wi-Fi nền (giảm spike ping)")
            } else {
                snapshot = snapshot.copy(wifiScanAlwaysEnabled = null)
                snapshots.save(snapshot)
                log("Cảnh báo tắt quét Wi-Fi nền: ${res.exceptionOrNull()?.message}")
            }
        }
        if (origBleScan == 1) {
            val res = withContext(Dispatchers.IO) { shell.setBleScanAlwaysEnabled(false) }
            if (res.isSuccess) {
                bleBlocked = true
                log("OK: Tạm tắt quét BLE nền")
            } else {
                snapshot = snapshot.copy(bleScanAlwaysEnabled = null)
                snapshots.save(snapshot)
                log("Cảnh báo tắt quét BLE nền: ${res.exceptionOrNull()?.message}")
            }
        }
        _networkScanBlocked.value = wifiBlocked || bleBlocked

        // 5. Downscale theo SDK/capability và kiểm tra trạng thái thật qua readDownscaleState.
        // Trên Android 12+, `cmd game downscale` ép PlatformCompat KILL UID tiến trình game đang chạy,
        // nên tuyệt đối bỏ qua nếu game đang chạy ở chế độ tự nhận diện hoặc đã ở đúng tỉ lệ cần thiết.
        val ratio = runCatching { downscaleRatioProvider(gamePkg) }.getOrNull()
            ?.trim()?.ifBlank { null } ?: DOWNSCALE_RATIO
        val targetFps = preset.targetFps?.takeIf { it in 30..240 }
        var dsApplied = false
        var gmApplied = false
        var fpsCapResult: Int? = null
        var usedCmdGameSet = false
        val existingState = if (capabilities.supportsDownscale) {
            withContext(Dispatchers.IO) { shell.readDownscaleState(gamePkg) }.getOrNull()
        } else null
        if (!applyDownscale) {
            if (existingState != null && existingState.startsWith("APPLIED")) {
                dsApplied = true
                snapshot = snapshot.copy(downscaleApplied = true)
                snapshots.save(snapshot)
            }
            log("Giữ nguyên downscale hiện tại của $gamePkg (${existingState ?: "chưa áp dụng"}) vì game đang chạy")
        } else if (!capabilities.supportsDownscale) {
            log("Bỏ qua downscale $gamePkg: thiết bị SDK $currentSdk yêu cầu Android 12+")
        } else if (ratio == "disable") {
            if (existingState == "NOT_APPLIED") {
                log("downscale $gamePkg -> đã ở độ phân giải gốc (bỏ qua lệnh tránh kill game)")
            } else {
                val ds = withContext(Dispatchers.IO) { shell.downscale(gamePkg, "disable", currentSdk) }
                log("downscale $gamePkg -> Gốc: ${if (ds.isSuccess) "OK" else "LỖI: ${ds.exceptionOrNull()?.message}"}")
            }
        } else {
            val currentRatio = existingState
                ?.takeIf { it.startsWith("APPLIED:") }
                ?.removePrefix("APPLIED:")
                ?.toFloatOrNull()
            val desiredRatio = ratio.toFloatOrNull()
            val alreadyAtTargetRatio = currentRatio != null && desiredRatio != null &&
                kotlin.math.abs(currentRatio - desiredRatio) < 0.001f
            if (alreadyAtTargetRatio) {
                dsApplied = true
                snapshot = snapshot.copy(downscaleApplied = true)
                snapshots.save(snapshot)
                log("OK downscale $ratio $gamePkg (đã áp dụng sẵn, bỏ qua chạy lại tránh kill game)")
            } else {
                // Đánh dấu downscaleApplied TRƯỚC khi chạy lệnh để rollbackAll() (khôi phục nguyên bản) có thể reset.
                // Khi thoát phiên bình thường (exitGame), downscale được GIỮ NGUYÊN để lần mở game kế tiếp ăn đúng tỉ lệ.
                val backend = when {
                    capabilities.supportsCmdGameSet -> "cmd_game_set"
                    capabilities.supportsGameOverlay -> "game_overlay"
                    else -> "legacy_cmd"
                }
                snapshot = snapshot.copy(downscaleApplied = true, downscaleBackend = backend)
                snapshots.save(snapshot)
                val cmdSetRes = if (capabilities.supportsCmdGameSet) {
                    val fpsForSet = if (capabilities.supportsFpsCap) targetFps else null
                    withContext(Dispatchers.IO) {
                        shell.applyCmdGameSet(gamePkg, ratio, fpsForSet, currentSdk)
                    }
                } else null
                val ds = if (cmdSetRes?.isSuccess == true) {
                    usedCmdGameSet = true
                    if (targetFps != null && capabilities.supportsFpsCap) {
                        fpsCapResult = targetFps
                        gmApplied = true
                        snapshot = snapshot.copy(fpsCapApplied = true, gameModeApplied = true)
                        snapshots.save(snapshot)
                    } else if (capabilities.supportsGameMode) {
                        gmApplied = true
                        snapshot = snapshot.copy(gameModeApplied = true)
                        snapshots.save(snapshot)
                    }
                    cmdSetRes
                } else {
                    if (cmdSetRes != null) {
                        val fallbackBackend = if (capabilities.supportsGameOverlay) "game_overlay" else "legacy_cmd"
                        snapshot = snapshot.copy(downscaleBackend = fallbackBackend)
                        snapshots.save(snapshot)
                        log("cmd game set thất bại, fallback sang $fallbackBackend: ${cmdSetRes.exceptionOrNull()?.message}")
                    }
                    withContext(Dispatchers.IO) { shell.downscale(gamePkg, ratio, currentSdk) }
                }
                if (ds.isFailure) {
                    if (currentSdk >= SDK_TIRAMISU) {
                        // Android 13+ chạy lệnh ghép `device_config put && cmd game mode`; chỉ bỏ cờ khi xác nhận NOT_APPLIED.
                        val afterState = withContext(Dispatchers.IO) { shell.readDownscaleState(gamePkg) }.getOrNull()
                        if (afterState == "NOT_APPLIED") {
                            snapshot = snapshot.copy(downscaleApplied = false, downscaleBackend = null)
                            snapshots.save(snapshot)
                            log("LỖI downscale $gamePkg: ${ds.exceptionOrNull()?.message}")
                        } else {
                            log("Cảnh báo downscale $gamePkg lỗi một phần (${afterState ?: "UNKNOWN"}): giữ cờ khôi phục để dọn dẹp")
                        }
                    } else {
                        snapshot = snapshot.copy(downscaleApplied = false, downscaleBackend = null)
                        snapshots.save(snapshot)
                        log("LỖI downscale $gamePkg: ${ds.exceptionOrNull()?.message}")
                    }
                } else {
                    val stateRes = withContext(Dispatchers.IO) { shell.readDownscaleState(gamePkg) }
                    val state = stateRes.getOrNull()
                    if (state != null && state.startsWith("APPLIED")) {
                        dsApplied = true
                        val backendTag = if (usedCmdGameSet) " [cmd game set]" else ""
                        log("OK downscale $ratio $gamePkg$backendTag (trạng thái thật: $state)")
                    } else {
                        if (state == "NOT_APPLIED") {
                            snapshot = snapshot.copy(downscaleApplied = false, downscaleBackend = null)
                            snapshots.save(snapshot)
                        }
                        val detail = state ?: "lỗi đọc trạng thái: ${stateRes.exceptionOrNull()?.message}"
                        log("Cảnh báo downscale $gamePkg: lệnh chạy OK nhưng chưa xác nhận áp dụng ($detail)")
                    }
                }
            }
        }
        _downscaleApplied.value = dsApplied

        // 5b. Game Mode hiệu năng trên Android 12+ và trần FPS qua game_overlay trên Android 13+.
        if (!usedCmdGameSet && applyDownscale && targetFps != null && capabilities.supportsFpsCap) {
            val effectiveRatio = if (ratio == "disable") null else ratio
            snapshot = snapshot.copy(fpsCapApplied = true)
            snapshots.save(snapshot)
            val ovRes = withContext(Dispatchers.IO) {
                shell.applyGameOverlay(gamePkg, effectiveRatio, targetFps, currentSdk)
            }
            if (ovRes.isSuccess) {
                fpsCapResult = targetFps
                gmApplied = true
                snapshot = snapshot.copy(gameModeApplied = true)
                snapshots.save(snapshot)
                log("OK: Khóa trần ${targetFps} FPS (game_overlay) + Game Mode cho $gamePkg")
            } else {
                // Giữ fpsCapApplied để rollback dọn game_overlay nếu ghi một phần, nhưng không đánh dấu gameModeApplied khi Game Mode chưa đổi.
                log("Cảnh báo khóa ${targetFps} FPS $gamePkg (giữ cờ rollback overlay): ${ovRes.exceptionOrNull()?.message}")
            }
        }
        if (!gmApplied && preset.performanceGameMode && capabilities.supportsGameMode) {
            snapshot = snapshot.copy(gameModeApplied = true)
            snapshots.save(snapshot)
            val gmRes = withContext(Dispatchers.IO) { shell.setGameMode(gamePkg, "performance", currentSdk) }
            if (gmRes.isSuccess) {
                gmApplied = true
                log("OK: Game Mode performance cho $gamePkg")
            } else {
                snapshot = snapshot.copy(gameModeApplied = false)
                snapshots.save(snapshot)
                log("Cảnh báo Game Mode $gamePkg: ${gmRes.exceptionOrNull()?.message}")
            }
        }
        _gameModeApplied.value = gmApplied
        _fpsCapApplied.value = fpsCapResult

        var miuiPerfOk = false
        if (canApplyMiuiPerf) {
            snapshot = snapshot.copy(
                miuiPerfApplied = true,
                oemPerfAdapterId = oemPerfAdapter.id,
                oemPerfOriginalState = oemPerfOriginal.orEmpty(),
                origPowerBalancedMode = readOrigPowerBalanced,
                origPowerPerfMode = readOrigPowerPerf,
                origSpeedMode = readOrigSpeedMode
            )
            snapshots.save(snapshot)
            val mpRes = withContext(Dispatchers.IO) { oemPerfAdapter.applyPerformanceMode() }
            if (mpRes.isSuccess) {
                miuiPerfOk = mpRes.getOrNull() == true
                log(
                    if (miuiPerfOk) "OK: Bật Chế độ Hiệu suất ${oemPerfAdapter.displayName}"
                    else "Cảnh báo Chế độ Hiệu suất ${oemPerfAdapter.displayName}: lệnh chạy OK nhưng chưa giữ cờ hiệu suất"
                )
            } else {
                // Giữ miuiPerfApplied = true + giá trị gốc vì chuỗi `&&` có thể đã ghi xong key đầu tiên.
                log("Cảnh báo Chế độ Hiệu suất ${oemPerfAdapter.displayName} (giữ cờ rollback): ${mpRes.exceptionOrNull()?.message}")
            }
        } else if (preset.performanceGameMode && capabilities.isXiaomi) {
            log("Bỏ qua Chế độ Hiệu suất Xiaomi: không đọc được giá trị gốc")
        }
        _miuiPerfApplied.value = miuiPerfOk

        var uiEffectsOk = false
        if (canApplyUiEffects) {
            snapshot = snapshot.copy(
                uiEffectsApplied = true,
                origDisableWindowBlurs = blurRes?.getOrNull(),
                origWindowAnimScale = winAnimRes?.getOrNull(),
                origTransitionAnimScale = transAnimRes?.getOrNull(),
                origAnimatorScale = animatorRes?.getOrNull()
            )
            snapshots.save(snapshot)
            val uiRes = withContext(Dispatchers.IO) { shell.applyReducedUiEffects() }
            if (uiRes.isSuccess) {
                uiEffectsOk = true
                log("OK: Đã tạm tắt mờ cửa sổ & hiệu ứng chuyển động hệ thống")
            } else {
                log("Cảnh báo tắt hiệu ứng UI (giữ cờ rollback): ${uiRes.exceptionOrNull()?.message}")
            }
        } else if (wantUiEffects) {
            log("Bỏ qua tắt hiệu ứng UI: không đọc được giá trị gốc")
        }
        _uiEffectsApplied.value = uiEffectsOk

        var autoSyncOk = false
        if (origAutoSync == true) {
            snapshot = snapshot.copy(origAutoSyncEnabled = true)
            snapshots.save(snapshot)
            val syncDisabled = withContext(Dispatchers.IO) { autoSyncGateway.setMasterSync(false) }
            if (syncDisabled) {
                autoSyncOk = true
                log("OK: Đã tạm tắt Auto-Sync nền trong lúc chơi")
            } else {
                snapshot = snapshot.copy(origAutoSyncEnabled = null)
                snapshots.save(snapshot)
                log("Cảnh báo: không tạm tắt được Auto-Sync")
            }
        }
        _autoSyncPaused.value = autoSyncOk

        // 5c. Khóa tần số quét màn hình chỉ khi đọc đủ giá trị gốc (hỗ trợ cả mức trung gian/tùy chỉnh và user_refresh_rate trên MIUI).
        var rrApplied = false
        if (targetRefreshHz != null && canChangeRefreshRate) {
            snapshot = snapshot.copy(
                refreshRateApplied = true,
                origMinRefreshRate = readOrigMinRr,
                origPeakRefreshRate = readOrigPeakRr,
                origUserRefreshRate = readOrigUserRr
            )
            snapshots.save(snapshot)
            val rrRes = withContext(Dispatchers.IO) {
                shell.setRefreshRate(targetRefreshHz, includeUserRefreshRate = isXiaomi)
            }
            if (rrRes.isSuccess) {
                rrApplied = true
                log("OK: Khóa tần số quét ${targetRefreshHz}Hz")
            } else {
                // Giữ nguyên refreshRateApplied = true + giá trị gốc vì chuỗi `&&` có thể đã ghi xong min_refresh_rate trước khi key sau lỗi.
                log("Cảnh báo khóa tần số quét ${targetRefreshHz}Hz (giữ cờ rollback): ${rrRes.exceptionOrNull()?.message}")
            }
        } else if (targetRefreshHz != null) {
            log("Bỏ qua khóa ${targetRefreshHz}Hz: không đọc được tần số quét gốc nên giữ nguyên hiện trạng")
        } else if (preset.refreshRateMode != GameProfilePreset.REFRESH_DEFAULT && supportedRates.size <= 1) {
            log("Bỏ qua khóa Hz: màn hình chỉ có 1 mức (${supportedRates.firstOrNull() ?: 60}Hz)")
        }
        _refreshRateApplied.value = rrApplied

        // 6. Siết app trong restrictList qua API có kiểm tra an toàn (+ force-stop hoặc trim RAM nếu clearBgRam bật).
        val useForceStop = preset.clearBgRam && runCatching { forceStopEnabledProvider() }.getOrDefault(false)
        val useGentleTrim = preset.clearBgRam && !useForceStop
        var clearedCount = 0
        for (pkg in toRestrict) {
            val r = withContext(Dispatchers.IO) { shell.restrictBackground(pkg, useForceStop) }
            if (useForceStop && r.isSuccess) {
                clearedCount++
            } else if (useGentleTrim) {
                val trimRes = withContext(Dispatchers.IO) { shell.trimBackgroundRam(pkg) }
                if (trimRes.isSuccess) clearedCount++
            }
            val modeTag = if (useForceStop) " + đóng hẳn" else if (useGentleTrim) " + xả RAM nhẹ" else ""
            log("siết $pkg$modeTag: ${if (r.isSuccess) "OK" else "LỖI: ${r.exceptionOrNull()?.message}"}")
        }
        if (useForceStop || useGentleTrim) {
            for (pkg in alreadyRestricted) {
                val r = withContext(Dispatchers.IO) {
                    if (useForceStop) shell.forceStop(pkg) else shell.trimBackgroundRam(pkg)
                }
                if (r.isSuccess) clearedCount++
                log("${if (useForceStop) "đóng hẳn" else "xả RAM nhẹ"} $pkg: ${if (r.isSuccess) "OK" else "LỖI: ${r.exceptionOrNull()?.message}"}")
            }
        }
        if (preset.clearBgRam) {
            val sweepExcludedGames = runCatching { trackedGamesProvider() }.getOrDefault(emptySet()) + gamePkg
            val alreadyHandled = toRestrict.toSet() + alreadyRestricted.toSet()
            val sweepPm = runCatching { context.packageManager }.getOrNull()
            val cachedPkgs = withContext(Dispatchers.IO) { shell.queryCachedPackages() }.getOrNull()
                .orEmpty()
                .filter { pkg ->
                    pkg !in alreadyHandled &&
                        ShizukuShell.isSafeForAutoCachedTrim(pkg, sweepPm, sweepExcludedGames)
                }
            if (cachedPkgs.isNotEmpty()) {
                val sweepRes = withContext(Dispatchers.IO) {
                    shell.trimSafeCachedMemory(cachedPkgs, includeCacheTrim = true)
                }
                if (sweepRes.isSuccess) {
                    clearedCount += cachedPkgs.size
                    log("Xả RAM sâu (cached an toàn): ${cachedPkgs.size} app (${cachedPkgs.take(5).joinToString()}${if (cachedPkgs.size > 5) "..." else ""})")
                } else {
                    log("Cảnh báo xả RAM sâu: ${sweepRes.exceptionOrNull()?.message}")
                }
            } else {
                withContext(Dispatchers.IO) { shell.trimSafeCachedMemory(emptyList(), includeCacheTrim = true) }
            }
        }
        _ramTrimmedCount.value = clearedCount

        _activeGame.value = gamePkg
        _isGaming.value = true
        val appliedSuffix = buildString {
            if (dndOk) append(" · DND bật")
            if (headsUpOk) append(" · Chặn pop-up")
            if (dsApplied) append(" · Downscale $ratio")
            if (gmApplied) append(" · Game Mode")
            if (miuiPerfOk) append(" · MIUI Hiệu suất")
            if (uiEffectsOk) append(" · Tắt hiệu ứng")
            if (autoSyncOk) append(" · Tắt Auto-Sync")
            if (wifiBlocked || bleBlocked) append(" · Chặn quét Wi-Fi/BLE")
            if (rrApplied) append(" · Khóa ${targetRefreshHz}Hz")
            if (fpsCapResult != null) append(" · Trần ${fpsCapResult} FPS")
            if (clearedCount > 0) append(" · Xả RAM $clearedCount app")
        }
        log("Bật Gaming Profile cho $gamePkg$appliedSuffix")
        Result.success(Unit)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            log("LỖI bật Gaming Profile: ${t.message ?: t.javaClass.simpleName}")
            Result.failure(t)
        }
    }

    /** Thoát phiên chơi bình thường: khôi phục DND & app nền nhưng GIỮ downscale cố định cho lần vào game sau. */
    override suspend fun exitGame(): Result<Unit> = rollbackInternal(resetDownscale = false)

    /** Khôi phục nguyên bản: khôi phục toàn bộ kể cả reset downscale về độ phân giải gốc. */
    override suspend fun rollbackAll(): Result<Unit> = rollbackInternal(resetDownscale = true)

    private suspend fun rollbackInternal(resetDownscale: Boolean): Result<Unit> = mutex.withLock {
        try {
        val snapshot = when (val loadRes = snapshots.loadResult()) {
            is SnapshotLoadResult.Loaded -> loadRes.snapshot
            SnapshotLoadResult.Missing -> {
                // Idempotent: không có gì để khôi phục.
                _isGaming.value = false
                _activeGame.value = null
                _dndApplied.value = false
                _headsUpBlocked.value = false
                _downscaleApplied.value = false
                _gameModeApplied.value = false
                _networkScanBlocked.value = false
                _refreshRateApplied.value = false
                _fpsCapApplied.value = null
                _ramTrimmedCount.value = 0
                _miuiPerfApplied.value = false
                _uiEffectsApplied.value = false
                _autoSyncPaused.value = false
                return@withLock Result.success(Unit)
            }
            is SnapshotLoadResult.Corrupted -> {
                if (!resetDownscale) {
                    log("Snapshot bị lỗi (${loadRes.reason}), giữ nguyên để người dùng xử lý qua Khôi phục nguyên bản")
                    return@withLock Result.failure(IllegalStateException("Snapshot bị lỗi: ${loadRes.reason}"))
                }
                snapshots.clear()
                _isGaming.value = false
                _activeGame.value = null
                _dndApplied.value = false
                _headsUpBlocked.value = false
                _downscaleApplied.value = false
                _gameModeApplied.value = false
                _networkScanBlocked.value = false
                _refreshRateApplied.value = false
                _fpsCapApplied.value = null
                _ramTrimmedCount.value = 0
                _miuiPerfApplied.value = false
                _uiEffectsApplied.value = false
                _autoSyncPaused.value = false
                log("Đã dọn Snapshot bị hỏng theo yêu cầu Khôi phục nguyên bản (${loadRes.reason})")
                return@withLock Result.success(Unit)
            }
        }

        var failures = 0
        val currentSdkRollback = sdkIntProvider()
        if (resetDownscale && snapshot.downscaleApplied) {
            val r = withContext(Dispatchers.IO) {
                if (snapshot.downscaleBackend == "cmd_game_set") {
                    val resetSet = shell.applyCmdGameSet(snapshot.gamePkg, null, null, currentSdkRollback)
                    if (resetSet.isSuccess) resetSet
                    else shell.downscale(snapshot.gamePkg, "disable", currentSdkRollback)
                } else {
                    shell.downscale(snapshot.gamePkg, "disable", currentSdkRollback)
                }
            }
            if (r.isFailure) failures++
            log("reset downscale ${snapshot.gamePkg}: ${if (r.isSuccess) "OK" else "LỖI: ${r.exceptionOrNull()?.message}"}")
        } else if (snapshot.downscaleApplied) {
            log("giữ nguyên downscale cho ${snapshot.gamePkg} để lần vào game sau có hiệu lực ngay")
        }
        if (snapshot.fpsCapApplied && currentSdkRollback >= SDK_TIRAMISU) {
            if (!resetDownscale && snapshot.downscaleApplied) {
                val keptRatio = runCatching { downscaleRatioProvider(snapshot.gamePkg) }.getOrNull()
                    ?.trim()?.takeIf { it.isNotEmpty() && it != "disable" } ?: DOWNSCALE_RATIO
                val r = withContext(Dispatchers.IO) {
                    shell.applyGameOverlay(snapshot.gamePkg, keptRatio, null, currentSdkRollback)
                }
                if (r.isFailure) failures++
                log("gỡ trần FPS (giữ downscale $keptRatio) cho ${snapshot.gamePkg}: ${if (r.isSuccess) "OK" else "LỖI"}")
            } else if (!snapshot.downscaleApplied) {
                val r = withContext(Dispatchers.IO) {
                    shell.applyGameOverlay(snapshot.gamePkg, null, null, currentSdkRollback)
                }
                if (r.isFailure) failures++
                log("gỡ trần FPS ${snapshot.gamePkg}: ${if (r.isSuccess) "OK" else "LỖI"}")
            }
        }
        val origZen = snapshot.zenMode
        if (origZen != null) {
            val r = withContext(Dispatchers.IO) {
                if (origZen in 0..3) {
                    shell.setZenMode(origZen)
                } else {
                    Result.failure(IllegalArgumentException("zenMode gốc không hợp lệ: $origZen"))
                }
            }
            if (r.isFailure) failures++
            log("khôi phục DND (zen_mode=$origZen): ${if (r.isSuccess) "OK" else "LỖI: ${r.exceptionOrNull()?.message}"}")
        }
        val origHeadsUp = snapshot.headsUpEnabled
        if (origHeadsUp != null) {
            val r = withContext(Dispatchers.IO) {
                shell.setHeadsUpEnabled(origHeadsUp != 0)
            }
            if (r.isFailure) failures++
            log("khôi phục thông báo nổi (heads_up=$origHeadsUp): ${if (r.isSuccess) "OK" else "LỖI: ${r.exceptionOrNull()?.message}"}")
        }
        if (snapshot.gameModeApplied) {
            val r = withContext(Dispatchers.IO) {
                shell.setGameMode(snapshot.gamePkg, "standard", sdkIntProvider())
            }
            if (r.isFailure) failures++
            log("khôi phục Game Mode standard (${snapshot.gamePkg}): ${if (r.isSuccess) "OK" else "LỖI: ${r.exceptionOrNull()?.message}"}")
        }
        if (snapshot.miuiPerfApplied) {
            val adapter = if (snapshot.oemPerfAdapterId == XiaomiPerformanceAdapter.ID || snapshot.oemPerfAdapterId == null) {
                XiaomiPerformanceAdapter(shell)
            } else {
                GenericNoOpAdapter()
            }
            val originalState = if (snapshot.oemPerfOriginalState.isNotEmpty()) snapshot.oemPerfOriginalState else mapOfNotNull(
                "POWER_BALANCED_MODE_OPEN" to snapshot.origPowerBalancedMode,
                "POWER_PERFORMANCE_MODE_OPEN" to snapshot.origPowerPerfMode,
                "speed_mode" to snapshot.origSpeedMode
            )
            val r = withContext(Dispatchers.IO) {
                adapter.restoreState(originalState)
            }
            if (r.isFailure) failures++
            else if (adapter is XiaomiPerformanceAdapter) {
                val stillPerf = withContext(Dispatchers.IO) {
                    shell.readMiuiPerfSetting("POWER_PERFORMANCE_MODE_OPEN").getOrNull() == "1" ||
                        shell.readMiuiPerfSetting("speed_mode").getOrNull() == "1"
                }
                if (stillPerf) {
                    log("Cảnh báo: MIUI vẫn giữ cờ hiệu suất sau khi khôi phục")
                }
            }
            log("khôi phục Chế độ Hiệu suất ${adapter.displayName}: ${if (r.isSuccess) "OK" else "LỖI: ${r.exceptionOrNull()?.message}"}")
        }
        if (snapshot.uiEffectsApplied) {
            val r = withContext(Dispatchers.IO) {
                shell.restoreUiEffects(
                    snapshot.origDisableWindowBlurs,
                    snapshot.origWindowAnimScale,
                    snapshot.origTransitionAnimScale,
                    snapshot.origAnimatorScale
                )
            }
            if (r.isFailure) failures++
            log("khôi phục hiệu ứng UI hệ thống: ${if (r.isSuccess) "OK" else "LỖI: ${r.exceptionOrNull()?.message}"}")
        }
        if (snapshot.origAutoSyncEnabled == true) {
            val ok = withContext(Dispatchers.IO) { autoSyncGateway.setMasterSync(true) }
            if (!ok) failures++
            log("khôi phục Auto-Sync: ${if (ok) "OK" else "LỖI"}")
        }
        val origWifi = snapshot.wifiScanAlwaysEnabled
        if (origWifi != null) {
            val r = withContext(Dispatchers.IO) { shell.setWifiScanAlwaysEnabled(origWifi != 0) }
            if (r.isFailure) failures++
            log("khôi phục quét Wi-Fi nền ($origWifi): ${if (r.isSuccess) "OK" else "LỖI: ${r.exceptionOrNull()?.message}"}")
        }
        val origBle = snapshot.bleScanAlwaysEnabled
        if (origBle != null) {
            val r = withContext(Dispatchers.IO) { shell.setBleScanAlwaysEnabled(origBle != 0) }
            if (r.isFailure) failures++
            log("khôi phục quét BLE nền ($origBle): ${if (r.isSuccess) "OK" else "LỖI: ${r.exceptionOrNull()?.message}"}")
        }
        if (snapshot.refreshRateApplied) {
            val r = withContext(Dispatchers.IO) {
                shell.restoreRefreshRate(
                    snapshot.origMinRefreshRate,
                    snapshot.origPeakRefreshRate,
                    snapshot.origUserRefreshRate
                )
            }
            if (r.isFailure) failures++
            log("khôi phục tần số quét màn hình: ${if (r.isSuccess) "OK" else "LỖI: ${r.exceptionOrNull()?.message}"}")
        }
        val canCheckMissing = snapshot.apps.isNotEmpty() && shell.isAvailable() && shell.hasPermission()
        val pmAvailable = if (canCheckMissing) isPmAvailable() else false
        for (app in snapshot.apps) {
            if (!ShizukuShell.isSafe(app.pkg)) continue
            val mode = normalizeAppOpMode(app.appOpsMode)
            val bucket = normalizeBucket(app.standbyBucket)
            val r1 = run("appops set ${app.pkg} RUN_ANY_IN_BACKGROUND $mode")
            var r2 = run("am set-standby-bucket ${app.pkg} $bucket")
            if (r2.isFailure && (bucket == "exempted" || bucket == "never") &&
                !isPackageMissingError(r2.exceptionOrNull())
            ) {
                // Android 12+ không cho shell đặt bucket exempted/never; khôi phục về active.
                r2 = run("am set-standby-bucket ${app.pkg} active")
            }
            if (r1.isFailure || r2.isFailure) {
                // Package đã gỡ: bỏ qua, không tính là lỗi (nếu không Snapshot kẹt và DND/Gaming không kết thúc).
                val missing = isPackageMissingError(r1.exceptionOrNull()) ||
                    isPackageMissingError(r2.exceptionOrNull()) ||
                    (canCheckMissing && pmAvailable && !isPackageInstalledWithPm(app.pkg))
                if (missing) {
                    log("bỏ qua ${app.pkg}: ứng dụng không còn cài đặt trên máy")
                    continue
                }
            }
            if (r1.isFailure) failures++
            if (r2.isFailure) failures++
            log("khôi phục ${app.pkg}: appops ${if (r1.isSuccess) "OK" else "LỖI"}, bucket ${if (r2.isSuccess) "OK" else "LỖI"}")
        }

        if (failures > 0) {
            // Giữ Snapshot để lần sau thử lại; các lệnh khôi phục đều an toàn khi chạy lặp.
            log("Khôi phục chưa hoàn tất ($failures lỗi), giữ Snapshot để thử lại")
            return@withLock Result.failure(IllegalStateException("Khôi phục chưa hoàn tất ($failures lỗi)"))
        }
        snapshots.clear()
        _isGaming.value = false
        _activeGame.value = null
        _dndApplied.value = false
        _headsUpBlocked.value = false
        _downscaleApplied.value = false
        _gameModeApplied.value = false
        _networkScanBlocked.value = false
        _refreshRateApplied.value = false
        _fpsCapApplied.value = null
        _ramTrimmedCount.value = 0
        _miuiPerfApplied.value = false
        _uiEffectsApplied.value = false
        _autoSyncPaused.value = false
        log("Đã khôi phục xong và xóa Snapshot")
        Result.success(Unit)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            log("LỖI khôi phục Snapshot: ${t.message ?: t.javaClass.simpleName}")
            Result.failure(t)
        }
    }

    override suspend fun compileGame(pkg: String): Result<String> = mutex.withLock {
        if (_isGaming.value) {
            return@withLock Result.failure(IllegalStateException("Đang ở chế độ Gaming, không thể biên dịch lúc này"))
        }
        val battery = withContext(Dispatchers.IO) { readBattery(context) }
        val pct = battery.percent
            ?: return@withLock Result.failure(IllegalStateException("Không đọc được mức pin thật"))
        if (pct <= MIN_BATTERY_PERCENT) {
            return@withLock Result.failure(IllegalStateException("Pin $pct% — cần trên $MIN_BATTERY_PERCENT% để biên dịch"))
        }
        val temp = battery.tempC
            ?: return@withLock Result.failure(IllegalStateException("Không đọc được nhiệt độ thật"))
        if (temp >= MAX_TEMP_C) {
            return@withLock Result.failure(IllegalStateException("Máy đang ${"%.1f".format(temp)}°C — cần dưới ${MAX_TEMP_C.toInt()}°C để biên dịch"))
        }

        // Chỉ dùng speed-profile, cấm everything/speed; compileSpeedProfile đã kiểm tra isSafe + regex.
        val result = withContext(Dispatchers.IO) { shell.compileSpeedProfile(pkg) }
        log("$ compile speed-profile $pkg -> ${if (result.isSuccess) "OK" else "LỖI: ${result.exceptionOrNull()?.message}"}")
        log(if (result.isSuccess) "OK biên dịch speed-profile $pkg" else "LỖI biên dịch $pkg")
        result
    }

    override suspend fun testDownscale(pkg: String): Boolean = mutex.withLock {
        if (_isGaming.value) return@withLock false
        val sdk = sdkIntProvider()
        val applied = withContext(Dispatchers.IO) { shell.downscale(pkg, DOWNSCALE_RATIO, sdk) }
        val state = if (applied.isSuccess) {
            withContext(Dispatchers.IO) { shell.readDownscaleState(pkg) }.getOrNull()
        } else {
            null
        }
        // Luôn reset sau khi thử.
        withContext(Dispatchers.IO) { shell.downscale(pkg, "disable", sdk) }
        val msg = applied.exceptionOrNull()?.message.orEmpty()
        val ok = applied.isSuccess && state?.startsWith("APPLIED:") == true
        log(
            if (ok) "Downscale được hỗ trợ cho $pkg ($state)"
            else "Downscale không hỗ trợ/lỗi cho $pkg: ${state ?: msg}"
        )
        ok
    }

    /** Chạy lệnh shell trên Dispatchers.IO và ghi log từng lệnh. */
    private suspend fun run(cmd: String): Result<String> {
        val r = withContext(Dispatchers.IO) { shell.exec(cmd) }
        log("$ $cmd -> ${if (r.isSuccess) "OK" else "LỖI: ${r.exceptionOrNull()?.message}"}")
        return r
    }

    private fun log(msg: String) {
        val time = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())
        _logs.value = (_logs.value + "[$time] $msg").takeLast(MAX_LOG_LINES)
    }

    private suspend fun isPmAvailable(): Boolean {
        val probe = withContext(Dispatchers.IO) { shell.exec("pm path android") }
        val out = probe.getOrNull()?.trim().orEmpty()
        return probe.isSuccess && out.startsWith("package:")
    }

    private suspend fun isPackageInstalledWithPm(pkg: String): Boolean {
        val res = withContext(Dispatchers.IO) { shell.exec("pm path $pkg") }
        val out = res.getOrNull()?.trim().orEmpty()
        return res.isSuccess && out.startsWith("package:")
    }

    private fun isPackageMissingError(error: Throwable?): Boolean {
        val msg = error?.message?.lowercase() ?: return false
        return msg.contains("no uid for") ||
            msg.contains("unknown package") ||
            msg.contains("does not exist") ||
            msg.contains("doesn't exist") ||
            msg.contains("package not found") ||
            msg.contains("name not found")
    }

    private fun normalizeAppOpMode(mode: String): String {
        val m = mode.trim().lowercase()
        return if (m in VALID_APP_OP_MODES) m else "default"
    }

    private fun normalizeBucket(bucket: String): String {
        val b = bucket.trim().lowercase()
        val mapped = BUCKET_BY_CODE[b] ?: b
        return if (mapped in VALID_STANDBY_BUCKETS) mapped else "active"
    }

    private fun parseAppOpMode(out: String): String {
        val lines = out.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        val targetLine = lines.firstOrNull {
            it.contains("RUN_ANY_IN_BACKGROUND", ignoreCase = true) && it.contains(':')
        } ?: lines.firstOrNull { it.contains(':') }
        val raw = targetLine
            ?.substringAfter(':')?.trim()
            ?.split(';', ' ')?.first()?.lowercase()
            ?.ifBlank { null } ?: "default"
        return normalizeAppOpMode(raw)
    }

    private fun parseBucket(out: String): String {
        val v = out.trim().substringAfterLast(' ').trim()
        return normalizeBucket(v)
    }
}

private fun mapOfNotNull(vararg entries: Pair<String, String?>): Map<String, String> =
    entries.mapNotNull { (key, value) -> value?.let { key to it } }.toMap()

private object ShizukuShellGateway : ProfileEngineImpl.ShellGateway {
    override fun isAvailable(): Boolean = ShizukuShell.isAvailable()
    override fun hasPermission(): Boolean = ShizukuShell.hasPermission()
    override suspend fun exec(cmd: String): Result<String> = ShizukuShell.exec(cmd)
    override suspend fun downscale(pkg: String, ratio: String, sdkInt: Int): Result<String> =
        ShizukuShell.downscale(pkg, ratio, sdkInt)
    override suspend fun restrictBackground(pkg: String): Result<String> =
        ShizukuShell.restrictBackground(pkg)
    override suspend fun restrictBackground(pkg: String, forceStop: Boolean): Result<String> =
        ShizukuShell.restrictBackground(pkg, forceStop)
    override suspend fun forceStop(pkg: String): Result<String> =
        ShizukuShell.forceStop(pkg)
    override suspend fun trimBackgroundRam(pkg: String): Result<String> =
        ShizukuShell.trimBackgroundRam(pkg)
    override suspend fun compileSpeedProfile(pkg: String): Result<String> =
        ShizukuShell.compileSpeedProfile(pkg)
    override suspend fun setGameMode(pkg: String, mode: String, sdkInt: Int): Result<String> =
        ShizukuShell.setGameMode(pkg, mode, sdkInt)
    override suspend fun readZenMode(): Result<Int> = ShizukuShell.readZenMode()
    override suspend fun setZenMode(mode: Int): Result<String> = ShizukuShell.setZenMode(mode)
    override suspend fun readHeadsUpEnabled(): Result<Int> = ShizukuShell.readHeadsUpEnabled()
    override suspend fun setHeadsUpEnabled(enabled: Boolean): Result<String> = ShizukuShell.setHeadsUpEnabled(enabled)
    override suspend fun readWifiScanAlwaysEnabled(): Result<Int?> = ShizukuShell.readWifiScanAlwaysEnabled()
    override suspend fun setWifiScanAlwaysEnabled(enabled: Boolean): Result<String> =
        ShizukuShell.setWifiScanAlwaysEnabled(enabled)
    override suspend fun readBleScanAlwaysEnabled(): Result<Int?> = ShizukuShell.readBleScanAlwaysEnabled()
    override suspend fun setBleScanAlwaysEnabled(enabled: Boolean): Result<String> =
        ShizukuShell.setBleScanAlwaysEnabled(enabled)
    override suspend fun readRefreshRateSetting(key: String): Result<String> =
        ShizukuShell.readRefreshRateSetting(key)
    override suspend fun setRefreshRate(hz: Int): Result<String> =
        ShizukuShell.setRefreshRate(hz)
    override suspend fun setRefreshRate(hz: Int, includeUserRefreshRate: Boolean): Result<String> =
        ShizukuShell.setRefreshRate(hz, includeUserRefreshRate)
    override suspend fun restoreRefreshRate(origMin: String?, origPeak: String?): Result<String> =
        ShizukuShell.restoreRefreshRate(origMin, origPeak)
    override suspend fun restoreRefreshRate(origMin: String?, origPeak: String?, origUser: String?): Result<String> =
        ShizukuShell.restoreRefreshRate(origMin, origPeak, origUser)
    override suspend fun applyGameOverlay(pkg: String, ratio: String?, fps: Int?, sdkInt: Int): Result<String> =
        ShizukuShell.applyGameOverlay(pkg, ratio, fps, sdkInt)
    override suspend fun probeCmdGameSetSupport(sdkInt: Int): Boolean =
        ShizukuShell.probeCmdGameSetSupport(sdkInt)
    override suspend fun applyCmdGameSet(pkg: String, ratio: String?, fps: Int?, sdkInt: Int): Result<String> =
        ShizukuShell.applyCmdGameSet(pkg, ratio, fps, sdkInt)
    override suspend fun readDownscaleState(pkg: String): Result<String> =
        ShizukuShell.readDownscaleState(pkg)
    override suspend fun readMiuiPerfSetting(key: String): Result<String> =
        ShizukuShell.readMiuiPerfSetting(key)
    override suspend fun setMiuiPerformanceMode(enabled: Boolean): Result<String> =
        ShizukuShell.setMiuiPerformanceMode(enabled)
    override suspend fun restoreMiuiPerformanceMode(
        origPowerBalanced: String?,
        origPowerPerf: String?,
        origSpeed: String?
    ): Result<String> = ShizukuShell.restoreMiuiPerformanceMode(origPowerBalanced, origPowerPerf, origSpeed)
    override suspend fun readUiEffectSetting(key: String): Result<String> =
        ShizukuShell.readUiEffectSetting(key)
    override suspend fun applyReducedUiEffects(): Result<String> =
        ShizukuShell.applyReducedUiEffects()
    override suspend fun restoreUiEffects(
        origBlur: String?,
        origWindowAnim: String?,
        origTransitionAnim: String?,
        origAnimator: String?
    ): Result<String> = ShizukuShell.restoreUiEffects(origBlur, origWindowAnim, origTransitionAnim, origAnimator)
    override suspend fun queryCachedPackages(): Result<List<String>> =
        ShizukuShell.queryCachedPackages()
    override suspend fun trimSafeCachedMemory(packages: List<String>, includeCacheTrim: Boolean): Result<String> =
        ShizukuShell.trimSafeCachedMemory(packages, includeCacheTrim)
}
