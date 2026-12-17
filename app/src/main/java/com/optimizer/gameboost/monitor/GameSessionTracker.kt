package com.optimizer.gameboost.monitor

sealed interface MonitorAction {
    data object None : MonitorAction
    data class EnterGame(val packageName: String) : MonitorAction
    data object ExitGame : MonitorAction
}

/**
 * Pure state machine tracking both auto-detected and manually started gaming sessions.
 * Decides when to enter boost (when auto-detect is on) and when to automatically exit
 * boost after leaving the game, turning off the screen, or failing to launch the game.
 */
class GameSessionTracker {

    private var lastForegroundPkg: String? = null
    private var trackedSessionActive = false
    private var trackedActiveGame: String? = null
    private var sessionStartMs: Long? = null
    private var hasSeenActiveGameInForeground = false
    private var leftGameSinceMs: Long? = null
    private var screenOffSinceMs: Long? = null

    fun evaluate(
        nowMs: Long,
        foregroundPkg: String?,
        isInteractive: Boolean,
        autoDetectEnabled: Boolean,
        isGaming: Boolean,
        activeGame: String?,
        trackedGames: Set<String>
    ): MonitorAction {
        if (foregroundPkg != null) {
            lastForegroundPkg = foregroundPkg
        }
        val effectiveFg = lastForegroundPkg

        if (isGaming) {
            if (!trackedSessionActive || trackedActiveGame != activeGame) {
                trackedSessionActive = true
                trackedActiveGame = activeGame
                sessionStartMs = nowMs
                hasSeenActiveGameInForeground = (activeGame != null && effectiveFg == activeGame)
                leftGameSinceMs = null
                screenOffSinceMs = null
            }

            if (!isInteractive) {
                val offSince = screenOffSinceMs ?: nowMs.also { screenOffSinceMs = it }
                if (nowMs - offSince >= SCREEN_OFF_GRACE_MS) {
                    return MonitorAction.ExitGame
                }
            } else {
                screenOffSinceMs = null
            }

            if (activeGame != null && effectiveFg == activeGame) {
                hasSeenActiveGameInForeground = true
                leftGameSinceMs = null
            } else if (!hasSeenActiveGameInForeground) {
                val startedAt = sessionStartMs ?: nowMs
                if (nowMs - startedAt >= LAUNCH_GRACE_MS) {
                    return MonitorAction.ExitGame
                }
            } else if (effectiveFg != null && effectiveFg !in TRANSIENT_OVERLAY_PACKAGES) {
                val leftAt = leftGameSinceMs ?: nowMs.also { leftGameSinceMs = it }
                if (nowMs - leftAt >= EXIT_GRACE_MS) {
                    return MonitorAction.ExitGame
                }
            }

            return MonitorAction.None
        }

        onSessionExited()

        if (autoDetectEnabled && isInteractive && foregroundPkg != null && foregroundPkg in trackedGames) {
            return MonitorAction.EnterGame(foregroundPkg)
        }

        return MonitorAction.None
    }

    fun onSessionExited() {
        lastForegroundPkg = null
        trackedSessionActive = false
        trackedActiveGame = null
        sessionStartMs = null
        hasSeenActiveGameInForeground = false
        leftGameSinceMs = null
        screenOffSinceMs = null
    }

    companion object {
        const val LAUNCH_GRACE_MS = 60_000L
        const val EXIT_GRACE_MS = 60_000L
        const val SCREEN_OFF_GRACE_MS = 60_000L

        val TRANSIENT_OVERLAY_PACKAGES = setOf(
            "com.android.systemui",
            "com.google.android.gms",
            "com.google.android.play.games",
            "com.android.permissioncontroller",
            "com.google.android.permissioncontroller"
        )
    }
}
