package com.optimizer.gameboost.shizuku

import android.content.pm.ApplicationInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlinx.coroutines.runBlocking

class ShizukuShellTest {

    // ---- isSafe() ----

    @Test
    fun isSafe_allowsNormalGamePackages() {
        assertTrue(ShizukuShell.isSafe("com.example.game"))
        assertTrue(ShizukuShell.isSafe("com.dts.freefireth"))
        assertTrue(ShizukuShell.isSafe("com.nexon.bluearchive"))
        assertTrue(ShizukuShell.isSafe("com.garena.game.kgvn"))
        assertTrue(ShizukuShell.isSafe("com.example.vibe"))
    }

    @Test
    fun isSafe_blocksProtectedPackageExactAndChild() {
        assertFalse(ShizukuShell.isSafe("android"))
        assertFalse(ShizukuShell.isSafe("com.android.systemui"))
        assertFalse(ShizukuShell.isSafe("com.miui.home.xxx"))
        assertFalse(ShizukuShell.isSafe("com.google.android.gms"))
    }

    @Test
    fun isSafe_blocksProtectedPackageCaseInsensitive() {
        assertFalse(ShizukuShell.isSafe("COM.ANDROID.SYSTEMUI"))
    }

    @Test
    fun isSafe_blocksSensitiveAppsAndKeywords() {
        assertFalse(ShizukuShell.isSafe("com.vnpay.app"))
        assertFalse(ShizukuShell.isSafe("com.example.mybanking"))
        assertFalse(ShizukuShell.isSafe("vn.com.vietcombank.mobile"))
        assertFalse(ShizukuShell.isSafe("com.mservice.momo"))
        assertFalse(ShizukuShell.isSafe("com.acme.vnid.app"))
        assertFalse(ShizukuShell.isSafe("com.zing.zalo"))
        assertFalse(ShizukuShell.isSafe("com.facebook.orca"))
        assertFalse(ShizukuShell.isSafe("com.facebook.services"))
        // Opaque core & finance/wallet identifiers must also be blocked
        assertFalse(ShizukuShell.isSafe("com.android.contacts"))
        assertFalse(ShizukuShell.isSafe("com.google.android.contacts"))
        assertFalse(ShizukuShell.isSafe("com.mbmobile"))
        assertFalse(ShizukuShell.isSafe("com.VCB"))
        assertFalse(ShizukuShell.isSafe("com.bplus.vtpay"))
        assertFalse(ShizukuShell.isSafe("com.vnid"))
    }

    @Test
    fun isSafeWithFlags_blocksPersistentButAllowsPreinstalledUserApps() {
        assertFalse(ShizukuShell.isSafeWithFlags("com.example.core", ApplicationInfo.FLAG_PERSISTENT))
        assertTrue(ShizukuShell.isSafeWithFlags("com.google.android.youtube", ApplicationInfo.FLAG_SYSTEM))
        assertTrue(
            ShizukuShell.isSafeWithFlags(
                "com.android.chrome",
                ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP
            )
        )
    }

    @Test
    fun isSafe_blocksSensitiveSegments() {
        assertFalse(ShizukuShell.isSafe("com.example.acb.app"))
        assertFalse(ShizukuShell.isSafe("vn.pay.wallet"))
    }

    @Test
    fun isSafe_rejectsInvalidPackageFormat() {
        assertFalse(ShizukuShell.isSafe(""))
        assertFalse(ShizukuShell.isSafe("nodots"))
        assertFalse(ShizukuShell.isSafe("com.example.game; rm -rf /"))
        assertFalse(ShizukuShell.isSafe("com.app\$(id)"))
        assertFalse(ShizukuShell.isSafe("1com.example.game"))
    }

    // ---- buildDowngradeCommand() ----

