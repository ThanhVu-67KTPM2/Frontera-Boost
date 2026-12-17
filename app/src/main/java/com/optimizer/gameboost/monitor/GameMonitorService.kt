package com.optimizer.gameboost.monitor

import android.app.AppOpsManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import android.os.Process
import com.optimizer.gameboost.GameBoostApp
import com.optimizer.gameboost.data.ProfileRepositoryImpl
import com.optimizer.gameboost.data.SettingsStore
import com.optimizer.gameboost.engine.ProfileEngineImpl
import com.optimizer.gameboost.engine.SnapshotStore as EngineSnapshotStore
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first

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
    private lateinit var settings: SettingsStore
    private lateinit var engine: ProfileEngineImpl

    companion object {
        private const val CHANNEL_ID = GameBoostApp.MONITOR_CHANNEL_ID
        private const val NOTIF_ID = 1
        private const val POLL_MS = 4000L
        private const val ROLLBACK_TIMEOUT_MS = 30_000L
        const val ACTION_STOP = "com.optimizer.gameboost.monitor.ACTION_STOP"

        @Volatile
        private var isRunning = false

        @Volatile
        private var startPending = false

        fun start(context: Context) {
            startPending = true
            context.startForegroundService(Intent(context, GameMonitorService::class.java))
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

    private fun ensureForeground(): Boolean {
        if (foregroundStarted) return true
        val notif = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }.setContentTitle("Frontera Boost đang theo dõi phiên chơi")
            .setSmallIcon(android.R.drawable.ic_menu_info_details)
            .setOngoing(true)
            .build()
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

    private fun hasUsageAccess(): Boolean = runCatching {
        val appOps = getSystemService(Context.APP_OPS_SERVICE) as? AppOpsManager ?: return false
        appOps.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), packageName) ==
            AppOpsManager.MODE_ALLOWED
    }.getOrDefault(false)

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
