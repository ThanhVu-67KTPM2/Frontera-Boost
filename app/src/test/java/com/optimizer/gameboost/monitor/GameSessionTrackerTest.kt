package com.optimizer.gameboost.monitor

import org.junit.Assert.assertEquals
import org.junit.Test

class GameSessionTrackerTest {

    private val gamePkg = "com.dts.freefireth"
    private val secondGamePkg = "com.garena.game.kgvn"
    private val launcherPkg = "com.miui.home"
    private val trackedGames = setOf(gamePkg, secondGamePkg)

    @Test
    fun manualBoost_entersGame_thenExitsAfterLeavingGameForExitGrace() {
        val tracker = GameSessionTracker()

        assertEquals(
            MonitorAction.None,
            tracker.evaluate(
                nowMs = 1_000L,
                foregroundPkg = gamePkg,
                isInteractive = true,
                autoDetectEnabled = false,
                isGaming = true,
                activeGame = gamePkg,
                trackedGames = trackedGames
            )
        )

        // User exits game to launcher; UsageStats emits launcher once then null while idle
        assertEquals(
            MonitorAction.None,
            tracker.evaluate(
                nowMs = 5_000L,
                foregroundPkg = launcherPkg,
                isInteractive = true,
                autoDetectEnabled = false,
                isGaming = true,
                activeGame = gamePkg,
                trackedGames = trackedGames
            )
        )
        assertEquals(
            MonitorAction.None,
            tracker.evaluate(
                nowMs = 64_999L,
                foregroundPkg = null,
                isInteractive = true,
                autoDetectEnabled = false,
                isGaming = true,
                activeGame = gamePkg,
                trackedGames = trackedGames
            )
        )

        // After 60_000ms away from game -> triggers ExitGame
        assertEquals(
            MonitorAction.ExitGame,
            tracker.evaluate(
                nowMs = 65_000L,
                foregroundPkg = null,
                isInteractive = true,
                autoDetectEnabled = false,
                isGaming = true,
                activeGame = gamePkg,
                trackedGames = trackedGames
            )
        )
    }

    @Test
    fun manualBoost_userNeverOpensGame_exitsAfterLaunchGrace() {
        val tracker = GameSessionTracker()

        assertEquals(
            MonitorAction.None,
            tracker.evaluate(
                nowMs = 1_000L,
                foregroundPkg = "com.optimizer.gameboost",
                isInteractive = true,
                autoDetectEnabled = false,
                isGaming = true,
                activeGame = gamePkg,
                trackedGames = trackedGames
            )
        )

        assertEquals(
            MonitorAction.None,
            tracker.evaluate(
                nowMs = 60_999L,
                foregroundPkg = null,
                isInteractive = true,
                autoDetectEnabled = false,
                isGaming = true,
                activeGame = gamePkg,
                trackedGames = trackedGames
            )
        )

        assertEquals(
            MonitorAction.ExitGame,
            tracker.evaluate(
                nowMs = 61_000L,
                foregroundPkg = null,
                isInteractive = true,
                autoDetectEnabled = false,
                isGaming = true,
                activeGame = gamePkg,
                trackedGames = trackedGames
            )
        )
    }

    @Test
    fun transientOverlayDuringGameplay_doesNotTriggerExit() {
        val tracker = GameSessionTracker()

        tracker.evaluate(
            nowMs = 1_000L,
            foregroundPkg = gamePkg,
            isInteractive = true,
            autoDetectEnabled = false,
            isGaming = true,
            activeGame = gamePkg,
            trackedGames = trackedGames
        )

        // SystemUI / Play Games overlay stays for > 60_000ms
        assertEquals(
            MonitorAction.None,
            tracker.evaluate(
                nowMs = 2_000L,
                foregroundPkg = "com.android.systemui",
                isInteractive = true,
                autoDetectEnabled = false,
                isGaming = true,
                activeGame = gamePkg,
                trackedGames = trackedGames
            )
        )
        assertEquals(
            MonitorAction.None,
            tracker.evaluate(
                nowMs = 70_000L,
                foregroundPkg = "com.google.android.play.games",
                isInteractive = true,
                autoDetectEnabled = false,
                isGaming = true,
                activeGame = gamePkg,
                trackedGames = trackedGames
            )
        )
    }