    @Test
    fun buildCommand_tiramisuUsesSetDownscale() {
        assertEquals(
            "device_config put game_overlay com.example.game mode=2,downscaleFactor=0.5 && cmd game mode performance com.example.game",
            ShizukuShell.buildDowngradeCommand("com.example.game", "0.5", 34)
        )
        assertEquals(
            "device_config put game_overlay com.dts.freefireth mode=2,downscaleFactor=0.8 && cmd game mode performance com.dts.freefireth",
            ShizukuShell.buildDowngradeCommand("com.dts.freefireth", "0.8", 33)
        )
        assertEquals(
            "device_config put game_overlay com.garena.game.kgvn mode=2,downscaleFactor=0.75 && cmd game mode performance com.garena.game.kgvn",
            ShizukuShell.buildDowngradeCommand("com.garena.game.kgvn", "0.75", 33)
        )
    }

    @Test
    fun buildCommand_tiramisuDisableResets() {
        assertEquals(
            "device_config delete game_overlay com.example.game; cmd game reset com.example.game",
            ShizukuShell.buildDowngradeCommand("com.example.game", "disable", 33)
        )
        assertEquals(
            "device_config delete game_overlay com.dts.freefireth; cmd game reset com.dts.freefireth",
            ShizukuShell.buildDowngradeCommand("com.dts.freefireth", "disable", 34)
        )
    }

    @Test
    fun buildCommand_sSdkUsesLegacyDownscale() {
        assertEquals(
            "cmd game downscale 0.7 com.example.game",
            ShizukuShell.buildDowngradeCommand("com.example.game", "0.7", 31)
        )
        assertEquals(
            "cmd game downscale 0.5 com.nexon.bluearchive",
            ShizukuShell.buildDowngradeCommand("com.nexon.bluearchive", "0.5", 31)
        )
        assertEquals(
            "cmd game downscale disable com.nexon.bluearchive",
            ShizukuShell.buildDowngradeCommand("com.nexon.bluearchive", "disable", 32)
        )
    }

    @Test
    fun buildCommand_unsupportedSdkReturnsNull() {
        assertNull(ShizukuShell.buildDowngradeCommand("com.example.game", "0.5", 30))
        assertNull(ShizukuShell.buildDowngradeCommand("com.dts.freefireth", "0.8", 30))
    }

    @Test
    fun buildCommand_invalidRatioReturnsNull() {
        assertNull(ShizukuShell.buildDowngradeCommand("com.example.game", "0", 34))
        assertNull(ShizukuShell.buildDowngradeCommand("com.dts.freefireth", "0.0", 33))
        assertNull(ShizukuShell.buildDowngradeCommand("com.example.game", "0.05", 34))
        assertNull(ShizukuShell.buildDowngradeCommand("com.example.game", "1.5", 34))
        assertNull(ShizukuShell.buildDowngradeCommand("com.example.game", "0.5;id", 34))
    }

    @Test
    fun buildCommand_ratioOneIsValid() {
        assertEquals(
            "device_config put game_overlay com.example.game mode=2,downscaleFactor=1.0 && cmd game mode performance com.example.game",
            ShizukuShell.buildDowngradeCommand("com.example.game", "1.0", 34)
        )
        assertEquals(
            "device_config put game_overlay com.garena.game.kgvn mode=2,downscaleFactor=1.0 && cmd game mode performance com.garena.game.kgvn",
            ShizukuShell.buildDowngradeCommand("com.garena.game.kgvn", "1.0", 34)
        )
    }

    @Test
    fun buildCommand_invalidPackageReturnsNull() {
        assertNull(ShizukuShell.buildDowngradeCommand("bad pkg", "0.5", 34))
        assertNull(ShizukuShell.buildDowngradeCommand("com.app; reboot", "0.8", 33))
    }

    // ---- zen mode ----

    @Test
    fun zenMode_validation() {
        assertTrue(ShizukuShell.isValidZenMode(0))
        assertTrue(ShizukuShell.isValidZenMode(1))
        assertTrue(ShizukuShell.isValidZenMode(2))
        assertTrue(ShizukuShell.isValidZenMode(3))
        assertFalse(ShizukuShell.isValidZenMode(4))
        assertFalse(ShizukuShell.isValidZenMode(-1))
    }

    @Test
    fun zenMode_parse() {
        assertEquals(1, ShizukuShell.parseZenMode("1\n"))
        assertEquals(0, ShizukuShell.parseZenMode(" 0 "))
        assertNull(ShizukuShell.parseZenMode("null"))
        assertNull(ShizukuShell.parseZenMode(""))
        assertNull(ShizukuShell.parseZenMode("9"))
    }

