package com.optimizer.gameboost.monitor

import android.app.AppOpsManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Build
import android.os.IBinder
import android.os.Process
import com.optimizer.gameboost.GameBoostApp
import com.optimizer.gameboost.R
import com.optimizer.gameboost.data.ProfileRepositoryImpl
import com.optimizer.gameboost.data.SettingsStore
import com.optimizer.gameboost.engine.ProfileEngineImpl
import com.optimizer.gameboost.engine.SnapshotStore as EngineSnapshotStore
import com.optimizer.gameboost.shizuku.ShizukuShell
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Foreground service theo dõi game qua UsageStatsManager (poll mỗi 2.5s).
 * Khi mở game trong danh sách -> áp Gaming Profile qua ProfileEngineImpl (có Snapshot + isSafe).
 * Khi rời game (chỉ với phiên tự kích hoạt) -> rollbackAll.
 * Danh sách app bị siết lấy từ ProfileRepository.restrictList() (cấu hình người dùng).
 */
class GameMonitorService : Service() {

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val tracker = GameSessionTracker()
    private var hasCompletedInitialPoll = false
    private var pollJob: Job? = null
    private var foregroundStarted = false
    private val trimBusy = AtomicBoolean(false)
    private lateinit var settings: SettingsStore
    private lateinit var engine: ProfileEngineImpl

    companion object {
        private const val CHANNEL_ID = GameBoostApp.MONITOR_CHANNEL_ID
        private const val NOTIF_ID = 1
        private const val POLL_MS = 4000L
        private const val ROLLBACK_TIMEOUT_MS = 30_000L
        const val ACTION_STOP = "com.optimizer.gameboost.monitor.ACTION_STOP"
        const val ACTION_TRIM_RAM = "com.optimizer.gameboost.monitor.ACTION_TRIM_RAM"

        @Volatile
        private var isRunning = false

        @Volatile
        private var startPending = false

        fun hasUsageAccess(context: Context): Boolean = runCatching {
            val appOps = context.getSystemService(Context.APP_OPS_SERVICE) as? AppOpsManager ?: return false
            appOps.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName) ==
                AppOpsManager.MODE_ALLOWED
        }.getOrDefault(false)

        fun start(context: Context): Boolean {
            startPending = true
            return try {
                context.startForegroundService(Intent(context, GameMonitorService::class.java))
                true
            } catch (_: Throwable) {
                startPending = false
                false
            }
        }

        /** Dừng service êm qua ACTION_STOP sau khi FGS hoàn tất startForeground, tránh ForegroundServiceDidNotStartInTimeException. */
        fun stop(context: Context) {
            if (!isRunning && !startPending) return
            val stopIntent = Intent(context, GameMonitorService::class.java).setAction(ACTION_STOP)
            val sent = runCatching { context.startService(stopIntent) }.isSuccess
            if (!sent) {
                runCatching { context.stopService(Intent(context, GameMonitorService::class.java)) }
            }
        }

        /** Scope cấp process cho rollback khi Service bị hủy; không bị cancel cùng Service. */
        private val rollbackScope = CoroutineScope(Dispatchers.IO + SupervisorJob())

        /** Các game được theo dõi tự động; đồng bộ với danh sách chọn trong MainActivity. */
        val GAME_PACKAGES: Set<String> = setOf(
            "com.dts.freefireth",
            "com.garena.ffvn",
            "com.nexon.bluearchive",
            "com.garena.game.kgvn"
        )

        @Volatile
        private var engineInstance: ProfileEngineImpl? = null

