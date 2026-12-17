package com.optimizer.gameboost.engine

/** Đọc tỉ lệ khung hình giật từ output của `dumpsys gfxinfo <pkg>`. */
object GfxInfoParser {
    private val JANKY = Regex("""Janky frames:\s*\d+\s*\(([\d.]+)%\)""")

    /** Trả về phần trăm Janky frames, hoặc null nếu output không có dữ liệu. */
    fun parseJankPercent(output: String): Float? =
        JANKY.find(output)?.groupValues?.get(1)?.toFloatOrNull()
}