    @Test
    fun restoreBackground_rejectsInvalidPackage() = runBlocking {
        val result = ShizukuShell.restoreBackground("com.example.game;id")

        assertTrue(result.isFailure)
    }

    @Test
    fun zenMode_commandsRejectInvalidMode() = runBlocking {
        assertTrue(ShizukuShell.setZenMode(4).isFailure)
        assertTrue(ShizukuShell.setZenMode(-1).isFailure)
    }

    @Test
    fun zenMode_buildCommandUsesExactModes() {
        assertEquals("cmd notification set_dnd off", ShizukuShell.buildZenModeCommand(0))
        assertEquals("cmd notification set_dnd priority", ShizukuShell.buildZenModeCommand(1))
        assertEquals("cmd notification set_dnd none", ShizukuShell.buildZenModeCommand(2))
        assertEquals("cmd notification set_dnd alarms", ShizukuShell.buildZenModeCommand(3))
        assertNull(ShizukuShell.buildZenModeCommand(4))
        assertNull(ShizukuShell.buildZenModeCommand(-1))
    }

    @Test
    fun headsUp_parseAndBuildCommand() {
        assertEquals(1, ShizukuShell.parseHeadsUpEnabled("1\n"))
        assertEquals(0, ShizukuShell.parseHeadsUpEnabled("0"))
        assertEquals(1, ShizukuShell.parseHeadsUpEnabled("null"))
        assertEquals(1, ShizukuShell.parseHeadsUpEnabled(""))
        assertNull(ShizukuShell.parseHeadsUpEnabled("error"))
        assertEquals("settings put global heads_up_notifications_enabled 0", ShizukuShell.buildHeadsUpCommand(false))
        assertEquals("settings put global heads_up_notifications_enabled 1", ShizukuShell.buildHeadsUpCommand(true))
    }


    @Test
    fun downscale_parse() {
        val pkg = "com.example.game"
        assertEquals("APPLIED:0.5", ShizukuShell.parseDownscaleState("Package: $pkg\n  Scaling: 0.5", pkg))
        assertEquals("APPLIED:0.7", ShizukuShell.parseDownscaleState("*Dump GameManagerService*\n[Name:com.garena.ffvn Modes: {2=[Game Mode:2,Scaling:0.7,Use Angle:false,Fps:,Loading Boost Duration:-1]}]", "com.garena.ffvn"))
        assertEquals("NOT_APPLIED", ShizukuShell.parseDownscaleState("$pkg\n scaling=1.0", pkg))
        assertEquals("UNKNOWN", ShizukuShell.parseDownscaleState("com.other.app scaling=0.5", pkg))
        assertEquals("UNKNOWN", ShizukuShell.parseDownscaleState("x", "bad pkg"))
    }

    @Test
    fun platformCompatDownscale_parse() {
        val sample = """
            ChangeId(168419799; name=DOWNSCALED; disabled; packageOverrides={com.dts.freefireth=true, com.nexon.bluearchive=true, com.garena.game.kgvn=false}; overridable)
            ChangeId(176926829; name=DOWNSCALE_70; disabled; packageOverrides={com.dts.freefireth=true, com.nexon.bluearchive=false}; overridable)
            ChangeId(189969734; name=DOWNSCALE_85; disabled; packageOverrides={com.nexon.bluearchive=true, com.garena.game.kgvn=true, com.dts.freefireth=false}; overridable)
        """.trimIndent()

        assertEquals("APPLIED:0.7", ShizukuShell.parsePlatformCompatDownscaleState(sample, "com.dts.freefireth"))
        assertEquals("APPLIED:0.85", ShizukuShell.parsePlatformCompatDownscaleState(sample, "com.nexon.bluearchive"))
        // DOWNSCALE_85=true nhưng cờ tổng DOWNSCALED=false -> NOT_APPLIED
        assertEquals("NOT_APPLIED", ShizukuShell.parsePlatformCompatDownscaleState(sample, "com.garena.game.kgvn"))
        assertEquals("NOT_APPLIED", ShizukuShell.parsePlatformCompatDownscaleState(sample, "com.other.game"))
        assertEquals("UNKNOWN", ShizukuShell.parsePlatformCompatDownscaleState("unrelated output", "com.dts.freefireth"))
    }

