package com.optimizer.gameboost.shizuku

import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import com.optimizer.gameboost.engine.DeviceCapabilities
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import rikka.shizuku.Shizuku
import rikka.shizuku.ShizukuRemoteProcess
import java.lang.reflect.InvocationTargetException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * Wrapper lệnh shell qua Shizuku (quyền shell) kèm Safety Whitelist.
 * Mọi thao tác siết (restrict/downscale/compile) đều đi qua isSafe().
 */
object ShizukuShell {

    private const val EXEC_TIMEOUT_MS = 15_000L
    private const val SDK_UPSIDE_DOWN_CAKE = 34
    private const val SDK_TIRAMISU = 33
    private const val SDK_S = 31

    /** Danh sách bảo vệ tuyệt đối (README mục 3). */
    val PROTECTED_PACKAGES: Set<String> = setOf(
        "android",
        "com.android.systemui",
        "com.android.settings",
        "com.android.packageinstaller",
        "com.google.android.packageinstaller",
        "com.android.phone",
        "com.android.webview",
        "com.google.android.webview",
        "com.google.android.gms",
        "com.google.android.gsf",
        "com.android.vending",
        "com.miui.home",
        "com.miui.securitycenter",
        "com.miui.powerkeeper",
        "com.xiaomi.finddevice",
        "com.xiaomi.account",
        "com.xiaomi.xmsf",
        "com.xiaomi.joyose",
        "com.zing.zalo",
        "com.facebook.orca",
        "com.facebook.services",
        // Liên lạc, trình quay số, đồng hồ, lịch, bàn phím và các provider hệ thống lõi
        "com.android.contacts",
        "com.google.android.contacts",
        "com.miui.contacts",
        "com.android.dialer",
        "com.google.android.dialer",
        "com.android.incallui",
        "com.android.mms",
        "com.miui.mms",
        "com.google.android.apps.messaging",
        "com.android.telecom",
        "com.android.server.telecom",
        "com.android.providers.contacts",
        "com.android.providers.telephony",
        "com.android.providers.media",
        "com.android.providers.downloads",
        "com.android.keychain",
        "com.android.permissioncontroller",
        "com.google.android.permissioncontroller",
        "com.android.deskclock",
        "com.google.android.deskclock",
        "com.miui.deskclock",
        "com.android.calendar",
        "com.google.android.calendar",
        "com.google.android.inputmethod.latin"
    )

    /** Các package ngân hàng / ví điện tử / VNeID xác minh có tên không chứa từ khóa thông thường. */
    val SENSITIVE_PACKAGES: Set<String> = setOf(
        "com.mbmobile",
        "com.vcb",
        "com.bplus.vtpay",
        "com.vnid",
        "vn.com.techcombank.bb.app",
        "com.vnpay.bidv",
        "com.vietinbank.ipay",
        "com.vnpay.agribank3g",
        "com.vnpay.vpbankonline",
        "com.tpb.mb.gprsandroid",
        "com.sacombank.ewallet",
        "com.hdbank.retail.mb",
        "com.ocb.omni",
        "com.msb.mobile",
        "vn.com.seabank.mb1",
        "com.mservice.momotransfer",
        "vn.com.vng.zalopay",
        "com.viettel.viettelpay"
    )

    /**
     * Từ khóa nhận diện app ngân hàng / ví điện tử / VNeID (so khớp contains, không phân biệt hoa thường).
     * Các mã ngắn dễ trùng chuỗi con (vib, scb, timo, cake) KHÔNG đưa vào đây; chỉ kiểm tra theo segment.
     */
    private val SENSITIVE_KEYWORDS = listOf(
        "bank", "banking", "wallet", "vnid", "vneid", "momo", "zalopay", "vnpay",
        "shopeepay", "viettelpay", "moneylover", "vietcombank", "techcombank", "bidv",
        "vietinbank", "agribank", "mbbank", "vpbank", "tpbank", "sacombank", "hdbank",
        "ocbbank", "msbbank", "acbbank", "seabank", "ngan_hang"
    )

    /** Mã ngắn chỉ khớp khi là segment đứng riêng trong package (tránh false-positive như com.example.vibe). */
    private val SENSITIVE_SEGMENTS = setOf(
        "acb", "vib", "scb", "pay", "cake", "timo", "bank", "wallet", "vnid"
    )

    private val PKG_REGEX = Regex("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+$")
    private val COMPONENT_REGEX = Regex("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+/[A-Za-z0-9_.$]+$")
    private val RATIO_REGEX = Regex("^(0\\.[1-9][0-9]?|1(\\.0+)?)$")
    private val VALID_BINARY_GLOBAL_KEYS = setOf("wifi_scan_always_enabled", "ble_scan_always_enabled")
    private val VALID_GAME_MODES = setOf("standard", "performance", "battery")
    private val VALID_REFRESH_RATE_KEYS = setOf("min_refresh_rate", "peak_refresh_rate", "user_refresh_rate")
    private val VALID_MIUI_PERF_KEYS = setOf("POWER_BALANCED_MODE_OPEN", "POWER_PERFORMANCE_MODE_OPEN", "speed_mode")
    private val VALID_UI_EFFECT_KEYS = setOf(
        "disable_window_blurs",
        "window_animation_scale",
        "transition_animation_scale",
        "animator_duration_scale"
    )
    private val REFRESH_RATE_VALUE_REGEX = Regex("^[0-9]{1,3}(\\.[0-9]{1,2})?$")
    private val BINARY_SETTING_REGEX = Regex("^[01]$")
    private val UI_EFFECT_VALUE_REGEX = Regex("^[0-9]+(\\.[0-9]+)?$")
    private val CACHED_LRU_LINE_REGEX = Regex(
        """^\s*#\s*\d+:\s*cch(?:\+\s*\d+)?\s+(?:CEM|CAC)(?:\s+\S+)?\s+\d+:([A-Za-z][A-Za-z0-9_]*(?:\.[A-Za-z0-9_]+)+)(?::[^\s/]+)?/"""
    )
    private val PS_RSS_LINE_REGEX = Regex(
        """^\s*(\d+)\s+([A-Za-z][A-Za-z0-9_]*(?:\.[A-Za-z0-9_]+)+)(?::\S+)?\s*$"""
    )
    private val AUTO_TRIM_PROTECTED_KEYWORDS = listOf(
        "zalo", "whatsapp", "telegram", "nekogram", "viber", "discord", "signal",
        "wechat", "tencent.mm", "jp.naver.line", "skype", "slack", "teams",
        "protonvpn", "cloudflare", "wireguard", "openvpn", "v2ray", "v2cross", "kiwivpn",
        "shizuku", "gameboost"
    )
    private val AUTO_TRIM_PROTECTED_PREFIXES = listOf(
        "com.xiaomi.", "com.miui.", "com.qualcomm.", "com.qti.", "android.process.",
        "com.google.android.gms", "com.google.android.gsf", "com.facebook.orca",
        "com.facebook.services"
    )

