package com.optimizer.gameboost.tile

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.widget.Toast
import com.optimizer.gameboost.MainActivity
import com.optimizer.gameboost.data.ProfileRepositoryImpl
import com.optimizer.gameboost.data.SettingsStore
import com.optimizer.gameboost.data.SnapshotLoadResult
import com.optimizer.gameboost.engine.SnapshotStore
import com.optimizer.gameboost.monitor.GameMonitorService
import com.optimizer.gameboost.shizuku.ShizukuShell
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Quick Settings Tile để bật Gaming Profile + mở game hoặc khôi phục nhanh 1 chạm từ thanh trạng thái. */
class BoostTileService : TileService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    override fun onStartListening() {
        super.onStartListening()
        scope.launch { refreshTileState() }
    }

    override fun onClick() {
        super.onClick()
        val runAction = Runnable {
            scope.launch { toggleBoost() }
        }
        if (isLocked) {
            unlockAndRun(runAction)
        } else {
            runAction.run()
        }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private suspend fun refreshTileState() {
        val tile = qsTile ?: return
        val app = applicationContext
        val settings = SettingsStore(app)
        val snapshots = SnapshotStore(ProfileRepositoryImpl(app))
        val shizukuReady = ShizukuShell.isAvailable() && ShizukuShell.hasPermission()
        val loadRes = withContext(Dispatchers.IO) { snapshots.loadResult() }
        val selectedPkg = withContext(Dispatchers.IO) { settings.selectedGameFlow.first() }
        val engine = GameMonitorService.sharedEngine(app)
        val activePkg = engine.activeGame.value ?: (loadRes as? SnapshotLoadResult.Loaded)?.snapshot?.gamePkg

        when {
            loadRes is SnapshotLoadResult.Corrupted -> {
                tile.state = Tile.STATE_UNAVAILABLE
                tile.label = "Frontera Boost"
                tile.subtitle = "Mở app khôi phục"
            }
            !shizukuReady -> {
                tile.state = Tile.STATE_UNAVAILABLE
                tile.label = "Frontera Boost"
                tile.subtitle = "Chưa bật Shizuku"
            }
            engine.isGaming.value || loadRes is SnapshotLoadResult.Loaded -> {
                val label = resolveLabel(activePkg ?: selectedPkg)
                tile.state = Tile.STATE_ACTIVE
                tile.label = "Đang Boost"
                tile.subtitle = label.ifBlank { "Nhấn để khôi phục" }
            }
            selectedPkg.isBlank() -> {
                tile.state = Tile.STATE_UNAVAILABLE
                tile.label = "Frontera Boost"
                tile.subtitle = "Chưa chọn game"
            }
            else -> {
                tile.state = Tile.STATE_INACTIVE
                tile.label = "Frontera Boost"
                tile.subtitle = resolveLabel(selectedPkg)
            }
        }
        tile.updateTile()
    }

    private suspend fun toggleBoost() {
        val app = applicationContext
        val settings = SettingsStore(app)
        val snapshots = SnapshotStore(ProfileRepositoryImpl(app))
        val engine = GameMonitorService.sharedEngine(app)

        if (!ShizukuShell.isAvailable() || !ShizukuShell.hasPermission()) {
            openMainApp()
            Toast.makeText(app, "Hãy cấp quyền Shizuku trước", Toast.LENGTH_SHORT).show()
            refreshTileState()
            return
        }

        val loadRes = withContext(Dispatchers.IO) { snapshots.loadResult() }
        if (loadRes is SnapshotLoadResult.Corrupted) {
            openMainApp()
            Toast.makeText(app, "Mở Frontera để khôi phục snapshot bị lỗi", Toast.LENGTH_SHORT).show()
            refreshTileState()
            return
        }

        if (engine.isGaming.value || loadRes is SnapshotLoadResult.Loaded) {
            val res = engine.exitGame()
            if (res.isSuccess) {
                runCatching { settings.setGamingProfileEnabled(false) }
                GameMonitorService.stop(app)
                Toast.makeText(app, "Đã khôi phục hệ thống", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(app, "Khôi phục lỗi: ${res.exceptionOrNull()?.message}", Toast.LENGTH_SHORT).show()
            }
            refreshTileState()
            return
        }

        val selectedGame = withContext(Dispatchers.IO) { settings.selectedGameFlow.first() }
        val trackedGames = withContext(Dispatchers.IO) {
            (SettingsStore.DEFAULT_GAMES.toSet() - settings.removedGamesFlow.first()) +
                settings.customGamesFlow.first()
        }
        val runningGame = withContext(Dispatchers.IO) {
            when {
                selectedGame.isNotBlank() && ShizukuShell.isPackageRunning(selectedGame) -> selectedGame
                else -> trackedGames.firstOrNull { ShizukuShell.isPackageRunning(it) }
            }
        }
        val targetGame = runningGame ?: selectedGame
        val gameAlreadyRunning = runningGame != null
        if (targetGame.isBlank()) {
            openMainApp()
            refreshTileState()
            return
        }

        try {
            // Nếu game đã đang chạy: KHÔNG áp downscale/overlay và KHÔNG relaunch để tránh reset game về màn hình đầu.
            val res = engine.enterGame(targetGame, applyDownscale = !gameAlreadyRunning)
            if (res.isFailure) {
                Toast.makeText(app, "Không bật được: ${res.exceptionOrNull()?.message}", Toast.LENGTH_SHORT).show()
                refreshTileState()
                return
            }
            runCatching { settings.setGamingProfileEnabled(true) }
            if (GameMonitorService.hasUsageAccess(app)) {
                runCatching { GameMonitorService.start(app) }
            }
            refreshTileState()
            if (gameAlreadyRunning) {
                Toast.makeText(app, "Đã Boost ${resolveLabel(targetGame)} (giữ nguyên game đang mở)", Toast.LENGTH_SHORT).show()
            } else {
                launchGameFromTile(targetGame)
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Toast.makeText(app, "Lỗi Boost: ${t.message ?: t.javaClass.simpleName}", Toast.LENGTH_SHORT).show()
            refreshTileState()
        }
    }

    @SuppressLint("StartActivityAndCollapseDeprecated")
    private suspend fun launchGameFromTile(gamePkg: String) {
        val launchIntent = packageManager.getLaunchIntentForPackage(gamePkg)?.apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (launchIntent != null) {
            val direct = runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    val pi = PendingIntent.getActivity(
                        this,
                        0,
                        launchIntent,
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                    )
                    startActivityAndCollapse(pi)
                } else {
                    @Suppress("DEPRECATION")
                    startActivityAndCollapse(launchIntent)
                }
            }
            if (direct.isSuccess) return
        }
        val component = launchIntent?.component?.flattenToShortString()
            ?.takeIf { ShizukuShell.buildLaunchCommand(gamePkg, it) != null }
        ShizukuShell.launchApp(gamePkg, component)
    }

    @SuppressLint("StartActivityAndCollapseDeprecated")
    private fun openMainApp() {
        val intent = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val pi = PendingIntent.getActivity(
                this,
                1,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            runCatching { startActivityAndCollapse(pi) }
        } else {
            @Suppress("DEPRECATION")
            runCatching { startActivityAndCollapse(intent) }
        }
    }

    private fun resolveLabel(pkg: String): String {
        if (pkg.isBlank()) return ""
        return runCatching {
            val info = packageManager.getApplicationInfo(pkg, 0)
            packageManager.getApplicationLabel(info).toString()
        }.getOrDefault(pkg)
    }
}
