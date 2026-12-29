package com.vecolam.dngcamera

import com.vecolam.dngcamera.camera.LoupeFocusCheck
import com.vecolam.dngcamera.camera.LoupeFocusVerdict
import com.vecolam.dngcamera.camera.LoupeSharpness
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Loupe focus check: green only when the lens ended at the sharpest point of the loupe center. */
class LoupeFocusCheckTest {

    /** Vertical stripes with an edge softened over [blur] pixels. */
    private fun stripes(size: Int, blur: Int, brightness: Int = 200): IntArray = IntArray(size * size) { i ->
        val x = i % size
        val phase = x % 16
        val t = when {
            blur == 0 -> if (phase < 8) 1f else 0f
            phase < 8 -> (phase.toFloat() / blur).coerceAtMost(1f)
            else -> (1f - (phase - 8).toFloat() / blur).coerceAtLeast(0f)
        }
        val v = (20 + t * (brightness - 20)).toInt()
        (0xFF shl 24) or (v shl 16) or (v shl 8) or v
    }

    @Test
    fun sharpEdgeMeasuresHigherThanBlurred() {
        val sharp = LoupeSharpness.of(stripes(64, 0), 64, 64)
        val soft = LoupeSharpness.of(stripes(64, 6), 64, 64)
        assertTrue("sharp $sharp vs soft $soft", sharp > 2 * soft)
    }

    @Test
    fun sharpnessDoesNotDependOnExposure() {
        val bright = LoupeSharpness.of(stripes(64, 2, brightness = 240), 64, 64)
        val dark = LoupeSharpness.of(stripes(64, 2, brightness = 120), 64, 64)
        assertTrue("bright $bright vs dark $dark", bright / dark in 0.5f..2f)
    }

    @Test
    fun endingAtThePeakIsSharp() {
        val search = listOf(0.10f, 0.20f, 0.40f, 0.80f, 0.90f, 0.60f, 0.85f)
        assertEquals(LoupeFocusVerdict.SHARP, LoupeFocusCheck.evaluate(search, listOf(0.88f, 0.90f, 0.87f)).verdict)
    }

    @Test
    fun passingThePeakAndStoppingElsewhereIsBlurred() {
        // The phone focused on something else: the loupe center was sharp on the way, but not at the end
        val search = listOf(0.10f, 0.40f, 0.90f, 0.95f, 0.50f, 0.30f)
        assertEquals(LoupeFocusVerdict.BLURRED, LoupeFocusCheck.evaluate(search, listOf(0.30f, 0.31f, 0.29f)).verdict)
    }

    @Test
    fun slightlyBelowThePeakOnALowDetailSurfaceIsNotRed() {
        // Honor log: final 0.27, peak 0.32, low 0.18 - frame noise, not a missed focus
        val search = listOf(0.18f, 0.20f, 0.30f, 0.34f, 0.30f)
        val verdict = LoupeFocusCheck.evaluate(search, listOf(0.265f, 0.27f)).verdict
        assertTrue(verdict != LoupeFocusVerdict.BLURRED)
    }

    @Test
    fun aSmallChangeInASharpDistantPictureIsNotRed() {
        // S23 3x: branches moving in the wind, the photos were as sharp as with full auto
        val tree = LoupeFocusCheck.evaluate(listOf(0.1060f, 0.1100f, 0.1178f, 0.1178f, 0.1058f), listOf(0.1061f, 0.1061f))
        assertTrue(tree.verdict != LoupeFocusVerdict.BLURRED)
        // A real miss: 73 % of the peak
        val missed = LoupeFocusCheck.evaluate(listOf(0.1287f, 0.1287f, 0.1838f, 0.1838f), listOf(0.1346f, 0.1346f))
        assertEquals(LoupeFocusVerdict.BLURRED, missed.verdict)
    }

    @Test
    fun aPlainKeyIsNotSharp() {
        // Honor screenshot: the loupe on a plain key cap, blurred, but noise changed the value by 11 %
        val search = listOf(0.0032f, 0.0045f, 0.0058f, 0.0060f)
        assertEquals(LoupeFocusVerdict.UNKNOWN, LoupeFocusCheck.evaluate(search, listOf(0.0059f, 0.0059f)).verdict)
    }

