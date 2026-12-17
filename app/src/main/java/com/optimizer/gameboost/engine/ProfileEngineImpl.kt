package com.optimizer.gameboost.engine

import android.content.Context
import android.hardware.display.DisplayManager
import android.os.Build
import android.view.Display
import com.optimizer.gameboost.data.AppSnapshot
import com.optimizer.gameboost.data.GameProfilePreset
import com.optimizer.gameboost.data.ProfileRepository
import com.optimizer.gameboost.data.SettingsStore
import com.optimizer.gameboost.data.Snapshot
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
    private val isXiaomiProvider: () -> Boolean = { isXiaomiDevice() }
) : ProfileEngine {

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
        suspend fun readDownscaleState(pkg: String): Result<String>
    }

    companion object {
        private const val MIN_BATTERY_PERCENT = 50
        private const val MAX_TEMP_C = 37f
        private const val DOWNSCALE_RATIO = "0.8"
        private const val MAX_LOG_LINES = 200
        private const val SDK_S = 31
        private const val SDK_TIRAMISU = 33

        fun isXiaomiDevice(): Boolean = runCatching {
            val brand = (Build.MANUFACTURER.orEmpty() + " " + Build.BRAND.orEmpty()).lowercase()
            brand.contains("xiaomi") || brand.contains("redmi") || brand.contains("poco")
        }.getOrDefault(false)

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

    init {
        // Nếu app bị kill giữa chừng khi đang Gaming, khôi phục DND/app nền theo Snapshot nhưng vẫn giữ downscale cố định.
        scope.launch {
            try {
                if (snapshots.load() != null) {
                    log("Phát hiện Snapshot dở từ lần trước, tự khôi phục (giữ downscale cố định)...")
                    exitGame()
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

        // 1. Chọn danh sách app bị siết: giữ package qua isSafe và loại bỏ toàn bộ game đang theo dõi + chính game hiện tại.
        val trackedGames = runCatching { trackedGamesProvider() }.getOrDefault(emptySet())
        val candidates = repo.restrictList().first()
            .filter { it != gamePkg && it !in trackedGames && ShizukuShell.isSafe(it) }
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
        val isXiaomi = runCatching { isXiaomiProvider() }.getOrDefault(false)
        val readOrigMinRr: String? = if (targetRefreshHz != null) {
            withContext(Dispatchers.IO) { shell.readRefreshRateSetting("min_refresh_rate") }.getOrNull()
        } else {
            null
        }
        val readOrigPeakRr: String? = if (targetRefreshHz != null) {
            withContext(Dispatchers.IO) { shell.readRefreshRateSetting("peak_refresh_rate") }.getOrNull()
        } else {
            null
        }
        val readOrigUserRr: String? = if (targetRefreshHz != null && isXiaomi) {
            withContext(Dispatchers.IO) { shell.readRefreshRateSetting("user_refresh_rate") }.getOrNull()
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

        // 4. Bật DND ưu tiên + tắt pop-up thông báo nổi (heads_up=0) nếu SettingsStore.dndEnabled bật.
        var dndOk = false
        var headsUpOk = false
        if (dndEnabled) {
            val dndRes = withContext(Dispatchers.IO) { shell.setZenMode(1) }
            // Thiết kế readZenMode(): tối đa 2 lần trong enterGame — (1) đọc giá trị gốc ở bước 2,
            // (2) xác minh một lần sau khi setZenMode(1) thành công. Không đọc lại giá trị gốc.
            // snapshot.zenMode CHỈ được ghi khi đọc gốc thành công VÀ setZenMode(1) thành công,
            // để rollbackAll() không bao giờ setZenMode(0) khi app chưa từng bật DND.
            if (dndRes.isFailure && snapshot.zenMode != null) {
                snapshot = snapshot.copy(zenMode = null)
                snapshots.save(snapshot)
            }
            if (dndRes.isSuccess) {
                val verify = withContext(Dispatchers.IO) { shell.readZenMode() }
                val actual = verify.getOrNull()
                if (actual != null && actual != 0) {
                    dndOk = true
                    // Không đọc được gốc nhưng app đã thật sự bật DND → ghi zenMode=0 để rollback tắt DND.
                    if (snapshot.zenMode == null) {
                        snapshot = snapshot.copy(zenMode = 0)
                        snapshots.save(snapshot)
                    }
                    log("OK: DND bật (zen_mode thật=$actual, gốc=${originalZenMode ?: "không rõ → không khôi phục"})")
                } else {
                    val detail = actual?.toString() ?: "lỗi đọc: ${verify.exceptionOrNull()?.message}"
                    log("Cảnh báo DND: lệnh chạy OK nhưng zen_mode chưa đổi ($detail) — có thể bị MIUI chặn")
                }
            } else {
                log("LỖI bật DND: ${dndRes.exceptionOrNull()?.message}")
            }

            // Chặn triệt để thông báo nổi (pop-up banner như MB Bank/chat) trên Android/MIUI mà không tắt tiếng game.
            val huRes = withContext(Dispatchers.IO) { shell.setHeadsUpEnabled(false) }
            if (huRes.isSuccess) {
                headsUpOk = true
                if (snapshot.headsUpEnabled == null) {
                    snapshot = snapshot.copy(headsUpEnabled = 1)
                    snapshots.save(snapshot)
                }
                log("OK: Đã chặn thông báo nổi (heads_up=0, gốc=${originalHeadsUp ?: 1})")
            } else {
                if (snapshot.headsUpEnabled != null) {
                    snapshot = snapshot.copy(headsUpEnabled = null)
                    snapshots.save(snapshot)
                }
                log("Cảnh báo chặn thông báo nổi: ${huRes.exceptionOrNull()?.message}")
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

        // 5. Downscale theo SDK và kiểm tra trạng thái thật qua readDownscaleState.
        // Trên Android 12+, `cmd game downscale` ép PlatformCompat KILL UID tiến trình game đang chạy,
        // nên tuyệt đối bỏ qua nếu game đang chạy ở chế độ tự nhận diện hoặc đã ở đúng tỉ lệ cần thiết.
        val ratio = runCatching { downscaleRatioProvider(gamePkg) }.getOrNull()
            ?.trim()?.ifBlank { null } ?: DOWNSCALE_RATIO
        var dsApplied = false
        val existingState = withContext(Dispatchers.IO) { shell.readDownscaleState(gamePkg) }.getOrNull()
        if (!applyDownscale) {
            if (existingState != null && existingState.startsWith("APPLIED")) {
                dsApplied = true
                snapshot = snapshot.copy(downscaleApplied = true)
                snapshots.save(snapshot)
            }
            log("Giữ nguyên downscale hiện tại của $gamePkg (${existingState ?: "chưa áp dụng"}) vì game đang chạy")
        } else if (ratio == "disable") {
            if (existingState == "NOT_APPLIED") {
                log("downscale $gamePkg -> đã ở độ phân giải gốc (bỏ qua lệnh tránh kill game)")
            } else {
                val ds = withContext(Dispatchers.IO) { shell.downscale(gamePkg, "disable", sdkIntProvider()) }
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
                snapshot = snapshot.copy(downscaleApplied = true)
                snapshots.save(snapshot)
                val ds = withContext(Dispatchers.IO) { shell.downscale(gamePkg, ratio, sdkIntProvider()) }
                if (ds.isFailure) {
                    snapshot = snapshot.copy(downscaleApplied = false)
                    snapshots.save(snapshot)
                    log("LỖI downscale $gamePkg: ${ds.exceptionOrNull()?.message}")
                } else {
                    val stateRes = withContext(Dispatchers.IO) { shell.readDownscaleState(gamePkg) }
                    val state = stateRes.getOrNull()
                    if (state != null && state.startsWith("APPLIED")) {
                        dsApplied = true
                        log("OK downscale $ratio $gamePkg (trạng thái thật: $state)")
                    } else {
                        if (state == "NOT_APPLIED") {
                            snapshot = snapshot.copy(downscaleApplied = false)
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
        var gmApplied = false
        var fpsCapResult: Int? = null
        val currentSdk = sdkIntProvider()
        val targetFps = preset.targetFps?.takeIf { it in 30..240 }
        if (applyDownscale && targetFps != null && currentSdk >= SDK_TIRAMISU) {
            val effectiveRatio = if (ratio == "disable") null else ratio
            snapshot = snapshot.copy(fpsCapApplied = true, gameModeApplied = true)
            snapshots.save(snapshot)
            val ovRes = withContext(Dispatchers.IO) {
                shell.applyGameOverlay(gamePkg, effectiveRatio, targetFps, currentSdk)
            }
            if (ovRes.isSuccess) {
                fpsCapResult = targetFps
                gmApplied = true
                log("OK: Khóa trần ${targetFps} FPS (game_overlay) + Game Mode cho $gamePkg")
            } else {
                snapshot = snapshot.copy(fpsCapApplied = false, gameModeApplied = false)
                snapshots.save(snapshot)
                log("Cảnh báo khóa ${targetFps} FPS $gamePkg: ${ovRes.exceptionOrNull()?.message}")
            }
        }
        if (!gmApplied && preset.performanceGameMode && currentSdk >= SDK_S) {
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

        // 5c. Khóa tần số quét màn hình (hỗ trợ cả mức trung gian/tùy chỉnh như 90Hz và user_refresh_rate trên MIUI).
        var rrApplied = false
        if (targetRefreshHz != null) {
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
                snapshot = snapshot.copy(
                    refreshRateApplied = false,
                    origMinRefreshRate = null,
                    origPeakRefreshRate = null,
                    origUserRefreshRate = null
                )
                snapshots.save(snapshot)
                log("Cảnh báo khóa tần số quét ${targetRefreshHz}Hz: ${rrRes.exceptionOrNull()?.message}")
            }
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
        _ramTrimmedCount.value = clearedCount

        _activeGame.value = gamePkg
        _isGaming.value = true
        val appliedSuffix = buildString {
            if (dndOk) append(" · DND bật")
            if (headsUpOk) append(" · Chặn pop-up")
            if (dsApplied) append(" · Downscale $ratio")
            if (gmApplied) append(" · Game Mode")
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
        val snapshot = snapshots.load()
        if (snapshot == null) {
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
            return@withLock Result.success(Unit)
        }

        var failures = 0
        if (resetDownscale && snapshot.downscaleApplied) {
            val r = withContext(Dispatchers.IO) {
                shell.downscale(snapshot.gamePkg, "disable", sdkIntProvider())
            }
            if (r.isFailure) failures++
            log("reset downscale ${snapshot.gamePkg}: ${if (r.isSuccess) "OK" else "LỖI: ${r.exceptionOrNull()?.message}"}")
        } else if (snapshot.downscaleApplied) {
            log("giữ nguyên downscale cho ${snapshot.gamePkg} để lần vào game sau có hiệu lực ngay")
        }
        val currentSdkRollback = sdkIntProvider()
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
                // MIUI bỏ qua `settings put global zen_mode`; 1..3 đều là DND bật → dùng set_dnd priority.
                if (origZen in 0..3) {
                    shell.setZenMode(if (origZen == 0) 0 else 1)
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
    override suspend fun readDownscaleState(pkg: String): Result<String> =
        ShizukuShell.readDownscaleState(pkg)
}
