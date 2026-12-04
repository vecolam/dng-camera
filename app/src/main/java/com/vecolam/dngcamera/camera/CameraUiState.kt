package com.vecolam.dngcamera.camera

import androidx.compose.ui.geometry.Offset
import com.vecolam.dngcamera.data.DngSaveResult
import com.vecolam.dngcamera.data.LensLimitItem
import com.vecolam.dngcamera.data.LimitsProfile
import com.vecolam.dngcamera.model.CameraSensorInfo
import java.util.Locale

enum class SliderMode {
    NONE,
    ISO,
    EXPOSURE_TIME
}

enum class ShutterMode {
    NORMAL,
    FOCUS_BRACKETING,
    BRACKETING,
    TIMELAPSE,
    BURST
}

/** Self-timer as a pre-timer before any mode except timelapse. CUSTOM = time from the settings (1–60 s). */
enum class SelfTimer(val fixedSeconds: Int?) {
    OFF(null), CUSTOM(null), S2(2), S5(5), S10(10);

    fun next(): SelfTimer = entries[(ordinal + 1) % entries.size]

    fun seconds(customSeconds: Int): Int = when (this) {
        OFF -> 0
        CUSTOM -> customSeconds.coerceIn(1, 60)
        else -> fixedSeconds ?: 0
    }
}

/** Target distances of the calibration steps; null = the closest focus, which is measured. */
val DISTANCE_CALIBRATION_TARGETS_CM: List<Float?> = listOf(null, 30f, 100f, 500f)

data class CalibrationStepResult(val realCm: Float, val reportedDpt: Float)

/** Running distance calibration. step = index in DISTANCE_CALIBRATION_TARGETS_CM, past the end is the summary. */
data class DistanceCalibrationSession(
    val lensKey: String,
    val lensLabel: String,
    val step: Int = 0,
    val results: List<CalibrationStepResult?> = List(DISTANCE_CALIBRATION_TARGETS_CM.size) { null },
    val error: String? = null,
    /** Only this point is recalibrated, the others stay (null = all points in turn). */
    val singleSlot: Int? = null
) {
    val isSummary: Boolean get() = step >= results.size
}

/**
 * Color of the focus ring and the loupe. It changes only on events (tap, hold, ring), not on every frame:
 * white = autofocus searching, green = focused, orange = lock or manual refocus, red = not focused.
 */
enum class FocusRingState { SEARCHING, FOCUSED, LOCKED, FAILED }

/**
 * A lens from a backup (another app version or another phone) has a sensor that is not available here.
 * The proposed sensor is the one the app itself would give the same label on this phone.
 */
data class LensRemap(
    val entryKey: String,
    val label: String,
    val fromId: String,
    val toId: String,
    val toParentId: String?,
    val toDescription: String
)

/** Exposure display: red EV beyond the threshold and an optional simulation of the photo's exposure in the viewfinder. */
data class ExposureDisplaySettings(
    /** EV turns red when the deviation is larger (0.5 to 3 EV). */
    val warningThresholdEv: Float = 1.0f,
    /** In Auto the viewfinder darkens or brightens like the photo (within the phone's correction range). */
    val simulateInViewfinder: Boolean = false
)

/** Shake warning: red icon in the viewfinder when the time is longer than safe handheld. */
data class ShakeWarningSettings(
    val enabled: Boolean = true,
    /** Shift of the safe time in half EV steps, -2..2 (negative = stricter). */
    val toleranceHalfStops: Int = 0,
    /** Also warn about a time set manually or locked. */
    val includeManual: Boolean = false
)

/** Font multipliers for the size choice; the first is the original size. */
val FONT_SIZE_SCALES = listOf(1.0f, 1.15f)

/** Idle: after the limit the screen dims, then the camera goes to sleep. */
enum class IdleStage { ACTIVE, DIMMED, ASLEEP }

/** Longest preset name: it must fit on the button in the settings and above the exposure in the viewfinder. */
const val PRESET_NAME_MAX_LENGTH = 12

data class QuickPreset(
    val slot: Int, // 1 to 6
    val name: String,
    val limits: Map<String, LensLimitItem> = emptyMap()
)

