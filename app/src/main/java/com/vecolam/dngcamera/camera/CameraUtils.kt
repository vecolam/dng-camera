package com.vecolam.dngcamera.camera

import android.graphics.Rect
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.params.MeteringRectangle
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

object CameraUtils {

    val STANDARD_ISO_VALUES = listOf(
        50, 64, 80, 100, 125, 160, 200, 250, 320, 400,
        500, 640, 800, 1000, 1250, 1600, 2000, 2500, 3200
    )

    val STANDARD_EXPOSURE_TIMES_NS = listOf(
        125_000L,       // 1/8000s
        250_000L,       // 1/4000s
        500_000L,       // 1/2000s
        1_000_000L,     // 1/1000s
        2_000_000L,     // 1/500s
        4_000_000L,     // 1/250s
        8_000_000L,     // 1/125s
        16_666_667L,    // 1/60s
        33_333_333L,    // 1/30s
        66_666_667L,    // 1/15s
        125_000_000L,   // 1/8s
        250_000_000L,   // 1/4s
        500_000_000L,   // 1/2s
        700_000_000L,   // 0.7s
        1_000_000_000L, // 1s
        2_000_000_000L, // 2s
        5_000_000_000L, // 5s
        10_000_000_000L,// 10s
        30_000_000_000L // 30s
    )

    /**
     * Converts touch coordinates from the screen (View) to the sensor's active array,
     * taking the sensor rotation in the phone's portrait mode into account.
     */
    /** Shutter speeds in third stops from 1/1000 s to 1 s, for rounding the safe handheld time. */
    private val THIRD_STOP_TIMES_NS: List<Long> =
        listOf(1000, 800, 640, 500, 400, 320, 250, 200, 160, 125, 100, 80, 60, 50, 40, 30, 25, 20, 15, 13, 10, 8, 6, 5, 4, 3)
            .map { 1_000_000_000L / it } + listOf(400_000_000L, 500_000_000L, 600_000_000L, 800_000_000L, 1_000_000_000L)

    /**
     * The longest time that can be safely held by hand: the 1/focal length rule (35 mm equivalent),
     * 1.5 EV longer with optical stabilisation, 0.5 EV without (a phone is easier to hold than a heavy camera).
     * The tolerance shifts the time by half stops (negative = stricter). The result is rounded to a common speed.
     */
    fun safeHandheldNs(equivalentMm: Float, hasOis: Boolean, toleranceHalfStops: Int = 0): Long {
        if (equivalentMm <= 0f) return 0L
        val stops = (if (hasOis) 1.5 else 0.5) + toleranceHalfStops / 2.0
        val ns = Math.pow(2.0, stops) / equivalentMm * 1e9
        return THIRD_STOP_TIMES_NS.minBy { abs(ln(it.toDouble()) - ln(ns)) }
    }

    /** The highest ISO in the whole app: in auto, manual, series and the preview. A higher sensor ISO is not used. */
    const val MAX_ISO = 3200

    /** ISO ceiling in auto, applies even without a set limit. */
    const val AUTO_ISO_CEILING = MAX_ISO

    fun autoIsoLimit(userLimit: Int, sensorMaxIso: Int): Int {
        val limit = if (userLimit > 0) minOf(userLimit, AUTO_ISO_CEILING) else AUTO_ISO_CEILING
        return minOf(limit, sensorMaxIso)
    }

    /** The ISO limit applies while both ISO and time are automatic, so also after an exposure lock in Auto. */
    fun isLowLightShortcutNeeded(
        isEnabled: Boolean,
        evDiff: Double,
        evThreshold: Float,
        iso: Int?,
        isoThreshold: Int,
        isManualExposure: Boolean
    ): Boolean {
        if (!isEnabled) return false
        return evDiff <= evThreshold.toDouble() || (!isManualExposure && (iso ?: 0) >= isoThreshold)
    }

