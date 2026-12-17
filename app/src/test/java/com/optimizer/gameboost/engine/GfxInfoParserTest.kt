package com.optimizer.gameboost.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class GfxInfoParserTest {

    @Test
    fun parseJankPercent_extractsPercentageFromDump() {
        val dump = """
            Graphics info for pid 12345 [com.dts.freefireth]:
            Stats since: 123456789ns
            Total frames rendered: 1200
            Janky frames: 36 (3.00%)
            50th percentile: 8ms
        """.trimIndent()

        val result = GfxInfoParser.parseJankPercent(dump)

        assertEquals(3.00f, result!!, 0.001f)
    }

    @Test
    fun parseJankPercent_handlesZeroAndIntegerPercentages() {
        assertEquals(0.0f, GfxInfoParser.parseJankPercent("Janky frames: 0 (0.00%)")!!, 0.001f)
        assertEquals(12.0f, GfxInfoParser.parseJankPercent("Janky frames: 12 (12%)")!!, 0.001f)
    }

    @Test
    fun parseJankPercent_handlesVariableWhitespace() {
        val result = GfxInfoParser.parseJankPercent("Janky frames:   42   (15.75%)")

        assertEquals(15.75f, result!!, 0.001f)
    }

    @Test
    fun parseJankPercent_returnsNullWhenMissingOrMalformed() {
        assertNull(GfxInfoParser.parseJankPercent(""))
        assertNull(GfxInfoParser.parseJankPercent("Total frames rendered: 500"))
        assertNull(GfxInfoParser.parseJankPercent("Janky frames: 10 (abc%)"))
        assertNull(GfxInfoParser.parseJankPercent("Janky frames: 10 (--%)"))
        assertNull(GfxInfoParser.parseJankPercent("Janky frames: 10 (105.0%)"))
        assertNull(GfxInfoParser.parseJankPercent("Janky frames: 10 (-1.5%)"))
        assertNull(GfxInfoParser.parseJankPercent("Janky frames: 10 (9999999999999999999999999999999999999999%)"))
    }
}
