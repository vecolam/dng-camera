package com.vecolam.dngcamera.camera

import androidx.compose.ui.geometry.Offset
import org.junit.Assert.assertEquals
import org.junit.Test

/** The loupe window stays whole in the viewfinder, the spot it shows may be anywhere in the picture. */
class LoupeGeometryTest {
    @Test
    fun theLoupeTakesTheSameShareInBothOrientations() {
        assertEquals(432f, LoupeGeometry.diameter(1440, 1080), 0.01f)
        assertEquals(432f, LoupeGeometry.diameter(1080, 1440), 0.01f)
        assertEquals(288f, LoupeGeometry.diameter(960, 720), 0.01f)
    }

    @Test
    fun atTheEdgeOnlyTheWindowIsHeldBack() {
        val corner = LoupeGeometry.insideView(Offset(1500f, -20f), 1440, 1080)
        assertEquals(Offset(1440f, 0f), corner)
        assertEquals(Offset(1224f, 216f), LoupeGeometry.windowCenter(corner, 216f, 1440, 1080))
        assertEquals(Offset(700f, 500f), LoupeGeometry.windowCenter(Offset(700f, 500f), 216f, 1440, 1080))
    }

    @Test
    fun theEmptyPartBeyondTheEdgeIsNotMeasured() {
        // In the middle of the picture the center of the crop is measured
        assertEquals(50, LoupeGeometry.measuredStart(144, 44, 0, 144))
        // The spot at the left edge: the picture starts in the middle of the crop
        assertEquals(72, LoupeGeometry.measuredStart(144, 44, 72, 144))
        // At the right edge it ends there
        assertEquals(28, LoupeGeometry.measuredStart(144, 44, 0, 72))
    }
}
