package com.vecolam.dngcamera.camera

import android.graphics.Rect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class LogicalMeteringTest {
    private val tele = Rect(0, 0, 3648, 2736)
    private val logical = Rect(0, 0, 4080, 3060)

    /** How the S23 reads an area sent to the logical camera on its 3x lens (from its diagnostic log). */
    private fun usedByS23(sent: Rect) = Rect(
        ((sent.left - 2040) * 2.5625f + 1824).toInt(), ((sent.top - 1530) * 2.5625f + 1368).toInt(),
        ((sent.right - 2040) * 2.5625f + 1824).toInt(), ((sent.bottom - 1530) * 2.5625f + 1368).toInt()
    )

    @Test
    fun theModelMatchesTheAreasFromTheLog() {
        val used = usedByS23(Rect(1853, 1603, 2157, 1831))
        assertTrue("$used", abs(used.left - 1345) <= 2 && abs(used.top - 1555) <= 2)
        assertTrue("$used", abs(used.right - 2124) <= 2 && abs(used.bottom - 2140) <= 2)
    }

    @Test
    fun aTapOnTheTeleLensIsUsedWhereItWasTapped() {
        // Center, a tap from the log, the loupe from the log, a corner; the scale from the lens data is about 1 % off
        for (tap in listOf(Rect(1672, 1254, 1976, 1482), Rect(2737, 2026, 3041, 2254), Rect(942, 1206, 1056, 1290), Rect(0, 0, 304, 228))) {
            val used = usedByS23(CameraUtils.toLogicalArea(tap, tele, logical, 2.59f))
            assertTrue("$tap used as $used", abs(used.centerX() - tap.centerX()) <= 25 && abs(used.centerY() - tap.centerY()) <= 25)
        }
    }

    @Test
    fun anAreaOutsideTheLogicalImageIsNeverEmpty() {
        val mapped = CameraUtils.toLogicalArea(Rect(0, 0, 200, 150), Rect(0, 0, 4000, 3000), logical, 0.5f)
        assertTrue(!mapped.isEmpty && logical.contains(mapped))
        assertEquals(logical, mapped)
    }
}
