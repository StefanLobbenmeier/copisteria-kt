package io.github.stefanlobbenmeier.copisteria

import kotlin.test.Test
import kotlin.test.assertEquals

class StaffFinderTest {
    @Test
    fun weightedCenterMatchesPythonOnAScannedStaffLine() {
        val start = 1407
        val rowInk = listOf(534, 554, 556, 556, 559, 2104, 2106, 2106, 2107)
        val coverage = DoubleArray(start + rowInk.size)
        rowInk.forEachIndexed { index, ink -> coverage[start + index] = ink / 2480.0 }

        assertEquals(1412.3947415489176, StaffFinder.lineCenter(coverage, start, coverage.size))
    }
}
