package com.optimizer.gameboost.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceCapabilitiesTest {
    @Test
    fun sdkFeatureMatrix_coversAndroid11To17() {
        val expectedLegacy = setOf(31, 32)
        for (sdk in 30..37) {
            val caps = DeviceCapabilities(sdk, DeviceCapabilities.OemFamily.OTHER)
            assertEquals(sdk in expectedLegacy, caps.supportsLegacyDownscale)
            assertEquals(sdk >= 31, caps.supportsGameMode)
            assertEquals(sdk >= 33, caps.supportsGameOverlay)
            assertEquals(sdk >= 31, caps.supportsDownscale)
            assertEquals(sdk >= 33, caps.supportsFpsCap)
            assertEquals(sdk >= 33, caps.supportsPostNotificationsRuntime)
            assertEquals(sdk >= 31, caps.supportsWindowBlurSetting)
            assertFalse(caps.isXiaomi)
        }
        assertFalse(DeviceCapabilities(30, DeviceCapabilities.OemFamily.OTHER).supportsDownscale)
        assertTrue(DeviceCapabilities(30, DeviceCapabilities.OemFamily.OTHER, supportsCmdGameSet = true).supportsDownscale)
        assertTrue(DeviceCapabilities(36, DeviceCapabilities.OemFamily.XIAOMI).isXiaomi)
    }

    @Test
    fun detectOemFamily_mapsMajorManufacturers() {
        assertEquals(DeviceCapabilities.OemFamily.XIAOMI, DeviceCapabilities.detectOemFamily("Xiaomi", "Redmi"))
        assertEquals(DeviceCapabilities.OemFamily.XIAOMI, DeviceCapabilities.detectOemFamily("Xiaomi", "POCO"))
        assertEquals(DeviceCapabilities.OemFamily.SAMSUNG, DeviceCapabilities.detectOemFamily("samsung", "samsung"))
        assertEquals(DeviceCapabilities.OemFamily.OPPO_ONEPLUS_REALME, DeviceCapabilities.detectOemFamily("OnePlus", "OnePlus"))
        assertEquals(DeviceCapabilities.OemFamily.OPPO_ONEPLUS_REALME, DeviceCapabilities.detectOemFamily("OPPO", "realme"))
        assertEquals(DeviceCapabilities.OemFamily.VIVO, DeviceCapabilities.detectOemFamily("vivo", "iQOO"))
        assertEquals(DeviceCapabilities.OemFamily.PIXEL_AOSP, DeviceCapabilities.detectOemFamily("Google", "google"))
        assertEquals(DeviceCapabilities.OemFamily.OTHER, DeviceCapabilities.detectOemFamily("UnknownVendor", "Unknown"))
    }

    @Test
    fun detectCmdGameSetSupport_requiresSetSubcommandAndFlags() {
        val android14Help = """
            Game manager (game) commands:
              help
              downscale [ratio] <PACKAGE_NAME>
              mode [--user <USER_ID>] [1|2|3|standard|performance|battery] <PACKAGE_NAME>
              set [options] <PACKAGE_NAME>
                  --mode [2|3|performance|battery]
                  --downscale [0.3|0.35|0.4|...|disable]
                  --fps [30|45|60|90|120|disable]
              reset [--mode [2|3|performance|battery] --user <USER_ID>] <PACKAGE_NAME>
        """.trimIndent()
        assertTrue(DeviceCapabilities.detectCmdGameSetSupport(android14Help))

        val android12Help = """
            Game manager (game) commands:
              help
              downscale [ratio] <PACKAGE_NAME>
              mode [1|2|3|standard|performance|battery] <PACKAGE_NAME>
        """.trimIndent()
        assertFalse(DeviceCapabilities.detectCmdGameSetSupport(android12Help))
        assertFalse(DeviceCapabilities.detectCmdGameSetSupport(""))
        assertFalse(DeviceCapabilities.detectCmdGameSetSupport("  set something unrelated"))
    }
}