    /**
     * Focus distance: below 10 cm in mm (focusing there is slow and fine), otherwise cm and m.
     * A manufacturer estimate has the ~ sign, an uncalibrated sensor ≈ (only a rough value).
     */
    fun formatFocusDistance(diopters: Float, calibration: Int): String {
        if (diopters <= 0.05f) return "∞"
        val meters = 1f / diopters
        val text = when {
            meters < 0.1f -> "${(meters * 1000).roundToInt()} mm"
            meters < 1f -> "${(meters * 100).roundToInt()} cm"
            else -> String.format(java.util.Locale.US, "%.2f m", meters)
        }
        val prefix = when (calibration) {
            CameraMetadata.LENS_INFO_FOCUS_DISTANCE_CALIBRATION_CALIBRATED -> ""
            CameraMetadata.LENS_INFO_FOCUS_DISTANCE_CALIBRATION_APPROXIMATE -> "~"
            else -> "≈"
        }
        return prefix + text
    }

    /** Half of the focus area as a fraction of the sensor: a tap about 8 % of the frame, the loupe about 3 % (its center). */
    const val TAP_AF_DIVISOR = 24
    const val LOUPE_AF_DIVISOR = 64

    fun calculateMeteringRectangle(
        touchX: Float,
        touchY: Float,
        viewWidth: Int,
        viewHeight: Int,
        activeArray: Rect,
        sensorOrientation: Int,
        displayRotationDegrees: Int = 0,
        isFrontFacing: Boolean = false,
        halfSizeDivisor: Int = TAP_AF_DIVISOR
    ): MeteringRectangle {
        if (viewWidth <= 0 || viewHeight <= 0) {
            return MeteringRectangle(activeArray, MeteringRectangle.METERING_WEIGHT_MAX)
        }

        // Normalized coordinates (0.0 .. 1.0)
        val normX = (touchX / viewWidth).coerceIn(0f, 1f)
        val normY = (touchY / viewHeight).coerceIn(0f, 1f)

        // Sensor rotation relative to the image on the display (also depends on how you hold the phone)
        val relativeRotation = if (isFrontFacing) {
            (sensorOrientation + displayRotationDegrees) % 360
        } else {
            (sensorOrientation - displayRotationDegrees + 360) % 360
        }
        val (sensorNormX, sensorNormY) = when (relativeRotation) {
            90 -> Pair(normY, 1f - normX)
            180 -> Pair(1f - normX, 1f - normY)
            270 -> Pair(1f - normY, normX)
            else -> Pair(normX, normY)
        }

        val centerX = (activeArray.left + sensorNormX * activeArray.width()).toInt()
        val centerY = (activeArray.top + sensorNormY * activeArray.height()).toInt()

        val boxHalfWidth = max(20, activeArray.width() / halfSizeDivisor)
        val boxHalfHeight = max(20, activeArray.height() / halfSizeDivisor)

        val left = max(activeArray.left, centerX - boxHalfWidth)
        val right = min(activeArray.right, centerX + boxHalfWidth)
        val top = max(activeArray.top, centerY - boxHalfHeight)
        val bottom = min(activeArray.bottom, centerY + boxHalfHeight)

        val rect = Rect(left, top, right, bottom)
        return MeteringRectangle(rect, MeteringRectangle.METERING_WEIGHT_MAX)
    }

    /**
     * An area on the sensor of one lens, in the coordinates of the logical camera the lens belongs to. The two images
     * share the center; [scale] = how many pixels of the lens cover one pixel of the logical camera (tele: above 1).
     */
    fun toLogicalArea(area: Rect, lensArray: Rect, logicalArray: Rect, scale: Float): Rect {
        if (scale <= 0f) return area
        fun x(v: Int) = (logicalArray.exactCenterX() + (v - lensArray.exactCenterX()) / scale).roundToInt()
            .coerceIn(logicalArray.left, logicalArray.right)
        fun y(v: Int) = (logicalArray.exactCenterY() + (v - lensArray.exactCenterY()) / scale).roundToInt()
            .coerceIn(logicalArray.top, logicalArray.bottom)
        val mapped = Rect(x(area.left), y(area.top), x(area.right), y(area.bottom))
        // Outside the logical image (a lens wider than it): the phone could not use an empty area
        return if (mapped.isEmpty) logicalArray else mapped
    }

