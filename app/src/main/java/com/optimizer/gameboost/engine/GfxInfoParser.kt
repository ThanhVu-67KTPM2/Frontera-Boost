package com.optimizer.gameboost.engine

/** Đọc tỉ lệ khung hình giật từ output của `dumpsys gfxinfo <pkg>`. */
object GfxInfoParser {
    private val JANKY = Regex("""Janky frames:\s*\d+\s*\(([\d.]+)%\)""")

    /** Trả về phần trăm Janky frames hợp lệ trong [0..100], hoặc null nếu output thiếu/lỗi. */
    fun parseJankPercent(output: String): Float? =
        JANKY.find(output)?.groupValues?.get(1)?.toFloatOrNull()
            ?.takeIf { it.isFinite() && it in 0f..100f }
}
