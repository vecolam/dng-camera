package com.vecolam.dngcamera.camera

import android.graphics.Bitmap
import android.graphics.Rect
import kotlin.math.max
import kotlin.math.min

/**
 * The phone's "focused" after a tap in the loupe is not reliable: with a small focus area some phones (e.g. Honor)
 * report it at almost any distance, and with a larger one they focus on something else in the frame. So the loupe
 * checks the image itself: during the focus search it measures the contrast in the loupe center, and green is shown
 * only when the lens ended where the center was sharpest.
 */
object LoupeSharpness {
    /** Side of the measured square as a share of the loupe crop (the area around the crosshair). */
    const val CENTER_FRACTION = 0.3f

    /** [brightness]: mean brightness 0..255 of the measured square. */
    data class Reading(val sharpness: Float, val brightness: Float)

    /** Contrast of the center of [bitmap] (within its part [image] that shows the picture); null if it is too small. */
    fun measure(bitmap: Bitmap, fraction: Float = CENTER_FRACTION, image: Rect? = null): Reading? {
        val side = (min(bitmap.width, bitmap.height) * fraction).toInt()
        if (side < 8) return null
        val left = LoupeGeometry.measuredStart(bitmap.width, side, image?.left ?: 0, image?.right ?: bitmap.width)
        val top = LoupeGeometry.measuredStart(bitmap.height, side, image?.top ?: 0, image?.bottom ?: bitmap.height)
        val pixels = IntArray(side * side)
        bitmap.getPixels(pixels, 0, side, left, top, side, side)
        return read(pixels, side, side)
    }

    /**
     * Mean squared gradient of the luminance divided by the squared mean brightness, so the value
     * does not depend on exposure. A sharp edge gives a much higher value than the same edge blurred.
     */
    fun of(pixels: IntArray, width: Int, height: Int): Float = read(pixels, width, height).sharpness

    private fun read(pixels: IntArray, width: Int, height: Int): Reading {
        val luma = FloatArray(pixels.size)
        var sum = 0.0
        for (i in pixels.indices) {
            val p = pixels[i]
            val y = (((p shr 16) and 0xFF) * 77 + ((p shr 8) and 0xFF) * 150 + (p and 0xFF) * 29) / 256f
            luma[i] = y
            sum += y
        }
        val mean = sum / pixels.size
        var energy = 0.0
        var count = 0
        for (y in 1 until height - 1) {
            for (x in 1 until width - 1) {
                val i = y * width + x
                val gx = luma[i + 1] - luma[i - 1]
                val gy = luma[i + width] - luma[i - width]
                energy += gx * gx + gy * gy
                count++
            }
        }
        if (count == 0) return Reading(0f, mean.toFloat())
        return Reading((energy / count / (mean * mean + 1.0)).toFloat(), mean.toFloat())
    }
}

/** Result of the loupe focus check. */
enum class LoupeFocusVerdict {
    /** The lens ended at the sharpest point of the loupe center. */
    SHARP,
    /** The loupe center was sharper during the search than where the lens ended. */
    BLURRED,
    /** Not enough evidence: too few frames, no detail in the center, or the sharpness hardly changed. */
    UNKNOWN
}

/**
 * Collects loupe center sharpness during a focus search and decides whether the result is really sharp.
 * Thread-safe: samples come from the UI, the decision from the camera coroutine.
 */
class LoupeFocusCheck(private val clock: () -> Long = System::currentTimeMillis) {
    private data class Sample(val atMs: Long, val value: Float, val distance: Float?, val brightness: Float?)

    private val samples = ArrayList<Sample>()
    @Volatile private var recording = false

    /** Start of a focus search: old samples are dropped. */
    @Synchronized
    fun start() {
        samples.clear()
        recording = true
    }

    @Synchronized
    fun add(value: Float, distance: Float? = null, brightness: Float? = null) {
        if (recording) samples.add(Sample(clock(), value, distance, brightness))
    }

    /** Samples since [settledAtMs] show the final lens position, the earlier ones the search. */
    @Synchronized
    fun finish(settledAtMs: Long): Evaluation {
        recording = false
        val (search, final) = samples.partition { it.atMs < settledAtMs }
        samples.clear()
        val result = evaluateSamples(search, final)
        if (result.verdict != LoupeFocusVerdict.BLURRED) return result
        // A tap also sets the exposure. When that changes the brightness of a dark area, its measured sharpness changes
        // too, without any lens movement (P30 at a black TV: brightness 33 to 65, sharpness 0.84 to 0.30). So a blurred
        // result must hold also among the frames as bright as the final ones.
        val finalBrightness = final.mapNotNull { it.brightness }.sorted().let { it.getOrNull(it.size / 2) } ?: return result
        return evaluateSamples(search.filter { isSameBrightness(it.brightness, finalBrightness) }, final)
    }