        /** Một engine dùng chung cho cả MainActivity và service để tránh hai Snapshot xung đột. */
        fun sharedEngine(context: Context): ProfileEngineImpl =
            engineInstance ?: synchronized(this) {
                engineInstance ?: run {
                    val app = context.applicationContext
                    val repo = ProfileRepositoryImpl(app)
                    ProfileEngineImpl(app, repo, EngineSnapshotStore(repo)).also { engineInstance = it }
                }
            }
    }

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        startPending = false
        settings = SettingsStore(applicationContext)
        engine = sharedEngine(applicationContext)
        val nm = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            nm?.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Game Monitor", NotificationManager.IMPORTANCE_LOW)
            )
        }
        ensureForeground()
    }

    private fun buildNotification(contentText: String? = null): Notification {
        val trimIntent = Intent(this, GameMonitorService::class.java).setAction(ACTION_TRIM_RAM)
        val trimPendingIntent = PendingIntent.getService(
            this,
            NOTIF_ID,
            trimIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val trimAction = Notification.Action.Builder(
            Icon.createWithResource(this, R.drawable.ic_boost_tile),
            "Xả RAM nhanh",
            trimPendingIntent
        ).build()
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }.setContentTitle("Frontera Boost đang theo dõi phiên chơi")
            .setSmallIcon(android.R.drawable.ic_menu_info_details)
            .setOngoing(true)
            .addAction(trimAction)
        if (!contentText.isNullOrBlank()) {
            builder.setContentText(contentText)
        }
        return builder.build()
    }

    private fun ensureForeground(): Boolean {
        if (foregroundStarted) return true
        val notif = buildNotification()
        foregroundStarted = try {
            startForeground(NOTIF_ID, notif)
            true
        } catch (_: Throwable) {
            false
        }
        return foregroundStarted
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val fgOk = ensureForeground()
        if (intent?.action == ACTION_STOP) {
            pollJob?.cancel()
            pollJob = null
            if (fgOk) {
                runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
            }
            stopSelf()
            return START_NOT_STICKY
        }
        if (!fgOk) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_TRIM_RAM) {
            scope.launch { performQuickRamTrim() }
        }
        if (pollJob?.isActive == true) return START_NOT_STICKY
        pollJob = scope.launch {
            while (isActive) {
                try {
                    tick()
                } catch (_: CancellationException) {
                    throw CancellationException()
                } catch (_: Throwable) {
                    // Một lần lỗi không được làm chết vòng theo dõi.
                }
                delay(POLL_MS)
            }
        }
        return START_NOT_STICKY
    }

    private suspend fun performQuickRamTrim() {
        if (!trimBusy.compareAndSet(false, true)) return
        try {
            val nm = getSystemService(NotificationManager::class.java)
            if (!ShizukuShell.isAvailable() || !ShizukuShell.hasPermission()) {
                nm?.notify(NOTIF_ID, buildNotification("Shizuku chưa sẵn sàng để xả RAM"))
                return
            }
            val app = applicationContext
            val repo = ProfileRepositoryImpl(app)
            val restrictPkgs = repo.restrictList().first()
                .filter { ShizukuShell.isSafeToRestrict(it, packageManager) }
            val trackedGames = (
                SettingsStore.DEFAULT_GAMES.toSet() -
                    settings.removedGamesFlow.first() +
                    settings.customGamesFlow.first()
                ) + listOfNotNull(engine.activeGame.value)
            var count = 0
            for (pkg in restrictPkgs) {
                if (pkg !in trackedGames && ShizukuShell.trimBackgroundRam(pkg).isSuccess) {
                    count++
                }
            }
            val restrictSet = restrictPkgs.toSet()
            val cachedPkgs = ShizukuShell.queryCachedPackages().getOrNull().orEmpty()
                .filter { pkg ->
                    pkg !in restrictSet &&
                        ShizukuShell.isSafeForAutoCachedTrim(pkg, packageManager, trackedGames)
                }
            if (ShizukuShell.trimSafeCachedMemory(cachedPkgs, includeCacheTrim = true).isSuccess) {
                count += cachedPkgs.size
            }
            nm?.notify(NOTIF_ID, buildNotification("Vừa xả RAM nền an toàn ($count app)"))
        } finally {
            trimBusy.set(false)
        }
    }

    private suspend fun tick() {
        val autoDetect = settings.autoDetectEnabledFlow.first()
        val usageGranted = hasUsageAccess()
        if (!usageGranted) {
            if (engine.isGaming.value) {
                engine.exitGame()
                settings.setGamingProfileEnabled(false)
            }
            tracker.onSessionExited()
            stopSelf()
            return
        }
        val games = (GAME_PACKAGES - settings.removedGamesFlow.first()) + settings.customGamesFlow.first()
        val fg = queryForegroundPackage()
        val powerManager = getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager
        val isInteractive = powerManager?.isInteractive ?: true

        when (
            val action = tracker.evaluate(
                nowMs = System.currentTimeMillis(),
                foregroundPkg = fg,
                isInteractive = isInteractive,
                autoDetectEnabled = autoDetect,
                isGaming = engine.isGaming.value,
                activeGame = engine.activeGame.value,
                trackedGames = games
            )
        ) {
            is MonitorAction.ExitGame -> {
                engine.exitGame()
                settings.setGamingProfileEnabled(false)
                tracker.onSessionExited()
                if (!autoDetect) {
                    stopSelf()
                }
            }
            is MonitorAction.EnterGame -> {
                // Game đang chạy ở foreground -> không chạy lại downscale để tránh PlatformCompat KILL UID.
                engine.enterGame(action.packageName, applyDownscale = false)
            }
            MonitorAction.None -> {
                if (!autoDetect && !engine.isGaming.value) {
                    stopSelf()
                }
            }
        }
    }

    private fun hasUsageAccess(): Boolean = hasUsageAccess(this)

    private fun queryForegroundPackage(): String? {
        val usm = getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager ?: return null
        val end = System.currentTimeMillis()
        val lookbackMs = if (hasCompletedInitialPoll) 6_000L else 60_000L
        hasCompletedInitialPoll = true
        val events = usm.queryEvents(end - lookbackMs, end)
        val event = UsageEvents.Event()
        var lastPkg: String? = null
        while (events.hasNextEvent()) {
            events.getNextEvent(event)
            if (event.eventType == UsageEvents.Event.ACTIVITY_RESUMED) {
                lastPkg = event.packageName
            }
        }
        return lastPkg
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        pollJob?.cancel()
        pollJob = null
        if (engine.isGaming.value) {
            val e = engine
            rollbackScope.launch {
                try {
                    withTimeoutOrNull(ROLLBACK_TIMEOUT_MS) { e.exitGame() }
                } catch (_: Throwable) {
                }
            }
        }
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        stopSelf()
    }

    override fun onDestroy() {
        pollJob?.cancel()
        scope.cancel()
        // Service bị dừng (ví dụ stopService từ UI) khi còn profile: khôi phục trước khi thoát.
        // Không chặn main thread: chạy rollback trên scope riêng (sống ngoài vòng đời Service), có timeout.
        if (engine.isGaming.value) {
            val e = engine
            rollbackScope.launch {
                try {
                    withTimeoutOrNull(ROLLBACK_TIMEOUT_MS) { e.exitGame() }
                } catch (_: Throwable) {
                    // Bỏ qua: không để lỗi rollback làm crash process.
                }
            }
        }
        isRunning = false
        startPending = false
        tracker.onSessionExited()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