    fun isAvailable(): Boolean = try {
        Shizuku.pingBinder()
    } catch (_: Throwable) {
        false
    }

    fun hasPermission(): Boolean = try {
        isAvailable() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    } catch (_: Throwable) {
        false
    }

    /**
     * Chạy lệnh shell với quyền shell qua Shizuku, có timeout.
     * stdout/stderr được đọc song song để tránh deadlock khi buffer đầy;
     * khi hết timeout tiến trình bị destroy.
     */
    suspend fun exec(cmd: String): Result<String> = withContext(Dispatchers.IO) {
        if (!hasPermission()) return@withContext Result.failure(IllegalStateException("Shizuku not ready"))
        val process = try {
            newProcessCompat(arrayOf("sh", "-c", cmd))
        } catch (t: Throwable) {
            val cause = if (t is InvocationTargetException) (t.cause ?: t) else t
            return@withContext Result.failure(cause)
        }
        try {
            runProcess(process)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(t)
        } finally {
            runCatching {
                process.destroy()
            }
        }
    }

    private suspend fun runProcess(process: ShizukuRemoteProcess): Result<String> = coroutineScope {
        val stdoutJob = async(Dispatchers.IO) { process.inputStream.bufferedReader().use { it.readText() } }
        val stderrJob = async(Dispatchers.IO) { process.errorStream.bufferedReader().use { it.readText() } }
        val finished = withContext(Dispatchers.IO) {
            process.waitForTimeout(EXEC_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        }
        if (!finished) {
            process.destroy()
            stdoutJob.cancel()
            stderrJob.cancel()
            return@coroutineScope Result.failure(TimeoutException("Lệnh vượt quá ${EXEC_TIMEOUT_MS}ms"))
        }
        val stdout = stdoutJob.await().trim()
        val stderr = stderrJob.await().trim()
        val exit = process.exitValue()
        if (exit == 0) Result.success(stdout)
        else Result.failure(RuntimeException("Exit $exit: ${stderr.ifBlank { stdout }}"))
    }

    /** Shizuku.newProcess là private trong 13.1.5 nên gọi qua reflection. */
    private fun newProcessCompat(cmd: Array<String>): ShizukuRemoteProcess {
        if (!isAvailable()) {
            throw IllegalStateException("Shizuku binder không khả dụng")
        }
        val m = try {
            Shizuku::class.java.getDeclaredMethod(
                "newProcess",
                Array<String>::class.java,
                Array<String>::class.java,
                String::class.java
            ).apply { isAccessible = true }
        } catch (t: Throwable) {
            throw IllegalStateException("Không tìm thấy Shizuku.newProcess (API Shizuku không tương thích)", t)
        }
        return try {
            (m.invoke(null, cmd, null, null) as? ShizukuRemoteProcess)
                ?: throw IllegalStateException("Shizuku.newProcess trả về null")
        } catch (t: InvocationTargetException) {
            val cause = t.cause ?: t
            throw IllegalStateException("Shizuku.newProcess thất bại: ${cause.message ?: cause.javaClass.simpleName}", cause)
        } catch (t: IllegalStateException) {
            throw t
        } catch (t: Throwable) {
            throw IllegalStateException("Không thể gọi Shizuku.newProcess: ${t.message ?: t.javaClass.simpleName}", t)
        }
    }

    /** true chỉ khi package hợp lệ, không nằm trong whitelist bảo vệ và không phải app nhạy cảm. */
    fun isSafe(pkg: String): Boolean {
        if (!PKG_REGEX.matches(pkg)) return false
        val lower = pkg.lowercase()
        if (PROTECTED_PACKAGES.any { it.equals(pkg, ignoreCase = true) }) return false
        // Chặn cả package con của các package bảo vệ (ví dụ com.miui.home.xxx)
        if (PROTECTED_PACKAGES.any { lower.startsWith("${it.lowercase()}.") }) return false
        if (SENSITIVE_PACKAGES.any { lower == it || lower.startsWith("$it.") }) return false
        if (SENSITIVE_KEYWORDS.any { lower.contains(it) }) return false
        val segments = lower.split('.')
        if (segments.any { it in SENSITIVE_SEGMENTS }) return false
        return true
    }

    /** Chặn thêm các service hệ thống bền vững (`FLAG_PERSISTENT`), nhưng giữ app cài sẵn thông thường (YouTube, Chrome...) để siết RAM. */
    fun isSafeWithFlags(pkg: String, appFlags: Int): Boolean =
        isSafe(pkg) && (appFlags and ApplicationInfo.FLAG_PERSISTENT) == 0

    /** Tìm package đang giữ vai trò Launcher mặc định (`CATEGORY_HOME`). */
    fun resolveHomeLauncherPackage(packageManager: PackageManager?): String? {
        if (packageManager == null) return null
        return runCatching {
            val homeIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
            @Suppress("DEPRECATION")
            val resolved = packageManager.resolveActivity(homeIntent, PackageManager.MATCH_DEFAULT_ONLY)
            resolved?.activityInfo?.packageName?.takeIf { PKG_REGEX.matches(it) && it != "android" }
        }.getOrNull()
    }

    /** Kiểm tra đồng bộ cả chính sách tên/package, launcher HOME và metadata thực tế từ PackageManager. */
    fun isSafeToRestrict(pkg: String, packageManager: PackageManager?): Boolean {
        if (!isSafe(pkg)) return false
        if (packageManager == null) return true
        val homePkg = resolveHomeLauncherPackage(packageManager)
        if (homePkg != null && (pkg.equals(homePkg, ignoreCase = true) || pkg.lowercase().startsWith("${homePkg.lowercase()}."))) {
            return false
        }
        return try {
            val info = packageManager.getApplicationInfo(pkg, 0)
            isSafeWithFlags(pkg, info.flags)
        } catch (_: PackageManager.NameNotFoundException) {
            true
        } catch (_: Throwable) {
            // Lỗi bất thường từ PackageManager -> không siết mù khi không xác minh được metadata.
            false
        }
    }

    /** Dựng lệnh downscale theo SDK. ratio: "disable" hoặc số trong (0.1..1.0]. */
    fun buildDowngradeCommand(pkg: String, ratio: String, sdkInt: Int): String? {
        if (!PKG_REGEX.matches(pkg)) return null
        if (ratio != "disable" && !RATIO_REGEX.matches(ratio)) return null
        return if (sdkInt >= SDK_TIRAMISU) {
            if (ratio == "disable") "device_config delete game_overlay $pkg; cmd game reset $pkg"
            else "device_config put game_overlay $pkg mode=2,downscaleFactor=$ratio && cmd game mode performance $pkg"
        } else if (sdkInt >= SDK_S) {
            "cmd game downscale $ratio $pkg"
        } else {
            null
        }
    }

    suspend fun downscale(pkg: String, ratio: String, sdkInt: Int): Result<String> {
        if (!isSafe(pkg)) return Result.failure(SecurityException("Blocked: $pkg không an toàn để siết"))
        val cmd = buildDowngradeCommand(pkg, ratio, sdkInt)
            ?: return Result.failure(IllegalArgumentException("Tham số không hợp lệ hoặc SDK không hỗ trợ"))
        return exec(cmd)
    }

    /** Dựng lệnh kết hợp downscale + trần FPS cho Android 13+ (`game_overlay`) để không ghi đè lẫn nhau. */
    fun buildGameOverlayCommand(pkg: String, ratio: String?, fps: Int?, sdkInt: Int): String? {
        if (sdkInt < SDK_TIRAMISU) return null
        if (!PKG_REGEX.matches(pkg)) return null
        val effRatio = ratio?.trim()?.takeIf { it.isNotEmpty() && it != "disable" }
        if (effRatio != null && !RATIO_REGEX.matches(effRatio)) return null
        if (fps != null && fps !in 30..240) return null
        if (effRatio == null && fps == null) {
            return "device_config delete game_overlay $pkg; cmd game reset $pkg"
        }
        val attrs = buildList {
            add("mode=2")
            if (effRatio != null) add("downscaleFactor=$effRatio")
            if (fps != null) add("fps=$fps")
        }.joinToString(",")
        return "device_config put game_overlay $pkg $attrs && cmd game mode performance $pkg"
    }

    suspend fun applyGameOverlay(pkg: String, ratio: String?, fps: Int?, sdkInt: Int): Result<String> {
        if (!isSafe(pkg)) return Result.failure(SecurityException("Blocked: $pkg không an toàn để chỉnh game_overlay"))
        val cmd = buildGameOverlayCommand(pkg, ratio, fps, sdkInt)
            ?: return Result.failure(IllegalArgumentException("Tham số game_overlay không hợp lệ hoặc SDK < 33"))
        return exec(cmd).mapCatching { checkNoErrorOutput(it) }
    }

    /** Dựng lệnh `cmd game set` (Android 14–17) làm backend ưu tiên khi thiết bị hỗ trợ. */
    fun buildCmdGameSetCommand(pkg: String, ratio: String?, fps: Int?, sdkInt: Int): String? {
        if (sdkInt < SDK_UPSIDE_DOWN_CAKE) return null
        if (!PKG_REGEX.matches(pkg)) return null
        val effRatio = ratio?.trim()?.takeIf { it.isNotEmpty() && it != "disable" }
        if (effRatio != null && !RATIO_REGEX.matches(effRatio)) return null
        if (fps != null && fps !in 30..240) return null
        if (effRatio == null && fps == null) {
            return "cmd game reset $pkg"
        }
        return buildString {
            append("cmd game set --mode performance")
            if (effRatio != null) append(" --downscale $effRatio")
            if (fps != null) append(" --fps $fps")
            append(" $pkg")
        }
    }

    suspend fun probeCmdGameSetSupport(sdkInt: Int): Boolean {
        if (sdkInt < SDK_UPSIDE_DOWN_CAKE) return false
        val out = exec("cmd game --help").getOrNull() ?: return false
        return DeviceCapabilities.detectCmdGameSetSupport(out)
    }

    suspend fun applyCmdGameSet(pkg: String, ratio: String?, fps: Int?, sdkInt: Int): Result<String> {
        if (!isSafe(pkg)) return Result.failure(SecurityException("Blocked: $pkg không an toàn để chỉnh cmd game set"))
        val cmd = buildCmdGameSetCommand(pkg, ratio, fps, sdkInt)
            ?: return Result.failure(IllegalArgumentException("Tham số cmd game set không hợp lệ hoặc SDK < 34"))
        return exec(cmd).mapCatching { checkNoErrorOutput(it) }
    }

    suspend fun restrictBackground(pkg: String, forceStop: Boolean = false): Result<String> {
        if (!isSafe(pkg)) return Result.failure(SecurityException("Blocked: $pkg không an toàn để siết"))
        val cmd = if (forceStop) {
            // Không dùng && sau set-standby-bucket để lỗi standby trên MIUI không chặn `am force-stop`.
            "appops set $pkg RUN_ANY_IN_BACKGROUND ignore; rc1=\$?; am set-standby-bucket $pkg rare; am force-stop $pkg; rc3=\$?; [ \$rc1 -eq 0 ] && [ \$rc3 -eq 0 ]"
        } else {
            "appops set $pkg RUN_ANY_IN_BACKGROUND ignore && am set-standby-bucket $pkg rare"
        }
        return exec(cmd)
    }

    suspend fun forceStop(pkg: String): Result<String> {
        if (!isSafe(pkg)) return Result.failure(SecurityException("Blocked: $pkg không an toàn để đóng"))
        return exec("am force-stop $pkg")
    }

    /** Dựng lệnh giải phóng RAM nền nhẹ (am kill + send-trim-memory) cho app trong whitelist. */
    fun buildTrimRamCommand(pkg: String): String? {
        if (!isSafe(pkg)) return null
        return "am kill $pkg && (am send-trim-memory $pkg COMPLETE 2>/dev/null || true)"
    }

    suspend fun trimBackgroundRam(pkg: String): Result<String> {
        if (!isSafe(pkg)) return Result.failure(SecurityException("Blocked: $pkg không an toàn để giải phóng RAM"))
        val cmd = buildTrimRamCommand(pkg)
            ?: return Result.failure(IllegalArgumentException("Package không hợp lệ: $pkg"))
        return exec(cmd)
    }

    /** Lọc danh sách package đang ở trạng thái cached (CEM/CAC) từ `dumpsys activity lru`. */
    fun parseCachedTrimPackages(lruOutput: String): List<String> =
        lruOutput.lineSequence()
            .mapNotNull { line -> CACHED_LRU_LINE_REGEX.find(line)?.groupValues?.getOrNull(1) }
            .filter { PKG_REGEX.matches(it) }
            .distinct()
            .toList()

    /**
     * Chỉ cho phép tự động dọn `am kill` các app nền ở trạng thái cached không phải chat/VPN/hệ thống/game.
     * App ngân hàng, launcher, dịch vụ bền vững và app đang chạy vẫn được bảo vệ tuyệt đối.
     */
    fun isSafeForAutoCachedTrim(
        pkg: String,
        packageManager: PackageManager?,
        excludedPackages: Set<String> = emptySet()
    ): Boolean {
        if (excludedPackages.any { it.equals(pkg, ignoreCase = true) }) return false
        if (!isSafeToRestrict(pkg, packageManager)) return false
        val lower = pkg.lowercase()
        if (AUTO_TRIM_PROTECTED_PREFIXES.any { lower.startsWith(it) || lower == it.removeSuffix(".") }) return false
        if (AUTO_TRIM_PROTECTED_KEYWORDS.any { lower.contains(it) }) return false
        return true
    }

    fun buildBatchCachedTrimCommand(packages: List<String>, includeCacheTrim: Boolean = true): String? {
        val safePkgs = packages.filter { PKG_REGEX.matches(it) && isSafe(it) }.distinct().take(15)
        if (safePkgs.isEmpty() && !includeCacheTrim) return null
        val cmds = buildList {
            safePkgs.forEach { add("(am kill $it 2>/dev/null || true)") }
            if (includeCacheTrim) add("(pm trim-caches 512M 2>/dev/null || true)")
        }
        return cmds.joinToString("; ")
    }

    suspend fun queryCachedPackages(): Result<List<String>> =
        exec("dumpsys activity lru").map { parseCachedTrimPackages(it) }

    suspend fun trimSafeCachedMemory(packages: List<String>, includeCacheTrim: Boolean = true): Result<String> {
        val cmd = buildBatchCachedTrimCommand(packages, includeCacheTrim)
            ?: return Result.success("OK")
        return exec(cmd)
    }

    /** Phân tích `ps -A -o RSS,ARGS` và gộp RAM (MB) theo package gốc để gợi ý app ngốn RAM trong UI. */
    fun parseTopRamPackages(psOutput: String, minMb: Int = 40): List<Pair<String, Int>> {
        val kbByPkg = mutableMapOf<String, Long>()
        for (line in psOutput.lineSequence()) {
            val match = PS_RSS_LINE_REGEX.matchEntire(line) ?: continue
            val rssKb = match.groupValues[1].toLongOrNull() ?: continue
            val pkg = match.groupValues[2]
            if (!PKG_REGEX.matches(pkg)) continue
            kbByPkg[pkg] = (kbByPkg[pkg] ?: 0L) + rssKb
        }
        return kbByPkg.entries
            .map { (pkg, kb) -> pkg to (kb / 1024L).toInt() }
            .filter { (_, mb) -> mb >= minMb }
            .sortedByDescending { it.second }
    }

    suspend fun queryTopRamPackages(minMb: Int = 40): Result<List<Pair<String, Int>>> =
        exec("ps -A -o RSS,ARGS").map { parseTopRamPackages(it, minMb) }

    /** Dựng lệnh Game Mode chuẩn Android 12+ (`cmd game mode`). */
    fun buildGameModeCommand(pkg: String, mode: String, sdkInt: Int): String? {
        if (sdkInt < SDK_S) return null
        if (!PKG_REGEX.matches(pkg)) return null
        if (mode !in VALID_GAME_MODES) return null
        return "cmd game mode $mode $pkg"
    }

    suspend fun setGameMode(pkg: String, mode: String, sdkInt: Int): Result<String> {
        if (!isSafe(pkg)) return Result.failure(SecurityException("Blocked: $pkg không an toàn để đổi Game Mode"))
        val cmd = buildGameModeCommand(pkg, mode, sdkInt)
            ?: return Result.failure(IllegalArgumentException("Tham số Game Mode không hợp lệ hoặc SDK < 31"))
        return exec(cmd).mapCatching { checkNoErrorOutput(it) }
    }

    suspend fun restoreBackground(pkg: String): Result<String> {
        if (!PKG_REGEX.matches(pkg)) return Result.failure(IllegalArgumentException("Package không hợp lệ"))
        return exec("appops set $pkg RUN_ANY_IN_BACKGROUND allow && am set-standby-bucket $pkg active")
            .mapCatching { out -> checkNoErrorOutput(out) }
    }

    /** Một số lệnh MIUI/cmd in lỗi ra stdout nhưng vẫn exit 0; coi đó là thất bại. */
    private fun checkNoErrorOutput(out: String): String {
        val err = out.lineSequence().firstOrNull { line ->
            val l = line.lowercase()
            l.contains("error") || l.contains("exception") || l.contains("unknown") || l.contains("denied")
        }
        if (err != null) throw RuntimeException("Lệnh báo lỗi: ${err.trim()}")
        return out
    }

    /** Biên dịch profile nhẹ: chỉ speed-profile, không bao giờ dùng everything/speed -a. */
    suspend fun compileSpeedProfile(pkg: String): Result<String> {
        if (!isSafe(pkg)) return Result.failure(SecurityException("Blocked: $pkg không an toàn để siết"))
        return exec("cmd package compile -m speed-profile -f $pkg")
    }

    /** Kiểm tra nhanh app có đang chạy tiến trình (có PID) hay không để tránh áp downscale/relaunch làm reset game. */
    suspend fun isPackageRunning(pkg: String): Boolean {
        if (!PKG_REGEX.matches(pkg)) return false
        val out = exec("pidof $pkg").getOrNull()?.trim().orEmpty()
        return out.isNotEmpty() && out.split(Regex("\\s+")).any { it.toIntOrNull() != null }
    }

    /** Dựng lệnh mở ứng dụng qua shell (fallback khi Activity không ở foreground). */
    fun buildLaunchCommand(pkg: String, component: String? = null): String? {
        if (!PKG_REGEX.matches(pkg)) return null
        if (component != null) {
            if (!COMPONENT_REGEX.matches(component)) return null
            if (component.substringBefore('/') != pkg) return null
            // Quote dấu nháy đơn để `sh -c` không bung ký tự `$` trong tên class lồng nhau.
            return "am start -n '$component'"
        }
        return "monkey -p $pkg -c android.intent.category.LAUNCHER 1"
    }

    suspend fun launchApp(pkg: String, component: String? = null): Result<String> {
        val cmd = buildLaunchCommand(pkg, component)
            ?: return Result.failure(IllegalArgumentException("Package hoặc component không hợp lệ"))
        return exec(cmd).mapCatching { out ->
            if (out.contains("No activities found to run", ignoreCase = true)) {
                throw RuntimeException("Không tìm thấy activity để mở $pkg")
            }
            checkNoErrorOutput(out)
        }
    }

    // ---- DND (zen_mode) ----

    /** Chấp nhận 0..3 để khôi phục chính xác chế độ DND gốc; khi vào Gaming luôn dùng 1 (priority). */
    fun isValidZenMode(mode: Int): Boolean = mode in 0..3

    /** Parse output của `settings get global zen_mode`; null nếu không hợp lệ (vd "null"). */
    fun parseZenMode(output: String): Int? {
        val v = output.trim().lines().firstOrNull()?.trim()?.toIntOrNull() ?: return null
        return if (v in 0..3) v else null
    }

    suspend fun readZenMode(): Result<Int> = exec("settings get global zen_mode").mapCatching { out ->
        parseZenMode(out) ?: throw IllegalStateException("Không parse được zen_mode: '$out'")
    }

    /**
     * Dựng lệnh `cmd notification set_dnd`.
     * Vào Gaming luôn dùng `priority` (1) để không tắt tiếng game; khôi phục hỗ trợ đủ `off`/`priority`/`none`/`alarms`.
     */
    fun buildZenModeCommand(mode: Int): String? = when (mode) {
        0 -> "cmd notification set_dnd off"
        1 -> "cmd notification set_dnd priority"
        2 -> "cmd notification set_dnd none"
        3 -> "cmd notification set_dnd alarms"
        else -> null
    }

    /** Ưu tiên `cmd notification set_dnd` (priority/off), fallback `settings put global zen_mode`. */
    suspend fun setZenMode(mode: Int): Result<String> {
        val cmd = buildZenModeCommand(mode)
            ?: return Result.failure(IllegalArgumentException("zen mode không hợp lệ: $mode"))
        val primary = exec(cmd)
            .mapCatching { checkNoErrorOutput(it) }
        if (primary.isSuccess) return primary
        val fallback = exec("settings put global zen_mode $mode")
            .mapCatching { checkNoErrorOutput(it) }
        return if (fallback.isSuccess) fallback
        else Result.failure(RuntimeException(
            "set_dnd lỗi: ${primary.exceptionOrNull()?.message}; fallback lỗi: ${fallback.exceptionOrNull()?.message}"
        ))
    }

    // ---- Heads-up (thông báo nổi pop-up trên màn hình game) ----

    /** Parse output `settings get global heads_up_notifications_enabled`; "null"/rỗng trên Android mặc định là 1 (bật). */
    fun parseHeadsUpEnabled(output: String): Int? {
        val raw = output.trim().lines().firstOrNull()?.trim().orEmpty()
        if (raw.isEmpty() || raw.equals("null", ignoreCase = true)) return 1
        val v = raw.toIntOrNull() ?: return null
        return if (v == 0 || v == 1) v else null
    }

    fun buildHeadsUpCommand(enabled: Boolean): String =
        "settings put global heads_up_notifications_enabled ${if (enabled) 1 else 0}"

    suspend fun readHeadsUpEnabled(): Result<Int> =
        exec("settings get global heads_up_notifications_enabled").mapCatching { out ->
            parseHeadsUpEnabled(out) ?: throw IllegalStateException("Không parse được heads_up_notifications_enabled: '$out'")
        }

    suspend fun setHeadsUpEnabled(enabled: Boolean): Result<String> =
        exec(buildHeadsUpCommand(enabled)).mapCatching { checkNoErrorOutput(it) }

    // ---- Wi-Fi / BLE background scan (giảm spike ping) ----

    fun parseBinarySetting(output: String): Int? {
        val raw = output.trim().lines().firstOrNull()?.trim().orEmpty()
        if (raw.isEmpty() || raw.equals("null", ignoreCase = true)) return null
        val v = raw.toIntOrNull() ?: return null
        return if (v == 0 || v == 1) v else null
    }

    fun buildGlobalBinarySettingCommand(key: String, enabled: Boolean): String? {
        if (key !in VALID_BINARY_GLOBAL_KEYS) return null
        return "settings put global $key ${if (enabled) 1 else 0}"
    }

    suspend fun readWifiScanAlwaysEnabled(): Result<Int?> =
        exec("settings get global wifi_scan_always_enabled").map { parseBinarySetting(it) }

    suspend fun setWifiScanAlwaysEnabled(enabled: Boolean): Result<String> {
        val cmd = buildGlobalBinarySettingCommand("wifi_scan_always_enabled", enabled)
            ?: return Result.failure(IllegalArgumentException("Key không hợp lệ"))
        return exec(cmd).mapCatching { checkNoErrorOutput(it) }
    }

    suspend fun readBleScanAlwaysEnabled(): Result<Int?> =
        exec("settings get global ble_scan_always_enabled").map { parseBinarySetting(it) }

    suspend fun setBleScanAlwaysEnabled(enabled: Boolean): Result<String> {
        val cmd = buildGlobalBinarySettingCommand("ble_scan_always_enabled", enabled)
            ?: return Result.failure(IllegalArgumentException("Key không hợp lệ"))
        return exec(cmd).mapCatching { checkNoErrorOutput(it) }
    }

    // ---- Refresh rate lock (min_refresh_rate / peak_refresh_rate) ----

    /**
     * Trả "" nếu key chưa được đặt ("null"/rỗng), trả số hợp lệ nếu có, và trả null nếu output bất thường
     * (tránh hiểu nhầm output lỗi thành key chưa tồn tại rồi settings delete khi rollback).
     */
    fun parseRefreshRateSetting(output: String): String? {
        val raw = output.trim().lines().firstOrNull()?.trim().orEmpty()
        if (raw.isEmpty() || raw.equals("null", ignoreCase = true)) return ""
        return if (REFRESH_RATE_VALUE_REGEX.matches(raw)) raw else null
    }

    fun buildSetRefreshRateCommand(key: String, hz: Int): String? {
        if (key !in VALID_REFRESH_RATE_KEYS) return null
        if (hz !in 30..240) return null
        return "settings put system $key $hz"
    }

    fun buildRestoreRefreshRateCommand(key: String, originalValue: String): String? {
        if (key !in VALID_REFRESH_RATE_KEYS) return null
        if (originalValue.isEmpty()) return "settings delete system $key"
        return if (REFRESH_RATE_VALUE_REGEX.matches(originalValue)) {
            "settings put system $key $originalValue"
        } else {
            null
        }
    }

    suspend fun readRefreshRateSetting(key: String): Result<String> {
        if (key !in VALID_REFRESH_RATE_KEYS) {
            return Result.failure(IllegalArgumentException("Key tần số quét không hợp lệ: $key"))
        }
        return exec("settings get system $key").mapCatching { out ->
            parseRefreshRateSetting(out)
                ?: throw IllegalStateException("Output $key không hợp lệ: '$out'")
        }
    }

    suspend fun setRefreshRate(hz: Int, includeUserRefreshRate: Boolean = false): Result<String> {
        val minCmd = buildSetRefreshRateCommand("min_refresh_rate", hz)
            ?: return Result.failure(IllegalArgumentException("Tần số quét không hợp lệ: $hz"))
        val peakCmd = buildSetRefreshRateCommand("peak_refresh_rate", hz)
            ?: return Result.failure(IllegalArgumentException("Tần số quét không hợp lệ: $hz"))
        val cmds = buildList {
            add(minCmd)
            add(peakCmd)
            if (includeUserRefreshRate) {
                buildSetRefreshRateCommand("user_refresh_rate", hz)?.let { add(it) }
            }
        }
        return exec(cmds.joinToString(" && ")).mapCatching { checkNoErrorOutput(it) }
    }

    suspend fun restoreRefreshRate(origMin: String?, origPeak: String?, origUser: String? = null): Result<String> {
        val cmds = buildList {
            if (origMin != null) {
                buildRestoreRefreshRateCommand("min_refresh_rate", origMin)?.let { add(it) }
                    ?: return Result.failure(IllegalArgumentException("Giá trị min_refresh_rate gốc không hợp lệ: $origMin"))
            }
            if (origPeak != null) {
                buildRestoreRefreshRateCommand("peak_refresh_rate", origPeak)?.let { add(it) }
                    ?: return Result.failure(IllegalArgumentException("Giá trị peak_refresh_rate gốc không hợp lệ: $origPeak"))
            }
            if (origUser != null) {
                buildRestoreRefreshRateCommand("user_refresh_rate", origUser)?.let { add(it) }
                    ?: return Result.failure(IllegalArgumentException("Giá trị user_refresh_rate gốc không hợp lệ: $origUser"))
            }
        }
        if (cmds.isEmpty()) return Result.success("OK")
        return exec(cmds.joinToString(" && ")).mapCatching { checkNoErrorOutput(it) }
    }

    // ---- MIUI / HyperOS Performance Mode (POWER_PERFORMANCE_MODE_OPEN / speed_mode) ----

    fun parseSystemBinarySetting(output: String): String? {
        val raw = output.trim().lines().firstOrNull()?.trim().orEmpty()
        if (raw.isEmpty() || raw.equals("null", ignoreCase = true)) return ""
        return if (BINARY_SETTING_REGEX.matches(raw)) raw else null
    }

    fun buildRestoreSystemBinaryCommand(key: String, originalValue: String): String? {
        if (key !in VALID_MIUI_PERF_KEYS) return null
        if (originalValue.isEmpty()) return "settings delete system $key"
        return if (BINARY_SETTING_REGEX.matches(originalValue)) {
            "settings put system $key $originalValue"
        } else {
            null
        }
    }

    suspend fun readMiuiPerfSetting(key: String): Result<String> {
        if (key !in VALID_MIUI_PERF_KEYS) {
            return Result.failure(IllegalArgumentException("Key hiệu suất MIUI không hợp lệ: $key"))
        }
        return exec("settings get system $key").mapCatching { out ->
            parseSystemBinarySetting(out)
                ?: throw IllegalStateException("Output $key không hợp lệ: '$out'")
        }
    }

    suspend fun setMiuiPerformanceMode(enabled: Boolean): Result<String> {
        val balanced = if (enabled) 0 else 1
        val perf = if (enabled) 1 else 0
        return exec(
            "settings put system POWER_BALANCED_MODE_OPEN $balanced && " +
                "settings put system POWER_PERFORMANCE_MODE_OPEN $perf && " +
                "settings put system speed_mode $perf"
        ).mapCatching { checkNoErrorOutput(it) }
    }

    fun buildRestoreMiuiPerformanceCommand(
        origPowerBalanced: String?,
        origPowerPerf: String?,
        origSpeed: String?
    ): Result<String?> {
        val cmds = buildList {
            // Tắt cờ hiệu suất TRƯỚC rồi mới bật lại Balanced; trên MIUI `delete` đôi khi không kích hoạt ContentObserver tắt tile.
            if (origPowerPerf != null) {
                val targetPerf = origPowerPerf.ifEmpty { "0" }
                buildRestoreSystemBinaryCommand("POWER_PERFORMANCE_MODE_OPEN", targetPerf)?.let { add(it) }
                    ?: return Result.failure(IllegalArgumentException("Giá trị POWER_PERFORMANCE_MODE_OPEN gốc không hợp lệ: $origPowerPerf"))
            }
            if (origSpeed != null) {
                val targetSpeed = origSpeed.ifEmpty { "0" }
                buildRestoreSystemBinaryCommand("speed_mode", targetSpeed)?.let { add(it) }
                    ?: return Result.failure(IllegalArgumentException("Giá trị speed_mode gốc không hợp lệ: $origSpeed"))
            }
            if (origPowerBalanced != null) {
                val targetBalanced = origPowerBalanced.ifEmpty { "1" }
                buildRestoreSystemBinaryCommand("POWER_BALANCED_MODE_OPEN", targetBalanced)?.let { add(it) }
                    ?: return Result.failure(IllegalArgumentException("Giá trị POWER_BALANCED_MODE_OPEN gốc không hợp lệ: $origPowerBalanced"))
            }
        }
        return Result.success(cmds.takeIf { it.isNotEmpty() }?.joinToString(" && "))
    }

    suspend fun restoreMiuiPerformanceMode(
        origPowerBalanced: String?,
        origPowerPerf: String?,
        origSpeed: String?
    ): Result<String> {
        val cmd = buildRestoreMiuiPerformanceCommand(origPowerBalanced, origPowerPerf, origSpeed)
            .getOrElse { return Result.failure(it) }
            ?: return Result.success("OK")
        return exec(cmd).mapCatching { checkNoErrorOutput(it) }
    }

    // ---- UI Blurs & Animation Scales ----

    fun parseUiEffectSetting(output: String): String? {
        val raw = output.trim().lines().firstOrNull()?.trim().orEmpty()
        if (raw.isEmpty() || raw.equals("null", ignoreCase = true)) return ""
        return if (UI_EFFECT_VALUE_REGEX.matches(raw)) raw else null
    }

    fun buildRestoreUiEffectCommand(key: String, originalValue: String): String? {
        if (key !in VALID_UI_EFFECT_KEYS) return null
        if (originalValue.isEmpty()) return "settings delete global $key"
        return if (UI_EFFECT_VALUE_REGEX.matches(originalValue)) {
            "settings put global $key $originalValue"
        } else {
            null
        }
    }

    suspend fun readUiEffectSetting(key: String): Result<String> {
        if (key !in VALID_UI_EFFECT_KEYS) {
            return Result.failure(IllegalArgumentException("Key hiệu ứng UI không hợp lệ: $key"))
        }
        return exec("settings get global $key").mapCatching { out ->
            parseUiEffectSetting(out)
                ?: throw IllegalStateException("Output $key không hợp lệ: '$out'")
        }
    }

    suspend fun applyReducedUiEffects(): Result<String> = exec(
        "settings put global disable_window_blurs 1 && " +
            "settings put global window_animation_scale 0 && " +
            "settings put global transition_animation_scale 0 && " +
            "settings put global animator_duration_scale 0"
    ).mapCatching { checkNoErrorOutput(it) }

    suspend fun restoreUiEffects(
        origBlur: String?,
        origWindowAnim: String?,
        origTransitionAnim: String?,
        origAnimator: String?
    ): Result<String> {
        val pairs = listOf(
            "disable_window_blurs" to origBlur,
            "window_animation_scale" to origWindowAnim,
            "transition_animation_scale" to origTransitionAnim,
            "animator_duration_scale" to origAnimator
        )
        val cmds = buildList {
            for ((key, orig) in pairs) {
                if (orig != null) {
                    buildRestoreUiEffectCommand(key, orig)?.let { add(it) }
                        ?: return Result.failure(IllegalArgumentException("Giá trị $key gốc không hợp lệ: $orig"))
                }
            }
        }
        if (cmds.isEmpty()) return Result.success("OK")
        return exec(cmds.joinToString(" && ")).mapCatching { checkNoErrorOutput(it) }
    }

    // ---- Downscale state ----

    /**
     * Phân tích output `dumpsys game` / `cmd game mode` cho pkg.
     * Trả "APPLIED:<ratio>", "NOT_APPLIED" hoặc "UNKNOWN" (không giả định thành công).
     */
    fun parseDownscaleState(output: String, pkg: String): String {
        if (!PKG_REGEX.matches(pkg)) return "UNKNOWN"
        val lines = output.lines()
        // Khớp chính xác pkg (không nhận package cùng tiền tố như pkg.max), thử mọi block chứa pkg.
        val pkgRe = Regex("(?<![A-Za-z0-9_.])" + Regex.escape(pkg) + "(?![A-Za-z0-9_.])")
        val scaleRe = Regex("(?i)(?:scaling|downscale(?:factor)?)\\s*[:=]\\s*([0-9]*\\.?[0-9]+)")
        val disabledRe = Regex("(?i)(?:downscale(?:factor)?\\s*[:=]\\s*disabled?|disable)")
        var sawDisable = false
        var sawPkg = false
        for ((idx, line) in lines.withIndex()) {
            if (!pkgRe.containsMatchIn(line)) continue
            sawPkg = true
            val block = mutableListOf(line)
            for (next in lines.drop(idx + 1).take(15)) {
                // Dừng khi gặp block package khác.
                if (Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+){2,}").containsMatchIn(next) && !pkgRe.containsMatchIn(next)) break
                block.add(next)
            }
            val window = block.joinToString("\n")
            val m = scaleRe.find(window)
            if (m == null) {
                if (disabledRe.containsMatchIn(window)) sawDisable = true
                continue
            }
            val ratio = m.groupValues[1].toFloatOrNull() ?: continue
            return if (ratio > 0f && ratio < 1f) "APPLIED:${m.groupValues[1]}" else "NOT_APPLIED"
        }
        if (!sawPkg) return "UNKNOWN"
        return if (sawDisable) "NOT_APPLIED" else "UNKNOWN"
    }

    /**
     * Phân tích output `dumpsys platform_compat` trên Android 12 (MIUI 14 hay trả `dumpsys game` rỗng).
     * Kiểm tra đồng thời cờ tổng `DOWNSCALED` và cờ tỉ lệ `DOWNSCALE_<xx>` trong `packageOverrides={...}`.
     */
    fun parsePlatformCompatDownscaleState(output: String, pkg: String): String {
        if (!PKG_REGEX.matches(pkg)) return "UNKNOWN"
        val blocks = output.split("ChangeId(").drop(1)
        if (blocks.isEmpty()) return "UNKNOWN"

        val pkgOverrideRe = Regex("(?<![A-Za-z0-9_.])" + Regex.escape(pkg) + "\\s*=\\s*(true|false)(?![A-Za-z0-9_])")
        val nameRe = Regex("name=([A-Z0-9_]+)\\s*;")
        val overridesRe = Regex("packageOverrides=\\{([^}]*)\\}")

        var sawDownscaledChange = false
        var downscaledOverride: Boolean? = null
        var activeRatioPercent: Int? = null

        for (block in blocks) {
            val name = nameRe.find(block)?.groupValues?.get(1) ?: continue
            val overrides = overridesRe.find(block)?.groupValues?.get(1) ?: continue
            val pkgMatch = pkgOverrideRe.find(overrides)?.groupValues?.get(1)?.equals("true", ignoreCase = true)

            if (name == "DOWNSCALED") {
                sawDownscaledChange = true
                downscaledOverride = pkgMatch
            } else if (name.startsWith("DOWNSCALE_") && pkgMatch == true) {
                val pct = name.removePrefix("DOWNSCALE_").toIntOrNull()
                if (pct != null && pct in 10..99) {
                    activeRatioPercent = pct
                }
            }
        }

        if (!sawDownscaledChange) return "UNKNOWN"
        if (downscaledOverride != true) return "NOT_APPLIED"
        val pct = activeRatioPercent ?: return "APPLIED"
        val ratioStr = if (pct % 10 == 0) "0.${pct / 10}" else "0.%02d".format(pct)
        return "APPLIED:$ratioStr"
    }

    suspend fun readDownscaleState(pkg: String): Result<String> {
        if (!PKG_REGEX.matches(pkg)) return Result.failure(IllegalArgumentException("Package không hợp lệ"))
        val dump = exec("dumpsys game")
        val fromDump = dump.getOrNull()?.let { parseDownscaleState(it, pkg) }
        if (fromDump != null && fromDump != "UNKNOWN") return Result.success(fromDump)

        // MIUI 14 / Android 12 thường trả `dumpsys game` rỗng -> đọc trực tiếp `dumpsys platform_compat`.
        val compatDump = exec("dumpsys platform_compat")
        val fromCompat = compatDump.getOrNull()?.let { parsePlatformCompatDownscaleState(it, pkg) }
        if (fromCompat != null) return Result.success(fromCompat)

        if (fromDump != null) return Result.success(fromDump)
        return Result.failure(
            compatDump.exceptionOrNull()
                ?: dump.exceptionOrNull()
                ?: IllegalStateException("Không đọc được trạng thái downscale")
        )
    }
}
