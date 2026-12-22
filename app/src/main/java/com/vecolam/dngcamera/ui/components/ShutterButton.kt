package com.vecolam.dngcamera.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitLongPressOrCancellation
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BurstMode
import androidx.compose.material.icons.filled.Timelapse
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.compose.ui.res.stringResource
import com.vecolam.dngcamera.R
import com.vecolam.dngcamera.camera.CameraDiagnostics
import com.vecolam.dngcamera.camera.CameraUiState
import com.vecolam.dngcamera.camera.ShutterMode
import com.vecolam.dngcamera.ui.theme.RawAmber
import com.vecolam.dngcamera.ui.theme.RawDarkBackground
import com.vecolam.dngcamera.ui.theme.RawSurfaceDark
import kotlin.math.abs
import kotlin.math.sqrt

/** How long the finger must stay on a mode in the selector before it switches. */
private const val SELECT_DWELL_MS = 350L

@Composable
fun ShutterButton(
    uiState: CameraUiState,
    onShutterClick: () -> Unit,
    onSetShutterMode: (ShutterMode) -> Unit,
    onToggleSelector: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    val density = LocalDensity.current
    var dragHighlightedMode by remember { mutableStateOf<ShutterMode?>(null) }

    val currentUiState by rememberUpdatedState(uiState)
    val currentOnShutterClick by rememberUpdatedState(onShutterClick)
    val currentOnSetShutterMode by rememberUpdatedState(onSetShutterMode)
    val currentOnToggleSelector by rememberUpdatedState(onToggleSelector)

    val isFocusMode = uiState.shutterMode == ShutterMode.FOCUS_BRACKETING
    val isBracketingMode = uiState.shutterMode == ShutterMode.BRACKETING
    val isTimelapseMode = uiState.shutterMode == ShutterMode.TIMELAPSE
    val isBurstMode = uiState.shutterMode == ShutterMode.BURST
    val hasOrangeBorder = isFocusMode || isBracketingMode || isTimelapseMode || isBurstMode
    val isExposing = uiState.isCapturing || uiState.seriesProgress != null || uiState.isBurstRunning

    val activeHighlight = dragHighlightedMode ?: uiState.shutterMode

    // Fixed 66 dp anchor and zIndex to cover Gallery and Flash
    Box(
        modifier = modifier
            .zIndex(if (uiState.isShutterModeSelectorOpen) 50f else 0f)
            .size(66.dp),
        contentAlignment = Alignment.Center
    ) {
        // Touch layer over the shutter: tap, hold and drag
        Box(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(Unit) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        CameraDiagnostics.logShutterGesture("DOWN", "Position: [${down.position.x}, ${down.position.y}]")

                        val centerPx = Offset(size.width / 2f, size.height / 2f)
                        val thresholdPx = with(density) { 26.dp.toPx() }

                        fun calculateTargetMode(pos: Offset): ShutterMode {
                            val dx = pos.x - centerPx.x
                            val dy = pos.y - centerPx.y
                            val dist = sqrt(dx * dx + dy * dy)
                            return if (dist < thresholdPx) {
                                ShutterMode.NORMAL
                            } else if (abs(dx) > abs(dy)) {
                                if (dx < 0) ShutterMode.FOCUS_BRACKETING else ShutterMode.BRACKETING
                            } else {
                                if (dy < 0) ShutterMode.TIMELAPSE else ShutterMode.BURST
                            }
                        }

                        // Wait for a long press, passing the pointerId
                        val longPressChange = awaitLongPressOrCancellation(down.id)

                        if (longPressChange == null) {
                            // Short touch
                            CameraDiagnostics.logShutterGesture("TAP", "Short touch treated as a tap")
                            if (currentUiState.isShutterModeSelectorOpen) {
                                currentOnToggleSelector(false)
                                CameraDiagnostics.logShutterSelector(false, "Closed by tapping the shutter")
                            } else {
                                currentOnShutterClick()
                            }
                        } else {
                            // Long press confirmed – open the round selector
                            CameraDiagnostics.logShutterGesture("LONG_PRESS", "Long press confirmed")
                            currentOnToggleSelector(true)
                            CameraDiagnostics.logShutterSelector(true, "Mode wheel opened")

                            var hasDraggedOutside = false
                            var currentTarget: ShutterMode? = null
                            var targetSinceMs = 0L
                            var committed = false
                            dragHighlightedMode = null

                            // Finger held on a mode: after a short moment the mode switches (with vibration) before release
                            fun commitTarget(target: ShutterMode, reason: String) {
                                CameraDiagnostics.logShutterGesture("DWELL_SELECT", "$reason: $target")
                                CameraDiagnostics.logShutterModeChange(currentUiState.shutterMode.name, target.name, reason)
                                currentOnSetShutterMode(target)
                                currentOnToggleSelector(false)
                                dragHighlightedMode = null
                                committed = true
                            }

                            // Follow the finger
                            while (true) {
                                val target = currentTarget
                                val event = if (!committed && target != null) {
                                    val remaining = SELECT_DWELL_MS - (System.currentTimeMillis() - targetSinceMs)
                                    withTimeoutOrNull(remaining.coerceAtLeast(1L)) { awaitPointerEvent(PointerEventPass.Main) }
                                } else {
                                    awaitPointerEvent(PointerEventPass.Main)
                                }
                                if (event == null) {
                                    if (target != null) commitTarget(target, "Finger held on a mode")
                                    continue
                                }
                                val change = event.changes.firstOrNull { it.id == down.id } ?: break

                                val dx = change.position.x - centerPx.x
                                val dy = change.position.y - centerPx.y
                                val dist = sqrt(dx * dx + dy * dy)

                                if (dist >= thresholdPx) {
                                    hasDraggedOutside = true
                                }

                                if (committed) {
                                    // The mode is already switched, just wait for the finger to lift
                                    change.consume()
                                    if (!change.pressed) break
                                    continue
                                }

                                if (!change.pressed) {
                                    if (hasDraggedOutside && currentTarget != null) {
                                        // Dragged to a mode -> activate and close
                                        CameraDiagnostics.logShutterGesture("UP_DRAG", "Released after dragging to mode: $currentTarget")
                                        currentOnSetShutterMode(currentTarget)
                                        CameraDiagnostics.logShutterModeChange(currentUiState.shutterMode.name, currentTarget.name, "Drag-to-select")
                                        currentOnToggleSelector(false)
                                    } else {
                                        // Released in place -> the menu STAYS OPEN for a tap
                                        CameraDiagnostics.logShutterGesture("UP_HOLD", "Released without dragging, the wheel stays open")
                                    }
                                    dragHighlightedMode = null
                                    change.consume()
                                    break
                                } else {
                                    if (hasDraggedOutside) {
                                        val newTarget = calculateTargetMode(change.position)
                                        if (newTarget != currentTarget) {
                                            CameraDiagnostics.logShutterGesture("DRAG_MOVE", "Target: $newTarget")
                                            currentTarget = newTarget
                                            targetSinceMs = System.currentTimeMillis()
                                            dragHighlightedMode = newTarget
                                        }
                                    }
                                    change.consume()
                                }
                            }
                        }
                    }
                }
        )

        // The shutter button itself
        Box(
            modifier = Modifier
                .fillMaxSize()
                .clip(CircleShape)
                .background(Color.White.copy(alpha = 0.25f))
                .border(
                    // During an exposure (also a whole series) a thick orange rim, otherwise a thin one in a mode other than Normal
                    width = when {
                        isExposing -> 4.dp
                        hasOrangeBorder -> 2.5.dp
                        else -> 0.dp
                    },
                    color = if (isExposing || hasOrangeBorder) RawAmber else Color.Transparent,
                    shape = CircleShape
                )
                .padding(3.dp),
            contentAlignment = Alignment.Center
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .clip(CircleShape)
                    .background(
                        when {
                            isExposing || uiState.isTimelapseRunning -> RawAmber
                            hasOrangeBorder -> RawDarkBackground
                            else -> Color.White
                        }
                    ),
                contentAlignment = Alignment.Center
            ) {
                when {
                    uiState.isTimerRunning && uiState.timerRemainingSeconds != null -> {
                        Text(
                            text = "${uiState.timerRemainingSeconds}",
                            color = RawAmber,
                            fontSize = 24.sp,
                            fontWeight = FontWeight.Bold,
                            fontFamily = FontFamily.Monospace
                        )
                    }
                    uiState.seriesProgress != null -> {
                        Text(
                            text = uiState.seriesProgress,
                            color = Color.Black,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold,
                            fontFamily = FontFamily.Monospace
                        )
                    }
                    isFocusMode -> {
                        Icon(
                            imageVector = Icons.Default.Layers,
                            contentDescription = stringResource(R.string.mode_focus_bracketing),
                            tint = RawAmber,
                            modifier = Modifier.size(24.dp)
                        )
                    }
                    isBracketingMode -> {
                        Text(
                            text = uiState.bracketingLabel,
                            color = RawAmber,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                            fontFamily = FontFamily.Monospace
                        )
                    }
                    isTimelapseMode -> {
                        if (uiState.isTimelapseRunning) {
                            val totalPlanned = if (uiState.timelapseDurationMinutes > 0 && uiState.timelapseIntervalSeconds > 0) {
                                (uiState.timelapseDurationMinutes * 60) / uiState.timelapseIntervalSeconds
                            } else 0

                            val displayText = if (totalPlanned > 0) {
                                maxOf(0, totalPlanned - uiState.timelapseShotCount).toString()
                            } else {
                                uiState.timelapseShotCount.toString()
                            }

                            Text(
                                text = displayText,
                                color = Color.Black,
                                fontSize = 18.sp,
                                fontWeight = FontWeight.Bold,
                                fontFamily = FontFamily.Monospace
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Default.Timelapse,
                                contentDescription = stringResource(R.string.mode_timelapse),
                                tint = RawAmber,
                                modifier = Modifier.size(24.dp)
                            )
                        }
                    }
                    isBurstMode -> {
                        if (uiState.isBurstRunning) {
                            Text(
                                text = "...",
                                color = Color.Black,
                                fontSize = 18.sp,
                                fontWeight = FontWeight.Bold,
                                fontFamily = FontFamily.Monospace
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Default.BurstMode,
                                contentDescription = stringResource(R.string.mode_burst),
                                tint = RawAmber,
                                modifier = Modifier.size(24.dp)
                            )
                        }
                    }
                }
            }
        }

        // Round selector (180 dp) as a layer above (zIndex = 100f)
        if (uiState.isShutterModeSelectorOpen) {
            Box(
                modifier = Modifier
                    .wrapContentSize(unbounded = true)
                    .requiredSize(180.dp)
                    .zIndex(100f)
                    .clip(CircleShape)
                    .background(RawDarkBackground.copy(alpha = 0.95f))
                    .border(1.5.dp, RawAmber, CircleShape),
                contentAlignment = Alignment.Center
            ) {
                // 1. UP: Timelapse
                val isTlActive = activeHighlight == ShutterMode.TIMELAPSE
                Box(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = 10.dp)
                        .size(42.dp)
                        .clip(CircleShape)
                        .background(if (isTlActive) RawAmber else RawSurfaceDark)
                        .clickable {
                            CameraDiagnostics.logShutterModeChange(uiState.shutterMode.name, ShutterMode.TIMELAPSE.name, "Tap on the Timelapse icon")
                            onSetShutterMode(ShutterMode.TIMELAPSE)
                            onToggleSelector(false)
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.Timelapse,
                        contentDescription = stringResource(R.string.mode_timelapse),
                        tint = if (isTlActive) Color.Black else Color.White,
                        modifier = Modifier.size(22.dp)
                    )
                }

                // 2. DOWN: Burst
                val isBurstActive = activeHighlight == ShutterMode.BURST
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = 10.dp)
                        .size(42.dp)
                        .clip(CircleShape)
                        .background(if (isBurstActive) RawAmber else RawSurfaceDark)
                        .clickable {
                            CameraDiagnostics.logShutterModeChange(uiState.shutterMode.name, ShutterMode.BURST.name, "Tap na ikonu Burst")
                            onSetShutterMode(ShutterMode.BURST)
                            onToggleSelector(false)
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.BurstMode,
                        contentDescription = stringResource(R.string.mode_burst),
                        tint = if (isBurstActive) Color.Black else Color.White,
                        modifier = Modifier.size(22.dp)
                    )
                }

                // 3. LEFT: Focus bracketing (3 focus planes)
                val isFocusActive = activeHighlight == ShutterMode.FOCUS_BRACKETING
                Box(
                    modifier = Modifier
                        .align(Alignment.CenterStart)
                        .padding(start = 10.dp)
                        .size(42.dp)
                        .clip(CircleShape)
                        .background(if (isFocusActive) RawAmber else RawSurfaceDark)
                        .clickable {
                            CameraDiagnostics.logShutterModeChange(uiState.shutterMode.name, ShutterMode.FOCUS_BRACKETING.name, "Tap na ikonu Focus bracketing")
                            onSetShutterMode(ShutterMode.FOCUS_BRACKETING)
                            onToggleSelector(false)
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.Layers,
                        contentDescription = stringResource(R.string.mode_focus_bracketing),
                        tint = if (isFocusActive) Color.Black else Color.White,
                        modifier = Modifier.size(22.dp)
                    )
                }

                // 4. NAPRAVO: Bracketing
                val isBrakActive = activeHighlight == ShutterMode.BRACKETING
                Box(
                    modifier = Modifier
                        .align(Alignment.CenterEnd)
                        .padding(end = 10.dp)
                        .size(42.dp)
                        .clip(CircleShape)
                        .background(if (isBrakActive) RawAmber else RawSurfaceDark)
                        .clickable {
                            CameraDiagnostics.logShutterModeChange(uiState.shutterMode.name, ShutterMode.BRACKETING.name, "Tap na ikonu Bracketing")
                            onSetShutterMode(ShutterMode.BRACKETING)
                            onToggleSelector(false)
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "±EV",
                        color = if (isBrakActive) Color.Black else Color.White,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace
                    )
                }

                // 5. CENTER: Normal mode
                val isNormActive = activeHighlight == ShutterMode.NORMAL
                Box(
                    modifier = Modifier
                        .size(46.dp)
                        .clip(CircleShape)
                        .background(if (isNormActive) RawAmber else RawSurfaceDark)
                        .clickable {
                            CameraDiagnostics.logShutterModeChange(uiState.shutterMode.name, ShutterMode.NORMAL.name, "Tap na stred Normal")
                            onSetShutterMode(ShutterMode.NORMAL)
                            onToggleSelector(false)
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Box(
                        modifier = Modifier
                            .size(22.dp)
                            .clip(CircleShape)
                            .background(if (isNormActive) Color.Black else Color.White)
                    )
                }
            }
        }
    }
}