    @Test
    fun aFineGridSharpOnlyDuringTheSearchIsBlurred() {
        val search = listOf(0.0008f, 0.0030f, 0.0052f, 0.0054f, 0.0030f, 0.0008f)
        assertEquals(LoupeFocusVerdict.BLURRED, LoupeFocusCheck.evaluate(search, listOf(0.0006f, 0.0006f)).verdict)
        // Stopped only partly out of focus
        val partly = listOf(0.0012f, 0.0040f, 0.0069f, 0.0050f)
        assertEquals(LoupeFocusVerdict.BLURRED, LoupeFocusCheck.evaluate(partly, listOf(0.0030f, 0.0030f)).verdict)
        // Stopped sharp enough
        assertEquals(LoupeFocusVerdict.UNKNOWN, LoupeFocusCheck.evaluate(partly, listOf(0.0063f, 0.0063f)).verdict)
    }

    @Test
    fun theSharpestFrameKeepsItsLensDistance() {
        var now = 0L
        val check = LoupeFocusCheck { now }
        check.start()
        listOf(0.01f to 3f, 0.09f to 4.8f, 0.02f to 6f, 0.02f to 6.4f, 0.02f to 6.4f).forEach { (value, distance) ->
            now += 100
            check.add(value, distance)
        }
        assertEquals(4.8f, check.finish(400L).peakDistance!!, 0.001f)
    }

    /** Feeds a search of (sharpness, brightness) frames and a final position, 100 ms apart. */
    private fun verdictOf(search: List<Pair<Float, Float>>, final: List<Pair<Float, Float>>): LoupeFocusVerdict {
        var now = 0L
        val check = LoupeFocusCheck { now }
        check.start()
        (search + final).forEach { (value, brightness) ->
            now += 100
            check.add(value, 0.23f, brightness)
        }
        return check.finish(search.size * 100L + 50L).verdict
    }

    @Test
    fun anExposureChangeAloneIsNotBlurred() {
        // P30 log: a tap at the edge of a black TV brightened the picture, the lens did not move
        val search = listOf(0.852f to 33f, 0.844f to 33f, 0.833f to 33f, 0.329f to 61f, 0.295f to 65f, 0.269f to 55f, 0.295f to 63f)
        assertTrue(verdictOf(search, listOf(0.293f to 66f, 0.300f to 65f, 0.302f to 65f)) != LoupeFocusVerdict.BLURRED)
    }

    @Test
    fun aMissAfterAnExposureChangeIsStillBlurred() {
        val search = listOf(0.85f to 33f, 0.30f to 61f, 0.90f to 64f, 0.92f to 65f, 0.40f to 65f)
        assertEquals(LoupeFocusVerdict.BLURRED, verdictOf(search, listOf(0.30f to 65f, 0.30f to 66f)))
    }

    @Test
    fun noDetailInTheCenterIsUnknown() {
        val search = listOf(0.050f, 0.052f, 0.049f, 0.051f)
        assertEquals(LoupeFocusVerdict.UNKNOWN, LoupeFocusCheck.evaluate(search, listOf(0.050f, 0.051f)).verdict)
    }

    @Test
    fun aShortSearchNearFocusIsStillSharp() {
        // The lens was almost in focus: the sharpness changed only by about 10 %
        val search = listOf(0.218f, 0.230f, 0.250f, 0.262f)
        assertEquals(LoupeFocusVerdict.SHARP, LoupeFocusCheck.evaluate(search, listOf(0.249f, 0.250f)).verdict)
    }

    @Test
    fun littleDetailWithAClearPeakIsSharp() {
        // Little detail, but enough to judge: the sharpness rose clearly (Honor log, 0.74 dpt)
        val search = listOf(0.0025f, 0.006f, 0.011f, 0.0137f)
        assertEquals(LoupeFocusVerdict.SHARP, LoupeFocusCheck.evaluate(search, listOf(0.0128f, 0.013f)).verdict)
    }

    @Test
    fun tooFewFinalFramesIsUnknown() {
        assertEquals(LoupeFocusVerdict.UNKNOWN, LoupeFocusCheck.evaluate(listOf(0.1f, 0.9f), listOf(0.9f)).verdict)
    }

    @Test
    fun samplesAreSplitByTime() {
        var now = 0L
        val check = LoupeFocusCheck { now }
        check.start()
        listOf(0.1f, 0.5f, 1.0f, 0.4f).forEach { now += 40; check.add(it) }
        val settledAt = now + 1
        listOf(0.4f, 0.41f, 0.39f).forEach { now += 40; check.add(it) }
        assertEquals(LoupeFocusVerdict.BLURRED, check.finish(settledAt).verdict)
        // After finishing nothing is recorded until the next search
        check.add(5f)
        assertEquals(LoupeFocusVerdict.UNKNOWN, check.finish(0L).verdict)
    }
}
