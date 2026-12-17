package com.optimizer.gameboost.shizuku

import kotlinx.coroutines.async

/** A read-only value returned by a MIUI diagnostic query. */
data class MiuiDiagnosticValue(
    val value: String?,
    val reason: String? = null
) {
    val isKnown: Boolean get() = value != null
}

/**
 * Snapshot of the MIUI controls relevant to a gaming profile.
 * A null value is intentional: it means the shell could not establish the state.
 */
data class MiuiDiagnosticsReport(
    val appOp10021: MiuiDiagnosticValue,
    val appOp10008: MiuiDiagnosticValue,
    val zenMode: MiuiDiagnosticValue,
    val notificationPolicyPermission: MiuiDiagnosticValue
)

/** Read-only MIUI/AppOps diagnostics. This class never changes device state. */
object MiuiDiagnostics {
    private val PACKAGE_NAME = Regex("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+$")
    // Khớp: "10021: ignore", "MIUIOP_10021=deny", "MIUIOP(10021): ignore", "MIUIOP (10008) : allow".
    internal val APP_OP_LINE = Regex("(?im)^\\s*(?:MIUIOP[_\\s]*)?\\(?\\s*(10021|10008)\\s*\\)?\\s*[:=]?\\s*([A-Za-z_]+)")
    internal val APP_OP_INLINE = Regex("(?i)(?<![A-Za-z0-9_])(?:MIUIOP[_\\s]*)?\\(?\\s*(10021|10008)\\s*\\)?\\s*[:=]?\\s*([A-Za-z_]+)")

    /**
     * Reads appops, notification-policy permission and zen_mode concurrently where possible.
     * Shell failures are represented as unknown values and are never propagated to callers.
     */
    suspend fun diagnose(pkg: String): MiuiDiagnosticsReport {
        if (!PACKAGE_NAME.matches(pkg)) {
            val reason = "Package không hợp lệ"
            return unknownReport(reason)
        }

        return try {
            kotlinx.coroutines.coroutineScope {
                val appOpsD = async { safeExec("appops get $pkg") }
                val zenD = async { safeExec("settings get global zen_mode") }
                val policyD = async { safeExec("appops get $pkg ACCESS_NOTIFICATION_POLICY") }
                fromOutputs(appOpsD.await(), zenD.await(), policyD.await())
            }
        } catch (t: Throwable) {
            unknownReport(reasonOf(t))
        }
    }

    /** Pure parsing step (unit-testable). */
    internal fun fromOutputs(
        appOps: Result<String>,
        zen: Result<String>,
        policy: Result<String>
    ) = MiuiDiagnosticsReport(
        appOp10021 = appOpValue(appOps, "10021"),
        appOp10008 = appOpValue(appOps, "10008"),
        zenMode = zenValue(zen),
        notificationPolicyPermission = policyValue(policy)
    )

    private suspend fun safeExec(command: String): Result<String> = try {
        ShizukuShell.exec(command)
    } catch (t: Throwable) {
        Result.failure(t)
    }

    private fun appOpValue(result: Result<String>, op: String): MiuiDiagnosticValue {
        if (result.isFailure) return unknown("appops get lỗi: ${reasonOf(result.exceptionOrNull())}")
        val output = result.getOrNull().orEmpty()
        val match = APP_OP_LINE.findAll(output).firstOrNull { it.groupValues[1] == op }
            ?: APP_OP_INLINE.findAll(output).firstOrNull { it.groupValues[1] == op }
        return if (match == null) {
            unknown("Không tìm thấy MIUIOP $op trong output appops")
        } else {
            MiuiDiagnosticValue(match.groupValues[2].lowercase())
        }
    }

    private fun zenValue(result: Result<String>): MiuiDiagnosticValue {
        if (result.isFailure) return unknown("Đọc zen_mode lỗi: ${reasonOf(result.exceptionOrNull())}")
        val raw = result.getOrNull().orEmpty().trim()
        val mode = raw.lines().firstOrNull()?.trim()?.toIntOrNull()
        return if (mode != null && mode in 0..3) {
            MiuiDiagnosticValue(mode.toString())
        } else {
            unknown("zen_mode không hợp lệ hoặc bị MIUI chặn: '$raw'")
        }
    }

    private fun policyValue(result: Result<String>): MiuiDiagnosticValue {
        if (result.isFailure) {
            return unknown(
                "Không đọc được ACCESS_NOTIFICATION_POLICY: ${reasonOf(result.exceptionOrNull())}"
            )
        }
        val output = result.getOrNull().orEmpty()
        val state = Regex("(?i)\\b(allow|deny|foreground|ignore|default|errored)\\b")
            .find(output)?.value?.lowercase()
        return if (state != null) {
            MiuiDiagnosticValue(state)
        } else {
            unknown("Không xác định được quyền ACCESS_NOTIFICATION_POLICY từ output appops")
        }
    }

    private fun unknown(reason: String) = MiuiDiagnosticValue(value = null, reason = reason)

    private fun unknownReport(reason: String) = MiuiDiagnosticsReport(
        appOp10021 = unknown(reason),
        appOp10008 = unknown(reason),
        zenMode = unknown(reason),
        notificationPolicyPermission = unknown(reason)
    )

    private fun reasonOf(error: Throwable?): String =
        error?.message?.takeIf { it.isNotBlank() } ?: error?.javaClass?.simpleName ?: "unknown shell error"
}