    // ---- buildLaunchCommand / launchApp ----

    @Test
    fun buildLaunchCommand_usesAmStartWhenComponentValid() {
        assertEquals(
            "am start -n 'com.dts.freefireth/.FFMainActivity'",
            ShizukuShell.buildLaunchCommand("com.dts.freefireth", "com.dts.freefireth/.FFMainActivity")
        )
        assertEquals(
            "am start -n 'com.nexon.bluearchive/com.nexon.bluearchive.MainActivity'",
            ShizukuShell.buildLaunchCommand("com.nexon.bluearchive", "com.nexon.bluearchive/com.nexon.bluearchive.MainActivity")
        )
        assertEquals(
            "am start -n 'com.example.app/.Outer\$Inner'",
            ShizukuShell.buildLaunchCommand("com.example.app", "com.example.app/.Outer\$Inner")
        )
    }

    @Test
    fun buildLaunchCommand_usesMonkeyWhenComponentOmitted() {
        assertEquals(
            "monkey -p com.dts.freefireth -c android.intent.category.LAUNCHER 1",
            ShizukuShell.buildLaunchCommand("com.dts.freefireth")
        )
    }

    @Test
    fun buildLaunchCommand_rejectsInvalidPackageOrComponent() {
        assertNull(ShizukuShell.buildLaunchCommand("bad pkg"))
        assertNull(ShizukuShell.buildLaunchCommand("com.dts.freefireth;id"))
        assertNull(ShizukuShell.buildLaunchCommand("com.dts.freefireth", "com.other.pkg/.MainActivity"))
        assertNull(ShizukuShell.buildLaunchCommand("com.dts.freefireth", "com.dts.freefireth/.Main;id"))
        assertNull(ShizukuShell.buildLaunchCommand("com.dts.freefireth", "com.dts.freefireth/"))
    }

    @Test
    fun launchApp_rejectsInvalidPackage() = runBlocking {
        val result = ShizukuShell.launchApp("com.dts.freefireth;id")
        assertTrue(result.isFailure)
    }

    @Test
    fun binaryGlobalSettings_parseAndBuildCommands() {
        assertEquals(1, ShizukuShell.parseBinarySetting("1\n"))
        assertEquals(0, ShizukuShell.parseBinarySetting("0"))
        assertNull(ShizukuShell.parseBinarySetting("null"))
        assertNull(ShizukuShell.parseBinarySetting(""))
        assertNull(ShizukuShell.parseBinarySetting("2"))

        assertEquals(
            "settings put global wifi_scan_always_enabled 0",
            ShizukuShell.buildGlobalBinarySettingCommand("wifi_scan_always_enabled", false)
        )
        assertEquals(
            "settings put global ble_scan_always_enabled 1",
            ShizukuShell.buildGlobalBinarySettingCommand("ble_scan_always_enabled", true)
        )
        assertNull(ShizukuShell.buildGlobalBinarySettingCommand("adb_enabled", false))
    }

    @Test
    fun trimRamCommand_enforcesSafetyWhitelist() {
        assertEquals(
            "am kill com.facebook.katana && (am send-trim-memory com.facebook.katana COMPLETE 2>/dev/null || true)",
            ShizukuShell.buildTrimRamCommand("com.facebook.katana")
        )
        assertNull(ShizukuShell.buildTrimRamCommand("com.android.systemui"))
        assertNull(ShizukuShell.buildTrimRamCommand("com.mservice.momo"))
        assertNull(ShizukuShell.buildTrimRamCommand("bad;pkg"))
    }