    /**
     * Formats an exposure time in seconds the photographic way (e.g. 1/250s, 1/30s, 0.7s, 2s or 10s).
     */
    /** Bend of the loupe focus scale: distances closer than about 10 m are spread logarithmically, farther ones squeezed. */
    const val FOCUS_SCALE_KNEE_DPT = 0.1f

    /**
     * Position on the loupe focus scale: 0 = mountains (infinity), 1 = flower (the lens's closest focus).
     * One smooth curve ln(1 + D / knee), so there is no jump anywhere: near distances get more room than in
     * diopters, where everything beyond 50 cm sat next to the mountains. With a 9 cm closest focus 1 m is about
     * in the middle, with 16 cm about 2 m. Both values are real distances in diopters.
     */
    fun focusScalePosition(realDpt: Float, closestRealDpt: Float): Float {
        if (closestRealDpt <= 0f) return 0f
        val d = realDpt.coerceIn(0f, closestRealDpt)
        return ln(1f + d / FOCUS_SCALE_KNEE_DPT) / ln(1f + closestRealDpt / FOCUS_SCALE_KNEE_DPT)
    }

    /**
     * How long to wait for a photo: some phones take a dark frame as long as the exposure after it, and the frames
     * already on the way and handing the data over take a few seconds at most.
     */
    fun stillCaptureTimeoutMs(exposureNs: Long): Long = exposureNs / 1_000_000L * 2 + 5_000L

    /** 1:1 ring step: diopters per 30° of rotation with a wide lens and close focus. */
    const val MANUAL_FOCUS_STEP_DPT = 0.18f
    private const val MANUAL_FOCUS_REF_MM = 24f
    private const val MANUAL_FOCUS_FAR_DPT = 0.5f
    private const val MANUAL_FOCUS_FAR_MIN_SCALE = 0.3f

    /**
     * Ring damping: a long focal length has a narrower depth of field, and far away (beyond 2 m) the step
     * would skip the whole range to infinity too fast.
     */
    fun manualFocusStepScale(equivalentMm: Float, currentDiopters: Float): Float {
        val lens = sqrt(MANUAL_FOCUS_REF_MM / equivalentMm.coerceAtLeast(1f)).coerceIn(0.5f, 1f)
        val far = (MANUAL_FOCUS_FAR_MIN_SCALE + (1f - MANUAL_FOCUS_FAR_MIN_SCALE) * currentDiopters / MANUAL_FOCUS_FAR_DPT)
            .coerceIn(MANUAL_FOCUS_FAR_MIN_SCALE, 1f)
        return lens * far
    }

    /**
     * Three focus distances for Focus bracketing: closer, middle, farther (in diopters).
     * The closer one is limited by the lens's closest focus, the farther one by infinity (0 dpt).
     */
    fun focusBracketDistances(center: Float, step: Float, maxDiopters: Float): Triple<Float, Float, Float> {
        val c = center.coerceIn(0f, maxDiopters)
        return Triple((c + step).coerceAtMost(maxDiopters), c, (c - step).coerceAtLeast(0f))
    }

    fun formatExposureSeconds(nanoseconds: Long): String {
        if (nanoseconds <= 0) return "--"
        val seconds = nanoseconds / 1_000_000_000.0
        return when {
            seconds >= 1.0 -> {
                val roundSec = seconds.roundToInt()
                if (kotlin.math.abs(seconds - roundSec) < 0.05) {
                    "${roundSec}s"
                } else {
                    String.format(java.util.Locale.US, "%.1fs", seconds)
                }
            }
            seconds >= 0.5 -> {
                String.format(java.util.Locale.US, "%.1fs", seconds)
            }
            else -> {
                val fraction = (1.0 / seconds).roundToInt()
                "1/${fraction}s"
            }
        }
    }
}