data class CameraUiState(
    val availableLenses: List<CameraSensorInfo> = emptyList(),
    val selectedLens: CameraSensorInfo? = null,
    val iso: Int? = null,
    val exposureTimeFormatted: String = "--",
    val exposureTimeNs: Long? = null,
    
    // AE / AF Lock stavy
    val isAeLocked: Boolean = false,
    val isAfLocked: Boolean = false,
    val isFocused: Boolean = false,
    val isFocusFailed: Boolean = false,
    val focusPoint: Offset? = null,
    val showFocusRing: Boolean = false,
    val lockedIso: Int? = null,
    val lockedExposureTimeNs: Long? = null,

    // Manual ISO control
    val manualIso: Int? = null,
    val minIso: Int = 50,
    val maxIso: Int = 3200,

    // Manual exposure time control
    val manualExposureTimeNs: Long? = null,
    val minExposureTimeNs: Long = 125_000L,        // 1/8000s
    val maxExposureTimeNs: Long = 30_000_000_000L, // 30 seconds

    // User limits for automatic exposure
    val maxAutoIsoLimit: Int = 0,                // 0 = no limit (Auto), 400, 800, 1600, 3200
    val antiBlurMinShutterSpeedNs: Long = 0L,    // 0L = Off (Auto), e.g. 8_000_000L (1/125s)

    // Hardware LED flash
    val flashMode: FlashMode = FlashMode.OFF,
    val isFlashAvailable: Boolean = false,
    val isAutoFlashSupported: Boolean = false,

    // Slider
    val activeSlider: SliderMode = SliderMode.NONE,

    // Long exposure capture and countdown
    val isCapturing: Boolean = false,
    val isFlashActive: Boolean = false,
    val exposureCountdownText: String? = null,    // Countdown for long exposures >= 1s
    val lastSavedResult: DngSaveResult? = null,
    /** Photos from this app run, newest first. */
    val sessionPhotos: List<DngSaveResult> = emptyList(),
    val distanceCalibration: DistanceCalibrationSession? = null,
    /** Real lens position (phone diopters) for the loupe indicator; changes in steps >= 0.01 dpt. */
    val lensFocusDiopters: Float? = null,
    val focusRingState: FocusRingState = FocusRingState.SEARCHING,
    /** Manual focus is being matched to the loupe autofocus by the image: the ring waits. */
    val isFocusMatching: Boolean = false,
    /** Progress of an AEB or Focus bracketing series ("2/3"), null outside a series. */
    val seriesProgress: String? = null,
    val errorMessage: String? = null,

    // JSON configuration and limit profiles
    val activeProfileName: String? = null,
    val savedProfiles: List<LimitsProfile> = emptyList(),

    // Numeric display of the exposure deviation (EV)
    val evOffsetFormatted: String = "±0.0 EV",

    // 3 quick limit presets for all lenses
    val quickPresets: List<QuickPreset> = listOf(
        QuickPreset(1, "Preset 1", emptyMap()),
        QuickPreset(2, "Preset 2", emptyMap()),
        QuickPreset(3, "Preset 3", emptyMap()),
        QuickPreset(4, "Preset 4", emptyMap()),
        QuickPreset(5, "Preset 5", emptyMap()),
        QuickPreset(6, "Preset 6", emptyMap())
    ),
    val activeQuickPresetSlot: Int? = null,

    // Shutter behaviour settings
    val isShutterSoundEnabled: Boolean = true,      // Shutter sound (replaces vibration, which could shake the shot)
    val isModeNameOverlayEnabled: Boolean = true,   // After choosing a shutter mode, briefly show its name in the viewfinder
    val isShutterFlashScreenEnabled: Boolean = false,   // Off by default, no distracting flashing

    // Haptics: controls (sliders, buttons) and the loupe focus ring separately
    val isControlHapticsEnabled: Boolean = true,
    val isFocusRingHapticsEnabled: Boolean = true,

    // Shutter modes: Normal, Self-timer, Bracketing, Timelapse, Burst
    val shutterMode: ShutterMode = ShutterMode.NORMAL,
    val isShutterModeSelectorOpen: Boolean = false,

    // Self-timer
    val timerDurationSeconds: Int = 1,                 // 1 to 60 seconds (value for SelfTimer.CUSTOM)
    val selfTimer: SelfTimer = SelfTimer.OFF,          // not remembered: always OFF after start
    val focusBracketStepMultiplier: Float = 1f,        // Fine 0.5 / Normal 1 / Wide 2
    val timerRemainingSeconds: Int? = null,            // Remaining countdown seconds shown in the shutter
    val isTimerRunning: Boolean = false,
    val isTimerBeepEnabled: Boolean = true,
    val isTimerFlashBlinkEnabled: Boolean = true,

    // Auto Bracketing (AEB)
    val bracketingEvStep: Float = 1.0f,                // Exposure shift step in EV (e.g. 0.3, 0.7, 1.0, 1.5, 2.0, 3.0)

    // Timelapse / intervalometer
    val timelapseIntervalSeconds: Int = 3,             // 3 to 10 seconds
    val timelapseDurationMinutes: Int = 0,             // 0 = Neobmedzene, 5, 15, 30, 60, 120 min
    val timelapseShotCount: Int = 0,                   // Number of photos taken
    val isTimelapseRunning: Boolean = false,
    val isTimelapseOledDimmed: Boolean = false,        // Power-saving black dimming of the OLED display
    val timelapseSafeRemainingShots: Int = 0,          // Estimate of safely remaining shots by the 95% storage limit
    val storageAvailableFormatted: String = "",        // Free storage info

    // Burst
    val burstCount: Int = 5,
    val isBurstRunning: Boolean = false,

    // Internal fullscreen viewer of the last photo
    val isFullscreenViewerOpen: Boolean = false,
    val fullscreenPhotoResult: DngSaveResult? = null,
    val dngProfileName: String = "DNG Camera",

    // Shortcut to another camera on strong underexposure
    val isUnderExposureShortcutEnabled: Boolean = true,
    val underExposureEvThreshold: Float = -2.5f,
    val underExposureDelaySeconds: Int = 2,
    val rawEvDiff: Double = 0.0,

    // Exposure calibration and loupe focusing speed
    val exposureCalibrationEv: Float = 0.0f,
    val dmfSensitivity: Float = 1.0f,

    // Hardware test switches
    val isZslEnabled: Boolean = false,
    val isShadingModeOff: Boolean = true,
    val viewfinderMinBrightness: Float = 0f,
    val idleSleepSeconds: Int = 120,
    /** Font size in the whole app: index into FONT_SIZE_SCALES, 0 = original. */
    val fontSizeStep: Int = 0,
    /** Screen rotation: 0 = auto, 1 = portrait, 2 = landscape (photo orientation is computed separately from the sensor). */
    val screenRotation: Int = 0,
    val shakeWarning: ShakeWarningSettings = ShakeWarningSettings(),
    val exposureDisplay: ExposureDisplaySettings = ExposureDisplaySettings(),
    /** Deviation of the photo's exposure from the phone's metering (EV), numeric. */
    val evDiffValue: Double = 0.0,
    /** The phone's auto exposure is searching right now (preview brightness changes). */
    val isAeSearching: Boolean = false,
    /** Exposure simulation calibration is running for this lens (key), otherwise null. */
    /** The phone gives RAW from no sensor (not even hidden ones): the app can't take photos here. */
    val isRawUnsupported: Boolean = false,
    /** Question whether to transfer the calibration to the replacement sensor (null = nothing is asked). */
    val pendingLensRemap: LensRemap? = null,
    val idleStage: IdleStage = IdleStage.ACTIVE,
    val isViewfinderBrightnessLocked: Boolean = true,  // true = fixed brightness, false = only a lower bound in the dark
    val underExposureAutoIso: Int = 400                // Night shortcut threshold for pure Auto mode
) {
    val isIsoLocked: Boolean
        get() = manualIso != null

    val isExposureTimeLocked: Boolean
        get() = manualExposureTimeNs != null

    val isAnyLocked: Boolean
        get() = isAeLocked || isIsoLocked || isExposureTimeLocked

    val bracketingLabel: String
        get() = String.format(Locale.US, "±%.1f", bracketingEvStep)
}