    @Test
    fun gameModeCommand_checksSdkAndValidModes() {
        assertNull(ShizukuShell.buildGameModeCommand("com.dts.freefireth", "performance", 30))
        assertEquals(
            "cmd game mode performance com.dts.freefireth",
            ShizukuShell.buildGameModeCommand("com.dts.freefireth", "performance", 31)
        )
        assertEquals(
            "cmd game mode standard com.dts.freefireth",
            ShizukuShell.buildGameModeCommand("com.dts.freefireth", "standard", 33)
        )
        assertNull(ShizukuShell.buildGameModeCommand("com.dts.freefireth", "ultra", 33))
        assertNull(ShizukuShell.buildGameModeCommand("bad pkg", "performance", 33))
    }

    @Test
    fun refreshRateSettings_parseSetAndRestoreCommands() {
        assertEquals("", ShizukuShell.parseRefreshRateSetting("null\n"))
        assertEquals("", ShizukuShell.parseRefreshRateSetting(""))
        assertEquals("120.0", ShizukuShell.parseRefreshRateSetting("120.0\n"))
        assertEquals("60", ShizukuShell.parseRefreshRateSetting("60"))
        assertNull(ShizukuShell.parseRefreshRateSetting("error"))
        assertNull(ShizukuShell.parseRefreshRateSetting("Setting not found"))

        assertEquals(
            "settings put system min_refresh_rate 60",
            ShizukuShell.buildSetRefreshRateCommand("min_refresh_rate", 60)
        )
        assertEquals(
            "settings put system peak_refresh_rate 120",
            ShizukuShell.buildSetRefreshRateCommand("peak_refresh_rate", 120)
        )
        assertNull(ShizukuShell.buildSetRefreshRateCommand("screen_brightness", 60))
        assertNull(ShizukuShell.buildSetRefreshRateCommand("min_refresh_rate", 15))

        assertEquals(
            "settings delete system min_refresh_rate",
            ShizukuShell.buildRestoreRefreshRateCommand("min_refresh_rate", "")
        )
        assertEquals(
            "settings put system peak_refresh_rate 120.0",
            ShizukuShell.buildRestoreRefreshRateCommand("peak_refresh_rate", "120.0")
        )
        assertEquals(
            "settings put system user_refresh_rate 144",
            ShizukuShell.buildSetRefreshRateCommand("user_refresh_rate", 144)
        )
        assertEquals(
            "settings delete system user_refresh_rate",
            ShizukuShell.buildRestoreRefreshRateCommand("user_refresh_rate", "")
        )
        assertNull(ShizukuShell.buildRestoreRefreshRateCommand("peak_refresh_rate", "120;id"))
    }

    @Test
    fun gameOverlayCommand_buildsCombinedDownscaleAndFpsOnSdk33Plus() {
        assertNull(ShizukuShell.buildGameOverlayCommand("com.dts.freefireth", "0.8", 90, 32))
        assertEquals(
            "device_config put game_overlay com.dts.freefireth mode=2,downscaleFactor=0.8,fps=90 && cmd game mode performance com.dts.freefireth",
            ShizukuShell.buildGameOverlayCommand("com.dts.freefireth", "0.8", 90, 33)
        )
        assertEquals(
            "device_config put game_overlay com.dts.freefireth mode=2,fps=60 && cmd game mode performance com.dts.freefireth",
            ShizukuShell.buildGameOverlayCommand("com.dts.freefireth", "disable", 60, 33)
        )
        assertEquals(
            "device_config delete game_overlay com.dts.freefireth; cmd game reset com.dts.freefireth",
            ShizukuShell.buildGameOverlayCommand("com.dts.freefireth", null, null, 33)
        )
        assertNull(ShizukuShell.buildGameOverlayCommand("com.dts.freefireth", "0.8", 999, 33))
    }

