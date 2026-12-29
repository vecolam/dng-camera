package com.vecolam.dngcamera.ui.components

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Landscape
import androidx.compose.material.icons.outlined.LocalFlorist
import androidx.compose.material3.Icon
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import com.vecolam.dngcamera.R
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.Dp
import com.vecolam.dngcamera.ui.components.ExposureSimulation.exposureSimulation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import android.hardware.camera2.CameraMetadata
import com.vecolam.dngcamera.camera.CameraUtils
import com.vecolam.dngcamera.camera.FocusRingState
import com.vecolam.dngcamera.data.FocusCalPoint
import com.vecolam.dngcamera.data.LensConfig
import com.vecolam.dngcamera.ui.theme.RawAmber
import com.vecolam.dngcamera.ui.theme.RawDarkBackground
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** Outer part of the loupe window's radius that belongs to the focus ring (a tap there does not refocus). */
private const val RING_BAND_SHARE = 0.33f

@Composable
fun DmfLoupeView(
    /** Center of the loupe window in the viewfinder (at the edge of the picture not the same as the spot in the crosshair). */
    windowCenter: Offset,
    cropBitmap: Bitmap?,
    initialFocusDistance: Float,
    onAdjustFocus: (Float) -> Float,
    onLimitReached: () -> Unit = {},
    onMoveLoupe: ((Offset) -> Unit)? = null,
    onTapRefocus: (() -> Unit)? = null,
    loupeSize: Dp = 180.dp,
    exposureSimulationEv: Float = 0f,
    onLongPressLock: (() -> Unit)? = null,
    ringState: FocusRingState = FocusRingState.LOCKED,
    focusCalibration: Int = 1,
    equivalentMm: Float = 24f,
    distanceCalibration: List<FocusCalPoint> = emptyList(),
    /** Real lens position from the phone (also during autofocus); null = not known yet. */
    lensFocusDiopters: Float? = null,
    /** Closest focus of the lens as a real distance (own calibration first); 0 = fixed focus, no scale. */
    closestFocusRealDpt: Float = 0f,
    /** The app is matching manual focus to autofocus: the ring doesn't move the lens meanwhile. */
    isFocusMatching: Boolean = false,
    /** Current manual focus distance of the controller (the ring continues from it after matching). */
    readFocusDistance: () -> Float = { initialFocusDistance },
    modifier: Modifier = Modifier
) {
    val density = LocalDensity.current
    val haptic = LocalHapticFeedback.current

    // pointerInput(Unit) does not restart: without this the gestures would call functions from the first composition
    // (a tap would focus at the loupe's original position even after it was moved)
    val currentOnAdjustFocus by rememberUpdatedState(onAdjustFocus)
    val currentOnLimitReached by rememberUpdatedState(onLimitReached)
    val currentOnMoveLoupe by rememberUpdatedState(onMoveLoupe)
    val currentOnTapRefocus by rememberUpdatedState(onTapRefocus)
    val currentOnLongPressLock by rememberUpdatedState(onLongPressLock)
    val currentEquivalentMm by rememberUpdatedState(equivalentMm)
    val currentIsFocusMatching by rememberUpdatedState(isFocusMatching)
    val currentReadFocusDistance by rememberUpdatedState(readFocusDistance)
    // After matching the lens is elsewhere than the ring last set it: re-read before the next step
    var needsDistanceSync by remember { mutableStateOf(false) }

    // The loupe window and its touch area grow together (originally 180 and 220 dp)
    val visualSize = loupeSize
    val touchAreaSize = loupeSize * (220f / 180f)
    val touchRadiusPx = with(density) { (touchAreaSize / 2).toPx() }

    var lastAngle by remember { mutableFloatStateOf(0f) }
    var currentDistanceDiopters by remember(initialFocusDistance) { mutableFloatStateOf(initialFocusDistance) }
    // Turning the ring by finger: the ring and the scale follow the finger exactly; smoothing only when autofocus moves the lens
    var isTurningRing by remember { mutableStateOf(false) }
    // The ring turns with the real lens movement (manual and autofocus), at the same ratio as turning it by finger
    var ringTargetAngle by remember { mutableFloatStateOf(0f) }
    var lastLensDpt by remember { mutableStateOf<Float?>(null) }
    LaunchedEffect(lensFocusDiopters) {
        val now = lensFocusDiopters ?: return@LaunchedEffect
        val prev = lastLensDpt
        lastLensDpt = now
        // While the finger turns the ring, the angle comes from the finger; the lens reports arrive later
        if (prev != null && !isTurningRing) {
            val dptPer30Deg = CameraUtils.MANUAL_FOCUS_STEP_DPT * CameraUtils.manualFocusStepScale(currentEquivalentMm, now)
            if (dptPer30Deg > 0f) ringTargetAngle += (now - prev) / dptPer30Deg * 30f
        }
    }
    val ringAngle = remember { Animatable(0f) }
    LaunchedEffect(ringTargetAngle) {
        if (isTurningRing) ringAngle.snapTo(ringTargetAngle)
        else ringAngle.animateTo(ringTargetAngle, spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessLow))
    }
    val ringRotationAngle = ringAngle.value
    // Position on the scale: 0 = infinity (mountains), 1 = closest focus (flower)
    val shownDiopters = if (isTurningRing) currentDistanceDiopters else lensFocusDiopters
    val focusFraction = if (closestFocusRealDpt > 0f && shownDiopters != null) {
        // The phone's value converted to a real distance by the lens calibration
        val realDpt = if (distanceCalibration.isNotEmpty()) LensConfig.calibratedDiopters(distanceCalibration, shownDiopters) else shownDiopters
        CameraUtils.focusScalePosition(realDpt, closestFocusRealDpt)
    } else null
    val scaleFraction = remember { Animatable(0f) }
    LaunchedEffect(focusFraction) {
        val target = focusFraction ?: 0f
        if (isTurningRing) scaleFraction.snapTo(target)
        else scaleFraction.animateTo(target, spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessLow))
    }
    val shownFraction = scaleFraction.value
    var isAtLimit by remember { mutableStateOf(false) }
    var isTryingPastNearLimit by remember { mutableStateOf(false) }

    LaunchedEffect(initialFocusDistance) {
        currentDistanceDiopters = initialFocusDistance
    }

    val ringColor = when {
        // Pushing the ring past the lens limit is red at once, the other colors are shared with the focus ring
        isTryingPastNearLimit -> focusRingColor(FocusRingState.FAILED)
        else -> focusRingColor(ringState)
    }


    Box(
        modifier = modifier
            .offset {
                IntOffset(
                    x = (windowCenter.x - touchRadiusPx).toInt(),
                    y = (windowCenter.y - touchRadiusPx).toInt()
                )
            }
            .requiredSize(touchAreaSize)
            .zIndex(60f)
            // Outer ring: tangential turning for focus is fully kept
            .pointerInput(Unit) {
                detectDragGestures(
                    onDragStart = { startOffset ->
                        val dx = startOffset.x - touchRadiusPx
                        val dy = startOffset.y - touchRadiusPx
                        val dist = sqrt(dx * dx + dy * dy)
                        if (dist > touchRadiusPx * 0.35f) {
                            lastAngle = atan2(dy, dx)
                            isTurningRing = true
                            currentDistanceDiopters = currentReadFocusDistance()
                        }
                    },
                    onDragEnd = {
                        isTryingPastNearLimit = false
                        isTurningRing = false
                    },
                    onDragCancel = {
                        isTryingPastNearLimit = false
                        isTurningRing = false
                    },
                    onDrag = { change, _ ->
                        change.consume()
                        val currentPos = change.position
                        val dx = currentPos.x - touchRadiusPx
                        val dy = currentPos.y - touchRadiusPx
                        val dist = sqrt(dx * dx + dy * dy)

                        if (dist > touchRadiusPx * 0.35f) {
                            val currentAngle = atan2(dy, dx)
                            var deltaAngle = currentAngle - lastAngle

                            if (deltaAngle > PI) deltaAngle -= (2 * PI).toFloat()
                            if (deltaAngle < -PI) deltaAngle += (2 * PI).toFloat()

                            if (currentIsFocusMatching) {
                                // The finger may keep turning, the lens is not moved until matching ends
                                lastAngle = currentAngle
                                needsDistanceSync = true
                                return@detectDragGestures
                            }
                            if (needsDistanceSync) {
                                currentDistanceDiopters = currentReadFocusDistance()
                                needsDistanceSync = false
                            }

                            if (abs(deltaAngle) in 0.015f..0.8f) {
                                val diopterStep = (deltaAngle / (PI / 6f).toFloat()) * CameraUtils.MANUAL_FOCUS_STEP_DPT *
                                    CameraUtils.manualFocusStepScale(currentEquivalentMm, currentDistanceDiopters)
                                val newDist = currentOnAdjustFocus(diopterStep)

                                val applied = newDist - currentDistanceDiopters
                                val hitLimit = abs(applied) < abs(diopterStep) - 0.0001f
                                if (hitLimit && !isAtLimit) currentOnLimitReached()
                                isAtLimit = hitLimit

                                // Red only when we are at the stop and try to focus even closer (diopterStep > 0)
                                isTryingPastNearLimit = hitLimit && diopterStep > 0f

                                // The ring turns exactly by what the lens was given (stops at the limit)
                                val dptPer30Deg = CameraUtils.MANUAL_FOCUS_STEP_DPT *
                                    CameraUtils.manualFocusStepScale(currentEquivalentMm, currentDistanceDiopters)
                                if (dptPer30Deg > 0f) ringTargetAngle += applied / dptPer30Deg * 30f
                                currentDistanceDiopters = newDist
                                lastAngle = currentAngle
                            }
                        }
                    }
                )
            },
        contentAlignment = Alignment.Center
    ) {
        // The visual 180 dp loupe window
        Box(
            modifier = Modifier
                .requiredSize(visualSize)
                // One detector for the loupe window: short tap = refocus, still hold + drag = move the loupe
                .pointerInput(Unit) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        val startPos = down.position
                        // The ring ticks sit on the window's edge: a short touch there is a start of turning the ring,
                        // never a refocus (an unwanted autofocus search would move the lens away from the set focus)
                        val windowRadius = size.width / 2f
                        val onRing = (startPos - Offset(windowRadius, size.height / 2f)).getDistance() >
                            windowRadius * (1f - RING_BAND_SHARE)
                        val startTime = System.currentTimeMillis()
                        val longPressTimeout = viewConfiguration.longPressTimeoutMillis
                        var isLongPressMode = false
                        var movedLoupe = false

                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.find { it.id == down.id } ?: break

                            if (!isLongPressMode) {
                                val elapsed = System.currentTimeMillis() - startTime
                                val dist = (change.position - startPos).getDistance()

                                if (elapsed >= longPressTimeout && dist < viewConfiguration.touchSlop * 2) {
                                    isLongPressMode = true
                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                } else if (dist > viewConfiguration.touchSlop) {
                                    // A quick move without holding started -> leave it to the ring
                                    break
                                }
                            }

                            if (isLongPressMode) {
                                val dragDelta = change.positionChange()
                                if (dragDelta != Offset.Zero) {
                                    change.consume()
                                    if ((change.position - startPos).getDistance() > viewConfiguration.touchSlop) movedLoupe = true
                                    currentOnMoveLoupe?.invoke(dragDelta)
                                }
                            }

                            if (!change.pressed && change.previousPressed) {
                                if (!isLongPressMode && (System.currentTimeMillis() - startTime) < longPressTimeout) {
                                    // It was a clean short tap inside the loupe -> refocus at the loupe center
                                    change.consume()
                                    if (!onRing) currentOnTapRefocus?.invoke()
                                } else if (isLongPressMode && !movedLoupe) {
                                    // Hold without moving: lock focus, exposure and white balance like outside the loupe
                                    change.consume()
                                    currentOnLongPressLock?.invoke()
                                }
                                break
                            }
                        }
                    }
                },
            contentAlignment = Alignment.Center
        ) {
            // 1. Live 1:1 crop from the sensor
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .clip(CircleShape)
                    .background(RawDarkBackground)
                    .border(2.dp, ringColor, CircleShape),
                contentAlignment = Alignment.Center
            ) {
                if (cropBitmap != null) {
                    Image(
                        bitmap = cropBitmap.asImageBitmap(),
                        contentDescription = stringResource(R.string.viewfinder_loupe_desc),
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .fillMaxSize()
                            .clip(CircleShape)
                            // The loupe shows the same exposure as the viewfinder (the simulation can be turned off in settings)
                            .exposureSimulation(exposureSimulationEv)
                    )
                }

                // Center optical crosshair [ + ]
                Canvas(modifier = Modifier.requiredSize(visualSize)) {
                    val center = Offset(size.width / 2f, size.height / 2f)
                    val crossSize = 7.dp.toPx()
                    drawLine(
                        color = ringColor.copy(alpha = 0.85f),
                        start = Offset(center.x - crossSize, center.y),
                        end = Offset(center.x + crossSize, center.y),
                        strokeWidth = 1.5.dp.toPx()
                    )
                    drawLine(
                        color = ringColor.copy(alpha = 0.85f),
                        start = Offset(center.x, center.y - crossSize),
                        end = Offset(center.x, center.y + crossSize),
                        strokeWidth = 1.5.dp.toPx()
                    )
                }
            }

            // 2. Ring ticks that physically turn
            Canvas(
                modifier = Modifier
                    .requiredSize(visualSize)
                    .graphicsLayer { rotationZ = ringRotationAngle }
            ) {
                val center = Offset(size.width / 2f, size.height / 2f)
                val outerR = size.width / 2f
                val tickLength = 7.dp.toPx()

                for (i in 0 until 24) {
                    val angle = (i * (360f / 24f)) * (PI / 180f).toFloat()
                    val isMajor = i % 4 == 0

                    val startR = outerR - (if (isMajor) tickLength * 1.5f else tickLength)
                    val startX = center.x + startR * cos(angle)
                    val startY = center.y + startR * sin(angle)
                    val endX = center.x + (outerR - 2.dp.toPx()) * cos(angle)
                    val endY = center.y + (outerR - 2.dp.toPx()) * sin(angle)

                    drawLine(
                        color = if (isMajor) ringColor else ringColor.copy(alpha = 0.45f),
                        start = Offset(startX, startY),
                        end = Offset(endX, endY),
                        strokeWidth = if (isMajor) 2.dp.toPx() else 1.dp.toPx(),
                        cap = StrokeCap.Round
                    )
                }
            }

            // 3. Focus scale: flower = closest focus, mountains = infinity (no numbers, phones don't report them accurately)
            if (focusFraction != null) {
                FocusScale(
                    fraction = shownFraction,
                    color = ringColor,
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = 20.dp)
                        .width(visualSize * 0.5f)
                )
            }
        }
    }
}
/** Thin scale between a flower (close) and mountains (far) with a dot at the current lens position. */
@Composable
private fun FocusScale(fraction: Float, color: Color, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(50))
            .background(RawDarkBackground.copy(alpha = 0.7f))
            .padding(horizontal = 6.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(Icons.Outlined.LocalFlorist, contentDescription = stringResource(R.string.viewfinder_loupe_close_desc), tint = color, modifier = Modifier.size(12.dp))
        Canvas(modifier = Modifier.weight(1f).height(10.dp).padding(horizontal = 5.dp)) {
            val y = size.height / 2f
            drawLine(color.copy(alpha = 0.45f), Offset(0f, y), Offset(size.width, y), strokeWidth = 1.5.dp.toPx(), cap = StrokeCap.Round)
            // The flower is on the left: close = 1 -> left edge
            drawCircle(color, radius = 3.5.dp.toPx(), center = Offset(size.width * (1f - fraction), y))
        }
        Icon(Icons.Outlined.Landscape, contentDescription = stringResource(R.string.viewfinder_loupe_far_desc), tint = color, modifier = Modifier.size(12.dp))
    }
}
