package com.optimizer.gameboost.shizuku

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MiuiDiagnosticsTest {

    @Test
    fun appOpLine_matchesPlainAndMiuiPrefixedLines() {
        val cases = listOf(
            "10021: allow" to ("10021" to "allow"),
            "MIUIOP_10008=ignore" to ("10008" to "ignore"),
            "MIUIOP(10021): deny" to ("10021" to "deny"),
            "MIUIOP (10008) : default" to ("10008" to "default")
        )

        cases.forEach { (line, expected) ->
            val match = MiuiDiagnostics.APP_OP_LINE.find(line)
            assertTrue("Expected APP_OP_LINE to match: $line", match != null)
            assertEquals(expected.first, match!!.groupValues[1])
            assertEquals(expected.second, match.groupValues[2])
        }
    }

    @Test
    fun appOpLine_requiresAStartOfLine() {
        assertNull(MiuiDiagnostics.APP_OP_LINE.find("prefix: 10021: allow"))
        assertNull(MiuiDiagnostics.APP_OP_LINE.find("not-an-appop-line"))
    }

    @Test
    fun appOpInline_matchesEmbeddedAppOpsAndAllPolicyWords() {
        val output = "result: MIUIOP_10021=allow; MIUIOP(10008): ignore; 10021: deny; 10008=default"
        val matches = MiuiDiagnostics.APP_OP_INLINE.findAll(output).toList()

        assertEquals(4, matches.size)
        assertEquals("10021", matches[0].groupValues[1])
        assertEquals("allow", matches[0].groupValues[2])
        assertEquals("10008", matches[1].groupValues[1])
        assertEquals("ignore", matches[1].groupValues[2])
        assertEquals("10021", matches[2].groupValues[1])
        assertEquals("deny", matches[2].groupValues[2])
        assertEquals("10008", matches[3].groupValues[1])
        assertEquals("default", matches[3].groupValues[2])
    }

    @Test
    fun fromOutputs_parsesLineBasedAppOps() {
        val report = MiuiDiagnostics.fromOutputs(
            Result.success("""
                AppOps state:
                  10021: allow
                  MIUIOP (10008) : ignore
            """.trimIndent()),
            Result.success("1\n"),
            Result.success("ACCESS_NOTIFICATION_POLICY: allow")
        )

        assertEquals("allow", report.appOp10021.value)
        assertEquals("ignore", report.appOp10008.value)
        assertEquals("1", report.zenMode.value)
        assertEquals("allow", report.notificationPolicyPermission.value)
    }

    @Test
    fun fromOutputs_parsesInlineAppOpsWhenNoLineMatchExists() {
        val report = MiuiDiagnostics.fromOutputs(
            Result.success("appops result => MIUIOP_10021=deny, MIUIOP(10008): default"),
            Result.success("0"),
            Result.success("ignore")
        )

        assertEquals("deny", report.appOp10021.value)
        assertEquals("default", report.appOp10008.value)
        assertEquals("0", report.zenMode.value)
        assertEquals("ignore", report.notificationPolicyPermission.value)
    }

    @Test
    fun fromOutputs_missingOrEmptyAppOpsAreUnknownWithoutCrashing() {
        val report = MiuiDiagnostics.fromOutputs(
            Result.success(""),
            Result.success("3"),
            Result.success("")
        )

        assertFalse(report.appOp10021.isKnown)
        assertFalse(report.appOp10008.isKnown)
        assertTrue(report.appOp10021.reason!!.contains("10021"))
        assertTrue(report.appOp10008.reason!!.contains("10008"))
        assertFalse(report.notificationPolicyPermission.isKnown)
    }

    @Test
    fun fromOutputs_missingOneMiuiOpDoesNotAffectTheOther() {
        val report = MiuiDiagnostics.fromOutputs(
            Result.success("MIUIOP_10021=allow"),
            Result.success("2"),
            Result.success("default")
        )

        assertEquals("allow", report.appOp10021.value)
        assertFalse(report.appOp10008.isKnown)
    }

    @Test
    fun policyValue_parsesAllowIgnoreDenyAndDefault() {
        listOf("allow", "ignore", "deny", "default").forEach { state ->
            val report = MiuiDiagnostics.fromOutputs(
                Result.success(""),
                Result.success("0"),
                Result.success("ACCESS_NOTIFICATION_POLICY: $state")
            )
            assertEquals(state, report.notificationPolicyPermission.value)
        }
    }

    @Test
    fun policyValue_acceptsOtherAppOpsStateAndRejectsEmptyOutput() {
        val errored = MiuiDiagnostics.fromOutputs(
            Result.success(""), Result.success("0"), Result.success("mode=errored")
        )
        assertEquals("errored", errored.notificationPolicyPermission.value)

        val empty = MiuiDiagnostics.fromOutputs(
            Result.success(""), Result.success("0"), Result.success("")
        )
        assertFalse(empty.notificationPolicyPermission.isKnown)
    }

    @Test
    fun fromOutputs_representsShellFailuresAsUnknown() {
        val report = MiuiDiagnostics.fromOutputs(
            Result.failure(IllegalStateException("appops failed")),
            Result.failure(IllegalStateException("zen failed")),
            Result.failure(IllegalStateException("policy failed"))
        )

        assertFalse(report.appOp10021.isKnown)
        assertFalse(report.appOp10008.isKnown)
        assertFalse(report.zenMode.isKnown)
        assertFalse(report.notificationPolicyPermission.isKnown)
    }
}