    @Test
    fun cachedTrimParserAndSafety_extractsOnlySafeCachedNonChatApps() {
        val sampleLru = """
            ACTIVITY MANAGER LRU PROCESSES (dumpsys activity lru)
              #70: fg     TOP  LCMN 3864:com.garena.ffvn/u0a388 act:activities
              #65: cch+ 5 CEM  ---- 17404:ch.protonvpn.android:quick_tile_service/u0a374
              #63: cch+ 5 CEM  ---- 17097:advanced.scientific.calculator.calc991.plus/u0a265
              #57: cch+25 CEM  ---- 17291:com.android.htmlviewer:remote/u0a139
              #56: cch+25 CEM  ---- 17246:com.android.camera/u0a91
              #54: svc    SVC  ---- 16941:com.whatsapp/u0a249
              #50: cch+45 CEM  ---- 13297:tw.nekomimi.nekogram/u999a382
              #47: cch+55 CEM  ---- 16148:com.cloudflare.onedotonedotonedotone/u0a309
              #44: prcp   FGS  ---N 32222:moe.shizuku.privileged.api/u0a385
              #34: cch+65 SVC  ---- 23846:com.qualcomm.telephony/u0a222
        """.trimIndent()

        val parsed = ShizukuShell.parseCachedTrimPackages(sampleLru)
        assertEquals(
            listOf(
                "ch.protonvpn.android",
                "advanced.scientific.calculator.calc991.plus",
                "com.android.htmlviewer",
                "com.android.camera",
                "tw.nekomimi.nekogram",
                "com.cloudflare.onedotonedotonedotone"
            ),
            parsed
        )

        val safe = parsed.filter {
            ShizukuShell.isSafeForAutoCachedTrim(it, null, setOf("com.garena.ffvn"))
        }
        assertEquals(
            listOf(
                "advanced.scientific.calculator.calc991.plus",
                "com.android.htmlviewer",
                "com.android.camera"
            ),
            safe
        )
        assertEquals(
            "(am kill advanced.scientific.calculator.calc991.plus 2>/dev/null || true); (am kill com.android.camera 2>/dev/null || true); (pm trim-caches 512M 2>/dev/null || true)",
            ShizukuShell.buildBatchCachedTrimCommand(listOf("advanced.scientific.calculator.calc991.plus", "com.android.camera", "com.mbmobile"))
        )
    }

    @Test
    fun miuiPerfSettings_parseAndRestoreCommands() {
        assertEquals("", ShizukuShell.parseSystemBinarySetting("null\n"))
        assertEquals("0", ShizukuShell.parseSystemBinarySetting("0"))
        assertEquals("1", ShizukuShell.parseSystemBinarySetting("1\n"))
        assertNull(ShizukuShell.parseSystemBinarySetting("error"))
        assertNull(ShizukuShell.parseSystemBinarySetting("2"))

        assertEquals(
            "settings delete system POWER_PERFORMANCE_MODE_OPEN",
            ShizukuShell.buildRestoreSystemBinaryCommand("POWER_PERFORMANCE_MODE_OPEN", "")
        )
        assertEquals(
            "settings put system POWER_BALANCED_MODE_OPEN 1",
            ShizukuShell.buildRestoreSystemBinaryCommand("POWER_BALANCED_MODE_OPEN", "1")
        )
        assertEquals(
            "settings put system speed_mode 0",
            ShizukuShell.buildRestoreSystemBinaryCommand("speed_mode", "0")
        )
        assertNull(ShizukuShell.buildRestoreSystemBinaryCommand("screen_brightness", "0"))
    }

    @Test
    fun uiEffectSettings_parseAndRestoreCommands() {
        assertEquals("", ShizukuShell.parseUiEffectSetting("null\n"))
        assertEquals("0", ShizukuShell.parseUiEffectSetting("0"))
        assertEquals("0.5", ShizukuShell.parseUiEffectSetting("0.5\n"))
        assertNull(ShizukuShell.parseUiEffectSetting("error"))
        assertNull(ShizukuShell.parseUiEffectSetting("0.5;id"))

        assertEquals(
            "settings delete global disable_window_blurs",
            ShizukuShell.buildRestoreUiEffectCommand("disable_window_blurs", "")
        )
        assertEquals(
            "settings put global animator_duration_scale 0.5",
            ShizukuShell.buildRestoreUiEffectCommand("animator_duration_scale", "0.5")
        )
        assertNull(ShizukuShell.buildRestoreUiEffectCommand("unknown_key", "0.5"))
    }