    @Test
    fun returningToGameBeforeExitGrace_cancelsExitTimer() {
        val tracker = GameSessionTracker()

        tracker.evaluate(
            nowMs = 1_000L,
            foregroundPkg = gamePkg,
            isInteractive = true,
            autoDetectEnabled = false,
            isGaming = true,
            activeGame = gamePkg,
            trackedGames = trackedGames
        )

        // Leaves at t=5_000
        assertEquals(
            MonitorAction.None,
            tracker.evaluate(
                nowMs = 5_000L,
                foregroundPkg = launcherPkg,
                isInteractive = true,
                autoDetectEnabled = false,
                isGaming = true,
                activeGame = gamePkg,
                trackedGames = trackedGames
            )
        )

        // Returns to game at t=50_000 (45s elapsed < 60s)
        assertEquals(
            MonitorAction.None,
            tracker.evaluate(
                nowMs = 50_000L,
                foregroundPkg = gamePkg,
                isInteractive = true,
                autoDetectEnabled = false,
                isGaming = true,
                activeGame = gamePkg,
                trackedGames = trackedGames
            )
        )

        // Even after t=65_000, stays boosted because return cancelled the timer
        assertEquals(
            MonitorAction.None,
            tracker.evaluate(
                nowMs = 65_000L,
                foregroundPkg = null,
                isInteractive = true,
                autoDetectEnabled = false,
                isGaming = true,
                activeGame = gamePkg,
                trackedGames = trackedGames
            )
        )
    }

    @Test
    fun screenTurnedOffDuringBoost_exitsAfterScreenOffGrace() {
        val tracker = GameSessionTracker()

        tracker.evaluate(
            nowMs = 1_000L,
            foregroundPkg = gamePkg,
            isInteractive = true,
            autoDetectEnabled = false,
            isGaming = true,
            activeGame = gamePkg,
            trackedGames = trackedGames
        )

        assertEquals(
            MonitorAction.None,
            tracker.evaluate(
                nowMs = 5_000L,
                foregroundPkg = null,
                isInteractive = false,
                autoDetectEnabled = false,
                isGaming = true,
                activeGame = gamePkg,
                trackedGames = trackedGames
            )
        )

        assertEquals(
            MonitorAction.None,
            tracker.evaluate(
                nowMs = 64_999L,
                foregroundPkg = null,
                isInteractive = false,
                autoDetectEnabled = false,
                isGaming = true,
                activeGame = gamePkg,
                trackedGames = trackedGames
            )
        )

        assertEquals(
            MonitorAction.ExitGame,
            tracker.evaluate(
                nowMs = 65_000L,
                foregroundPkg = null,
                isInteractive = false,
                autoDetectEnabled = false,
                isGaming = true,
                activeGame = gamePkg,
                trackedGames = trackedGames
            )
        )
    }