    private fun evaluateSamples(search: List<Sample>, final: List<Sample>): Evaluation =
        evaluate(search.map { it.value }, final.map { it.value })
            .copy(peakDistance = (search + final).maxByOrNull { it.value }?.distance)

    private fun isSameBrightness(a: Float?, b: Float): Boolean =
        a == null || max(a, b) <= MAX_BRIGHTNESS_RATIO * max(1f, min(a, b))

    /** [peakDistance]: where the lens reported to be at the sharpest frame (roughly, the image comes a bit later). */
    data class Evaluation(
        val verdict: LoupeFocusVerdict,
        val final: Float,
        val peak: Float,
        val low: Float,
        val peakDistance: Float? = null
    )

    companion object {
        /**
         * Where the final sharpness lies between the worst (0) and the best (1) one seen during the search.
         * Judged within that range, not as a share of the peak: on a low-detail surface frame noise is large
         * compared with the change, and a plain share gave false reds.
         */
        const val SHARP_POSITION = 0.6f
        const val BLURRED_POSITION = 0.35f
        /**
         * A smaller loss than this is not called blurred: moving branches or a shaking hand change a sharp picture by
         * about 10 % (S23 3x, trees and a block of flats: 0.89-0.93 of the peak); real misses ended at 0.73 or less.
         */
        const val BLURRED_MAX_SHARE = 0.8f
        /**
         * The best sharpness must be at least this much above the worst one, otherwise there is nothing to compare.
         * A short search near the right distance changes the sharpness only a little, so the bar is low.
         */
        const val MIN_CONTRAST_CHANGE = 1.08f
        /**
         * An area with almost no detail (a plain key, a wall) gives tiny values that are mostly frame noise:
         * it can't be judged (Honor: a blurred plain key 0.0046-0.0060 looked "sharp"; real detail gives 0.01 and more).
         */
        const val MIN_DETAIL = 0.008f
        /**
         * Even with little detail a blurred result is certain when the search saw an image about twice as sharp
         * (S23 3x on a fine printed grid: 0.0053 on the way and 0.0006 at the end, or 0.0069 and 0.0030).
         * Noise alone changes far less (a plain key: 0.0046 to 0.0060).
         */
        const val MIN_DETAIL_BLURRED = 0.002f
        const val BLURRED_PEAK_RATIO = 1.8f
        const val MIN_FINAL_SAMPLES = 2
        /** Frames differing more in brightness are not compared (sharpness drops by up to about a fifth at this ratio). */
        const val MAX_BRIGHTNESS_RATIO = 1.15f

        fun evaluate(search: List<Float>, final: List<Float>): Evaluation {
            if (final.size < MIN_FINAL_SAMPLES) return Evaluation(LoupeFocusVerdict.UNKNOWN, 0f, 0f, 0f)
            val finalValue = final.sorted()[final.size / 2]
            // Neighbouring frames are averaged so one noisy frame doesn't become the peak
            val smoothed = (search + final).windowed(2, 1, partialWindows = false) { (it[0] + it[1]) / 2f }
                .ifEmpty { listOf(finalValue) }
            val peak = max(smoothed.max(), finalValue)
            val low = min(smoothed.min(), finalValue)
            val verdict = when {
                // Only the change counts: a distant, low-detail area has tiny values but still a clear peak
                peak < MIN_CONTRAST_CHANGE * low -> LoupeFocusVerdict.UNKNOWN
                peak < MIN_DETAIL ->
                    if (peak >= MIN_DETAIL_BLURRED && peak >= BLURRED_PEAK_RATIO * finalValue) LoupeFocusVerdict.BLURRED
                    else LoupeFocusVerdict.UNKNOWN
                else -> {
                    val position = (finalValue - low) / (peak - low)
                    when {
                        position >= SHARP_POSITION -> LoupeFocusVerdict.SHARP
                        position < BLURRED_POSITION && finalValue < BLURRED_MAX_SHARE * peak -> LoupeFocusVerdict.BLURRED
                        else -> LoupeFocusVerdict.UNKNOWN
                    }
                }
            }
            return Evaluation(verdict, finalValue, peak, low)
        }
    }
}