    @Test
    fun parseTopRamPackages_aggregatesSubprocessesAndSortsByMb() {
        val samplePs = """
               RSS ARGS
              3488 init second_stage
                 0 [kthreadd]
            180000 com.android.chrome
             90000 com.android.chrome:privileged_process0
            240000 com.facebook.katana
             20000 com.small.app
        """.trimIndent()

        val top = ShizukuShell.parseTopRamPackages(samplePs, minMb = 40)
        assertEquals(
            listOf(
                "com.android.chrome" to 263,
                "com.facebook.katana" to 234
            ),
            top
        )
    }

    @Test
    fun buildCmdGameSetCommand_checksSdkValidationAndReset() {
        assertNull(ShizukuShell.buildCmdGameSetCommand("com.dts.freefireth", "0.8", 90, 33))
        assertEquals(
            "cmd game set --mode performance --downscale 0.8 --fps 90 com.dts.freefireth",
            ShizukuShell.buildCmdGameSetCommand("com.dts.freefireth", "0.8", 90, 34)
        )
        assertEquals(
            "cmd game set --mode performance --downscale 0.75 com.dts.freefireth",
            ShizukuShell.buildCmdGameSetCommand("com.dts.freefireth", "0.75", null, 36)
        )
        assertEquals(
            "cmd game set --mode performance --fps 60 com.dts.freefireth",
            ShizukuShell.buildCmdGameSetCommand("com.dts.freefireth", "disable", 60, 37)
        )
        assertEquals(
            "cmd game reset com.dts.freefireth",
            ShizukuShell.buildCmdGameSetCommand("com.dts.freefireth", null, null, 35)
        )
        assertNull(ShizukuShell.buildCmdGameSetCommand("bad pkg", "0.8", 90, 34))
        assertNull(ShizukuShell.buildCmdGameSetCommand("com.dts.freefireth", "1.5", 90, 34))
        assertNull(ShizukuShell.buildCmdGameSetCommand("com.dts.freefireth", "0.8", 10, 34))
    }

    @Test
    fun parseDownscaleState_supportsAndroid12To17Formats() {
        val pkg = "com.garena.ffvn"
        val android14ListModes = """
            $pkg:
              mode: performance (2)
              downscaleFactor=0.75
        """.trimIndent()
        assertEquals("APPLIED:0.75", ShizukuShell.parseDownscaleState(android14ListModes, pkg))

        val android16Disabled = """
            $pkg:
              mode: standard
              downscale: disabled
        """.trimIndent()
        assertEquals("NOT_APPLIED", ShizukuShell.parseDownscaleState(android16Disabled, pkg))
    }

    @Test
    fun parseCachedTrimPackages_supportsAndroid11To17LruSpacing() {
        val lru = """
              #12: cch+5 CAC ---- 1001:com.example.reader/u0a120
              #11: cch CEM 1002:com.example.notes:bg/u0a121
              #10: cch+ 10 CEM ---- 1003:com.example.music/u0a122
        """.trimIndent()
        assertEquals(
            listOf("com.example.reader", "com.example.notes", "com.example.music"),
            ShizukuShell.parseCachedTrimPackages(lru)
        )
    }

    @Test
    fun buildRestoreMiuiPerformanceCommand_resetsPerfAndSpeedBeforeBalancedAndDefaultsEmpty() {
        val ordered = ShizukuShell.buildRestoreMiuiPerformanceCommand("1", "0", "0").getOrNull()
        assertEquals(
            "settings put system POWER_PERFORMANCE_MODE_OPEN 0 && " +
                "settings put system speed_mode 0 && " +
                "settings put system POWER_BALANCED_MODE_OPEN 1",
            ordered
        )
        val defaulted = ShizukuShell.buildRestoreMiuiPerformanceCommand("", "", "").getOrNull()
        assertEquals(ordered, defaulted)
        assertTrue(ShizukuShell.buildRestoreMiuiPerformanceCommand("1", "invalid", "0").isFailure)
    }

    @Test
    fun isPackageRunning_rejectsInvalidPackageName() = runBlocking {
        assertFalse(ShizukuShell.isPackageRunning("bad pkg"))
        assertFalse(ShizukuShell.isPackageRunning("com.example.app;id"))
    }
}