    @Test
    fun autoDetect_entersGameWhenInteractiveAndTracksExitCleanly() {
        val tracker = GameSessionTracker()

        // Screen off -> should not enter game even if game is last foreground
        assertEquals(
            MonitorAction.None,
            tracker.evaluate(
                nowMs = 1_000L,
                foregroundPkg = secondGamePkg,
                isInteractive = false,
                autoDetectEnabled = true,
                isGaming = false,
                activeGame = null,
                trackedGames = trackedGames
            )
        )

        // Screen back on with null event -> must NOT enter from stale event
        assertEquals(
            MonitorAction.None,
            tracker.evaluate(
                nowMs = 2_000L,
                foregroundPkg = null,
                isInteractive = true,
                autoDetectEnabled = true,
                isGaming = false,
                activeGame = null,
                trackedGames = trackedGames
            )
        )

        // Fresh foreground event when interactive -> enters secondGamePkg
        assertEquals(
            MonitorAction.EnterGame(secondGamePkg),
            tracker.evaluate(
                nowMs = 2_500L,
                foregroundPkg = secondGamePkg,
                isInteractive = true,
                autoDetectEnabled = true,
                isGaming = false,
                activeGame = null,
                trackedGames = trackedGames
            )
        )

        // Now engine is gaming with secondGamePkg
        assertEquals(
            MonitorAction.None,
            tracker.evaluate(
                nowMs = 3_000L,
                foregroundPkg = null,
                isInteractive = true,
                autoDetectEnabled = true,
                isGaming = true,
                activeGame = secondGamePkg,
                trackedGames = trackedGames
            )
        )

        // User quits to Home for 60s -> triggers ExitGame
        assertEquals(
            MonitorAction.None,
            tracker.evaluate(
                nowMs = 4_000L,
                foregroundPkg = launcherPkg,
                isInteractive = true,
                autoDetectEnabled = true,
                isGaming = true,
                activeGame = secondGamePkg,
                trackedGames = trackedGames
            )
        )
        assertEquals(
            MonitorAction.ExitGame,
            tracker.evaluate(
                nowMs = 64_000L,
                foregroundPkg = null,
                isInteractive = true,
                autoDetectEnabled = true,
                isGaming = true,
                activeGame = secondGamePkg,
                trackedGames = trackedGames
            )
        )

        tracker.onSessionExited()
        // Stays off while on launcher
        assertEquals(
            MonitorAction.None,
            tracker.evaluate(
                nowMs = 65_000L,
                foregroundPkg = null,
                isInteractive = true,
                autoDetectEnabled = true,
                isGaming = false,
                activeGame = null,
                trackedGames = trackedGames
            )
        )
    }

    @Test
    fun screenOffExit_thenWakeWithNoForegroundEvent_doesNotReEnterGame() {
        val tracker = GameSessionTracker()

        tracker.evaluate(
            nowMs = 1_000L,
            foregroundPkg = gamePkg,
            isInteractive = true,
            autoDetectEnabled = true,
            isGaming = true,
            activeGame = gamePkg,
            trackedGames = trackedGames
        )

        // Screen off for 60s -> exits boost
        assertEquals(
            MonitorAction.None,
            tracker.evaluate(
                nowMs = 2_000L,
                foregroundPkg = null,
                isInteractive = false,
                autoDetectEnabled = true,
                isGaming = true,
                activeGame = gamePkg,
                trackedGames = trackedGames
            )
        )
        assertEquals(
            MonitorAction.ExitGame,
            tracker.evaluate(
                nowMs = 62_000L,
                foregroundPkg = null,
                isInteractive = false,
                autoDetectEnabled = true,
                isGaming = true,
                activeGame = gamePkg,
                trackedGames = trackedGames
            )
        )
        tracker.onSessionExited()

        // Screen wakes with null foreground event (e.g., lock screen or revoked permission) -> must NOT re-enter
        assertEquals(
            MonitorAction.None,
            tracker.evaluate(
                nowMs = 65_000L,
                foregroundPkg = null,
                isInteractive = true,
                autoDetectEnabled = true,
                isGaming = false,
                activeGame = null,
                trackedGames = trackedGames
            )
        )

        // Legitimate fresh game foreground event -> enters game
        assertEquals(
            MonitorAction.EnterGame(gamePkg),
            tracker.evaluate(
                nowMs = 68_000L,
                foregroundPkg = gamePkg,
                isInteractive = true,
                autoDetectEnabled = true,
                isGaming = false,
                activeGame = null,
                trackedGames = trackedGames
            )
        )
    }
}
