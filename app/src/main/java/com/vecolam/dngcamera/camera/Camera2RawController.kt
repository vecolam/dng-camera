package com.vecolam.dngcamera.camera

import com.vecolam.dngcamera.data.PhotoFileName
import com.vecolam.dngcamera.R
import com.vecolam.dngcamera.data.AppLanguage
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.ImageFormat
import android.graphics.Rect
import android.graphics.SurfaceTexture
import android.hardware.SensorManager
import android.hardware.camera2.CameraAccessException
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.hardware.camera2.params.ColorSpaceTransform
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.RggbChannelVector
import android.media.AudioManager
import android.media.Image
import android.media.ImageReader
import android.media.ToneGenerator
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.StatFs
import android.provider.MediaStore
import android.util.Log
import android.util.Size
import android.view.OrientationEventListener
import android.hardware.display.DisplayManager
import android.hardware.camera2.params.MeteringRectangle
import android.view.Display
import android.view.Surface
import androidx.compose.ui.geometry.Offset
import com.vecolam.dngcamera.data.CameraPreferences
import com.vecolam.dngcamera.data.DngSaveResult
import com.vecolam.dngcamera.data.DngPreviewCache
import com.vecolam.dngcamera.data.DngStorageService
import com.vecolam.dngcamera.data.LensLimitItem
import com.vecolam.dngcamera.data.LensConfig
import com.vecolam.dngcamera.data.LensEntry
import com.vecolam.dngcamera.data.FocusCalPoint
import com.vecolam.dngcamera.data.LimitsProfile
import com.vecolam.dngcamera.data.SensorSpec
import com.vecolam.dngcamera.data.ImportedFile
import com.vecolam.dngcamera.data.SettingsBackup
import com.vecolam.dngcamera.model.CameraSensorInfo
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.abs
import kotlin.math.sqrt
import kotlin.math.log2
import kotlin.math.pow
import kotlin.math.roundToInt

class Camera2RawController(
    private val context: Context,
    private val preferences: CameraPreferences,
    private val dngStorageService: DngStorageService
) {

    /** A text for the user in the app's language (Settings > General > Language). */
    private fun text(id: Int, vararg args: Any): String {
        val localized = AppLanguage.wrap(context)
        // Without arguments no formatting: a plain "95 %" in the text would throw
        return if (args.isEmpty()) localized.getString(id) else localized.getString(id, *args)
    }

    companion object {
        private const val TAG = "Camera2RawController"
        private const val PREFS_SETTINGS = "camera_settings_prefs"

        const val QUICK_PRESET_COUNT = 6

        // Focus after a tap: how long to wait for the search to start and to end
        private const val AF_SCAN_START_WAIT_MS = 500L
        private const val AF_SCAN_TIMEOUT_MS = 2_500L

        // Time to re-measure white balance: until then results may still refer to the previous lock
        private const val AWB_REMEASURE_MS = 700L

        // Margin so the auto exposure doesn't hit the limit with ordinary value noise
        private const val AF_LIMIT_MARGIN_DPT = 0.25f

        // Camera recovery: after this time without a preview frame the camera is reopened
        private const val FRAME_STALL_LIMIT_MS = 6_000L
        private const val MAX_CAMERA_REOPEN_ATTEMPTS = 3
        /** How long the app may be in the background for the photo preview to stay open after returning. */
        private const val VIEWER_KEEP_IN_BACKGROUND_MS = 60_000L
        /** During closest focus calibration the limit is released down to 2 cm, so the real minimum can be found. */
        private const val CALIBRATION_FOCUS_LIMIT_DPT = 50f
        /** How close to the reported closest focus AUTO must end for MACRO to be tried. */
        private const val MACRO_RETRY_MARGIN_DPT = 0.3f
        /** Time to switch the focus mode before the search starts (about two preview frames). */
        private const val AF_MODE_SWITCH_DELAY_MS = 120L
        /** After the phone's result: time for the preview to show the final lens position, then frames for the loupe check. */
        private const val LOUPE_CHECK_SETTLE_MS = 150L
        private const val LOUPE_CHECK_FINAL_MS = 250L
        private const val DMF_CHECK_DELAY_MS = 500L
        // Matching manual focus to a loupe autofocus (matchManualFocusToAutofocus)
        private const val SHARPNESS_HISTORY = 40
        private const val MATCH_SAMPLES = 2
        private const val MATCH_REFERENCE_WINDOW_MS = 300L
        private const val MATCH_LENS_SETTLE_TIMEOUT_MS = 450L
        /** A new request takes a few frames to reach the sensor and the lens. */
        private const val MATCH_MIN_SETTLE_MS = 70L
        private const val MATCH_FRAME_LAG_MS = 70L
        /** Manual focus counts as matching autofocus from this share of its sharpness. */
        private const val MATCH_OK_SHARE = 0.85f
        /** After a clear peak, a drop below this share of it ends the search in that direction. */
        private const val MATCH_PAST_PEAK_SHARE = 0.7f
        /** Coarse search step for a 24 mm lens; longer lenses have a narrower sharp zone and get a smaller one. */
        private const val MATCH_COARSE_STEP_DPT = 1.0f
        private const val MATCH_MIN_COARSE_STEP_DPT = 0.4f
        private const val MATCH_FAR_RANGE_DPT = 1.5f
        // Towards infinity a tele lens is sharp only within a few hundredths of a diopter (S23 3x: neither 0.10 nor
        // 0.25 dpt was sharp), so there the search goes on in finer steps
        private const val MATCH_FAR_ZONE_DPT = 0.6f
        private const val MATCH_FAR_FINE_STEP_DPT = 0.03f
        /** A probe counts as a gain only above this share of the best so far (frame noise is a few percent). */
        private const val MATCH_GAIN_SHARE = 1.05f
        private const val MATCH_STEPS_WITHOUT_GAIN = 2
        private const val MATCH_LEARN_MAX_SHARE = 1.2f
        /**
         * How close to the closest focus limit a focus is no longer confirmed. The lens often stops a bit before the
         * calibrated limit (Honor 1x: limit 14.3 dpt, lens end 14.0 dpt), so the margin is a share of the limit.
         */
        private const val CLOSEST_FOCUS_TOLERANCE_DPT = 0.05f
        private const val CLOSEST_FOCUS_TOLERANCE_SHARE = 0.05f
        /** From dimming the screen to putting the camera to sleep. */
        private const val IDLE_DIM_TO_SLEEP_MS = 30_000L
        private const val SCREEN_UNLOCK_POLL_MS = 500L
        private const val SCREEN_UNLOCK_SETTLE_MS = 300L
        /** How often, during an exception (timelapse, self-timer, capture), it is checked whether it has ended. */
        private const val IDLE_EXEMPT_RECHECK_MS = 5_000L
    }

    private val cameraManager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
    private val coroutineScope = CoroutineScope(Dispatchers.Main + SupervisorJob())

    private val _uiState = MutableStateFlow(CameraUiState())
    val uiState: StateFlow<CameraUiState> = _uiState.asStateFlow()

    private var backgroundThread: HandlerThread? = null
    private var backgroundHandler: Handler? = null

    private var cameraDevice: CameraDevice? = null
    private var captureSession: CameraCaptureSession? = null
    private var rawImageReader: ImageReader? = null
    private var previewSurface: Surface? = null
    private var previewSurfaceTexture: SurfaceTexture? = null
    private var previewRequestBuilder: CaptureRequest.Builder? = null

    private var currentCharacteristics: CameraCharacteristics? = null
    private var currentActiveArray: Rect? = null
    /** Where autofocus last searched on this lens (sensor area), for focusing again after the camera is reopened. */
    private var lastAfArea: MeteringRectangle? = null
    /** The last loupe focus search saw a sharper image than where autofocus stopped. */
    private var missedPeak: LoupeFocusCheck.Evaluation? = null
    private var currentSensorOrientation: Int = 90
    var hasAutofocus: Boolean = true
        private set
    private var lastFocusDistance: Float? = null

    @Volatile
    private var isManualFocusActive: Boolean = false

    private var lastViewWidth: Int = 1080
    private var lastViewHeight: Int = 1440

    private var lastMeasuredIso: Int = 100
    private var lastMeasuredExpTime: Long = 33_333_333L

    private var exposureCountdownJob: Job? = null
    private var timerJob: Job? = null
    private var timelapseJob: Job? = null
    private var burstJob: Job? = null

    /** Completed once the shot is over: the photo is handed over to saving, the capture failed or the camera closed. */
    private var stillCaptureDeferred: CompletableDeferred<Unit>? = null
    private var stillCaptureTimeoutMs = 0L
    private var stillCaptureStartedAtMs = 0L

    private var aeLockJob: Job? = null
    @Volatile
    private var isAwaitingAeConvergence: Boolean = false
    @Volatile
    private var aePrecaptureStarted: Boolean = false
    @Volatile
    private var aePrecaptureStartTime: Long = 0L

    private var isTorchSuspendedForViewer: Boolean = false
    private var hasAwbConverged: Boolean = false
    @Volatile private var awbRemeasureUntilMs = 0L
    private var lastAwbGains: RggbChannelVector? = null
    private var lastAwbTransform: ColorSpaceTransform? = null

    private var toneGenerator: ToneGenerator? = try {
        ToneGenerator(AudioManager.STREAM_NOTIFICATION, 85)
    } catch (_: Exception) { null }

    var currentDeviceOrientationDegrees: Int = 0
        private set

    private val orientationEventListener = object : OrientationEventListener(context, SensorManager.SENSOR_DELAY_UI) {
        override fun onOrientationChanged(orientation: Int) {
            if (orientation == ORIENTATION_UNKNOWN) return
            val newRotation = when (orientation) {
                in 45..134 -> 90
                in 135..224 -> 180
                in 225..314 -> 270
                else -> 0
            }
            if (newRotation != currentDeviceOrientationDegrees) {
                currentDeviceOrientationDegrees = newRotation
            }
        }
    }

    private var pendingStillCaptureResult: TotalCaptureResult? = null
    private var pendingStillImage: Image? = null
    private var pendingCustomFileName: String? = null
    private val captureSyncLock = Any()

    private var lastActivePhysicalId: String? = null
    private var rearTorchCameraId: String? = null
    @Volatile private var afTriggerAtMs = 0L
    @Volatile private var afScanSeen = false
    /** Sharpness of the loupe center during a focus search from the loupe (samples come from the UI). */
    private val loupeFocusCheck = LoupeFocusCheck()
    private val focusMatchMemory = FocusMatchMemory(context)
    // Diagnostics: after a tap, log which focus area the phone really used and how it ended
    @Volatile private var afResultLogPending = false
    private var mainEquivalentMm = 0f

    // Preview watchdog: time of the last frame and number of camera recovery attempts
    @Volatile private var lastFrameAtMs = 0L
    @Volatile private var lastPreviewExposureMs = 0L
    @Volatile private var cameraReopenAttempts = 0
    /** Last lens that delivered an image; the app returns to it when another lens gives no image. */
    @Volatile private var lastWorkingLensKey: String? = null
    /** Notice shown only with the first preview frame (opening the camera clears old messages). */
    @Volatile private var pendingNotice: String? = null
    /** Camera being opened right now; an error of a camera closed later is thus not taken as an error of the new one. */
    @Volatile private var openingCameraId: String? = null
    private var cameraRecoveryJob: Job? = null
    private var frameWatchdogJob: Job? = null
    private var activeLens: CameraSensorInfo? = null
    private var lastLoggedAfDistance: Float? = null
    // Latest lens position from the preview results; matching the manual focus waits for the lens to stop
    @Volatile private var lensReportDist: Float? = null
    @Volatile private var lensReportStationary = false
    @Volatile private var lensReportManual = false
    @Volatile private var lensReportAtMs = 0L
    // Loupe sharpness of the last frames (also outside a focus search), for matching the manual focus to autofocus
    private val recentSharpness = ArrayDeque<Pair<Long, Float>>()
    @Volatile private var isMatchingFocus = false
    @Volatile private var pausedAtMs = 0L
    private var idleJob: Job? = null
    private var afScanJob: Job? = null
    // Diagnostics: where the lens really goes after switching to manual focus
    @Volatile private var dmfCheckTarget: Float? = null
    @Volatile private var dmfCheckAtMs = 0L
    private var lastUserActivityMs = 0L

    init {
        CameraDiagnostics.init(context)
        val crashPrefs = context.getSharedPreferences("camera_settings_prefs", Context.MODE_PRIVATE)
        if (crashPrefs.getBoolean("has_crashed_last_time", false)) {
            val errorMsg = crashPrefs.getString("last_crash_message", "Unknown error") ?: "Unknown crash event"
            crashPrefs.edit().putBoolean("has_crashed_last_time", false).apply()
            CameraDiagnostics.log("CRASH", "Previous crash: $errorMsg")
            pendingNotice = text(R.string.error_previous_crash)
        }

        try {
            orientationEventListener.enable()
        } catch (e: Exception) {
            Log.w(TAG, "Cannot enable orientation listener", e)
        }

        preferences.removeLegacyAppProfiles()
        loadSettingsFromPrefs()
        refreshStorageInfo()
        discoverCameras()
    }

    private fun loadSettingsFromPrefs() {
        val prefs = context.getSharedPreferences(PREFS_SETTINGS, Context.MODE_PRIVATE)
        val presets = (1..QUICK_PRESET_COUNT).map { loadPresetFromPrefs(prefs, it, "Preset $it") }
        val savedActiveSlot = if (prefs.contains("active_slot")) prefs.getInt("active_slot", -1).takeIf { it in 1..QUICK_PRESET_COUNT } else null
        val shutterSoundEnabled = prefs.getBoolean("shutter_sound", true)
        val modeNameOverlay = prefs.getBoolean("mode_name_overlay", true)
        val flashScreenEnabled = prefs.getBoolean("shutter_flash_screen", false)
        val controlHaptics = prefs.getBoolean("haptics_controls", true)
        val focusRingHaptics = prefs.getBoolean("haptics_focus_ring", true)
        val burstCount = prefs.getInt("burst_count", 5).coerceIn(2, 5)
        val timerDuration = prefs.getInt("timer_duration", 1).coerceIn(1, 60)
        val timerBeep = prefs.getBoolean("timer_beep", true)
        val timerFlash = prefs.getBoolean("timer_flash", true)
        val bracketingStep = prefs.getFloat("bracketing_ev", 1.0f)
        val focusStepMultiplier = prefs.getFloat("focus_bracket_step", 1f)
        val profileName = prefs.getString("dng_profile", "DNG Camera") ?: "DNG Camera"

        val savedMaxIso = preferences.getMaxAutoIso("default")
        val savedAntiBlur = preferences.getAntiBlurMinShutterSpeed("default")
        val savedManualIso = preferences.getLastManualIso()
        val savedManualExp = preferences.getLastManualExposureTime()
        val savedProfiles = preferences.getProfiles()
        // Older versions could leave a preset and a profile active together, or one whose limits are no longer set
        val activeSlot = savedActiveSlot?.takeIf { slot -> presets.any { it.slot == slot && areLimitsSet(it.limits) } }
        if (activeSlot != savedActiveSlot) saveActivePresetSlot(null)
        val savedActiveProfile = preferences.getActiveProfileName()
        val activeProfile = savedActiveProfile?.takeIf { name ->
            activeSlot == null && savedProfiles.any { it.name.equals(name, ignoreCase = true) && areLimitsSet(it.limits) }
        }
        if (activeProfile != savedActiveProfile) preferences.setActiveProfileName(null)
        // The range matches the slider in the settings: 1 s to 10 min
        val savedTimelapseInterval = preferences.getTimelapseInterval().coerceIn(1, 600)
        val savedTimelapseDuration = preferences.getTimelapseDuration()
        val underExpEnabled = preferences.isUnderExposureShortcutEnabled()
        val underExpThreshold = preferences.getUnderExposureEvThreshold()
        val underExpDelay = preferences.getUnderExposureDelaySeconds()
        val zslEnabled = preferences.isZslEnabled()
        val shadingOff = preferences.isShadingModeOff()
        val minBrightness = preferences.getViewfinderMinBrightness()

        _uiState.update {
            it.copy(
                maxAutoIsoLimit = savedMaxIso,
                antiBlurMinShutterSpeedNs = savedAntiBlur,
                manualIso = savedManualIso,
                manualExposureTimeNs = savedManualExp,
                savedProfiles = savedProfiles,
                activeProfileName = activeProfile,
                quickPresets = presets,
                activeQuickPresetSlot = activeSlot,
                isShutterSoundEnabled = shutterSoundEnabled,
                isModeNameOverlayEnabled = modeNameOverlay,
                isShutterFlashScreenEnabled = flashScreenEnabled,
                isControlHapticsEnabled = controlHaptics,
                isFocusRingHapticsEnabled = focusRingHaptics,
                burstCount = burstCount,
                timerDurationSeconds = timerDuration,
                isTimerBeepEnabled = timerBeep,
                isTimerFlashBlinkEnabled = timerFlash,
                bracketingEvStep = bracketingStep,
                focusBracketStepMultiplier = focusStepMultiplier,
                timelapseIntervalSeconds = savedTimelapseInterval,
                timelapseDurationMinutes = savedTimelapseDuration,
                dngProfileName = profileName,
                isUnderExposureShortcutEnabled = underExpEnabled,
                underExposureEvThreshold = underExpThreshold,
                underExposureDelaySeconds = underExpDelay,
                isZslEnabled = zslEnabled,
                isShadingModeOff = shadingOff,
                viewfinderMinBrightness = minBrightness,
                idleSleepSeconds = preferences.getIdleSleepSeconds(),
                fontSizeStep = preferences.getFontSizeStep().coerceIn(0, FONT_SIZE_SCALES.lastIndex),
                screenRotation = preferences.getScreenRotation().coerceIn(0, 2),
                shakeWarning = preferences.getShakeWarning(),
                exposureDisplay = preferences.getExposureDisplay(),
                isViewfinderBrightnessLocked = preferences.isViewfinderBrightnessLocked(),
                underExposureAutoIso = preferences.getUnderExposureAutoIso(),
                exposureCalibrationEv = preferences.getExposureCalibrationEv(),
                dmfSensitivity = preferences.getDmfSensitivity()
            )
        }
    }

    /** The limits now set for the lenses are exactly these. */
    private fun areLimitsSet(limits: Map<String, LensLimitItem>): Boolean = limits.isNotEmpty() && limits.all { (key, item) ->
        preferences.getMaxAutoIso(key) == item.maxAutoIso && preferences.getAntiBlurMinShutterSpeed(key) == item.antiBlurMinShutterNs
    }

    private fun saveActivePresetSlot(slot: Int?) {
        context.getSharedPreferences(PREFS_SETTINGS, Context.MODE_PRIVATE).edit().putInt("active_slot", slot ?: -1).apply()
    }

    private fun reloadAllFromPreferences() {
        loadSettingsFromPrefs()
        discoverCameras()
        val lensKey = _uiState.value.selectedLens?.uniqueKey ?: "default"
        _uiState.update {
            it.copy(
                maxAutoIsoLimit = preferences.getMaxAutoIso(lensKey),
                antiBlurMinShutterSpeedNs = preferences.getAntiBlurMinShutterSpeed(lensKey)
            )
        }
        reopenCurrentCamera()
    }

    private fun refreshProfileLists() {
        _uiState.update {
            it.copy(
                savedProfiles = preferences.getProfiles(),
                activeProfileName = preferences.getActiveProfileName()
            )
        }
    }

    fun exportLimitsProfile(name: String): String? =
        preferences.getProfiles().find { it.name == name }?.let { SettingsBackup.limitsProfileFile(it) }

    fun exportBackup(): String = SettingsBackup.backupFile(
        SettingsBackup.snapshot(context),
        preferences.getProfiles()
    )

    fun parseImportFile(text: String): ImportedFile = SettingsBackup.parseFile(text)

    fun addImportedLimitsProfile(profile: LimitsProfile, name: String) {
        val list = preferences.getProfiles().filterNot { it.name.equals(name, ignoreCase = true) }
        preferences.replaceAllProfiles(listOf(profile.copy(name = name.trim(), timestamp = System.currentTimeMillis())) + list)
        refreshProfileLists()
        CameraDiagnostics.log("IMPORT", "Imported limits profile '$name'")
    }

    /**
     * Restores a backup. Lens calibrations (distances, closest focus, exposure simulation strength) are valid only for
     * the same phone model: they are not transferred from a backup of another model, even if the sensors have the same IDs. Returns a message for
     * the user.
     */
    fun restoreBackup(backup: ImportedFile.BackupFile): String {
        SettingsBackup.apply(context, backup.settings)
        preferences.replaceAllProfiles(backup.limitsProfiles)
        val otherPhone = backup.device != null && !backup.device.equals(SettingsBackup.currentDevice, ignoreCase = true)
        if (otherPhone) {
            preferences.getLensEntries()?.let { entries ->
                preferences.setLensEntries(entries.map {
                    it.copy(closeFocusCm = null, distanceCalibration = emptyList(), exposureSimScale = null)
                })
            }
        }
        reloadAllFromPreferences()
        CameraDiagnostics.log(
            "IMPORT",
            "Restored backup from ${backup.device ?: "unknown phone"}: ${backup.limitsProfiles.size} limits profiles" +
                if (otherPhone) ", lens calibrations not restored (other phone model)" else ""
        )
        return if (otherPhone) text(R.string.backup_restored_other_phone, backup.device ?: "")
        else text(R.string.backup_restored)
    }

    private fun loadPresetFromPrefs(prefs: android.content.SharedPreferences, slot: Int, defaultName: String): QuickPreset {
        val raw = prefs.getString("slot_$slot", null) ?: return QuickPreset(slot, defaultName, emptyMap())
        return try {
            val obj = JSONObject(raw)
            val name = obj.optString("name", defaultName)
            val limitsObj = obj.optJSONObject("limits")
            val limitsMap = mutableMapOf<String, LensLimitItem>()
            if (limitsObj != null) {
                val it = limitsObj.keys()
                while (it.hasNext()) {
                    val key = it.next()
                    val item = limitsObj.getJSONObject(key)
                    limitsMap[key] = LensLimitItem(
                        lensKey = key,
                        maxAutoIso = item.optInt("maxIso", 0),
                        antiBlurMinShutterNs = item.optLong("antiBlur", 0L)
                    )
                }
            }
            QuickPreset(slot, name, limitsMap)
        } catch (_: Exception) {
            QuickPreset(slot, defaultName, emptyMap())
        }
    }

    private fun savePresetToPrefs(preset: QuickPreset) {
        val prefs = context.getSharedPreferences(PREFS_SETTINGS, Context.MODE_PRIVATE)
        try {
            val obj = JSONObject()
            obj.put("slot", preset.slot)
            obj.put("name", preset.name)
            val limitsObj = JSONObject()
            preset.limits.forEach { (key, item) ->
                val itemObj = JSONObject()
                itemObj.put("maxIso", item.maxAutoIso)
                itemObj.put("antiBlur", item.antiBlurMinShutterNs)
                limitsObj.put(key, itemObj)
            }
            obj.put("limits", limitsObj)
            prefs.edit().putString("slot_${preset.slot}", obj.toString()).apply()
        } catch (e: Exception) {
            Log.e(TAG, "Error saving preset ${preset.slot}", e)
        }
    }

    fun loadQuickPreset(slot: Int) {
        val preset = _uiState.value.quickPresets.find { it.slot == slot } ?: return
        val lenses = _uiState.value.availableLenses

        for (lens in lenses) {
            val limitItem = preset.limits[lens.uniqueKey]
            val maxIso = limitItem?.maxAutoIso ?: 0
            val antiBlur = limitItem?.antiBlurMinShutterNs ?: 0L
            preferences.setMaxAutoIso(lens.uniqueKey, maxIso)
            preferences.setAntiBlurMinShutterSpeed(lens.uniqueKey, antiBlur)
        }

        val curKey = _uiState.value.selectedLens?.uniqueKey ?: "default"
        val newMaxIso = preferences.getMaxAutoIso(curKey)
        val newAntiBlur = preferences.getAntiBlurMinShutterSpeed(curKey)

        // Only one of them is active, otherwise a limit changed by the sliders would be written into both
        saveActivePresetSlot(slot)
        preferences.setActiveProfileName(null)

        _uiState.update {
            it.copy(
                activeQuickPresetSlot = slot,
                activeProfileName = null,
                maxAutoIsoLimit = newMaxIso,
                antiBlurMinShutterSpeedNs = newAntiBlur
            )
        }
        updatePreviewExposure()
        CameraDiagnostics.log("PRESET", "Activated quick preset $slot: '${preset.name}'")
    }

    fun saveQuickPreset(slot: Int, name: String) {
        val trimmedName = name.trim().take(PRESET_NAME_MAX_LENGTH).trim().ifEmpty { "Preset $slot" }
        val lenses = _uiState.value.availableLenses
        val limitsMap = mutableMapOf<String, LensLimitItem>()
        for (lens in lenses) {
            val maxIso = preferences.getMaxAutoIso(lens.uniqueKey)
            val antiBlur = preferences.getAntiBlurMinShutterSpeed(lens.uniqueKey)
            limitsMap[lens.uniqueKey] = LensLimitItem(lens.uniqueKey, maxIso, antiBlur)
        }

        val updatedPreset = QuickPreset(slot, trimmedName, limitsMap)
        savePresetToPrefs(updatedPreset)

        val updatedList = _uiState.value.quickPresets.map {
            if (it.slot == slot) updatedPreset else it
        }

        // Only one of them is active, otherwise a limit changed by the sliders would be written into both
        saveActivePresetSlot(slot)
        preferences.setActiveProfileName(null)

        _uiState.update {
            it.copy(
                quickPresets = updatedList,
                activeQuickPresetSlot = slot,
                activeProfileName = null
            )
        }
        CameraDiagnostics.log("PRESET", "Saved new configuration to quick preset $slot: '$trimmedName'")
    }

    fun renameQuickPreset(slot: Int, name: String) {
        val preset = _uiState.value.quickPresets.find { it.slot == slot } ?: return
        val renamed = preset.copy(name = name.trim().take(PRESET_NAME_MAX_LENGTH).trim().ifEmpty { "Preset $slot" })
        savePresetToPrefs(renamed)
        _uiState.update { state ->
            state.copy(quickPresets = state.quickPresets.map { if (it.slot == slot) renamed else it })
        }
        CameraDiagnostics.log("PRESET", "Preset $slot renamed to '${renamed.name}'")
    }

    fun swapQuickPresets(slotA: Int, slotB: Int) {
        if (slotA == slotB) return
        val list = _uiState.value.quickPresets.toMutableList()
        val indexA = list.indexOfFirst { it.slot == slotA }
        val indexB = list.indexOfFirst { it.slot == slotB }
        if (indexA == -1 || indexB == -1) return

        val presetA = list[indexA]
        val presetB = list[indexB]

        val newPresetA = presetB.copy(slot = slotA)
        val newPresetB = presetA.copy(slot = slotB)

        list[indexA] = newPresetA
        list[indexB] = newPresetB

        savePresetToPrefs(newPresetA)
        savePresetToPrefs(newPresetB)

        var newActiveSlot = _uiState.value.activeQuickPresetSlot
        if (newActiveSlot == slotA) newActiveSlot = slotB
        else if (newActiveSlot == slotB) newActiveSlot = slotA

        context.getSharedPreferences(PREFS_SETTINGS, Context.MODE_PRIVATE)
            .edit()
            .putInt("active_slot", newActiveSlot ?: -1)
            .apply()

        _uiState.update {
            it.copy(
                quickPresets = list,
                activeQuickPresetSlot = newActiveSlot
            )
        }
        CameraDiagnostics.log("PRESET", "Swapped preset slots $slotA and $slotB")
    }

    fun getCurrentLimits(): Map<String, LensLimitItem> =
        _uiState.value.availableLenses.associate { lens ->
            lens.uniqueKey to LensLimitItem(
                lens.uniqueKey,
                preferences.getMaxAutoIso(lens.uniqueKey),
                preferences.getAntiBlurMinShutterSpeed(lens.uniqueKey)
            )
        }

    fun setShutterMode(mode: ShutterMode) {
        // Otherwise the timelapse would keep running without a sign on the shutter and couldn't be stopped with it
        if (mode != ShutterMode.TIMELAPSE && _uiState.value.isTimelapseRunning) {
            CameraDiagnostics.log("TIMELAPSE", "Stopped by switching to $mode")
            stopTimelapse()
        }
        _uiState.update { it.copy(shutterMode = mode, isShutterModeSelectorOpen = false) }
        if (mode == ShutterMode.TIMELAPSE) {
            refreshStorageInfo()
        }
    }

    fun toggleShutterModeSelector(open: Boolean? = null) {
        _uiState.update {
            it.copy(isShutterModeSelectorOpen = open ?: !it.isShutterModeSelectorOpen)
        }
        refreshStorageInfo()
    }

    fun setTimelapseInterval(seconds: Int) {
        // The range matches the slider in the settings: 1 s to 10 min
        val s = seconds.coerceIn(1, 600)
        preferences.setTimelapseInterval(s)
        _uiState.update { it.copy(timelapseIntervalSeconds = s) }
        refreshStorageInfo()
    }

    fun setTimelapseDuration(minutes: Int) {
        preferences.setTimelapseDuration(minutes)
        _uiState.update { it.copy(timelapseDurationMinutes = minutes) }
    }

    fun refreshStorageInfo() {
        try {
            val path = context.getExternalFilesDir(null) ?: context.filesDir
            val stat = StatFs(path.absolutePath)
            val blockSize = stat.blockSizeLong
            val totalBlocks = stat.blockCountLong
            val availableBlocks = stat.availableBlocksLong

            val totalBytes = totalBlocks * blockSize
            val usableBytes = availableBlocks * blockSize

            val minReservedBytes = (totalBytes * 0.05).toLong()
            val safeBytesForRaw = maxOf(0L, usableBytes - minReservedBytes)

            val avgDngBytes = 24_000_000L
            val estimatedShots = (safeBytesForRaw / avgDngBytes).toInt()

            val gbFree = safeBytesForRaw / (1024.0 * 1024.0 * 1024.0)
            val photos = AppLanguage.wrap(context).resources.getQuantityString(R.plurals.raw_photo_count, estimatedShots, estimatedShots)
            val formatted = String.format(Locale.US, "%.1f GB (≈ %s)", gbFree, photos)

            _uiState.update {
                it.copy(
                    storageAvailableFormatted = formatted,
                    timelapseSafeRemainingShots = estimatedShots
                )
            }
        } catch (e: Exception) {
            Log.w(TAG, "Error checking storage", e)
        }
    }

    fun setBurstCount(count: Int) {
        val clamped = count.coerceIn(2, 5)
        context.getSharedPreferences(PREFS_SETTINGS, Context.MODE_PRIVATE)
            .edit().putInt("burst_count", clamped).apply()
        _uiState.update { it.copy(burstCount = clamped) }
        CameraDiagnostics.log("SETTINGS", "Burst count: $clamped shots")
    }

    fun setTimerDurationSeconds(seconds: Int) {
        val clamped = seconds.coerceIn(1, 60)
        context.getSharedPreferences(PREFS_SETTINGS, Context.MODE_PRIVATE)
            .edit().putInt("timer_duration", clamped).apply()
        _uiState.update { it.copy(timerDurationSeconds = clamped) }
    }

    fun setTimerBeepEnabled(enabled: Boolean) {
        context.getSharedPreferences(PREFS_SETTINGS, Context.MODE_PRIVATE)
            .edit().putBoolean("timer_beep", enabled).apply()
        _uiState.update { it.copy(isTimerBeepEnabled = enabled) }
    }

    fun setTimerFlashBlinkEnabled(enabled: Boolean) {
        context.getSharedPreferences(PREFS_SETTINGS, Context.MODE_PRIVATE)
            .edit().putBoolean("timer_flash", enabled).apply()
        _uiState.update { it.copy(isTimerFlashBlinkEnabled = enabled) }
    }

    fun setBracketingEvStep(step: Float) {
        context.getSharedPreferences(PREFS_SETTINGS, Context.MODE_PRIVATE)
            .edit().putFloat("bracketing_ev", step).apply()
        _uiState.update { it.copy(bracketingEvStep = step) }
    }

    fun setModeNameOverlayEnabled(enabled: Boolean) {
        context.getSharedPreferences(PREFS_SETTINGS, Context.MODE_PRIVATE)
            .edit().putBoolean("mode_name_overlay", enabled).apply()
        _uiState.update { it.copy(isModeNameOverlayEnabled = enabled) }
    }

    fun setShutterSoundEnabled(enabled: Boolean) {
        context.getSharedPreferences(PREFS_SETTINGS, Context.MODE_PRIVATE)
            .edit().putBoolean("shutter_sound", enabled).apply()
        _uiState.update { it.copy(isShutterSoundEnabled = enabled) }
    }

    fun setControlHapticsEnabled(enabled: Boolean) {
        context.getSharedPreferences(PREFS_SETTINGS, Context.MODE_PRIVATE)
            .edit().putBoolean("haptics_controls", enabled).apply()
        _uiState.update { it.copy(isControlHapticsEnabled = enabled) }
    }

    fun setFocusRingHapticsEnabled(enabled: Boolean) {
        context.getSharedPreferences(PREFS_SETTINGS, Context.MODE_PRIVATE)
            .edit().putBoolean("haptics_focus_ring", enabled).apply()
        _uiState.update { it.copy(isFocusRingHapticsEnabled = enabled) }
    }

    fun setShutterFlashScreenEnabled(enabled: Boolean) {
        context.getSharedPreferences(PREFS_SETTINGS, Context.MODE_PRIVATE)
            .edit().putBoolean("shutter_flash_screen", enabled).apply()
        _uiState.update { it.copy(isShutterFlashScreenEnabled = enabled) }
    }

    fun setUnderExposureShortcutEnabled(enabled: Boolean) {
        preferences.setUnderExposureShortcutEnabled(enabled)
        _uiState.update { it.copy(isUnderExposureShortcutEnabled = enabled) }
    }

    fun setUnderExposureEvThreshold(threshold: Float) {
        preferences.setUnderExposureEvThreshold(threshold)
        _uiState.update { it.copy(underExposureEvThreshold = threshold) }
    }

    fun setUnderExposureDelaySeconds(seconds: Int) {
        val clamped = seconds.coerceIn(1, 5)
        preferences.setUnderExposureDelaySeconds(clamped)
        _uiState.update { it.copy(underExposureDelaySeconds = clamped) }
    }

    fun openFullscreenViewer(result: DngSaveResult? = null) {
        val target = result ?: _uiState.value.lastSavedResult
        if (target != null) {
            if (_uiState.value.flashMode == FlashMode.TORCH) {
                isTorchSuspendedForViewer = true
                temporarilySetTorchHardware(false)
            }
            _uiState.update {
                it.copy(
                    isFullscreenViewerOpen = true,
                    fullscreenPhotoResult = target
                )
            }
        }
    }

    fun closeFullscreenViewer() {
        val shouldResumeTorch = isTorchSuspendedForViewer
        isTorchSuspendedForViewer = false
        if (shouldResumeTorch && _uiState.value.flashMode == FlashMode.TORCH) {
            temporarilySetTorchHardware(true)
        }
        _uiState.update {
            it.copy(
                isFullscreenViewerOpen = false,
                fullscreenPhotoResult = null
            )
        }
    }

    fun clearLastSavedResult() {
        val shouldResumeTorch = isTorchSuspendedForViewer
        isTorchSuspendedForViewer = false
        if (shouldResumeTorch && _uiState.value.flashMode == FlashMode.TORCH) {
            temporarilySetTorchHardware(true)
        }
        _uiState.update {
            it.copy(
                lastSavedResult = null,
                fullscreenPhotoResult = null,
                isFullscreenViewerOpen = false
            )
        }
    }

    private fun temporarilySetTorchHardware(enabled: Boolean) {
        val session = captureSession ?: return
        val builder = previewRequestBuilder ?: return
        try {
            builder.set(CaptureRequest.FLASH_MODE, if (enabled) CaptureRequest.FLASH_MODE_TORCH else CaptureRequest.FLASH_MODE_OFF)
            session.setRepeatingRequest(builder.build(), previewCaptureCallback, backgroundHandler)
            updateStandaloneTorchState(enabled)
            CameraDiagnostics.log("TORCH", "Torch hardware temporarily set to: $enabled")
        } catch (e: Exception) {
            Log.w(TAG, "Failed to toggle torch hardware", e)
        }
    }

    fun checkLastSavedResultExists() {
        val current = _uiState.value.lastSavedResult ?: return
        val uri = current.uri ?: run {
            clearLastSavedResult()
            return
        }
        coroutineScope.launch(Dispatchers.IO) {
            val exists = try {
                context.contentResolver.query(
                    uri,
                    arrayOf(MediaStore.Images.Media._ID),
                    null,
                    null,
                    null
                )?.use { cursor -> cursor.moveToFirst() } == true
            } catch (e: Exception) {
                false
            }
            if (!exists) {
                CameraDiagnostics.log("STORAGE", "Last saved DNG no longer exists in MediaStore: $uri")
                withContext(Dispatchers.Main) {
                    _uiState.update { state ->
                        val isViewerAffected = state.fullscreenPhotoResult?.uri == uri
                        state.copy(
                            lastSavedResult = null,
                            sessionPhotos = state.sessionPhotos.filterNot { it.uri == uri },
                            fullscreenPhotoResult = if (isViewerAffected) null else state.fullscreenPhotoResult,
                            isFullscreenViewerOpen = if (isViewerAffected) false else state.isFullscreenViewerOpen
                        )
                    }
                }
            }
        }
    }

    private fun startBackgroundThread() {
        if (backgroundThread == null) {
            backgroundThread = HandlerThread("Camera2RawThread").apply {
                start()
                backgroundHandler = Handler(looper)
            }
        }
    }

    private fun stopBackgroundThread() {
        backgroundThread?.quitSafely()
        try {
            backgroundThread?.join()
        } catch (e: InterruptedException) {
            Log.e(TAG, "Error stopping background thread", e)
        }
        backgroundThread = null
        backgroundHandler = null
    }

    fun discoverCameras() {
        resolveUnavailableLenses()
        try {
            rearTorchCameraId = cameraManager.cameraIdList.firstOrNull { id ->
                try {
                    val chars = cameraManager.getCameraCharacteristics(id)
                    chars.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK &&
                        chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
                } catch (_: Exception) { false }
            }

            mainEquivalentMm = cameraManager.cameraIdList.firstNotNullOfOrNull { id ->
                sensorSpecFor(id, emptySet(), emptyMap())?.takeIf { !it.isFront }?.equivalentMm
            } ?: 0f

            val discoveredList = loadLensEntries().mapNotNull { sensorInfoFor(it) }.ifEmpty {
                // Setup from another phone or an invalid ID: propose a new one
                CameraDiagnostics.log("LENS_DISCOVERY", "Saved lens setup is not usable, proposing a new one")
                val fresh = LensConfig.autoAssign(scanSensors(), preferences.getHiddenCameraIds())
                preferences.setLensEntries(fresh)
                fresh.mapNotNull { sensorInfoFor(it) }
            }

            val sortedList = discoveredList.sortedWith(
                compareBy<CameraSensorInfo> { it.isFrontFacing }.thenBy { it.equivalentMm }
            )

            // Without RAW the app has nothing to shoot; a scan of all sensors only when the setup has no RAW at all
            val rawAvailable = sortedList.any { it.supportsRaw } || scanSensors().any { it.hasRaw }
            if (!rawAvailable) {
                CameraDiagnostics.log("RAW_SUPPORT", "No camera on this phone provides RAW to apps, DNG capture is not possible")
            }
            _uiState.update { it.copy(isRawUnsupported = !rawAvailable) }

            for (lens in sortedList) {
                try {
                    val cId = lens.physicalCameraId ?: lens.id
                    val cChars = cameraManager.getCameraCharacteristics(cId)
                    val afModes = cChars.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES) ?: intArrayOf()
                    val hasMacro = afModes.contains(CaptureRequest.CONTROL_AF_MODE_MACRO)
                    val minFocusDpt = cChars.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE) ?: 0f
                    CameraDiagnostics.log(
                        "MACRO_DISCOVERY",
                        "Lens '${lens.label}' (id $cId): supportsMacro=$hasMacro, minFocusDist=${minFocusDpt}dpt"
                    )
                } catch (_: Exception) {}
            }

            val savedCameraKey = preferences.getLastCameraId()
            val initialSelected = sortedList.find { it.uniqueKey == savedCameraKey && it.isVisible }
                ?: sortedList.filter { !it.isFrontFacing && it.isVisible }.minByOrNull { abs(it.magnification - 1f) }
                ?: sortedList.find { it.isVisible }
                ?: sortedList.firstOrNull()

            val initialMaxIso = initialSelected?.let { preferences.getMaxAutoIso(it.uniqueKey) } ?: 0
            val initialAntiBlur = initialSelected?.let { preferences.getAntiBlurMinShutterSpeed(it.uniqueKey) } ?: 0L

            _uiState.update {
                it.copy(
                    availableLenses = sortedList,
                    selectedLens = initialSelected,
                    maxAutoIsoLimit = initialMaxIso,
                    antiBlurMinShutterSpeedNs = initialAntiBlur
                )
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error detecting cameras", e)
            CameraDiagnostics.log("ERROR", "Camera detection failed: $e")
            _uiState.update { it.copy(errorMessage = text(R.string.error_camera_detection)) }
        }
    }

    // --- Lens setup (without knowing the brand or model) ---

    /** Reads the sensor parameters. Returns null if the phone doesn't know such an ID. */
    private fun sensorSpecFor(id: String, publicIds: Set<String>, parentOf: Map<String, String>): SensorSpec? {
        return try {
            val chars = cameraManager.getCameraCharacteristics(id)
            val focal = chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.firstOrNull() ?: 0f
            val physical = chars.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)
            val rawSize = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
                ?.getOutputSizes(ImageFormat.RAW_SENSOR)
                ?.maxByOrNull { it.width * it.height }
            SensorSpec(
                id = id,
                parentId = parentOf[id],
                focalMm = focal,
                equivalentMm = if (physical != null) LensConfig.equivalentFocalMm(focal, physical.width, physical.height) else focal,
                isFront = chars.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_FRONT,
                isLogical = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && chars.physicalCameraIds.isNotEmpty(),
                isPublic = id in publicIds,
                minFocusDpt = chars.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE) ?: 0f,
                rawWidth = rawSize?.width ?: 0,
                rawHeight = rawSize?.height ?: 0,
                hasRealDistances = chars.get(CameraCharacteristics.LENS_INFO_FOCUS_DISTANCE_CALIBRATION) !=
                    CameraMetadata.LENS_INFO_FOCUS_DISTANCE_CALIBRATION_UNCALIBRATED
            )
        } catch (_: Exception) {
            null
        }
    }

    private fun physicalIdsOfPublicCameras(publicIds: Set<String>): Map<String, String> {
        val parentOf = linkedMapOf<String, String>()
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return parentOf
        for (id in publicIds) {
            try {
                cameraManager.getCameraCharacteristics(id).physicalCameraIds.forEach { physical ->
                    if (physical !in publicIds) parentOf.putIfAbsent(physical, id)
                }
            } catch (_: Exception) {}
        }
        return parentOf
    }

    /** Finds all sensors: public ones, physical ones under them and hidden ones (tries IDs 0–99). */
    fun scanSensors(): List<SensorSpec> {
        val publicIds = cameraManager.cameraIdList.toSet()
        val parentOf = physicalIdsOfPublicCameras(publicIds)
        val ids = linkedSetOf<String>()
        ids.addAll(publicIds)
        ids.addAll(parentOf.keys)
        (0..99).forEach { ids.add(it.toString()) }
        val found = ids.mapNotNull { sensorSpecFor(it, publicIds, parentOf) }
        CameraDiagnostics.log("LENS_SCAN", found.joinToString(" | ") {
            "${it.id}:${String.format(Locale.US, "%.1f", it.focalMm)}mm eq${it.equivalentMm.toInt()}" +
                (if (it.isFront) " front" else "") + (if (it.isLogical) " logical" else "") +
                (if (it.isPublic) " public" else "") + (it.parentId?.let { p -> " via$p" } ?: "") +
                (if (it.hasRaw) "" else " noRAW")
        })
        return found
    }

    fun sensorSpecForId(id: String): SensorSpec? {
        val publicIds = cameraManager.cameraIdList.toSet()
        return sensorSpecFor(id.trim(), publicIds, physicalIdsOfPublicCameras(publicIds))
    }

    /** Saved setup; at first start it is proposed from the phone's sensors. */
    private fun loadLensEntries(): List<LensEntry> {
        preferences.getLensEntries()?.let { return it }
        val entries = LensConfig.autoAssign(scanSensors(), preferences.getHiddenCameraIds())
        preferences.setLensEntries(entries)
        CameraDiagnostics.log("LENS_DISCOVERY", "Proposed lens setup: ${entries.joinToString { "${it.label}=${it.cameraId}" }}")
        return entries
    }

    private fun sensorInfoFor(entry: LensEntry): CameraSensorInfo? {
        return try {
            val chars = cameraManager.getCameraCharacteristics(entry.cameraId)
            val focal = chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.firstOrNull() ?: 0f
            val physical = chars.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)
            val eq = if (physical != null) LensConfig.equivalentFocalMm(focal, physical.width, physical.height) else focal
            val rawSizes = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
                ?.getOutputSizes(ImageFormat.RAW_SENSOR) ?: emptyArray()
            val largestRaw = rawSizes.maxByOrNull { it.width * it.height }
                ?: chars.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)?.let { Size(it.width(), it.height()) }
                ?: Size(4000, 3000)
            CameraSensorInfo(
                id = entry.cameraId,
                label = entry.label,
                focalLength = focal,
                isFrontFacing = chars.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_FRONT,
                rawSize = largestRaw,
                supportsRaw = rawSizes.isNotEmpty(),
                isPhysical = entry.parentId != null,
                physicalCameraId = if (entry.parentId != null) entry.cameraId else null,
                logicalParentId = entry.parentId,
                isVisible = entry.enabled,
                details = String.format(Locale.US, "Sensor %s • %.1f mm", entry.cameraId, focal),
                uniqueKey = entry.key,
                equivalentMm = eq,
                magnification = if (mainEquivalentMm > 0f) eq / mainEquivalentMm else 1f,
                closeFocusCm = entry.closeFocusCm,
                // The slider saves tenths; other values (e.g. 1.05) come from a removed calibration and are not valid
                exposureSimScale = (entry.exposureSimScale ?: 1f).takeIf { abs(it * 10f - (it * 10f).roundToInt()) < 0.01f } ?: 1f,
                distanceCalibration = entry.distanceCalibration,
                sensorMinFocusDpt = chars.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE) ?: 0f,
                hasOis = chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION)
                    ?.contains(CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_ON) == true,
                focusCalibration = chars.get(CameraCharacteristics.LENS_INFO_FOCUS_DISTANCE_CALIBRATION)
                    ?: CameraMetadata.LENS_INFO_FOCUS_DISTANCE_CALIBRATION_UNCALIBRATED
            )
        } catch (e: Exception) {
            CameraDiagnostics.log("LENS_DISCOVERY", "Sensor ${entry.cameraId} (${entry.label}) is not available: ${e.message}")
            null
        }
    }

    /** Setup change: saves it, reloads the lenses and opens the camera. */
    private fun isSensorAvailable(entry: LensEntry): Boolean =
        try {
            cameraManager.getCameraCharacteristics(entry.cameraId)
            true
        } catch (_: Exception) {
            false
        }

    /**
     * A lens with a sensor that isn't here (a backup from the Samsung-ID version or from another phone): moved to the sensor
     * the app itself would give the same label on this phone. The calibration and closest focus are valid only
     * for the same phone, so the app asks about them. Without a replacement the lens is removed. Limits and presets
     * stay, they are tied to the lens key.
     */
    private fun resolveUnavailableLenses() {
        val entries = preferences.getLensEntries() ?: return
        val unavailable = entries.filterNot { isSensorAvailable(it) }
        if (unavailable.isEmpty()) {
            _uiState.update { it.copy(pendingLensRemap = null) }
            return
        }
        val sensors = scanSensors()
        val proposed = LensConfig.autoAssign(sensors, emptySet())
        var updated = entries
        var question: LensRemap? = null
        for (lens in unavailable) {
            val target = proposed.find { it.label == lens.label && it.cameraId != lens.cameraId }
            if (target == null) {
                updated = updated.filterNot { it.key == lens.key }
                CameraDiagnostics.log("LENS_REMAP", "Lens ${lens.label}: sensor ${lens.cameraId} is not available and has no replacement, removed")
                continue
            }
            val hasCalibration = lens.closeFocusCm != null || lens.distanceCalibration.isNotEmpty()
            if (!hasCalibration) {
                updated = remapLens(updated, lens, target.cameraId, target.parentId, keepCalibration = false)
                CameraDiagnostics.log("LENS_REMAP", "Lens ${lens.label}: sensor ${lens.cameraId} -> ${target.cameraId} (nothing to calibrate)")
            } else if (question == null) {
                val spec = sensors.find { it.id == target.cameraId }
                question = LensRemap(
                    entryKey = lens.key,
                    label = lens.label,
                    fromId = lens.cameraId,
                    toId = target.cameraId,
                    toParentId = target.parentId,
                    toDescription = spec?.let { LensConfig.describe(it) } ?: ""
                )
            }
        }
        if (updated != entries) preferences.setLensEntries(updated)
        _uiState.update { it.copy(pendingLensRemap = question) }
    }

    /** The lens gets a new sensor; another lens with the same sensor and label (added manually) is merged into it. */
    private fun remapLens(entries: List<LensEntry>, lens: LensEntry, toId: String, toParentId: String?, keepCalibration: Boolean): List<LensEntry> {
        val moved = lens.copy(
            cameraId = toId,
            parentId = toParentId,
            closeFocusCm = if (keepCalibration) lens.closeFocusCm else null,
            distanceCalibration = if (keepCalibration) lens.distanceCalibration else emptyList()
        )
        return entries
            .filterNot { it.key != lens.key && it.cameraId == toId && it.label == lens.label }
            .map { if (it.key == lens.key) moved else it }
    }

    /** Answer to the replacement sensor question. */
    fun applyLensRemap(keepCalibration: Boolean) {
        val remap = _uiState.value.pendingLensRemap ?: return
        val entries = preferences.getLensEntries() ?: return
        val lens = entries.find { it.key == remap.entryKey } ?: return
        CameraDiagnostics.log(
            "LENS_REMAP",
            "Lens ${remap.label}: sensor ${remap.fromId} -> ${remap.toId}, calibration ${if (keepCalibration) "kept" else "cleared"}"
        )
        _uiState.update { it.copy(pendingLensRemap = null) }
        applyLensEntries(remapLens(entries, lens, remap.toId, remap.toParentId, keepCalibration))
    }

    /** The question is postponed; it is repeated at the next start. */
    fun postponeLensRemap() {
        _uiState.update { it.copy(pendingLensRemap = null) }
    }

    private fun applyLensEntries(entries: List<LensEntry>) {
        preferences.setLensEntries(entries)
        discoverCameras()
        reopenCurrentCamera()
    }

    fun updateLensEntry(entry: LensEntry) {
        val current = preferences.getLensEntries() ?: return
        applyLensEntries(current.map { if (it.key == entry.key) entry else it })
    }

    fun addLens(sensor: SensorSpec, label: String) {
        val current = preferences.getLensEntries() ?: emptyList()
        var key = LensConfig.keyFor(sensor.id, label, sensor.isFront)
        if (current.any { it.key == key }) key = "${key}_${System.currentTimeMillis() % 10000}"
        applyLensEntries(current + LensEntry(key, sensor.id, sensor.parentId, label))
    }

    fun removeLens(key: String) {
        val current = preferences.getLensEntries() ?: return
        val remaining = current.filterNot { it.key == key }
        if (remaining.isNotEmpty()) applyLensEntries(remaining)
    }

    /** Discards the own setup and proposes it again from the phone's sensors. */
    fun resetLensesToAuto() {
        applyLensEntries(LensConfig.autoAssign(scanSensors()))
    }

    fun getLensEntries(): List<LensEntry> = preferences.getLensEntries() ?: emptyList()

    fun toggleCameraVisibility(sensorKey: String, visible: Boolean) {
        preferences.getLensEntries()?.let { entries ->
            preferences.setLensEntries(entries.map { if (it.key == sensorKey) it.copy(enabled = visible) else it })
        }
        _uiState.update { state ->
            val updated = state.availableLenses.map {
                if (it.uniqueKey == sensorKey) it.copy(isVisible = visible) else it
            }
            val currentSelected = state.selectedLens
            val newSelected = if (currentSelected?.uniqueKey == sensorKey && !visible) {
                updated.firstOrNull { it.isVisible }
            } else {
                currentSelected
            }
            state.copy(availableLenses = updated, selectedLens = newSelected)
        }
        _uiState.value.selectedLens?.let {
            selectLens(it)
        }
    }

    fun updateCameraLabel(sensorKey: String, label: String) {
        preferences.getLensEntries()?.let { entries ->
            preferences.setLensEntries(entries.map { if (it.key == sensorKey) it.copy(label = label) else it })
        }
        _uiState.update { state ->
            val updated = state.availableLenses.map {
                if (it.uniqueKey == sensorKey) it.copy(label = label) else it
            }
            state.copy(availableLenses = updated)
        }
    }

    fun selectLens(lens: CameraSensorInfo) {
        if (_uiState.value.isCapturing || _uiState.value.isTimelapseRunning || _uiState.value.isBurstRunning) {
            Log.w(TAG, "Lens switch ignored during ongoing exposure / timelapse")
            return
        }
        lastFocusDistance = null
        lastAfArea = null
        isManualFocusActive = false
        preferences.setLastCameraId(lens.uniqueKey)
        val savedMaxIso = preferences.getMaxAutoIso(lens.uniqueKey)
        val savedAntiBlur = preferences.getAntiBlurMinShutterSpeed(lens.uniqueKey)

        val curManualIso = _uiState.value.manualIso
        val curManualExp = _uiState.value.manualExposureTimeNs

        _uiState.update {
            it.copy(
                selectedLens = lens,
                isAeLocked = false,
                isAfLocked = false,
                focusPoint = null,
                showFocusRing = false,
                lockedIso = null,
                lockedExposureTimeNs = null,
                manualIso = curManualIso,
                manualExposureTimeNs = curManualExp,
                maxAutoIsoLimit = savedMaxIso,
                antiBlurMinShutterSpeedNs = savedAntiBlur
            )
        }
        reopenCurrentCamera()
    }

    fun onSurfaceAvailable(surface: Surface, surfaceTexture: SurfaceTexture? = null) {
        previewSurface = surface
        if (surfaceTexture != null) previewSurfaceTexture = surfaceTexture
        dismissErrorMessage()
        reopenCurrentCamera()
    }

    fun hasPreviewSurface(): Boolean = previewSurface != null

    /** The app went to the background. onSurfaceDestroyed closes the camera, everything else is turned off here. */
    fun onAppPaused() {
        pausedAtMs = System.currentTimeMillis()
        // Android takes the camera away from an app in the background, so the timelapse can't go on
        if (_uiState.value.isTimelapseRunning) {
            CameraDiagnostics.log("TIMELAPSE", "Stopped: the app went to the background")
            stopTimelapse()
            pendingNotice = text(R.string.error_timelapse_background)
        }
        try {
            orientationEventListener.disable()
        } catch (_: Exception) {}
        frameWatchdogJob?.cancel()
        frameWatchdogJob = null
        DngPreviewCache.setPaused(true)
        CameraDiagnostics.log("LIFECYCLE", "App paused: orientation sensor, watchdog and preview cache stopped")
    }

    /** A short leave (e.g. sharing to Lightroom) keeps the photo preview open, after a longer one the camera opens. */
    fun onAppResumed() {
        try {
            orientationEventListener.enable()
        } catch (_: Exception) {}
        DngPreviewCache.setPaused(false)
        val awayMs = if (pausedAtMs > 0L) System.currentTimeMillis() - pausedAtMs else 0L
        pausedAtMs = 0L
        if (awayMs > VIEWER_KEEP_IN_BACKGROUND_MS && _uiState.value.isFullscreenViewerOpen) {
            closeFullscreenViewer()
        }
        CameraDiagnostics.log("LIFECYCLE", "App resumed after ${awayMs / 1000} s")
    }

    fun onSurfaceDestroyed() {
        cameraRecoveryJob?.cancel()
        previewSurface = null
        previewSurfaceTexture = null
        closeCamera()
    }

    /** The camera disconnected, reported an error or frames stopped coming: reopen it without user action. */
    private fun scheduleCameraRecovery(reason: String) {
        if (previewSurface == null || cameraRecoveryJob?.isActive == true) return
        // With the screen off or locked Android gives the camera no image: that says nothing about the lens.
        // The camera stays closed (no battery drain) until the phone is unlocked, and the attempts are not counted.
        if (!isScreenUsable()) {
            CameraDiagnostics.log("CAMERA_RECOVERY", "Screen off or locked, camera closed until unlock: $reason")
            closeCamera()
            cameraRecoveryJob = coroutineScope.launch {
                while (!isScreenUsable()) delay(SCREEN_UNLOCK_POLL_MS)
                delay(SCREEN_UNLOCK_SETTLE_MS)
                cameraReopenAttempts = 0
                lastFrameAtMs = System.currentTimeMillis()
                if (previewSurface != null) reopenCurrentCamera()
            }
            return
        }
        if (cameraReopenAttempts >= MAX_CAMERA_REOPEN_ATTEMPTS) {
            CameraDiagnostics.log("CAMERA_RECOVERY", "Giving up recovery after $cameraReopenAttempts attempts: $reason")
            if (fallBackToWorkingLens()) return
            _uiState.update { it.copy(errorMessage = text(R.string.error_camera_not_responding)) }
            return
        }
        cameraReopenAttempts++
        val attempt = cameraReopenAttempts
        CameraDiagnostics.log("CAMERA_RECOVERY", "Attempt $attempt/$MAX_CAMERA_REOPEN_ATTEMPTS: $reason")
        cameraRecoveryJob = coroutineScope.launch {
            delay(500L * attempt)
            if (previewSurface != null) reopenCurrentCamera()
        }
    }

    /**
     * The lens gave no image even after repeated opening (e.g. the phone gives no RAW from this sensor): it is hidden
     * and the app returns to the last lens that worked, or to another visible one. Returns false if there is none.
     */
    private fun fallBackToWorkingLens(): Boolean {
        val state = _uiState.value
        val failed = state.selectedLens ?: return false
        // First a lens that already worked, otherwise the first other visible one (after app start on a non-working lens)
        val others = state.availableLenses.filter { it.isVisible && it.uniqueKey != failed.uniqueKey }
        val fallback = others.find { it.uniqueKey == lastWorkingLensKey } ?: others.firstOrNull() ?: return false
        CameraDiagnostics.log("CAMERA_RECOVERY", "Lens ${failed.label} (sensor ${failed.id}) gives no image: hidden, back to ${fallback.label}")
        cameraReopenAttempts = 0
        pendingNotice = text(R.string.error_lens_hidden, failed.label)
        preferences.getLensEntries()?.let { entries ->
            preferences.setLensEntries(entries.map { if (it.key == failed.uniqueKey) it.copy(enabled = false) else it })
        }
        _uiState.update { s ->
            s.copy(availableLenses = s.availableLenses.map { if (it.uniqueKey == failed.uniqueKey) it.copy(isVisible = false) else it })
        }
        selectLens(fallback)
        return true
    }

    private fun startFrameWatchdog() {
        if (frameWatchdogJob?.isActive == true) return
        frameWatchdogJob = coroutineScope.launch {
            while (true) {
                delay(2_000L)
                if (captureSession == null || previewSurface == null) continue
                val now = System.currentTimeMillis()
                // During a shutter exposure the preview legitimately stalls
                if (_uiState.value.isCapturing) {
                    lastFrameAtMs = now
                    continue
                }
                val limit = maxOf(FRAME_STALL_LIMIT_MS, lastPreviewExposureMs * 3)
                val silence = now - lastFrameAtMs
                if (silence > limit) {
                    lastFrameAtMs = now
                    scheduleCameraRecovery("no preview frame for ${silence} ms (camera ${cameraDevice?.id})")
                }
            }
        }
    }

    private fun isScreenUsable(): Boolean {
        val power = context.getSystemService(Context.POWER_SERVICE) as android.os.PowerManager
        val keyguard = context.getSystemService(Context.KEYGUARD_SERVICE) as android.app.KeyguardManager
        return power.isInteractive && !keyguard.isKeyguardLocked
    }

    private fun reopenCurrentCamera() {
        closeCamera()
        val lens = _uiState.value.selectedLens ?: return
        val surface = previewSurface ?: return
        openCamera(lens, surface)
    }

    fun getOptimalPreviewSize(isLandscape: Boolean = false): Size? {
        val chars = currentCharacteristics ?: return null
        val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP) ?: return null
        val sizes = map.getOutputSizes(SurfaceTexture::class.java)
            ?: map.getOutputSizes(Surface::class.java)
            ?: emptyArray()

        val fourToThreeSizes = sizes.filter {
            val aspect = it.width.toFloat() / it.height.toFloat()
            abs(aspect - (4f / 3f)) < 0.05f
        }

        return fourToThreeSizes.maxByOrNull { it.width * it.height }
            ?: sizes.maxByOrNull { it.width * it.height }
    }

    @SuppressLint("MissingPermission")
    private fun openCamera(lens: CameraSensorInfo, surface: Surface) {
        startBackgroundThread()
        try {
            val chars = cameraManager.getCameraCharacteristics(lens.id)
            currentCharacteristics = chars
            currentActiveArray = chars.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)
            currentSensorOrientation = chars.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90

            getOptimalPreviewSize()?.let { size ->
                previewSurfaceTexture?.setDefaultBufferSize(size.width, size.height)
                CameraDiagnostics.log("LENS_OPEN", "Preview for ID ${lens.id}: ${size.width}x${size.height}")
            }

            val minFocusDist = chars.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE) ?: 0f
            hasAutofocus = minFocusDist > 0f

            val isoRange = chars.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE)
            val minIso = isoRange?.lower ?: 50
            // The ISO 3200 ceiling applies everywhere, even if the sensor allows more
            val maxIso = minOf(isoRange?.upper ?: CameraUtils.MAX_ISO, CameraUtils.MAX_ISO)

            val expRange = chars.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE)
            val minExp = expRange?.lower ?: 125_000L
            val maxExp = maxOf(expRange?.upper ?: 30_000_000_000L, 30_000_000_000L)

            val hasRearFlash = rearTorchCameraId != null

            val isFlashAvail = if (lens.isFrontFacing) {
                chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            } else {
                chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true || hasRearFlash
            }
            val aeModes = chars.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_MODES) ?: intArrayOf()
            val autoFlashAvail = aeModes.contains(CameraCharacteristics.CONTROL_AE_MODE_ON_AUTO_FLASH) || (!lens.isFrontFacing && hasRearFlash)

            _uiState.update { state ->
                state.copy(
                    minIso = minIso,
                    maxIso = maxIso,
                    minExposureTimeNs = minExp,
                    maxExposureTimeNs = maxExp,
                    isFlashAvailable = isFlashAvail,
                    isAutoFlashSupported = autoFlashAvail,
                    flashMode = if (isFlashAvail) state.flashMode else FlashMode.OFF
                )
            }

            val rawSize = lens.rawSize
            rawImageReader = ImageReader.newInstance(
                rawSize.width,
                rawSize.height,
                ImageFormat.RAW_SENSOR,
                2
            ).apply {
                setOnImageAvailableListener({ reader ->
                    val image = reader.acquireNextImage() ?: return@setOnImageAvailableListener
                    Log.d(TAG, "RAW image received timestamp=${image.timestamp}")
                    synchronized(captureSyncLock) {
                        val result = pendingStillCaptureResult
                        val customName = pendingCustomFileName
                        if (result != null) {
                            pendingStillCaptureResult = null
                            pendingCustomFileName = null
                            processAndSaveDng(image, result, customFileName = customName)
                            stillCaptureDeferred?.complete(Unit)
                        } else {
                            pendingStillImage = image
                        }
                    }
                }, backgroundHandler)
            }

            lastActivePhysicalId = null
            activeLens = lens
            CameraDiagnostics.log(
                "LENS_OPEN",
                "Lens ${lens.label}: opening ID ${lens.id}" +
                    (lens.logicalParentId?.let { " via logical $it (physical stream)" } ?: "") +
                    " | sensor min focus $minFocusDist dpt, limit ${getMaxFocusDistance()} dpt, AF=$hasAutofocus"
            )

            tryOpenDevice(lens.logicalParentId ?: lens.id, lens, surface, null)

        } catch (e: Exception) {
            Log.e(TAG, "Error opening camera ${lens.id}", e)
            CameraDiagnostics.log("ERROR", "Opening camera ${lens.id} failed: $e")
            _uiState.update { it.copy(errorMessage = text(R.string.error_camera_open)) }
        }
    }

    @SuppressLint("MissingPermission")
    private fun tryOpenDevice(
        cameraIdToOpen: String,
        lens: CameraSensorInfo,
        surface: Surface,
        onFail: (() -> Unit)?
    ) {
        try {
            openingCameraId = cameraIdToOpen
            cameraManager.openCamera(cameraIdToOpen, object : CameraDevice.StateCallback() {
                override fun onOpened(camera: CameraDevice) {
                    cameraDevice = camera
                    dismissErrorMessage()
                    createCaptureSession(camera, surface, lens, cameraIdToOpen)
                }

                override fun onDisconnected(camera: CameraDevice) {
                    val wasCurrent = cameraDevice == camera
                    camera.close()
                    if (wasCurrent) cameraDevice = null
                    CameraDiagnostics.log("CAMERA_RECOVERY", "Camera ${camera.id} disconnected by the system")
                    if (wasCurrent) coroutineScope.launch { scheduleCameraRecovery("odpojenie kamery ${camera.id}") }
                }

                override fun onError(camera: CameraDevice, error: Int) {
                    val wasCurrent = cameraDevice == camera || (cameraDevice == null && camera.id == openingCameraId)
                    camera.close()
                    if (cameraDevice == camera) cameraDevice = null
                    CameraDiagnostics.log("CAMERA_RECOVERY", "Camera ${camera.id} error, code $error${if (wasCurrent) "" else " (already replaced, ignored)"}")
                    if (onFail != null) {
                        onFail()
                    } else if (wasCurrent) {
                        coroutineScope.launch { scheduleCameraRecovery("camera ${camera.id} error, code $error") }
                    }
                }
            }, backgroundHandler)
        } catch (e: Exception) {
            CameraDiagnostics.log("ERROR", "Opening camera $cameraIdToOpen failed: $e")
            if (onFail != null) onFail()
            else _uiState.update { it.copy(errorMessage = text(R.string.error_camera_open)) }
        }
    }

    private fun createCaptureSession(
        camera: CameraDevice,
        surface: Surface,
        lens: CameraSensorInfo,
        openedCameraId: String
    ) {
        val readerSurface = rawImageReader?.surface ?: return
        try {
            val isLogicalWithPhysicalTarget = openedCameraId == lens.logicalParentId && lens.physicalCameraId != null
            if (isLogicalWithPhysicalTarget && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val previewOutput = OutputConfiguration(surface).apply {
                    setPhysicalCameraId(lens.physicalCameraId)
                }
                val rawOutput = OutputConfiguration(readerSurface).apply {
                    setPhysicalCameraId(lens.physicalCameraId)
                }

                camera.createCaptureSessionByOutputConfigurations(
                    listOf(previewOutput, rawOutput),
                    object : CameraCaptureSession.StateCallback() {
                        override fun onConfigured(session: CameraCaptureSession) {
                            if (cameraDevice != camera) {
                                try { session.close() } catch (_: Exception) {}
                                return
                            }
                            captureSession = session
                            startPreview(camera, session, surface, lens, openedCameraId)
                        }

                        override fun onConfigureFailed(session: CameraCaptureSession) {
                            if (cameraDevice != camera) return
                            createFallbackSession(camera, surface, readerSurface, lens, openedCameraId)
                        }
                    },
                    backgroundHandler
                )
            } else {
                createFallbackSession(camera, surface, readerSurface, lens, openedCameraId)
            }
        } catch (e: Exception) {
            createFallbackSession(camera, surface, readerSurface, lens, openedCameraId)
        }
    }

    private fun createFallbackSession(
        camera: CameraDevice,
        surface: Surface,
        readerSurface: Surface,
        lens: CameraSensorInfo,
        openedCameraId: String
    ) {
        if (cameraDevice != camera) return
        try {
            val targets = listOf(surface, readerSurface)
            camera.createCaptureSession(targets, object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(session: CameraCaptureSession) {
                    if (cameraDevice != camera) {
                        try { session.close() } catch (_: Exception) {}
                        return
                    }
                    captureSession = session
                    startPreview(camera, session, surface, lens, openedCameraId)
                }

                override fun onConfigureFailed(session: CameraCaptureSession) {
                    if (cameraDevice != camera) return
                    CameraDiagnostics.log("LENS_OPEN", "Stream configuration failed for ID ${lens.id}")
                    _uiState.update { it.copy(errorMessage = text(R.string.error_preview_setup)) }
                }
            }, backgroundHandler)
        } catch (e: Exception) {
            Log.e(TAG, "Error in createFallbackSession", e)
        }
    }

    private fun startPreview(
        camera: CameraDevice,
        session: CameraCaptureSession,
        surface: Surface,
        lens: CameraSensorInfo,
        openedCameraId: String
    ) {
        if (cameraDevice != camera) {
            Log.w(TAG, "startPreview ignored: cameraDevice already closed or replaced")
            return
        }
        try {
            hasAwbConverged = false
            val builder = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                addTarget(surface)
                set(CaptureRequest.CONTROL_MODE, CameraMetadata.CONTROL_MODE_AUTO)

                // After returning to the app the locked focus is restored, otherwise it would switch to continuous:
                // manual focus at its distance, an autofocus lock by focusing on the same spot again (below)
                val lockedFocus = lastFocusDistance?.takeIf { isManualFocusActive }
                if (hasAutofocus && lockedFocus != null) {
                    set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_OFF)
                    set(CaptureRequest.LENS_FOCUS_DISTANCE, lockedFocus)
                    isManualFocusActive = true
                    CameraDiagnostics.log("DMF_FOCUS", "[camera ${camera.id}] Locked focus restored at $lockedFocus dpt")
                } else if (hasAutofocus) {
                    set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
                } else {
                    set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_OFF)
                }

                set(CaptureRequest.CONTROL_SCENE_MODE, CaptureRequest.CONTROL_SCENE_MODE_DISABLED)
                set(CaptureRequest.STATISTICS_FACE_DETECT_MODE, CaptureRequest.STATISTICS_FACE_DETECT_MODE_OFF)

                applyExposureSettingsToBuilder(this)
            }
            previewRequestBuilder = builder
            session.setRepeatingRequest(builder.build(), previewCaptureCallback, backgroundHandler)
            lastFrameAtMs = System.currentTimeMillis()
            startFrameWatchdog()
            if (hasAutofocus && !isManualFocusActive && _uiState.value.isAfLocked) refocusAfterReopening()
        } catch (e: IllegalStateException) {
            Log.w(TAG, "CameraDevice was closed during startPreview: ${e.message}")
        } catch (e: Exception) {
            Log.e(TAG, "Error starting preview", e)
        }
    }

    // 1. Continuous exposure and EV diff calculation in preview
    private val previewCaptureCallback = object : CameraCaptureSession.CaptureCallback() {
        override fun onCaptureCompleted(
            session: CameraCaptureSession,
            request: CaptureRequest,
            result: TotalCaptureResult
        ) {
            val measuredExpTime = result.get(CaptureResult.SENSOR_EXPOSURE_TIME) ?: 33_333_333L
            lastFrameAtMs = System.currentTimeMillis()
            lastPreviewExposureMs = measuredExpTime / 1_000_000L
            cameraReopenAttempts = 0
            activeLens?.uniqueKey?.let { if (it != lastWorkingLensKey) lastWorkingLensKey = it }
            // Not from the last frames of a camera just being closed: returning to the app would clear it unseen
            if (pausedAtMs == 0L) pendingNotice?.let { notice ->
                pendingNotice = null
                _uiState.update { it.copy(errorMessage = notice) }
            }
            val measuredIso = result.get(CaptureResult.SENSOR_SENSITIVITY) ?: 100
            val afState = result.get(CaptureResult.CONTROL_AF_STATE)
            val aeState = result.get(CaptureResult.CONTROL_AE_STATE)
            val focusDist = result.get(CaptureResult.LENS_FOCUS_DISTANCE)
            if (afResultLogPending && afScanSeen && (afState == CaptureResult.CONTROL_AF_STATE_FOCUSED_LOCKED ||
                    afState == CaptureResult.CONTROL_AF_STATE_NOT_FOCUSED_LOCKED)
            ) {
                afResultLogPending = false
                val used = result.get(CaptureResult.CONTROL_AF_REGIONS)?.joinToString { it.rect.toShortString() } ?: "none"
                val requested = result.request.get(CaptureRequest.CONTROL_AF_REGIONS)?.joinToString { it.rect.toShortString() } ?: "none"
                val mode = result.get(CaptureResult.CONTROL_AF_MODE)
                CameraDiagnostics.log(
                    "AF_RESULT",
                    "[camera ${cameraDevice?.id}] ${if (afState == CaptureResult.CONTROL_AF_STATE_FOCUSED_LOCKED) "FOCUSED" else "NOT FOCUSED"} at $focusDist dpt, mode $mode, region requested $requested, used by phone $used"
                )
            }
            val awbState = result.get(CaptureResult.CONTROL_AWB_STATE)
            val awbGains = result.get(CaptureResult.COLOR_CORRECTION_GAINS)
            val awbTransform = result.get(CaptureResult.COLOR_CORRECTION_TRANSFORM)
            if (awbGains != null) lastAwbGains = awbGains
            if (awbTransform != null) lastAwbTransform = awbTransform
            val awbSettled = awbState == CaptureResult.CONTROL_AWB_STATE_CONVERGED ||
                awbState == CaptureResult.CONTROL_AWB_STATE_LOCKED
            if (awbSettled && System.currentTimeMillis() >= awbRemeasureUntilMs) {
                if (!hasAwbConverged) {
                    hasAwbConverged = true
                    CameraDiagnostics.log("AWB", "White balance settled: $awbGains")
                    if (_uiState.value.isAeLocked) {
                        updatePreviewExposure()
                    }
                }
            }

            // Autofocus may end beyond the lens limit; we don't interrupt it during the search,
            // otherwise the lens would stop before it finds the tapped point
            val focusLimit = getMaxFocusDistance()
            val afSearching = afState == CaptureResult.CONTROL_AF_STATE_ACTIVE_SCAN ||
                afState == CaptureResult.CONTROL_AF_STATE_PASSIVE_SCAN
            // Uncalibrated sensor without its own limit: the numbers are not a distance, nothing to guard
            val limitIsMeaningful = activeLens?.closeFocusCm != null ||
                activeLens?.focusCalibration != CameraMetadata.LENS_INFO_FOCUS_DISTANCE_CALIBRATION_UNCALIBRATED
            if (hasAutofocus && !isManualFocusActive && focusLimit > 0f && !afSearching &&
                afTriggerAtMs == 0L && limitIsMeaningful &&
                focusDist != null && focusDist > focusLimit + AF_LIMIT_MARGIN_DPT
            ) {
                CameraDiagnostics.log("AF_CLAMP", "[camera ${cameraDevice?.id}] AF moved to ${String.format(Locale.US, "%.2f", focusDist)} dpt -> clamped at $focusLimit dpt")
                lastFocusDistance = focusLimit
                lockFocusForManualDmf()
                // Hitting the lens limit means it could not focus there: red
                _uiState.update { it.copy(focusRingState = FocusRingState.FAILED) }
            }

            // Where autofocus really focuses (on a change of >= 0.1 dpt)
            if (focusDist != null && !isManualFocusActive) {
                val prev = lastLoggedAfDistance
                if (prev == null || abs(focusDist - prev) >= 0.1f) {
                    lastLoggedAfDistance = focusDist
                    val cm = if (focusDist > 0.01f) "${(100f / focusDist).toInt()} cm" else "∞"
                    CameraDiagnostics.log("AF_DIST", "[camera ${cameraDevice?.id}] AF focusing at ${String.format(Locale.US, "%.2f", focusDist)} dpt ($cm), AF_STATE=${result.get(CaptureResult.CONTROL_AF_STATE)}, limit ${getMaxFocusDistance()} dpt")
                }
            }

            // Detect silent lens switch in logical camera (e.g. 3x -> 1x crop on close focus)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val activePhysId = result.get(CaptureResult.LOGICAL_MULTI_CAMERA_ACTIVE_PHYSICAL_ID)
                if (activePhysId != null && activePhysId != lastActivePhysicalId) {
                    CameraDiagnostics.log(
                        "LENS_SWITCH",
                        "Active physical sensor: ${lastActivePhysicalId ?: "-"} -> $activePhysId (camera ${cameraDevice?.id}, focus ${focusDist ?: "?"} dpt)"
                    )
                    lastActivePhysicalId = activePhysId
                }
            }

            // Lens position for the loupe indicator (also in manual focus: shows where the lens really got)
            if (focusDist != null) {
                val shown = _uiState.value.lensFocusDiopters
                if (shown == null || abs(focusDist - shown) >= 0.01f) {
                    _uiState.update { it.copy(lensFocusDiopters = focusDist) }
                }
            }

            // In manual focus (DMF), sensor must not overwrite chosen value
            // Real lens position; the limit guard stops at the limit above, clamping would defocus after opening the loupe
            if (focusDist != null && focusDist > 0f && !isManualFocusActive) {
                lastFocusDistance = focusDist
            }
            if (focusDist != null) {
                lensReportDist = focusDist
                lensReportStationary = result.get(CaptureResult.LENS_STATE) != CaptureResult.LENS_STATE_MOVING
                lensReportManual = result.get(CaptureResult.CONTROL_AF_MODE) == CaptureResult.CONTROL_AF_MODE_OFF
                lensReportAtMs = System.currentTimeMillis()
            }
            dmfCheckTarget?.let { target ->
                if (System.currentTimeMillis() - dmfCheckAtMs > DMF_CHECK_DELAY_MS) {
                    dmfCheckTarget = null
                    CameraDiagnostics.log(
                        "DMF_CHECK",
                        "[camera ${cameraDevice?.id}] requested $target dpt, lens reports $focusDist dpt, lens state ${result.get(CaptureResult.LENS_STATE)}"
                    )
                }
            }

            if (afState == CaptureResult.CONTROL_AF_STATE_ACTIVE_SCAN) afScanSeen = true
            val afSettled = afTriggerAtMs == 0L ||
                (afScanSeen && afState != CaptureResult.CONTROL_AF_STATE_ACTIVE_SCAN) ||
                System.currentTimeMillis() - afTriggerAtMs > AF_SCAN_START_WAIT_MS
            if (afSettled) afTriggerAtMs = 0L

            // Colors: white = focusing or unknown, green only after a verified focus. Whenever autofocus moves the lens
            // on its own (continuous focus), a green from before no longer applies.
            if (hasAutofocus && !isManualFocusActive && afScanJob?.isActive != true) {
                val requestMode = result.request.get(CaptureRequest.CONTROL_AF_MODE)
                val continuous = requestMode == CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE ||
                    requestMode == CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO
                val ring = _uiState.value.focusRingState
                val newRing = when {
                    afSearching && ring == FocusRingState.FOCUSED -> FocusRingState.SEARCHING
                    !continuous -> ring
                    afState == CaptureResult.CONTROL_AF_STATE_PASSIVE_UNFOCUSED ||
                        afState == CaptureResult.CONTROL_AF_STATE_NOT_FOCUSED_LOCKED -> FocusRingState.FAILED
                    afState == CaptureResult.CONTROL_AF_STATE_PASSIVE_SCAN -> FocusRingState.SEARCHING
                    afState == CaptureResult.CONTROL_AF_STATE_PASSIVE_FOCUSED ||
                        afState == CaptureResult.CONTROL_AF_STATE_FOCUSED_LOCKED ->
                        // Continuous focus finished: green, red at the lens limit
                        if (focusDist != null && isAtClosestFocusLimit(focusDist)) FocusRingState.FAILED
                        else if (ring == FocusRingState.LOCKED) ring
                        else FocusRingState.FOCUSED
                    else -> ring
                }
                if (newRing != ring) _uiState.update { it.copy(focusRingState = newRing) }
            }

            val isAfFocused = !hasAutofocus || (afSettled && (
                afState == CaptureResult.CONTROL_AF_STATE_FOCUSED_LOCKED ||
                    afState == CaptureResult.CONTROL_AF_STATE_PASSIVE_FOCUSED))
            val isAfFailed = afSettled && afState == CaptureResult.CONTROL_AF_STATE_NOT_FOCUSED_LOCKED

            val state = _uiState.value

            if (!state.isAeLocked && (state.manualIso == null || state.manualExposureTimeNs == null)) {
                lastMeasuredIso = measuredIso
                lastMeasuredExpTime = measuredExpTime
            }

            if (isAwaitingAeConvergence) {
                val timeElapsed = System.currentTimeMillis() - aePrecaptureStartTime
                CameraDiagnostics.logFrame(aeState, measuredIso, measuredExpTime, timeElapsed, true)

                if (aeState == CaptureResult.CONTROL_AE_STATE_SEARCHING ||
                    aeState == CaptureResult.CONTROL_AE_STATE_PRECAPTURE
                ) {
                    aePrecaptureStarted = true
                }
                val isConverged = aeState == CaptureResult.CONTROL_AE_STATE_CONVERGED ||
                                  aeState == CaptureResult.CONTROL_AE_STATE_FLASH_REQUIRED ||
                                  aeState == CaptureResult.CONTROL_AE_STATE_LOCKED

                if (aePrecaptureStarted && isConverged && timeElapsed >= 280L) {
                    isAwaitingAeConvergence = false
                    aePrecaptureStarted = false
                    aeLockJob?.cancel()
                    lastMeasuredIso = measuredIso
                    lastMeasuredExpTime = measuredExpTime
                    coroutineScope.launch {
                        lockCurrentExposure(measuredIso, measuredExpTime)
                    }
                }
            }

            val displayIso: Int
            val displayExpTime: Long

            if (state.manualIso != null && state.manualExposureTimeNs != null) {
                displayIso = state.manualIso.coerceIn(state.minIso, state.maxIso)
                displayExpTime = state.manualExposureTimeNs.coerceIn(state.minExposureTimeNs, state.maxExposureTimeNs)
            } else if (state.manualIso != null) {
                displayIso = state.manualIso.coerceIn(state.minIso, state.maxIso)
                if (state.isAeLocked && state.lockedExposureTimeNs != null) {
                    displayExpTime = state.lockedExposureTimeNs.coerceIn(state.minExposureTimeNs, state.maxExposureTimeNs)
                } else {
                    val factor = lastMeasuredIso.toDouble() / displayIso.toDouble()
                    var calculatedExp = (lastMeasuredExpTime.toDouble() * factor).toLong()

                    if (state.antiBlurMinShutterSpeedNs > 0L && calculatedExp > state.antiBlurMinShutterSpeedNs) {
                        calculatedExp = state.antiBlurMinShutterSpeedNs
                    }
                    displayExpTime = calculatedExp.coerceIn(state.minExposureTimeNs, state.maxExposureTimeNs)
                }
            } else if (state.manualExposureTimeNs != null) {
                displayExpTime = state.manualExposureTimeNs.coerceIn(state.minExposureTimeNs, state.maxExposureTimeNs)
                if (state.isAeLocked && state.lockedIso != null) {
                    displayIso = state.lockedIso.coerceIn(state.minIso, state.maxIso)
                } else {
                    val factor = lastMeasuredExpTime.toDouble() / displayExpTime.toDouble()
                    var calculatedIso = (lastMeasuredIso.toDouble() * factor).toInt()

                    val maxAllowedIso = autoIsoLimit(state)
                    val safeMaxIso = maxOf(state.minIso, maxAllowedIso)
                    displayIso = calculatedIso.coerceIn(state.minIso, safeMaxIso)
                }
            } else if (state.isAeLocked) {
                displayIso = state.lockedIso ?: lastMeasuredIso
                displayExpTime = state.lockedExposureTimeNs ?: lastMeasuredExpTime
            } else {
                var calcIso = lastMeasuredIso
                var calcExp = lastMeasuredExpTime

                if (calcIso > autoIsoLimit(state)) {
                    val factor = calcIso.toDouble() / autoIsoLimit(state).toDouble()
                    calcExp = (calcExp.toDouble() * factor).toLong()
                    calcIso = autoIsoLimit(state)
                }

                if (state.antiBlurMinShutterSpeedNs > 0L && calcExp > state.antiBlurMinShutterSpeedNs) {
                    val factor = calcExp.toDouble() / state.antiBlurMinShutterSpeedNs.toDouble()
                    calcExp = state.antiBlurMinShutterSpeedNs
                    val maxAllowedIso = autoIsoLimit(state)
                    val safeMaxIso = maxOf(state.minIso, maxAllowedIso)
                    calcIso = (calcIso.toDouble() * factor).toInt().coerceIn(state.minIso, safeMaxIso)
                }

                displayIso = calcIso
                displayExpTime = calcExp
            }

            val currentProduct = displayIso.toDouble() * (displayExpTime.toDouble() / 1_000_000_000.0)
            val meterProduct = lastMeasuredIso.toDouble() * (lastMeasuredExpTime.toDouble() / 1_000_000_000.0)
            val evDiff = if (meterProduct > 0.0 && currentProduct > 0.0) {
                log2(currentProduct / meterProduct)
            } else 0.0

            val evFormatted = when {
                abs(evDiff) < 0.15 -> "±0.0 EV"
                evDiff > 0 -> String.format(Locale.US, "+%.1f EV", evDiff)
                else -> String.format(Locale.US, "%.1f EV", evDiff)
            }

            val expFormatted = CameraUtils.formatExposureSeconds(displayExpTime)

            // Night shortcut is evaluated against real physical darkness (subtract bias)
            val uncalibratedPhysicalEv = evDiff - state.exposureCalibrationEv


            _uiState.update {
                it.copy(
                    iso = displayIso.coerceAtMost(state.maxIso),
                    exposureTimeNs = displayExpTime,
                    exposureTimeFormatted = expFormatted,
                    evOffsetFormatted = evFormatted,
                    rawEvDiff = uncalibratedPhysicalEv,
                    evDiffValue = evDiff,
                    isAeSearching = aeState == CaptureResult.CONTROL_AE_STATE_SEARCHING ||
                        aeState == CaptureResult.CONTROL_AE_STATE_PRECAPTURE,
                    isFocused = isAfFocused,
                    isFocusFailed = if (isAfFailed) true else if (isAfFocused) false else it.isFocusFailed
                )
            }
        }
    }

    private fun applyExposureSettingsToBuilder(builder: CaptureRequest.Builder) {
        val state = _uiState.value

        builder.set(CaptureRequest.CONTROL_AWB_MODE, CaptureRequest.CONTROL_AWB_MODE_AUTO)

        if (state.isAeLocked && hasAwbConverged) {
            builder.set(CaptureRequest.CONTROL_AWB_LOCK, true)
        } else {
            builder.set(CaptureRequest.CONTROL_AWB_LOCK, false)
        }

        if (state.isAeLocked || (state.manualIso != null && state.manualExposureTimeNs != null)) {
            builder.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_OFF)
            builder.set(CaptureRequest.CONTROL_AE_LOCK, false)

            val targetIso = (state.manualIso ?: state.lockedIso ?: state.iso ?: lastMeasuredIso).coerceIn(state.minIso, state.maxIso)
            val targetExp = (state.manualExposureTimeNs ?: state.lockedExposureTimeNs ?: state.exposureTimeNs ?: lastMeasuredExpTime).coerceIn(state.minExposureTimeNs, state.maxExposureTimeNs)

            val previewExp = minOf(targetExp, 200_000_000L).coerceIn(state.minExposureTimeNs, state.maxExposureTimeNs)
            val boostRatio = targetExp.toDouble() / previewExp.toDouble()
            val previewIso = (targetIso * boostRatio).toInt().coerceIn(state.minIso, state.maxIso)
            val frameDur = maxOf(previewExp, 33_333_333L)

            builder.set(CaptureRequest.SENSOR_SENSITIVITY, previewIso)
            builder.set(CaptureRequest.SENSOR_EXPOSURE_TIME, previewExp)
            builder.set(CaptureRequest.SENSOR_FRAME_DURATION, frameDur)

            CameraDiagnostics.logApplyExposure(
                aeMode = CaptureRequest.CONTROL_AE_MODE_OFF,
                targetIso = targetIso,
                targetExp = targetExp,
                previewIso = previewIso,
                previewExp = previewExp,
                frameDuration = frameDur
            )
        } else {
            builder.set(CaptureRequest.CONTROL_AE_LOCK, false)

            val aeMode = when (state.flashMode) {
                FlashMode.ON -> CaptureRequest.CONTROL_AE_MODE_ON_ALWAYS_FLASH
                else -> CaptureRequest.CONTROL_AE_MODE_ON
            }
            builder.set(CaptureRequest.CONTROL_AE_MODE, aeMode)

            val compStep = currentCharacteristics?.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_STEP)
            val compRange = currentCharacteristics?.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE)
            if (compStep != null && compRange != null && compStep.toFloat() > 0f) {
                val targetIndex = (state.exposureCalibrationEv / compStep.toFloat()).roundToInt().coerceIn(compRange.lower, compRange.upper)
                builder.set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, targetIndex)
            }

            val availableFpsRanges = currentCharacteristics?.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)
            val lowestFpsRange = availableFpsRanges?.filter { it.upper >= 30 }?.minByOrNull { it.lower }
            if (lowestFpsRange != null) {
                builder.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, lowestFpsRange)
            }

            CameraDiagnostics.logApplyExposure(
                aeMode = aeMode,
                targetIso = lastMeasuredIso,
                targetExp = lastMeasuredExpTime,
                previewIso = lastMeasuredIso,
                previewExp = lastMeasuredExpTime,
                frameDuration = 33_333_333L
            )
        }

        val torchActive = state.flashMode == FlashMode.TORCH && !isTorchSuspendedForViewer
        if (torchActive) {
            builder.set(CaptureRequest.FLASH_MODE, CaptureRequest.FLASH_MODE_TORCH)
        } else {
            builder.set(CaptureRequest.FLASH_MODE, CaptureRequest.FLASH_MODE_OFF)
        }

        CameraExperimental.applyToPreview(builder, state)
    }

    private fun updatePreviewExposure() {
        val session = captureSession ?: return
        val builder = previewRequestBuilder ?: return
        if (cameraDevice == null) return
        try {
            applyExposureSettingsToBuilder(builder)
            session.setRepeatingRequest(builder.build(), previewCaptureCallback, backgroundHandler)
        } catch (e: IllegalStateException) {
            Log.w(TAG, "CameraDevice closed during updatePreviewExposure: ${e.message}")
        } catch (e: Exception) {
            Log.e(TAG, "Error updating preview exposure", e)
        }
    }

    fun setFlashMode(mode: FlashMode) {
        if (!_uiState.value.isFlashAvailable) return
        isTorchSuspendedForViewer = false
        _uiState.update { it.copy(flashMode = mode) }
        updatePreviewExposure()
        updateStandaloneTorchState(mode == FlashMode.TORCH)
    }

    private fun updateStandaloneTorchState(enabled: Boolean) {
        val openedId = cameraDevice?.id
        val isFront = _uiState.value.selectedLens?.isFrontFacing == true
        val torchId = rearTorchCameraId
        if (openedId != null && torchId != null && openedId != torchId && !isFront) {
            try {
                cameraManager.setTorchMode(torchId, enabled)
            } catch (_: Exception) {}
        }
    }

    fun cycleFlashMode() {
        if (!_uiState.value.isFlashAvailable) return
        val nextMode = when (_uiState.value.flashMode) {
            FlashMode.OFF -> FlashMode.ON
            FlashMode.ON -> FlashMode.TORCH
            FlashMode.TORCH -> FlashMode.OFF
            else -> FlashMode.OFF
        }
        setFlashMode(nextMode)
    }

    /** Long press on the flash button: straight to the torch, or off when the torch is already on. */
    fun toggleTorch() {
        setFlashMode(if (_uiState.value.flashMode == FlashMode.TORCH) FlashMode.OFF else FlashMode.TORCH)
    }

    fun setMaxAutoIsoLimit(maxIso: Int) {
        val lensKey = _uiState.value.selectedLens?.uniqueKey ?: "default"
        preferences.setMaxAutoIso(lensKey, maxIso)
        _uiState.update { it.copy(maxAutoIsoLimit = maxIso) }
        rememberLimitsInActivePresetAndProfile(lensKey)
        updatePreviewExposure()
    }

    fun setAntiBlurMinShutterSpeed(nanoseconds: Long) {
        val lensKey = _uiState.value.selectedLens?.uniqueKey ?: "default"
        preferences.setAntiBlurMinShutterSpeed(lensKey, nanoseconds)
        _uiState.update { it.copy(antiBlurMinShutterSpeedNs = nanoseconds) }
        rememberLimitsInActivePresetAndProfile(lensKey)
        updatePreviewExposure()
    }

    /**
     * A limit changed by the sliders belongs to the active preset and the active limit profile: otherwise
     * switching to another preset and back would bring the old values back and the change would be lost.
     */
    private fun rememberLimitsInActivePresetAndProfile(lensKey: String) {
        val item = LensLimitItem(lensKey, preferences.getMaxAutoIso(lensKey), preferences.getAntiBlurMinShutterSpeed(lensKey))
        val state = _uiState.value
        val preset = state.activeQuickPresetSlot?.let { slot -> state.quickPresets.find { it.slot == slot } }
        if (preset != null && preset.limits.isNotEmpty() && preset.limits[lensKey] != item) {
            val updated = preset.copy(limits = preset.limits + (lensKey to item))
            savePresetToPrefs(updated)
            _uiState.update { s -> s.copy(quickPresets = s.quickPresets.map { if (it.slot == updated.slot) updated else it }) }
            CameraDiagnostics.log("PRESET", "Preset ${updated.slot} '${updated.name}': $lensKey -> ISO ${item.maxAutoIso}, anti-blur ${item.antiBlurMinShutterNs} ns")
        }
        val profileName = state.activeProfileName
        val profile = profileName?.let { name -> preferences.getProfiles().find { it.name.equals(name, ignoreCase = true) } }
        if (profile != null && profile.limits[lensKey] != item) {
            if (preferences.updateProfile(profile.name, profile.copy(limits = profile.limits + (lensKey to item)))) {
                _uiState.update { it.copy(savedProfiles = preferences.getProfiles()) }
                CameraDiagnostics.log("PROFILE", "Profile '${profile.name}': $lensKey -> ISO ${item.maxAutoIso}, anti-blur ${item.antiBlurMinShutterNs} ns")
            }
        }
    }

    fun setManualIso(iso: Int?) {
        preferences.setLastManualIso(iso)
        _uiState.update {
            val isPureManual = iso != null && it.manualExposureTimeNs != null
            it.copy(
                manualIso = iso,
                lockedIso = null,
                isAeLocked = if (isPureManual) false else it.isAeLocked
            )
        }
        updatePreviewExposure()
    }

    fun unlockIso() {
        setManualIso(null)
    }

    fun setManualExposureTime(nanoseconds: Long?) {
        preferences.setLastManualExposureTime(nanoseconds)
        _uiState.update {
            val isPureManual = it.manualIso != null && nanoseconds != null
            it.copy(
                manualExposureTimeNs = nanoseconds,
                lockedExposureTimeNs = null,
                isAeLocked = if (isPureManual) false else it.isAeLocked
            )
        }
        updatePreviewExposure()
    }

    fun unlockExposureTime() {
        setManualExposureTime(null)
    }

    fun resetAllToAuto() {
        isManualFocusActive = false
        preferences.setLastManualIso(null)
        preferences.setLastManualExposureTime(null)
        cancelTimer()
        aeLockJob?.cancel()
        isAwaitingAeConvergence = false
        aePrecaptureStarted = false
        _uiState.update {
            it.copy(
                isAeLocked = false,
                isAfLocked = false,
                isFocused = !hasAutofocus,
                showFocusRing = false,
                focusPoint = null,
                lockedIso = null,
                lockedExposureTimeNs = null,
                manualIso = null,
                manualExposureTimeNs = null,
                activeSlider = SliderMode.NONE
            )
        }
        val session = captureSession ?: return
        val builder = previewRequestBuilder ?: return
        try {
            builder.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
            builder.set(CaptureRequest.CONTROL_AE_LOCK, false)
            builder.set(CaptureRequest.SENSOR_EXPOSURE_TIME, 33_333_333L)
            builder.set(CaptureRequest.SENSOR_FRAME_DURATION, 33_333_333L)
            if (hasAutofocus) {
                builder.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
                builder.set(CaptureRequest.CONTROL_AF_REGIONS, null)
            }
            builder.set(CaptureRequest.CONTROL_AE_REGIONS, null)
            session.setRepeatingRequest(builder.build(), previewCaptureCallback, backgroundHandler)
        } catch (e: Exception) {
            Log.e(TAG, "Error resetting to auto", e)
        }
    }

    fun toggleSlider(mode: SliderMode) {
        _uiState.update {
            it.copy(activeSlider = if (it.activeSlider == mode) SliderMode.NONE else mode)
        }
    }

    fun isMacroAfSupported(chars: CameraCharacteristics? = currentCharacteristics): Boolean {
        if (!hasAutofocus) return false
        val modes = chars?.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES) ?: return false
        return modes.contains(CaptureRequest.CONTROL_AF_MODE_MACRO)
    }

    private fun meteringRectFor(
        touchX: Float,
        touchY: Float,
        viewWidth: Int,
        viewHeight: Int,
        activeArray: Rect,
        halfSizeDivisor: Int = CameraUtils.TAP_AF_DIVISOR
    ): MeteringRectangle {
        val displayManager = context.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
        val rotation = displayManager.getDisplay(Display.DEFAULT_DISPLAY)?.rotation ?: Surface.ROTATION_0
        val area = CameraUtils.calculateMeteringRectangle(
            touchX, touchY, viewWidth, viewHeight, activeArray, currentSensorOrientation,
            displayRotationDegrees = rotation * 90,
            isFrontFacing = activeLens?.isFrontFacing == true,
            halfSizeDivisor = halfSizeDivisor
        )
        // A lens opened as a part of a logical camera: the phone reads areas in the coordinates of the whole camera
        val lens = activeLens ?: return area
        val logicalId = lens.logicalParentId ?: return area
        if (lens.physicalCameraId == null || cameraDevice?.id != logicalId) return area
        return try {
            val logical = cameraManager.getCameraCharacteristics(logicalId)
            val logicalArray = logical.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE) ?: return area
            val lensPx = currentCharacteristics?.let { focalLengthInPixels(it) } ?: return area
            val logicalPx = focalLengthInPixels(logical) ?: return area
            val mapped = CameraUtils.toLogicalArea(area.rect, activeArray, logicalArray, lensPx / logicalPx)
            MeteringRectangle(mapped, MeteringRectangle.METERING_WEIGHT_MAX)
        } catch (e: Exception) {
            Log.e(TAG, "Converting the metering area to the logical camera failed", e)
            area
        }
    }

    private fun focalLengthInPixels(chars: CameraCharacteristics): Float? {
        val focal = chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.firstOrNull() ?: return null
        val width = chars.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)?.width ?: return null
        val pixels = chars.get(CameraCharacteristics.SENSOR_INFO_PIXEL_ARRAY_SIZE)?.width ?: return null
        return if (focal > 0f && width > 0f && pixels > 0) focal / width * pixels else null
    }

    private fun autoIsoLimit(state: CameraUiState): Int =
        CameraUtils.autoIsoLimit(state.maxAutoIsoLimit, state.maxIso)

    /** Results from before the tap still report the old "focused" state; they are valid only after a real search. */
    private fun markAfTriggered() {
        afTriggerAtMs = System.currentTimeMillis()
        afScanSeen = false
        afResultLogPending = true
    }

    fun onTapToFocus(touchX: Float, touchY: Float, viewWidth: Int, viewHeight: Int) {
        isManualFocusActive = false
        lastViewWidth = viewWidth
        lastViewHeight = viewHeight
        val session = captureSession ?: return
        val builder = previewRequestBuilder ?: return
        val activeArray = currentActiveArray ?: return

        val meteringRect = meteringRectFor(touchX, touchY, viewWidth, viewHeight, activeArray)

        val isAeCurrentlyLocked = _uiState.value.isAeLocked
        // MACRO searches only up close and wouldn't find a distant object; the closest focus is guarded by the lens limit
        val afMode = CaptureRequest.CONTROL_AF_MODE_AUTO
        CameraDiagnostics.log("AF_MODE", "onTapToFocus: CONTROL_AF_MODE_AUTO [camera ${cameraDevice?.id}, lens ${activeLens?.label}]")

        _uiState.update {
            it.copy(
                focusPoint = Offset(touchX, touchY),
                showFocusRing = true,
                isFocused = !hasAutofocus,
                isFocusFailed = false,
                focusRingState = if (hasAutofocus) FocusRingState.SEARCHING else FocusRingState.FOCUSED,
                isAfLocked = hasAutofocus
            )
        }

        try {
            if (!isAeCurrentlyLocked) {
                builder.set(CaptureRequest.CONTROL_AE_REGIONS, arrayOf(meteringRect))
                if (_uiState.value.manualIso == null && _uiState.value.manualExposureTimeNs == null) {
                    builder.set(CaptureRequest.CONTROL_AE_LOCK, false)
                }
            }
            if (!hasAutofocus) {
                session.setRepeatingRequest(builder.build(), previewCaptureCallback, backgroundHandler)
            }

            if (hasAutofocus) {
                afScanJob?.cancel()
                loupeFocusCheck.start()
                afScanJob = coroutineScope.launch {
                    focusAndWait(meteringRect, afMode, "onTapToFocus")
                    if (shouldRetryInMacro()) {
                        CameraDiagnostics.log("AF_MODE", "onTapToFocus: AUTO stopped at the declared closest focus ($lastFocusDistance dpt), retrying in CONTROL_AF_MODE_MACRO")
                        focusAndWait(meteringRect, CaptureRequest.CONTROL_AF_MODE_MACRO, "onTapToFocus macro")
                    }
                    val ringState = verifiedFocusState("tap")
                    _uiState.update {
                        it.copy(
                            isFocusFailed = ringState == FocusRingState.FAILED,
                            focusRingState = ringState
                        )
                    }
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error during focusing", e)
        }
    }

    /**
     * Re-focuses autofocus at the exact center of the DMF loupe.
     * Keeps AE Lock and AE regions 100% intact and untouched.
     * Waits for real AF convergence before freezing into manual DMF.
     */
    fun refocusAtLoupe(touchX: Float, touchY: Float, viewWidth: Int, viewHeight: Int) {
        if (!hasAutofocus) return
        isManualFocusActive = false
        lastViewWidth = viewWidth
        lastViewHeight = viewHeight
        val session = captureSession ?: return
        val builder = previewRequestBuilder ?: return
        val activeArray = currentActiveArray ?: return

        val meteringRect = meteringRectFor(touchX, touchY, viewWidth, viewHeight, activeArray, CameraUtils.LOUPE_AF_DIVISOR)
        CameraDiagnostics.log("AF_REGION", "Loupe: point [${touchX.toInt()}, ${touchY.toInt()}] in preview ${viewWidth}x$viewHeight -> region ${meteringRect.rect} of $activeArray")

        // MACRO searches only up close and wouldn't find a distant object; the closest focus is guarded by the lens limit
        val afMode = CaptureRequest.CONTROL_AF_MODE_AUTO
        CameraDiagnostics.log("AF_MODE", "refocusAtLoupe: CONTROL_AF_MODE_AUTO [camera ${cameraDevice?.id}, lens ${activeLens?.label}]")

        // A tap in the loupe also meters exposure at that spot as outside the loupe; a locked or manual exposure stays
        if (!_uiState.value.isAeLocked) {
            builder.set(CaptureRequest.CONTROL_AE_REGIONS, arrayOf(meteringRectFor(touchX, touchY, viewWidth, viewHeight, activeArray)))
            if (_uiState.value.manualIso == null && _uiState.value.manualExposureTimeNs == null) {
                builder.set(CaptureRequest.CONTROL_AE_LOCK, false)
            }
        }
        _uiState.update { it.copy(isAfLocked = false, isFocused = false, isFocusFailed = false, focusRingState = FocusRingState.SEARCHING) }

        try {
            afScanJob?.cancel()
            loupeFocusCheck.start()
            afScanJob = coroutineScope.launch {
                focusAndWait(meteringRect, afMode, "refocusAtLoupe")
                if (shouldRetryInMacro()) {
                    CameraDiagnostics.log("AF_MODE", "refocusAtLoupe: AUTO stopped at the declared closest focus ($lastFocusDistance dpt), retrying in CONTROL_AF_MODE_MACRO")
                    focusAndWait(meteringRect, CaptureRequest.CONTROL_AF_MODE_MACRO, "refocusAtLoupe macro")
                }
                val afRingState = verifiedFocusState("loupe")
                // The lens stays with autofocus unless it failed or stopped at the end of its range (the subject may be
                // closer). Turning the ring matches manual focus first (adjustManualFocusDistance).
                val keepAutofocus = afRingState != FocusRingState.FAILED &&
                    lastFocusDistance?.let { isAtAutofocusRangeEnd(it) } != true
                val matchedState = if (keepAutofocus) null else matchManualFocusToAutofocus(afRingState)
                val ringState = matchedState ?: if (isManualFocusActive) {
                    // The search moved the lens and found nothing better: back to autofocus, now without another search
                    isManualFocusActive = false
                    loupeFocusCheck.start()
                    focusAndWait(meteringRect, afMode, "refocusAtLoupe after an unsuccessful search")
                    verifiedFocusState("loupe").also {
                        missedPeak = null
                        holdFocusForLoupe()
                    }
                } else {
                    holdFocusForLoupe()
                    afRingState
                }
                if (ringState == FocusRingState.FAILED) {
                    _uiState.update { it.copy(isFocusFailed = true) }
                }
                _uiState.update { it.copy(focusRingState = ringState) }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error refocusing at loupe", e)
        }
    }
    /**
     * A focus that can be trusted. At (or beyond) the closest focus limit the phone reports
     * "focused" even if the target is still closer and the lens can't go further: then it counts as a failure.
     */
    private fun isConfirmedFocus(): Boolean {
        if (!_uiState.value.isFocused) return false
        val limit = getMaxFocusDistance()
        val dist = lastFocusDistance ?: return true
        val atLimit = isAtClosestFocusLimit(dist)
        if (atLimit) CameraDiagnostics.log("AF_RESULT", "[camera ${cameraDevice?.id}] focused at $dist dpt, at the closest focus limit $limit dpt: shown as not focused")
        return !atLimit
    }

    /**
     * Ring color after a focus search: red when the phone failed or stopped at the lens limit; when the phone says
     * "focused", the image decides (green only if the area is really at its sharpest, white when it can't be told).
     */
    private suspend fun verifiedFocusState(where: String): FocusRingState {
        missedPeak = null
        if (!isConfirmedFocus()) {
            loupeFocusCheck.finish(Long.MAX_VALUE)
            return FocusRingState.FAILED
        }
        val settledAt = System.currentTimeMillis() + LOUPE_CHECK_SETTLE_MS
        delay(LOUPE_CHECK_SETTLE_MS + LOUPE_CHECK_FINAL_MS)
        val check = loupeFocusCheck.finish(settledAt)
        missedPeak = if (check.verdict == LoupeFocusVerdict.BLURRED) check else null
        CameraDiagnostics.log(
            "FOCUS_CHECK",
            "[camera ${cameraDevice?.id}] $where ${check.verdict}: final ${"%.4f".format(Locale.US, check.final)}, " +
                "peak ${"%.4f".format(Locale.US, check.peak)}, low ${"%.4f".format(Locale.US, check.low)} at $lastFocusDistance dpt"
        )
        return when (check.verdict) {
            LoupeFocusVerdict.SHARP -> FocusRingState.FOCUSED
            LoupeFocusVerdict.BLURRED -> FocusRingState.FAILED
            LoupeFocusVerdict.UNKNOWN -> FocusRingState.SEARCHING
        }
    }

    private fun isAtClosestFocusLimit(dist: Float): Boolean {
        val limit = getMaxFocusDistance()
        return limit > 0f && dist >= limit * (1f - CLOSEST_FOCUS_TOLERANCE_SHARE) - CLOSEST_FOCUS_TOLERANCE_DPT
    }

    /** Waits until autofocus focuses or gives up (at most AF_SCAN_TIMEOUT_MS). */
    private suspend fun awaitAfResult() {
        val startMs = System.currentTimeMillis()
        while (System.currentTimeMillis() - startMs < AF_SCAN_TIMEOUT_MS) {
            delay(50L)
            if (_uiState.value.isFocused || _uiState.value.isFocusFailed) break
        }
    }

    /**
     * AUTO searches only down to the closest focus the phone reports. If it hit it and the lens limit
     * from the Lenses tab allows going closer, the object may be even closer: then it searches again in MACRO.
     */
    private fun shouldRetryInMacro(): Boolean {
        if (!isMacroAfSupported()) return false
        val sensorMin = currentCharacteristics?.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE) ?: return false
        val dist = lastFocusDistance ?: return false
        // Only when AUTO stops at the boundary: some lenses (3x) focus closer in AUTO than they report
        return sensorMin > 0f && getMaxFocusDistance() > sensorMin + MACRO_RETRY_MARGIN_DPT &&
            abs(dist - sensorMin) <= MACRO_RETRY_MARGIN_DPT
    }

    /**
     * Starts the focus search and waits for the result. The phone ignores a trigger in the same frame
     * in which the focus mode changes (from manual to AUTO), and returns the old "focused" state. So the mode
     * is switched separately and the search is triggered only after that; if it still doesn't start, it is triggered once more.
     */
    private suspend fun focusAndWait(meteringRect: MeteringRectangle, afMode: Int, caller: String) {
        triggerAfScan(meteringRect, afMode)
        awaitAfResult()
        if (!afScanSeen) {
            CameraDiagnostics.log("AF_MODE", "$caller: the phone did not start a new search, triggering again")
            _uiState.update { it.copy(isFocused = false, isFocusFailed = false) }
            triggerAfScan(meteringRect, afMode)
            awaitAfResult()
        }
    }

    /** The camera was reopened with an autofocus lock: the lens position is lost, so it focuses on the same spot again. */
    private fun refocusAfterReopening() {
        val array = currentActiveArray ?: return
        val area = lastAfArea ?: meteringRectFor(lastViewWidth / 2f, lastViewHeight / 2f, lastViewWidth, lastViewHeight, array)
        val ringBefore = _uiState.value.focusRingState
        CameraDiagnostics.log("AF_MODE", "Locked focus after reopening: focusing on the same spot again")
        _uiState.update { it.copy(isFocused = false, isFocusFailed = false, focusRingState = FocusRingState.SEARCHING) }
        afScanJob?.cancel()
        afScanJob = coroutineScope.launch {
            focusAndWait(area, CaptureRequest.CONTROL_AF_MODE_AUTO, "refocusAfterReopening")
            val ringState = if (isConfirmedFocus()) ringBefore else FocusRingState.FAILED
            _uiState.update { it.copy(isFocusFailed = ringState == FocusRingState.FAILED, focusRingState = ringState) }
        }
    }

    private suspend fun triggerAfScan(meteringRect: MeteringRectangle, afMode: Int) {
        lastAfArea = meteringRect
        val session = captureSession ?: return
        val builder = previewRequestBuilder ?: return
        try {
            val previousMode = builder.get(CaptureRequest.CONTROL_AF_MODE)
            builder.set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_CANCEL)
            session.capture(builder.build(), null, backgroundHandler)
            builder.set(CaptureRequest.CONTROL_AF_REGIONS, arrayOf(meteringRect))
            builder.set(CaptureRequest.CONTROL_AF_MODE, afMode)
            builder.set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_IDLE)
            session.setRepeatingRequest(builder.build(), previewCaptureCallback, backgroundHandler)
            if (previousMode != afMode) delay(AF_MODE_SWITCH_DELAY_MS)
            builder.set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_START)
            markAfTriggered()
            session.capture(builder.build(), null, backgroundHandler)
            builder.set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_IDLE)
            session.setRepeatingRequest(builder.build(), previewCaptureCallback, backgroundHandler)
        } catch (e: Exception) {
            Log.e(TAG, "Starting the focus search failed", e)
        }
    }

    fun onLongPressLock(touchX: Float, touchY: Float, viewWidth: Int, viewHeight: Int) {
        // Calibration measures only focus; an exposure and focus lock would disturb it
        if (_uiState.value.distanceCalibration != null) return
        isManualFocusActive = false
        lastViewWidth = viewWidth
        lastViewHeight = viewHeight
        val session = captureSession ?: return
        val builder = previewRequestBuilder ?: return
        val activeArray = currentActiveArray ?: return

        val meteringRect = meteringRectFor(touchX, touchY, viewWidth, viewHeight, activeArray)

        val state = _uiState.value
        val isPureManual = state.manualIso != null && state.manualExposureTimeNs != null
        val shouldLockAe = !isPureManual

        aeLockJob?.cancel()
        isAwaitingAeConvergence = false
        aePrecaptureStarted = false
        aePrecaptureStartTime = System.currentTimeMillis()

        CameraDiagnostics.logLongPress(
            touchX = touchX,
            touchY = touchY,
            isAeLocked = state.isAeLocked,
            lockedIso = state.lockedIso,
            lockedExpNs = state.lockedExposureTimeNs,
            manualIso = state.manualIso,
            manualExpNs = state.manualExposureTimeNs,
            maxAutoIso = state.maxAutoIsoLimit,
            antiBlurNs = state.antiBlurMinShutterSpeedNs
        )

        _uiState.update {
            it.copy(
                focusPoint = Offset(touchX, touchY),
                showFocusRing = true,
                isFocused = !hasAutofocus,
                isFocusFailed = false,
                focusRingState = FocusRingState.SEARCHING,
                isAeLocked = false,
                isAfLocked = hasAutofocus,
                lockedIso = null,
                lockedExposureTimeNs = null
            )
        }

        try {
            if (hasAutofocus) {
                builder.set(CaptureRequest.CONTROL_AF_REGIONS, arrayOf(meteringRect))
                lastAfArea = meteringRect
                builder.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_AUTO)
                builder.set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_START)
                markAfTriggered()
            }
            // White balance is re-measured together with exposure and focus; it is locked only after settling
            builder.set(CaptureRequest.CONTROL_AWB_LOCK, false)
            hasAwbConverged = false
            awbRemeasureUntilMs = System.currentTimeMillis() + AWB_REMEASURE_MS
            CameraDiagnostics.log("AWB", "Re-measuring white balance (long press)")

            if (shouldLockAe) {
                builder.set(CaptureRequest.CONTROL_AE_REGIONS, arrayOf(meteringRect))
                builder.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
                builder.set(CaptureRequest.CONTROL_AE_LOCK, false)
                builder.set(CaptureRequest.SENSOR_EXPOSURE_TIME, 33_333_333L)
                builder.set(CaptureRequest.SENSOR_FRAME_DURATION, 33_333_333L)
                builder.set(CaptureRequest.CONTROL_AE_PRECAPTURE_TRIGGER, CameraMetadata.CONTROL_AE_PRECAPTURE_TRIGGER_START)
                isAwaitingAeConvergence = true
            }

            session.capture(builder.build(), null, backgroundHandler)

            if (hasAutofocus) {
                builder.set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_IDLE)
            }
            if (shouldLockAe) {
                builder.set(CaptureRequest.CONTROL_AE_PRECAPTURE_TRIGGER, CameraMetadata.CONTROL_AE_PRECAPTURE_TRIGGER_IDLE)
            }
            session.setRepeatingRequest(builder.build(), previewCaptureCallback, backgroundHandler)

            coroutineScope.launch {
                if (hasAutofocus) awaitAfResult()
                val failed = hasAutofocus && !_uiState.value.isFocused
                _uiState.update {
                    if (it.focusRingState != FocusRingState.SEARCHING) it
                    else it.copy(isFocusFailed = failed, focusRingState = if (failed) FocusRingState.FAILED else FocusRingState.LOCKED)
                }
            }

            if (shouldLockAe) {
                aeLockJob = coroutineScope.launch {
                    delay(1200)
                    if (isAwaitingAeConvergence) {
                        isAwaitingAeConvergence = false
                        aePrecaptureStarted = false
                        if (lastMeasuredExpTime < 190_000_000L) {
                            lockCurrentExposure(lastMeasuredIso, lastMeasuredExpTime)
                        } else {
                            CameraDiagnostics.log("TIMEOUT_GUARD", "Sensor did not converge from manual in time, lock skipped.")
                        }
                    }
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error activating AE/AF lock", e)
        }
    }

    private fun lockCurrentExposure(rawIso: Int, rawExpTime: Long) {
        val curState = _uiState.value
        if (curState.manualIso != null && curState.manualExposureTimeNs != null) {
            return
        }

        var newLockedIso: Int? = null
        var newLockedExp: Long? = null

        if (curState.manualIso != null) {
            val manualIso = curState.manualIso.coerceIn(curState.minIso, curState.maxIso)
            val factor = rawIso.toDouble() / manualIso.toDouble()
            var calculatedExp = (rawExpTime.toDouble() * factor).toLong()

            if (curState.antiBlurMinShutterSpeedNs > 0L && calculatedExp > curState.antiBlurMinShutterSpeedNs) {
                calculatedExp = curState.antiBlurMinShutterSpeedNs
            }
            newLockedExp = calculatedExp.coerceIn(curState.minExposureTimeNs, curState.maxExposureTimeNs)
        } else if (curState.manualExposureTimeNs != null) {
            val manualExp = curState.manualExposureTimeNs.coerceIn(curState.minExposureTimeNs, curState.maxExposureTimeNs)
            val factor = rawExpTime.toDouble() / manualExp.toDouble()
            var calculatedIso = (rawIso.toDouble() * factor).toInt()

            val maxAllowedIso = autoIsoLimit(curState)
            val safeMaxIso = maxOf(curState.minIso, maxAllowedIso)
            newLockedIso = calculatedIso.coerceIn(curState.minIso, safeMaxIso)
        } else {
            var calcIso = rawIso
            var calcExp = rawExpTime

            if (calcIso > autoIsoLimit(curState)) {
                val factor = calcIso.toDouble() / autoIsoLimit(curState).toDouble()
                calcExp = (calcExp.toDouble() * factor).toLong()
                calcIso = autoIsoLimit(curState)
            }

            if (curState.antiBlurMinShutterSpeedNs > 0L && calcExp > curState.antiBlurMinShutterSpeedNs) {
                val factor = calcExp.toDouble() / curState.antiBlurMinShutterSpeedNs.toDouble()
                calcExp = curState.antiBlurMinShutterSpeedNs
                val maxAllowedIso = autoIsoLimit(curState)
                val safeMaxIso = maxOf(curState.minIso, maxAllowedIso)
                calcIso = (calcIso.toDouble() * factor).toInt().coerceIn(curState.minIso, safeMaxIso)
            }

            newLockedIso = calcIso.coerceIn(curState.minIso, curState.maxIso)
            newLockedExp = calcExp.coerceIn(curState.minExposureTimeNs, curState.maxExposureTimeNs)
        }

        CameraDiagnostics.logLockCalculation(
            rawIso = rawIso,
            rawExpTime = rawExpTime,
            maxAutoIsoLimit = curState.maxAutoIsoLimit,
            antiBlurNs = curState.antiBlurMinShutterSpeedNs,
            resultIso = newLockedIso,
            resultExpNs = newLockedExp
        )

        _uiState.update {
            it.copy(
                isAeLocked = true,
                lockedIso = newLockedIso,
                lockedExposureTimeNs = newLockedExp
            )
        }
        updatePreviewExposure()
    }

    fun toggleAeLock() {
        if (_uiState.value.isAeLocked) {
            unlockAeAf()
        } else {
            lockCurrentExposure(lastMeasuredIso, lastMeasuredExpTime)
        }
    }

    fun unlockAeAf() {
        cancelTimer()
        aeLockJob?.cancel()
        isAwaitingAeConvergence = false
        aePrecaptureStarted = false
        hasAwbConverged = false
        lastAwbGains = null
        lastAwbTransform = null
        _uiState.update {
            it.copy(
                isAeLocked = false,
                isAfLocked = false,
                isFocused = !hasAutofocus,
                showFocusRing = false,
                focusPoint = null,
                lockedIso = null,
                lockedExposureTimeNs = null
            )
        }
        updatePreviewExposure()
    }

    /**
     * Opening the loupe and the end of a tap in the loupe. If autofocus locked the focus, the lens no longer moves:
     * the distance autofocus reports, sent back in manual mode, would set the lens slightly elsewhere
     * (phones have distances calibrated only roughly). Manual mode is entered only with the ring.
     */
    /** Sharpness of the loupe center (every frame while the loupe is open) or of the tapped area during a focus search. */
    fun reportFocusSharpness(reading: LoupeSharpness.Reading) {
        val value = reading.sharpness
        loupeFocusCheck.add(value, lensReportDist, reading.brightness)
        synchronized(recentSharpness) {
            recentSharpness.addLast(System.currentTimeMillis() to value)
            while (recentSharpness.size > SHARPNESS_HISTORY) recentSharpness.removeFirst()
        }
    }

    /** Median sharpness of at least [count] frames measured since [sinceMs]; null if they don't come in time. */
    private suspend fun sharpnessSince(sinceMs: Long, count: Int, timeoutMs: Long = 700L): Float? {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            val values = synchronized(recentSharpness) { recentSharpness.filter { it.first >= sinceMs }.map { it.second } }
            if (values.size >= count) return values.sorted()[values.size / 2]
            delay(15)
        }
        return null
    }

    /** Manual focus at [distance] in the preview (autofocus off). */
    private fun applyManualLens(distance: Float) {
        val session = captureSession ?: return
        val builder = previewRequestBuilder ?: return
        try {
            builder.set(CaptureRequest.CONTROL_AF_REGIONS, null)
            builder.set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_IDLE)
            builder.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_OFF)
            builder.set(CaptureRequest.LENS_FOCUS_DISTANCE, distance)
            builder.set(CaptureRequest.CONTROL_SCENE_MODE, CaptureRequest.CONTROL_SCENE_MODE_DISABLED)
            builder.set(CaptureRequest.STATISTICS_FACE_DETECT_MODE, CaptureRequest.STATISTICS_FACE_DETECT_MODE_OFF)
            session.setRepeatingRequest(builder.build(), previewCaptureCallback, backgroundHandler)
        } catch (e: Exception) {
            Log.e(TAG, "Setting the manual lens position failed", e)
        }
    }

    /** Moves the lens in manual focus and returns its sharpness there (null when the loupe feed stopped). */
    private suspend fun probeManualSharpness(distance: Float): Float? {
        applyManualLens(distance)
        val sentAt = System.currentTimeMillis()
        val deadline = sentAt + MATCH_LENS_SETTLE_TIMEOUT_MS
        // The frame must come from the new request: right after autofocus the phone still reports the autofocus
        // distance as stationary (S23: 10.0 dpt while the lens is closer), which looked like an already settled lens
        delay(MATCH_MIN_SETTLE_MS)
        while (System.currentTimeMillis() < deadline) {
            val reported = lensReportDist
            if (lensReportAtMs > sentAt + MATCH_MIN_SETTLE_MS && lensReportManual && lensReportStationary &&
                reported != null && abs(reported - distance) < 0.03f
            ) break
            delay(10)
        }
        // The frame with the lens at its place reaches the screen (and the loupe measurement) a little later
        return sharpnessSince(System.currentTimeMillis() + MATCH_FRAME_LAG_MS, MATCH_SAMPLES)
    }

    /**
     * Hands a loupe autofocus over to manual focus at the position where the loupe image is as sharp as after autofocus.
     *
     * Up close the distance autofocus reports is not the one manual focus needs (S23: the 1x reports exactly 10.0 dpt,
     * its official closest focus, while the same sharpness needs 12.6-12.9 dpt in manual; a warm phone shifts it
     * too). Sent back as it is, the first turn of the ring or the shot jumped to a blurred image. So the reported
     * distance is checked by the image; only if it is clearly less sharp is the right one searched for, closer
     * first (where the reports fall short), then farther.
     *
     * Returns the ring state to show, or null when it can't be judged (no loupe image, no detail): then the autofocus
     * lock stays as it is. Null also when the search after a miss came nowhere near the sharpness it was looking for:
     * the lens was moved then ([isManualFocusActive] is true) and autofocus is the better choice.
     */
    private suspend fun matchManualFocusToAutofocus(afRingState: FocusRingState): FocusRingState? {
        if (!hasAutofocus) return null
        // Autofocus passed the sharp position and stopped elsewhere: the search starts where the image was the sharpest
        val missed = missedPeak?.takeIf { afRingState == FocusRingState.FAILED }
        missedPeak = null
        val reported = missed?.peakDistance ?: lastFocusDistance ?: return null
        isMatchingFocus = true
        val startedAt = System.currentTimeMillis()
        try {
            // The lens is still where autofocus left it: this is the sharpness to reach
            val measuredReference = sharpnessSince(startedAt - MATCH_REFERENCE_WINDOW_MS, MATCH_SAMPLES, timeoutMs = 400L)
            val session = captureSession
            val builder = previewRequestBuilder
            if (measuredReference == null || (missed == null && measuredReference < LoupeFocusCheck.MIN_DETAIL) || session == null || builder == null) {
                CameraDiagnostics.log("FOCUS_MATCH", "[camera ${cameraDevice?.id}] not judged (sharpness $measuredReference), autofocus lock kept at $reported dpt")
                return null
            }
            val reference: Float = maxOf(measuredReference, missed?.peak ?: 0f)
            isManualFocusActive = true
            _uiState.update { it.copy(isFocusMatching = true, isAfLocked = true, isFocusFailed = false) }
            try {
                builder.set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_CANCEL)
                session.capture(builder.build(), null, backgroundHandler)
            } catch (_: Exception) {}
            val limit = maxOf(getMaxFocusDistance(), reported)
            // Autofocus searches only down to the closest focus the phone declares (S23 1x: 10 dpt) and stops there
            // even when the subject is closer; manual focus goes further (up to the lens limit from the calibration).
            // There the app continues the search itself by the loupe image.
            val atAfRangeEnd = isAtAutofocusRangeEnd(reported) && limit > reported + 0.1f
            // The manual position learned for this autofocus distance (none at the range end: the report says nothing there)
            val lensKey = _uiState.value.selectedLens?.uniqueKey
            val predicted = if (atAfRangeEnd || lensKey == null) null else focusMatchMemory.predict(lensKey, reported)?.coerceIn(0f, limit)
            val start = predicted ?: reported
            val atStart = probeManualSharpness(start)
            if (atStart == null) {
                lastFocusDistance = start
                return afRingState
            }
            // After a miss the best sharpness autofocus saw is only a lower bound: starting out of focus, it may never have
            // passed the sharp position (Honor on a printed grid: 4.5 dpt instead of 3.95). So both sides are tried.
            if (atStart >= reference * MATCH_OK_SHARE && !atAfRangeEnd && missed == null) {
                lastFocusDistance = start
                CameraDiagnostics.log("FOCUS_MATCH", "[camera ${cameraDevice?.id}] manual focus at ${if (predicted != null) "the learned $start dpt" else "the reported"} " +
                    "for the reported $reported dpt matches autofocus (sharpness ${fmt4(atStart)} vs ${fmt4(reference)}) in ${System.currentTimeMillis() - startedAt} ms")
                return afRingState
            }
            _uiState.update { it.copy(focusRingState = FocusRingState.SEARCHING) }
            // Coarse steps first, then two halvings around the best one: fewer lens stops than an even fine scan
            val coarseStep = (MATCH_COARSE_STEP_DPT * sqrt(24f / (_uiState.value.selectedLens?.equivalentMm ?: 24f).coerceAtLeast(12f)))
                .coerceIn(MATCH_MIN_COARSE_STEP_DPT, MATCH_COARSE_STEP_DPT)
            var best = start
            var bestSharpness: Float = atStart
            var lastProbed = start
            var probes = 1
            suspend fun probe(d: Float): Float? {
                probes++
                lastProbed = d
                return probeManualSharpness(d)
            }
            suspend fun scan(positions: List<Float>) {
                var withoutGain = 0
                for (d in positions) {
                    val s = probe(d) ?: return
                    if (s > bestSharpness * MATCH_GAIN_SHARE) {
                        if (s > bestSharpness) {
                            best = d
                            bestSharpness = s
                        }
                        withoutGain = 0
                    } else {
                        if (s > bestSharpness) {
                            best = d
                            bestSharpness = s
                        }
                        withoutGain++
                        val pastPeak = bestSharpness >= reference * MATCH_OK_SHARE && s < bestSharpness * MATCH_PAST_PEAK_SHARE
                        // Past a clear peak, or no real gain for several steps (also beyond the lens's physical end,
                        // where the image no longer changes)
                        if (pastPeak || withoutGain >= MATCH_STEPS_WITHOUT_GAIN) return
                    }
                }
            }
            val closer = stepsBetween(start, limit, coarseStep)
            val farther = stepsBetween(start, maxOf(0f, start - MATCH_FAR_RANGE_DPT), coarseStep)
            // The last learned position tells on which side manual focus lies on this lens
            val fartherFirst = predicted != null && predicted < reported
            scan(if (fartherFirst) farther else closer)
            if (bestSharpness < reference * MATCH_OK_SHARE || (missed != null && best == start)) {
                scan(if (fartherFirst) closer else farther)
            }
            var fineStep = coarseStep / 2f
            var round = 0
            while (round < 2 ||
                (best < MATCH_FAR_ZONE_DPT && bestSharpness < reference * MATCH_OK_SHARE && fineStep >= MATCH_FAR_FINE_STEP_DPT)
            ) {
                round++
                val center = best
                for (d in listOf(center - fineStep, center + fineStep)) {
                    if (d !in 0f..limit) continue
                    val s = probe(d) ?: break
                    if (s > bestSharpness) {
                        best = d
                        bestSharpness = s
                    }
                }
                fineStep /= 2f
            }
            // The lens goes to the best position; it was already measured, no need to wait
            if (lastProbed != best) applyManualLens(best)
            lastFocusDistance = best
            val matched = bestSharpness >= reference * MATCH_OK_SHARE
            // Still getting sharper at the limit: the subject is closer than the lens can focus
            val stillRisingAtLimit = best >= limit - 0.01f
            CameraDiagnostics.log(
                "FOCUS_MATCH",
                "[camera ${cameraDevice?.id}] autofocus reported $reported dpt (sharpness ${fmt4(reference)})" +
                    "${if (atAfRangeEnd) " at the end of its range" else ""}, manual at ${if (predicted != null) "the learned " else ""}$start dpt ${fmt4(atStart)}; " +
                    "best manual $best dpt (${fmt4(bestSharpness)}) in ${System.currentTimeMillis() - startedAt} ms, " +
                    "$probes lens stops, a frame measured every ${sharpnessIntervalMs()} ms" +
                    (if (!matched) ", not reached" else if (stillRisingAtLimit) ", still sharper at the limit" else "")
            )
            // Learned only from a clean case: a green autofocus inside the lens range whose sharpness manual focus
            // reached, not exceeded (then the best position is a better focus, not the autofocus position).
            // An autofocus beyond the closest focus limit taught a 2 dpt error once.
            if (afRingState == FocusRingState.FOCUSED && matched && !stillRisingAtLimit && !atAfRangeEnd &&
                !isAtClosestFocusLimit(reported) && bestSharpness <= reference * MATCH_LEARN_MAX_SHARE && lensKey != null
            ) {
                focusMatchMemory.learn(lensKey, reported, best)
            }
            if (missed != null && !matched && !stillRisingAtLimit && bestSharpness < (measuredReference + reference) / 2f) return null
            return when {
                stillRisingAtLimit -> FocusRingState.FAILED
                // Manual focus can't get as sharp as autofocus (S23: autofocus reaches closer than manual focus)
                !matched -> FocusRingState.FAILED
                missed != null -> FocusRingState.FOCUSED
                // Sharper than autofocus got: the peak of the loupe image itself
                bestSharpness > reference * MATCH_GAIN_SHARE -> FocusRingState.FOCUSED
                else -> afRingState
            }
        } finally {
            isMatchingFocus = false
            _uiState.update { it.copy(isFocusMatching = false) }
        }
    }

    /** Autofocus stopped at the closest focus the phone declares: its report says only "this close or closer". */
    private fun isAtAutofocusRangeEnd(reported: Float): Boolean {
        val sensorMin = currentCharacteristics?.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE) ?: 0f
        return sensorMin > 0f && abs(reported - sensorMin) < 0.05f
    }

    /** Average time between the last loupe sharpness measurements (for the diagnostic log). */
    private fun sharpnessIntervalMs(): Long {
        val times = synchronized(recentSharpness) { recentSharpness.takeLast(10).map { it.first } }
        return if (times.size < 2) 0L else (times.last() - times.first()) / (times.size - 1)
    }

    /** Positions from [from] (excluded) towards [to] (included) by [step]. */
    private fun stepsBetween(from: Float, to: Float, step: Float): List<Float> {
        if (abs(to - from) < 0.01f) return emptyList()
        val dir = if (to > from) 1f else -1f
        val list = ArrayList<Float>()
        var d = from + dir * step
        while ((to - d) * dir > step * 0.3f) {
            list.add(d)
            d += dir * step
        }
        list.add(to)
        return list
    }

    private fun fmt4(v: Float) = String.format(Locale.US, "%.4f", v)

    /**
     * Focus for a series: null = autofocus holds the lens (see captureStillFrame), a distance only in manual focus.
     * Continuous autofocus is locked for the series; [releaseSeriesFocus] lets it go again.
     */
    private fun holdSeriesFocus(): Float? {
        if (isManualFocusActive || !hasAutofocus) return lastFocusDistance
        if (!_uiState.value.isAfLocked) triggerContinuousAf(CameraMetadata.CONTROL_AF_TRIGGER_START)
        return null
    }

    private fun releaseSeriesFocus() {
        if (hasAutofocus && !isManualFocusActive && !_uiState.value.isAfLocked) {
            triggerContinuousAf(CameraMetadata.CONTROL_AF_TRIGGER_CANCEL)
        }
    }

    private fun triggerContinuousAf(trigger: Int) {
        val session = captureSession ?: return
        val builder = previewRequestBuilder ?: return
        if (builder.get(CaptureRequest.CONTROL_AF_MODE) != CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE) return
        try {
            builder.set(CaptureRequest.CONTROL_AF_TRIGGER, trigger)
            session.capture(builder.build(), null, backgroundHandler)
            builder.set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_IDLE)
        } catch (e: Exception) {
            Log.e(TAG, "Locking the focus for a series failed", e)
        }
    }

    fun holdFocusForLoupe() {
        if (!hasAutofocus) return
        val session = captureSession
        val builder = previewRequestBuilder
        val mode = builder?.get(CaptureRequest.CONTROL_AF_MODE)
        if (session == null || builder == null || mode == null || mode == CaptureRequest.CONTROL_AF_MODE_OFF) {
            lockFocusForManualDmf()
            return
        }
        val isContinuous = mode == CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE ||
            mode == CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO
        isManualFocusActive = false
        // The phone's "focused" refers to the whole frame or the last tap, not the loupe center: the loupe
        // starts white (unknown) and turns green only after a focus verified in the loupe itself
        _uiState.update {
            it.copy(
                isAfLocked = true,
                isFocusFailed = false,
                isFocused = if (isContinuous) false else it.isFocused,
                // Orange only stays for a real lock or manual focus
                focusRingState = if (!isContinuous && it.focusRingState == FocusRingState.LOCKED) FocusRingState.LOCKED
                    else FocusRingState.SEARCHING
            )
        }
        try {
            if (isContinuous) {
                // Continuous focus is locked where it is; the phone says whether it is focused
                builder.set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_START)
                markAfTriggered()
                session.capture(builder.build(), null, backgroundHandler)
                builder.set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_IDLE)
                session.setRepeatingRequest(builder.build(), previewCaptureCallback, backgroundHandler)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Holding the focus failed", e)
        }
        CameraDiagnostics.log("DMF_FOCUS", "[camera ${cameraDevice?.id}] Autofocus lock kept (mode $mode) at $lastFocusDistance dpt, lens not moved")
    }

    fun lockFocusForManualDmf() {
        if (!hasAutofocus) return
        isManualFocusActive = true
        _uiState.update {
            it.copy(
                isAfLocked = true,
                isFocusFailed = false,
                // Opening the loupe focuses manually: only a confirmed green focus stays, otherwise orange
                focusRingState = if (it.focusRingState == FocusRingState.FOCUSED) FocusRingState.FOCUSED else FocusRingState.LOCKED
            )
        }

        val session = captureSession ?: return
        val builder = previewRequestBuilder ?: return
        try {
            val maxLimit = getMaxFocusDistance()
            // The position found by autofocus stays, even if it were closer than the limit
            val dist = lastFocusDistance?.coerceAtLeast(0f) ?: (if (maxLimit > 0f) (maxLimit / 2f) else 1.0f)
            lastFocusDistance = dist
            dmfCheckTarget = dist
            dmfCheckAtMs = System.currentTimeMillis()

            builder.set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_CANCEL)
            builder.set(CaptureRequest.CONTROL_AF_REGIONS, null)
            session.capture(builder.build(), null, backgroundHandler)

            builder.set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_IDLE)
            builder.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_OFF)
            builder.set(CaptureRequest.LENS_FOCUS_DISTANCE, dist)
            builder.set(CaptureRequest.CONTROL_SCENE_MODE, CaptureRequest.CONTROL_SCENE_MODE_DISABLED)
            builder.set(CaptureRequest.STATISTICS_FACE_DETECT_MODE, CaptureRequest.STATISTICS_FACE_DETECT_MODE_OFF)

            session.setRepeatingRequest(builder.build(), previewCaptureCallback, backgroundHandler)
            CameraDiagnostics.log("DMF_FOCUS", "[camera ${cameraDevice?.id}] Autofocus OFF (CONTROL_AF_MODE_OFF), lens frozen at: $dist dpt (limit $maxLimit dpt)")
        } catch (e: Exception) {
            Log.e(TAG, "Error disabling AF for loupe", e)
        }
    }

    /** Closest focus of the lens in diopters: from the Lenses tab, otherwise the sensor value. */
    fun getMaxFocusDistance(): Float {
        if (!hasAutofocus) return 0f
        val sensorMin = currentCharacteristics?.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE) ?: 0f
        val lens = activeLens
        val realLimit = LensConfig.closeFocusDiopters(lens?.closeFocusCm, sensorMin)
        // The own limit is a real distance, the phone gets its own value
        val calibration = lens?.distanceCalibration.orEmpty()
        val limit = if (calibration.isNotEmpty() && lens?.closeFocusCm != null) {
            LensConfig.reportedDiopters(calibration, realLimit)
        } else {
            realLimit
        }
        return if (_uiState.value.distanceCalibration != null) maxOf(limit, CALIBRATION_FOCUS_LIMIT_DPT) else limit
    }

    fun isPreviewActive(): Boolean = captureSession != null

    // ---- Distance calibration ----

    /**
     * Closest focus measurement (a single point; replaces the lens's existing calibration). [slot] stays for the older
     * multi-point recalibration, the app no longer uses it.
     */
    fun startDistanceCalibration(lensKey: String, slot: Int? = null) {
        val lens = _uiState.value.availableLenses.find { it.uniqueKey == lensKey } ?: return
        if (_uiState.value.selectedLens?.uniqueKey != lensKey) selectLens(lens)
        val session = if (slot == null) {
            DistanceCalibrationSession(lensKey, lens.label, results = listOf(null), singleSlot = 0)
        } else {
            val results = MutableList<CalibrationStepResult?>(DISTANCE_CALIBRATION_TARGETS_CM.size) { null }
            lens.distanceCalibration.forEach { p ->
                if (p.slot in results.indices && p.realDpt > 0f) {
                    // To tenths of a cm, so the closest focus isn't rounded a centimeter higher after conversion from diopters
                    results[p.slot] = CalibrationStepResult((1000f / p.realDpt).roundToInt() / 10f, p.reportedDpt)
                }
            }
            DistanceCalibrationSession(lensKey, lens.label, step = slot, results = results, singleSlot = slot)
        }
        _uiState.update { it.copy(distanceCalibration = session) }
        CameraDiagnostics.log("CALIBRATION", "Started for ${lens.label} (sensor ${lens.id})${slot?.let { ", point ${it + 1} only" } ?: ""}")
    }

    fun saveCalibrationStep(realCm: Float) {
        val session = _uiState.value.distanceCalibration ?: return
        val reported = lastFocusDistance ?: return
        if (session.isSummary) return
        val results = session.results.toMutableList()
        results[session.step] = CalibrationStepResult(realCm, reported)
        CameraDiagnostics.log("CALIBRATION", "Point ${session.step + 1}: real $realCm cm, phone $reported dpt")
        val next = if (session.singleSlot != null) results.size else session.step + 1
        _uiState.update { it.copy(distanceCalibration = session.copy(step = next, results = results, error = null)) }
    }

    fun skipCalibrationStep() {
        val session = _uiState.value.distanceCalibration ?: return
        if (session.isSummary) return
        _uiState.update { it.copy(distanceCalibration = session.copy(step = session.step + 1, error = null)) }
    }

    fun redoDistanceCalibration() {
        val session = _uiState.value.distanceCalibration ?: return
        val slot = session.singleSlot
        _uiState.update {
            it.copy(
                distanceCalibration = if (slot != null) session.copy(step = slot, error = null)
                else DistanceCalibrationSession(session.lensKey, session.lensLabel)
            )
        }
    }

    fun cancelDistanceCalibration() {
        _uiState.update { it.copy(distanceCalibration = null) }
        CameraDiagnostics.log("CALIBRATION", "Cancelled")
    }

    fun finishDistanceCalibration() {
        val session = _uiState.value.distanceCalibration ?: return
        val fail = { text: String -> _uiState.update { it.copy(distanceCalibration = session.copy(error = text)) } }
        val points = session.results.mapIndexedNotNull { slot, r ->
            r?.let { FocusCalPoint(reportedDpt = it.reportedDpt, realDpt = 100f / it.realCm, slot = slot) }
        }
        if (points.isEmpty()) {
            fail(text(R.string.calibration_error_no_points))
            return
        }
        if (!LensConfig.isCalibrationConsistent(points)) {
            fail(text(R.string.calibration_error_inconsistent))
            return
        }
        val entry = preferences.getLensEntries()?.find { it.key == session.lensKey } ?: return
        // Rounding up: the limit must not be closer than it can really focus
        val closeFocusCm = session.results.firstOrNull()?.realCm?.let { ceil(it - 0.01f).toInt().coerceAtLeast(1) } ?: entry.closeFocusCm
        _uiState.update { it.copy(distanceCalibration = null) }
        CameraDiagnostics.log("CALIBRATION", "Saved ${points.size} points for ${session.lensLabel}, closest focus $closeFocusCm cm")
        updateLensEntry(entry.copy(distanceCalibration = points, closeFocusCm = closeFocusCm))
    }

    fun getLastFocusDistance(): Float {
        val maxDiopters = getMaxFocusDistance()
        return lastFocusDistance ?: if (maxDiopters > 0f) (maxDiopters / 2f) else 1.0f
    }

    fun adjustManualFocusDistance(deltaDiopters: Float): Float {
        if (!hasAutofocus) return 0f
        val maxDiopters = getMaxFocusDistance()
        if (maxDiopters <= 0f) return 0f
        // While the manual focus is being matched to autofocus, the ring waits (the loupe ignores it)
        if (isMatchingFocus) return lastFocusDistance ?: (maxDiopters / 2f)
        // First turn after an autofocus lock that wasn't handed over yet (e.g. a tap focus before opening the loupe):
        // match it first, the ring continues from the matched position
        if (!isManualFocusActive && lastFocusDistance != null && _uiState.value.isAfLocked && captureSession != null) {
            afScanJob?.cancel()
            afScanJob = coroutineScope.launch {
                val before = _uiState.value.focusRingState
                val state = matchManualFocusToAutofocus(before)
                if (state == null) {
                    // Can't be judged by the image: manual focus from the reported distance as before
                    isManualFocusActive = true
                    adjustManualFocusDistance(0f)
                } else {
                    _uiState.update { it.copy(focusRingState = state, isFocusFailed = state == FocusRingState.FAILED) }
                }
            }
            return lastFocusDistance ?: (maxDiopters / 2f)
        }
        isManualFocusActive = true

        val current = lastFocusDistance ?: (maxDiopters / 2f)
        // If autofocus focused closer than the limit, the ring may only go further from there
        val newDist = (current + deltaDiopters).coerceIn(0.0f, maxOf(maxDiopters, current))
        lastFocusDistance = newDist

        _uiState.update {
            it.copy(
                isAfLocked = true,
                isFocused = true,
                isFocusFailed = false,
                focusRingState = FocusRingState.LOCKED
            )
        }

        val session = captureSession ?: return newDist
        val builder = previewRequestBuilder ?: return newDist
        try {
            builder.set(CaptureRequest.CONTROL_AF_REGIONS, null)
            builder.set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_IDLE)
            builder.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_OFF)
            builder.set(CaptureRequest.LENS_FOCUS_DISTANCE, newDist)
            builder.set(CaptureRequest.CONTROL_SCENE_MODE, CaptureRequest.CONTROL_SCENE_MODE_DISABLED)
            builder.set(CaptureRequest.STATISTICS_FACE_DETECT_MODE, CaptureRequest.STATISTICS_FACE_DETECT_MODE_OFF)

            session.setRepeatingRequest(builder.build(), previewCaptureCallback, backgroundHandler)

            val formattedDist = if (newDist <= 0.05f) "∞" else {
                val meters = 1.0f / newDist
                when {
                    meters < 0.20f -> "${(meters * 1000).toInt()} mm"
                    meters < 1.0f -> "${(meters * 100).toInt()} cm"
                    else -> String.format(Locale.US, "%.2f m", meters)
                }
            }

            CameraDiagnostics.log(
                "DMF_FOCUS",
                "[camera ${cameraDevice?.id}] Lens shifted to: ${String.format(Locale.US, "%.3f", newDist)} dpt ($formattedDist) | step: ${String.format(Locale.US, "%+.3f", deltaDiopters)}"
            )
        } catch (e: Exception) {
            Log.e(TAG, "Error adjusting manual focus distance", e)
        }
        return newDist
    }

    fun cancelTimer() {
        timerJob?.cancel()
        timerJob = null
        setTorchContinuous(isTorchWanted())
        _uiState.update { it.copy(isTimerRunning = false, timerRemainingSeconds = null) }
        CameraDiagnostics.log("TIMER", "Self-timer cancelled by tap.")
    }

    private fun playTimerBeep() {
        if (!_uiState.value.isTimerBeepEnabled) return
        try {
            toneGenerator?.startTone(ToneGenerator.TONE_PROP_BEEP, 70)
        } catch (_: Exception) {}
    }

    /** The torch the user switched on; the self-timer blinking returns to it. */
    private fun isTorchWanted(): Boolean = _uiState.value.flashMode == FlashMode.TORCH && !isTorchSuspendedForViewer

    /** A short blink; with the torch switched on it goes dark for a moment instead. */
    private fun pulseTorch(durationMs: Long) {
        if (!_uiState.value.isFlashAvailable || !_uiState.value.isTimerFlashBlinkEnabled) return
        setTorchContinuous(!isTorchWanted())
        coroutineScope.launch {
            delay(durationMs)
            setTorchContinuous(isTorchWanted())
        }
    }

    private fun setTorchContinuous(on: Boolean) {
        if (!_uiState.value.isFlashAvailable || !_uiState.value.isTimerFlashBlinkEnabled) return
        val session = captureSession ?: return
        val builder = previewRequestBuilder ?: return
        try {
            builder.set(CaptureRequest.FLASH_MODE, if (on) CaptureRequest.FLASH_MODE_TORCH else CaptureRequest.FLASH_MODE_OFF)
            session.setRepeatingRequest(builder.build(), previewCaptureCallback, backgroundHandler)
            updateStandaloneTorchState(on)
        } catch (_: Exception) {}
    }

    private fun startTimerCountdown(duration: Int, action: () -> Unit) {
        _uiState.update { it.copy(isTimerRunning = true, timerRemainingSeconds = duration) }
        CameraDiagnostics.log("TIMER", "Starting self-timer for $duration seconds")

        timerJob = coroutineScope.launch {
            for (sec in duration downTo 1) {
                _uiState.update { it.copy(timerRemainingSeconds = sec) }

                when {
                    sec > 2 -> {
                        playTimerBeep()
                        pulseTorch(70)
                        delay(1000)
                    }
                    sec == 2 -> {
                        playTimerBeep()
                        pulseTorch(50)
                        delay(500)
                        playTimerBeep()
                        pulseTorch(50)
                        delay(500)
                    }
                    sec == 1 -> {
                        setTorchContinuous(true)
                        for (tick in 0 until 8) {
                            playTimerBeep()
                            delay(125)
                        }
                        setTorchContinuous(isTorchWanted())
                    }
                }
            }
            _uiState.update { it.copy(isTimerRunning = false, timerRemainingSeconds = null) }
            action()
        }
    }

    fun cycleSelfTimer() {
        if (_uiState.value.isTimerRunning) return
        _uiState.update { it.copy(selfTimer = it.selfTimer.next()) }
        CameraDiagnostics.log("TIMER", "Self-timer: ${_uiState.value.selfTimer}")
    }

    fun turnOffSelfTimer() {
        if (_uiState.value.isTimerRunning) cancelTimer()
        _uiState.update { it.copy(selfTimer = SelfTimer.OFF) }
    }

    fun setFocusBracketStepMultiplier(multiplier: Float) {
        context.getSharedPreferences(PREFS_SETTINGS, Context.MODE_PRIVATE)
            .edit().putFloat("focus_bracket_step", multiplier).apply()
        _uiState.update { it.copy(focusBracketStepMultiplier = multiplier) }
    }

    fun currentFocusBracketStep(): Float {
        val lens = activeLens ?: _uiState.value.selectedLens
        val isTele = (lens?.magnification ?: 1f) >= 2f
        val base = if (isTele) 0.25f else 0.60f
        return base * _uiState.value.focusBracketStepMultiplier
    }

    private suspend fun moveLensAndSettle(distance: Float) {
        val session = captureSession ?: return
        val builder = previewRequestBuilder ?: return
        try {
            builder.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_OFF)
            builder.set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_IDLE)
            builder.set(CaptureRequest.LENS_FOCUS_DISTANCE, distance)
            session.setRepeatingRequest(builder.build(), previewCaptureCallback, backgroundHandler)
        } catch (e: Exception) {
            Log.w(TAG, "Lens movement for focus bracketing failed", e)
        }
        delay(350)
    }

    private fun takeFocusBracketingPictures(onShutterFeedback: () -> Unit) {
        if (!hasAutofocus) {
            _uiState.update { it.copy(errorMessage = text(R.string.error_focus_bracketing_af)) }
            executeSingleRawCapture(onShutterFeedback)
            return
        }
        val state = _uiState.value
        val stillIso = (state.manualIso ?: state.lockedIso ?: state.iso ?: lastMeasuredIso).coerceIn(state.minIso, state.maxIso)
        val stillExp = (state.manualExposureTimeNs ?: state.lockedExposureTimeNs ?: state.exposureTimeNs ?: lastMeasuredExpTime).coerceIn(state.minExposureTimeNs, state.maxExposureTimeNs)

        val maxDiopters = getMaxFocusDistance()
        val center = lastFocusDistance ?: (maxDiopters / 2f)
        val step = currentFocusBracketStep()
        // The step applies in real diopters; for a calibrated lens it is converted to phone values
        val calibration = activeLens?.distanceCalibration.orEmpty()
        val (near, mid, far) = if (calibration.isEmpty()) {
            CameraUtils.focusBracketDistances(center, step, maxDiopters)
        } else {
            val (realNear, _, realFar) = CameraUtils.focusBracketDistances(
                LensConfig.calibratedDiopters(calibration, center), step, LensConfig.calibratedDiopters(calibration, maxDiopters)
            )
            Triple(
                LensConfig.reportedDiopters(calibration, realNear).coerceIn(0f, maxDiopters),
                center,
                LensConfig.reportedDiopters(calibration, realFar).coerceIn(0f, maxDiopters)
            )
        }
        val seriesTimestamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())

        val wasManualFocus = isManualFocusActive
        val previousAfMode = previewRequestBuilder?.get(CaptureRequest.CONTROL_AF_MODE)
        isManualFocusActive = true

        CameraDiagnostics.log(
            "FOCUS_BRACKET",
            "Starting focus bracket series [camera ${cameraDevice?.id}] step ±${String.format(Locale.US, "%.2f", step)} dpt: " +
                listOf(near, mid, far).joinToString(" | ") { d ->
                    String.format(Locale.US, "%.2f dpt (%s)", d, if (d > 0.01f) "${(100f / d).toInt()} cm" else "∞")
                }
        )

        coroutineScope.launch {
            try {
                listOf(near, mid, far).forEachIndexed { index, distance ->
                    _uiState.update { it.copy(seriesProgress = "${index + 1}/3") }
                    moveLensAndSettle(distance)
                    captureStillFrame(
                        stillIso, stillExp, onShutterFeedback,
                        forceFixedFocus = distance,
                        customFileName = PhotoFileName.build(context, "${seriesTimestamp}_FOCUS_${index + 1}of3")
                    )
                    waitForStillCapture()
                }
            } finally {
                _uiState.update { it.copy(seriesProgress = null) }
                lastFocusDistance = mid
                isManualFocusActive = wasManualFocus
                val builder = previewRequestBuilder
                val session = captureSession
                if (builder != null && session != null) {
                    try {
                        if (wasManualFocus || previousAfMode == null) {
                            builder.set(CaptureRequest.LENS_FOCUS_DISTANCE, mid)
                        } else {
                            builder.set(CaptureRequest.CONTROL_AF_MODE, previousAfMode)
                        }
                        session.setRepeatingRequest(builder.build(), previewCaptureCallback, backgroundHandler)
                    } catch (_: Exception) {}
                }
            }
        }
    }

    private data class ExposurePair(val iso: Int, val expTimeNs: Long)

    private fun calculateBracketingExposures(baseIso: Int, baseExpNs: Long, evStep: Float): Triple<ExposurePair, ExposurePair, ExposurePair> {
        val state = _uiState.value

        val basePair = ExposurePair(baseIso, baseExpNs)

        val underFactor = Math.pow(2.0, -evStep.toDouble())
        var underExp = (baseExpNs * underFactor).toLong()
        var underIso = baseIso
        if (underExp < state.minExposureTimeNs) {
            val remain = underExp.toDouble() / state.minExposureTimeNs.toDouble()
            underExp = state.minExposureTimeNs
            underIso = (baseIso * remain).toInt().coerceIn(state.minIso, state.maxIso)
        }
        val underPair = ExposurePair(underIso.coerceIn(state.minIso, state.maxIso), underExp.coerceIn(state.minExposureTimeNs, state.maxExposureTimeNs))

        val overFactor = Math.pow(2.0, +evStep.toDouble())
        var overExp = (baseExpNs * overFactor).toLong()
        var overIso = baseIso

        val maxAllowedExp = if (state.antiBlurMinShutterSpeedNs > 0L) state.antiBlurMinShutterSpeedNs else state.maxExposureTimeNs
        if (overExp > maxAllowedExp) {
            val missing = overExp.toDouble() / maxAllowedExp.toDouble()
            overExp = maxAllowedExp
            val maxAllowedIso = autoIsoLimit(state)
            val safeMaxIso = maxOf(state.minIso, maxAllowedIso)
            overIso = (baseIso * missing).toInt().coerceIn(state.minIso, safeMaxIso)
        }
        val overPair = ExposurePair(overIso.coerceIn(state.minIso, state.maxIso), overExp.coerceIn(state.minExposureTimeNs, state.maxExposureTimeNs))

        return Triple(underPair, basePair, overPair)
    }

    private suspend fun waitForStillCapture() {
        withTimeoutOrNull(stillCaptureTimeoutMs) {
            stillCaptureDeferred?.await()
        }
        delay(60)
    }

    /** The exposure of a photo still runs. Limited in time, so a photo the phone never delivers can't block the shutter. */
    private fun isStillCaptureRunning(): Boolean =
        stillCaptureDeferred?.isCompleted == false &&
            android.os.SystemClock.elapsedRealtime() - stillCaptureStartedAtMs < stillCaptureTimeoutMs

    private fun takeBracketingPictures(onShutterFeedback: () -> Unit) {
        val state = _uiState.value
        val baseIso = (state.manualIso ?: state.lockedIso ?: state.iso ?: lastMeasuredIso).coerceIn(state.minIso, state.maxIso)
        val baseExp = (state.manualExposureTimeNs ?: state.lockedExposureTimeNs ?: state.exposureTimeNs ?: lastMeasuredExpTime).coerceIn(state.minExposureTimeNs, state.maxExposureTimeNs)

        val (under, base, over) = calculateBracketingExposures(baseIso, baseExp, state.bracketingEvStep)
        val seriesTimestamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        CameraDiagnostics.log(
            "BRACKETING",
            "Starting AEB series (step ±${state.bracketingEvStep} EV, timestamp $seriesTimestamp): " +
                    "1. Under=[ISO ${under.iso}, ${CameraUtils.formatExposureSeconds(under.expTimeNs)}] | " +
                    "2. Base=[ISO ${base.iso}, ${CameraUtils.formatExposureSeconds(base.expTimeNs)}] | " +
                    "3. Over=[ISO ${over.iso}, ${CameraUtils.formatExposureSeconds(over.expTimeNs)}]"
        )

        // A locked autofocus needn't be overwritten with a number, it would move the lens; continuous focus is stopped for the series
        val fixedFocusDistance = holdSeriesFocus()

        coroutineScope.launch {
            try {
                listOf(under, base, over).forEachIndexed { index, exposure ->
                    _uiState.update { it.copy(seriesProgress = "${index + 1}/3") }
                    captureStillFrame(
                        exposure.iso, exposure.expTimeNs, onShutterFeedback,
                        forceFixedFocus = fixedFocusDistance,
                        customFileName = PhotoFileName.build(context, "${seriesTimestamp}_AEB_${index + 1}of3")
                    )
                    waitForStillCapture()
                }
            } finally {
                releaseSeriesFocus()
                _uiState.update { it.copy(seriesProgress = null) }
            }
        }
    }

    fun takeRawPicture(onShutterFeedback: () -> Unit) {
        val state = _uiState.value

        if (state.isTimerRunning) {
            cancelTimer()
            return
        }

        if (state.isTimelapseRunning) {
            stopTimelapse()
            return
        }

        // A second press during a series or an exposure would mix the photos of both
        if (state.isBurstRunning || state.seriesProgress != null || isStillCaptureRunning()) {
            CameraDiagnostics.log("SHUTTER", "Press ignored, the previous photo or series is still being taken")
            return
        }

        if (state.shutterMode == ShutterMode.TIMELAPSE) {
            startTimelapse(onShutterFeedback)
            return
        }

        val action: () -> Unit = when (state.shutterMode) {
            ShutterMode.FOCUS_BRACKETING -> { { takeFocusBracketingPictures(onShutterFeedback) } }
            ShutterMode.BRACKETING -> { { takeBracketingPictures(onShutterFeedback) } }
            ShutterMode.BURST -> { { startBurstCapture(onShutterFeedback) } }
            else -> { { executeSingleRawCapture(onShutterFeedback) } }
        }

        val delaySeconds = state.selfTimer.seconds(state.timerDurationSeconds)
        if (delaySeconds > 0) startTimerCountdown(delaySeconds, action) else action()
    }

    fun startTimelapse(onShutterFeedback: () -> Unit) {
        if (_uiState.value.isTimelapseRunning) {
            stopTimelapse()
            return
        }

        refreshStorageInfo()
        val state = _uiState.value
        if (state.timelapseSafeRemainingShots <= 5) {
            _uiState.update { it.copy(errorMessage = text(R.string.error_storage_full)) }
            return
        }

        val baseIso = (state.manualIso ?: state.lockedIso ?: state.iso ?: lastMeasuredIso).coerceIn(state.minIso, state.maxIso)
        val baseExp = (state.manualExposureTimeNs ?: state.lockedExposureTimeNs ?: state.exposureTimeNs ?: lastMeasuredExpTime).coerceIn(state.minExposureTimeNs, state.maxExposureTimeNs)
        val fixedFocus = holdSeriesFocus()

        // The range matches the slider in the settings: 1 s to 10 min
        val intervalSec = state.timelapseIntervalSeconds.coerceIn(1, 600)
        val durationMin = state.timelapseDurationMinutes
        val maxShotsByDuration = if (durationMin > 0) (durationMin * 60) / intervalSec else Int.MAX_VALUE

        val seriesTimestamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())

        _uiState.update {
            it.copy(
                isTimelapseRunning = true,
                timelapseShotCount = 0,
                isTimelapseOledDimmed = false
            )
        }

        CameraDiagnostics.log(
            "TIMELAPSE",
            "Starting RAW timelapse: interval=${intervalSec}s, duration=${if (durationMin > 0) "${durationMin}m" else "Unlimited"}, ISO=$baseIso, exp=${CameraUtils.formatExposureSeconds(baseExp)}"
        )

        timelapseJob = coroutineScope.launch {
            val oledDimJob = launch {
                delay(10_000L)
                if (isActive && _uiState.value.isTimelapseRunning) {
                    _uiState.update { it.copy(isTimelapseOledDimmed = true) }
                }
            }

            var shotIndex = 0
            val startTimeMs = android.os.SystemClock.elapsedRealtime()
            var nextShotAtMs = startTimeMs

            try {
                while (isActive && _uiState.value.isTimelapseRunning) {
                    refreshStorageInfo()
                    if (_uiState.value.timelapseSafeRemainingShots <= 2) {
                        _uiState.update {
                            it.copy(errorMessage = text(R.string.error_timelapse_storage))
                        }
                        break
                    }

                    // With exposures longer than the interval the shots take longer than planned, so the time counts too
                    val elapsedMs = android.os.SystemClock.elapsedRealtime() - startTimeMs
                    if (durationMin > 0 && (shotIndex >= maxShotsByDuration || elapsedMs >= durationMin * 60_000L)) {
                        break
                    }

                    // The camera is just reopening (rotation, recovery): no photo would be taken, so none is counted
                    if (cameraDevice == null || captureSession == null || rawImageReader == null) {
                        delay(200)
                        continue
                    }

                    shotIndex++
                    val fileName = PhotoFileName.build(context, "${seriesTimestamp}_TL_${String.format(Locale.US, "%04d", shotIndex)}")
                    _uiState.update { it.copy(timelapseShotCount = shotIndex) }

                    captureStillFrame(
                        stillIso = baseIso,
                        stillExp = baseExp,
                        onShutterFeedback = onShutterFeedback,
                        forceFixedFocus = fixedFocus,
                        customFileName = fileName
                    )

                    waitForStillCapture()

                    val nowMs = android.os.SystemClock.elapsedRealtime()
                    nextShotAtMs = maxOf(nextShotAtMs + intervalSec * 1000L, nowMs + 200L)
                    delay(nextShotAtMs - nowMs)
                }
            } finally {
                releaseSeriesFocus()
                oledDimJob.cancel()
                _uiState.update {
                    it.copy(
                        isTimelapseRunning = false,
                        isTimelapseOledDimmed = false
                    )
                }
                CameraDiagnostics.log("TIMELAPSE", "Timelapse finished. Total frames captured: $shotIndex.")
            }
        }
    }

    fun stopTimelapse() {
        timelapseJob?.cancel()
        timelapseJob = null
        _uiState.update {
            it.copy(
                isTimelapseRunning = false,
                isTimelapseOledDimmed = false
            )
        }
    }

    fun wakeTimelapseDimmed() {
        _uiState.update { it.copy(isTimelapseOledDimmed = false) }
    }

    private fun startBurstCapture(onShutterFeedback: () -> Unit) {
        val state = _uiState.value
        val stillIso = (state.manualIso ?: state.lockedIso ?: state.iso ?: lastMeasuredIso).coerceIn(state.minIso, state.maxIso)
        val stillExp = (state.manualExposureTimeNs ?: state.lockedExposureTimeNs ?: state.exposureTimeNs ?: lastMeasuredExpTime).coerceIn(state.minExposureTimeNs, state.maxExposureTimeNs)
        val fixedFocus = holdSeriesFocus()
        val totalShots = state.burstCount.coerceIn(2, 5)
        val seriesTimestamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())

        _uiState.update { it.copy(isBurstRunning = true) }

        burstJob = coroutineScope.launch {
            try {
                for (i in 1..totalShots) {
                    if (!isActive) break
                    val fileName = PhotoFileName.build(context, "${seriesTimestamp}_BURST_${i}of${totalShots}")
                    captureStillFrame(
                        stillIso = stillIso,
                        stillExp = stillExp,
                        onShutterFeedback = onShutterFeedback,
                        forceFixedFocus = fixedFocus,
                        customFileName = fileName
                    )
                    waitForStillCapture()
                }
            } finally {
                releaseSeriesFocus()
                _uiState.update { it.copy(isBurstRunning = false) }
            }
        }
    }

    private fun executeSingleRawCapture(onShutterFeedback: () -> Unit) {
        val state = _uiState.value
        val stillIso = (state.manualIso ?: state.lockedIso ?: state.iso ?: lastMeasuredIso).coerceIn(state.minIso, state.maxIso)
        val stillExp = (state.manualExposureTimeNs ?: state.lockedExposureTimeNs ?: state.exposureTimeNs ?: lastMeasuredExpTime).coerceIn(state.minExposureTimeNs, state.maxExposureTimeNs)
        captureStillFrame(stillIso, stillExp, onShutterFeedback)
    }

    private fun captureStillFrame(
        stillIso: Int,
        stillExp: Long,
        onShutterFeedback: () -> Unit,
        forceFixedFocus: Float? = null,
        customFileName: String? = null
    ) {
        val camera = cameraDevice ?: return
        val session = captureSession ?: return
        val readerSurface = rawImageReader?.surface ?: return
        val selectedLens = _uiState.value.selectedLens ?: return
        val state = _uiState.value

        if (!state.isAfLocked && state.focusPoint == null && hasAutofocus && !state.isTimelapseRunning) {
            val centerOffset = Offset(lastViewWidth / 2f, lastViewHeight / 2f)
            _uiState.update {
                it.copy(
                    focusPoint = centerOffset,
                    showFocusRing = true,
                    isFocused = true,
                    // Nobody focused this point: white, green is only for a verified focus
                    focusRingState = FocusRingState.SEARCHING
                )
            }
            coroutineScope.launch {
                delay(800)
                if (!_uiState.value.isAfLocked && !_uiState.value.isAeLocked) {
                    _uiState.update { it.copy(showFocusRing = false, focusPoint = null) }
                }
            }
        }

        exposureCountdownJob?.cancel()
        stillCaptureDeferred = CompletableDeferred()
        stillCaptureTimeoutMs = CameraUtils.stillCaptureTimeoutMs(stillExp)
        stillCaptureStartedAtMs = android.os.SystemClock.elapsedRealtime()

        if (state.isShutterSoundEnabled) {
            onShutterFeedback()
        }

        CameraDiagnostics.onShutterPressed(stillIso, stillExp)

        if (stillExp >= 1_000_000_000L) {
            val totalMs = stillExp / 1_000_000L
            val initialSec = String.format(Locale.US, "%.1fs", totalMs / 1000.0)
            _uiState.update { it.copy(isCapturing = true, isFlashActive = false, exposureCountdownText = initialSec) }

            exposureCountdownJob = coroutineScope.launch {
                val start = System.currentTimeMillis()
                while (isActive) {
                    val elapsed = System.currentTimeMillis() - start
                    val remaining = totalMs - elapsed
                    if (remaining <= 0) {
                        _uiState.update { it.copy(exposureCountdownText = null) }
                        break
                    }
                    val formatted = String.format(Locale.US, "%.1fs", remaining / 1000.0)
                    _uiState.update { it.copy(exposureCountdownText = formatted) }
                    delay(100)
                }
            }
        } else {
            val showFlash = state.isShutterFlashScreenEnabled
            _uiState.update { it.copy(isCapturing = true, isFlashActive = showFlash, exposureCountdownText = null) }
            if (showFlash) {
                coroutineScope.launch {
                    delay(60)
                    _uiState.update { it.copy(isFlashActive = false) }
                }
            }
        }

        synchronized(captureSyncLock) {
            pendingStillCaptureResult = null
            pendingStillImage = null
            pendingCustomFileName = customFileName
        }

        // A locked autofocus keeps holding the lens during the shot. The distance it reports is not the one manual focus
        // needs (S23 3x at 20 cm: 4.8 vs 4.0 dpt, it changes with temperature), sent back in manual it blurred the photo.
        val previewAfMode = previewRequestBuilder?.get(CaptureRequest.CONTROL_AF_MODE)
        val holdAutofocus = hasAutofocus && forceFixedFocus == null && !isManualFocusActive &&
            (state.isAfLocked || state.focusPoint != null) &&
            previewAfMode != null && previewAfMode != CaptureRequest.CONTROL_AF_MODE_OFF && lastFocusDistance != null
        if (holdAutofocus) {
            // After a shot the S23 reports the distance from the preview request instead of the lens position (0.1 dpt by
            // default). The preview carries the real one, otherwise a wrong distance would be remembered.
            try {
                previewRequestBuilder?.let { builder ->
                    builder.set(CaptureRequest.LENS_FOCUS_DISTANCE, lastFocusDistance)
                    session.setRepeatingRequest(builder.build(), previewCaptureCallback, backgroundHandler)
                }
            } catch (e: Exception) {
                Log.e(TAG, "Keeping the focus distance in the preview failed", e)
            }
        }

        try {
            val stillBuilder = camera.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE).apply {
                addTarget(readerSurface)

                set(CaptureRequest.CONTROL_MODE, CameraMetadata.CONTROL_MODE_AUTO)
                set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_OFF)
                set(CaptureRequest.CONTROL_AE_LOCK, false)

                set(CaptureRequest.CONTROL_AWB_MODE, CaptureRequest.CONTROL_AWB_MODE_AUTO)

                CameraExperimental.applyToStillCapture(this, state)

                if (state.isAeLocked && hasAwbConverged) {
                    set(CaptureRequest.CONTROL_AWB_LOCK, true)
                } else {
                    set(CaptureRequest.CONTROL_AWB_LOCK, false)
                }

                set(CaptureRequest.SENSOR_SENSITIVITY, stillIso)
                set(CaptureRequest.SENSOR_EXPOSURE_TIME, stillExp)
                set(CaptureRequest.SENSOR_FRAME_DURATION, maxOf(stillExp, 33_333_333L))

                if (state.flashMode == FlashMode.TORCH) {
                    set(CaptureRequest.FLASH_MODE, CaptureRequest.FLASH_MODE_TORCH)
                } else if (state.flashMode == FlashMode.ON) {
                    set(CaptureRequest.FLASH_MODE, CaptureRequest.FLASH_MODE_SINGLE)
                } else {
                    set(CaptureRequest.FLASH_MODE, CaptureRequest.FLASH_MODE_OFF)
                }

                if (hasAutofocus) {
                    if (forceFixedFocus != null) {
                        set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_OFF)
                        set(CaptureRequest.LENS_FOCUS_DISTANCE, forceFixedFocus)
                        set(CaptureRequest.CONTROL_SCENE_MODE, CaptureRequest.CONTROL_SCENE_MODE_DISABLED)
                        set(CaptureRequest.STATISTICS_FACE_DETECT_MODE, CaptureRequest.STATISTICS_FACE_DETECT_MODE_OFF)
                    } else if (isManualFocusActive) {
                        set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_OFF)
                        lastFocusDistance?.let { dist ->
                            set(CaptureRequest.LENS_FOCUS_DISTANCE, dist)
                        }
                        set(CaptureRequest.CONTROL_SCENE_MODE, CaptureRequest.CONTROL_SCENE_MODE_DISABLED)
                        set(CaptureRequest.STATISTICS_FACE_DETECT_MODE, CaptureRequest.STATISTICS_FACE_DETECT_MODE_OFF)
                    } else if (holdAutofocus) {
                        // The autofocus lock stays; the distance must go along, without it the S23 reports the lens
                        // at its default position in the shot
                        set(CaptureRequest.CONTROL_AF_MODE, previewAfMode)
                        set(CaptureRequest.LENS_FOCUS_DISTANCE, lastFocusDistance)
                        CameraDiagnostics.log("SHUTTER_FOCUS", "[camera ${camera.id}] Autofocus lock kept for the shot (mode $previewAfMode) at $lastFocusDistance dpt")
                        set(CaptureRequest.CONTROL_SCENE_MODE, CaptureRequest.CONTROL_SCENE_MODE_DISABLED)
                        set(CaptureRequest.STATISTICS_FACE_DETECT_MODE, CaptureRequest.STATISTICS_FACE_DETECT_MODE_OFF)
                    } else if (state.isAfLocked || state.focusPoint != null) {
                        // Locked autofocus (tap, loupe, long press): the lens is held exactly where the last preview
                        // frame reported it. A new still request in AF mode AUTO without a distance let some phones
                        // (Samsung S23) move the lens to their default position (~2 dpt) at the shot.
                        val heldDistance = lastFocusDistance
                        if (heldDistance != null) {
                            set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_OFF)
                            set(CaptureRequest.LENS_FOCUS_DISTANCE, heldDistance)
                            CameraDiagnostics.log("SHUTTER_FOCUS", "[camera ${camera.id}] Focus held for the shot at $heldDistance dpt")
                        } else {
                            set(CaptureRequest.CONTROL_AF_MODE, previewRequestBuilder?.get(CaptureRequest.CONTROL_AF_MODE) ?: CaptureRequest.CONTROL_AF_MODE_AUTO)
                        }
                        set(CaptureRequest.CONTROL_SCENE_MODE, CaptureRequest.CONTROL_SCENE_MODE_DISABLED)
                        set(CaptureRequest.STATISTICS_FACE_DETECT_MODE, CaptureRequest.STATISTICS_FACE_DETECT_MODE_OFF)
                    } else {
                        val currentAfMode = previewRequestBuilder?.get(CaptureRequest.CONTROL_AF_MODE)
                            ?: CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE
                        set(CaptureRequest.CONTROL_AF_MODE, currentAfMode)
                    }
                    set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_IDLE)
                    previewRequestBuilder?.get(CaptureRequest.CONTROL_AF_REGIONS)?.let {
                        set(CaptureRequest.CONTROL_AF_REGIONS, it)
                    }
                } else {
                    set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_OFF)
                }

                previewRequestBuilder?.get(CaptureRequest.CONTROL_AE_REGIONS)?.let {
                    set(CaptureRequest.CONTROL_AE_REGIONS, it)
                }

                set(CaptureRequest.NOISE_REDUCTION_MODE, CaptureRequest.NOISE_REDUCTION_MODE_OFF)
                set(CaptureRequest.EDGE_MODE, CaptureRequest.EDGE_MODE_OFF)
            }

            session.capture(stillBuilder.build(), object : CameraCaptureSession.CaptureCallback() {
                override fun onCaptureStarted(
                    session: CameraCaptureSession,
                    request: CaptureRequest,
                    timestamp: Long,
                    frameNumber: Long
                ) {
                    CameraDiagnostics.onCaptureStarted()
                }

                override fun onCaptureCompleted(
                    session: CameraCaptureSession,
                    request: CaptureRequest,
                    result: TotalCaptureResult
                ) {
                    Log.d(TAG, "Still capture result received timestamp=${result.get(CaptureResult.SENSOR_TIMESTAMP)}")
                    exposureCountdownJob?.cancel()
                    _uiState.update { it.copy(exposureCountdownText = null) }

                    CameraDiagnostics.verifyStillCaptureExposure(result)
                    CameraDiagnostics.log(
                        "SHUTTER_FOCUS",
                        "Photo taken at ${result.get(CaptureResult.LENS_FOCUS_DISTANCE)} dpt, AF mode ${result.get(CaptureResult.CONTROL_AF_MODE)}, AF state ${result.get(CaptureResult.CONTROL_AF_STATE)}"
                    )
                    currentCharacteristics?.let { chars ->
                        CameraDiagnostics.checkDngMetadata(chars, result)
                    }

                    synchronized(captureSyncLock) {
                        val img = pendingStillImage
                        val customName = pendingCustomFileName
                        if (img != null) {
                            pendingStillImage = null
                            pendingCustomFileName = null
                            processAndSaveDng(img, result, stillIso, stillExp, customFileName = customName)
                            stillCaptureDeferred?.complete(Unit)
                        } else {
                            pendingStillCaptureResult = result
                        }
                    }
                }

                override fun onCaptureFailed(
                    session: CameraCaptureSession,
                    request: CaptureRequest,
                    failure: android.hardware.camera2.CaptureFailure
                ) {
                    Log.e(TAG, "Still capture failed: reason ${failure.reason}")
                    exposureCountdownJob?.cancel()
                    synchronized(captureSyncLock) {
                        pendingStillCaptureResult = null
                        pendingStillImage = null
                        pendingCustomFileName = null
                    }
                    _uiState.update { it.copy(isCapturing = false, exposureCountdownText = null, errorMessage = text(R.string.error_raw_capture)) }
                    stillCaptureDeferred?.complete(Unit)
                }
            }, backgroundHandler)

        } catch (e: Exception) {
            Log.e(TAG, "Error capturing RAW", e)
            CameraDiagnostics.log("ERROR", "RAW capture failed: $e")
            exposureCountdownJob?.cancel()
            _uiState.update { it.copy(isCapturing = false, exposureCountdownText = null, errorMessage = text(R.string.error_raw_capture)) }
            stillCaptureDeferred?.complete(Unit)
        }
    }

    private fun processAndSaveDng(
        image: Image,
        result: TotalCaptureResult,
        stillIso: Int = result.get(CaptureResult.SENSOR_SENSITIVITY) ?: 100,
        stillExp: Long = result.get(CaptureResult.SENSOR_EXPOSURE_TIME) ?: 33_333_333L,
        customFileName: String? = null
    ) {
        val characteristics = currentCharacteristics
        if (characteristics == null) {
            try { image.close() } catch (_: Exception) {}
            _uiState.update { it.copy(isCapturing = false, exposureCountdownText = null) }
            return
        }

        val deviceRotation = currentDeviceOrientationDegrees
        val profile = _uiState.value.dngProfileName.ifEmpty { "DNG Camera" }
        val expFormatted = CameraUtils.formatExposureSeconds(stillExp)
        val evFormatted = _uiState.value.evOffsetFormatted
        val lensLabel = _uiState.value.selectedLens?.label ?: "1x"

        coroutineScope.launch {
            CameraDiagnostics.onDngSaveStarted()
            val saveResult = dngStorageService.saveRawImage(
                image = image,
                characteristics = characteristics,
                captureResult = result,
                deviceRotationDegrees = deviceRotation,
                profileName = profile,
                iso = stillIso,
                exposureTimeFormatted = expFormatted,
                evOffsetFormatted = evFormatted,
                lensLabel = lensLabel,
                customFileName = customFileName
            )
            saveResult.onSuccess { dng ->
                CameraDiagnostics.logDngSaveBenchmark(isSuccess = true)
                val wasTimelapse = _uiState.value.isTimelapseRunning
                _uiState.update { it.copy(lastSavedResult = dng, sessionPhotos = listOf(dng) + it.sessionPhotos, isCapturing = false, exposureCountdownText = null) }
                if (!wasTimelapse) {
                    DngPreviewCache.enqueue(context, dng) {
                        val now = _uiState.value
                        now.isCapturing || now.isBurstRunning || now.isTimerRunning
                    }
                }
            }.onFailure { err ->
                Log.e(TAG, "Failed to save DNG", err)
                CameraDiagnostics.logDngSaveBenchmark(isSuccess = false, errorMessage = err.message)
                _uiState.update {
                    it.copy(
                        errorMessage = text(R.string.error_dng_save),
                        isCapturing = false,
                        exposureCountdownText = null
                    )
                }
            }
        }
    }

    fun dismissLastSavedResult() {
        _uiState.update { it.copy(lastSavedResult = null) }
    }

    fun dismissErrorMessage() {
        _uiState.update { it.copy(errorMessage = null) }
    }

    fun setDngProfileName(name: String) {
        val trimmed = name.trim().ifEmpty { "DNG Camera" }
        context.getSharedPreferences(PREFS_SETTINGS, Context.MODE_PRIVATE)
            .edit().putString("dng_profile", trimmed).apply()
        _uiState.update { it.copy(dngProfileName = trimmed) }
    }

    fun saveLimitsProfile(name: String) {
        val trimmedName = name.trim().ifEmpty { "Profile_${System.currentTimeMillis() % 1000}" }
        val lenses = _uiState.value.availableLenses
        val limitsMap = mutableMapOf<String, LensLimitItem>()
        for (lens in lenses) {
            val maxIso = preferences.getMaxAutoIso(lens.uniqueKey)
            val antiBlur = preferences.getAntiBlurMinShutterSpeed(lens.uniqueKey)
            limitsMap[lens.uniqueKey] = LensLimitItem(lens.uniqueKey, maxIso, antiBlur)
        }
        val profile = LimitsProfile(trimmedName, System.currentTimeMillis(), limitsMap)
        preferences.saveProfile(profile)
        saveActivePresetSlot(null)
        _uiState.update {
            it.copy(
                savedProfiles = preferences.getProfiles(),
                activeProfileName = trimmedName,
                activeQuickPresetSlot = null
            )
        }
    }

    fun loadLimitsProfile(name: String) {
        val profile = preferences.getProfiles().find { it.name == name } ?: return
        for ((key, item) in profile.limits) {
            preferences.setMaxAutoIso(key, item.maxAutoIso)
            preferences.setAntiBlurMinShutterSpeed(key, item.antiBlurMinShutterNs)
        }
        preferences.setActiveProfileName(name)
        saveActivePresetSlot(null)

        val currentLensKey = _uiState.value.selectedLens?.uniqueKey ?: "default"
        val newMaxIso = preferences.getMaxAutoIso(currentLensKey)
        val newAntiBlur = preferences.getAntiBlurMinShutterSpeed(currentLensKey)

        _uiState.update {
            it.copy(
                activeProfileName = name,
                activeQuickPresetSlot = null,
                maxAutoIsoLimit = newMaxIso,
                antiBlurMinShutterSpeedNs = newAntiBlur
            )
        }
        updatePreviewExposure()
    }

    fun updateLimitsProfile(oldName: String, newName: String, limits: Map<String, LensLimitItem>): Boolean {
        val existing = preferences.getProfiles().find { it.name == oldName } ?: return false
        val trimmed = newName.trim().ifEmpty { oldName }
        val merged = existing.limits + limits
        val wasActive = preferences.getActiveProfileName() == oldName
        val ok = preferences.updateProfile(oldName, LimitsProfile(trimmed, System.currentTimeMillis(), merged))
        if (!ok) return false
        _uiState.update {
            it.copy(
                savedProfiles = preferences.getProfiles(),
                activeProfileName = preferences.getActiveProfileName()
            )
        }
        CameraDiagnostics.log("PROFILE", "Profile '$oldName' updated (new name '$trimmed', active=$wasActive)")
        if (wasActive) loadLimitsProfile(trimmed)
        return true
    }

    fun nextFreeProfileName(baseName: String): String = preferences.nextFreeProfileName(baseName)

    fun profileNameExists(name: String): Boolean = preferences.profileNameExists(name)

    fun deleteLimitsProfile(name: String) {
        preferences.deleteProfile(name)
        val activeProfile = preferences.getActiveProfileName()
        _uiState.update {
            it.copy(
                savedProfiles = preferences.getProfiles(),
                activeProfileName = activeProfile
            )
        }
    }

    fun resetAllLimitsToDefault() {
        val keys = _uiState.value.availableLenses.map { it.uniqueKey }
        preferences.resetAllLensLimits(keys)
        saveActivePresetSlot(null)
        _uiState.update {
            it.copy(
                activeProfileName = null,
                activeQuickPresetSlot = null,
                maxAutoIsoLimit = 0,
                antiBlurMinShutterSpeedNs = 0L
            )
        }
        updatePreviewExposure()
    }

    fun closeCamera() {
        try {
            // Before the torch goes off: cancelling the timer gives the torch back when it is switched on
            cancelTimer()
            rearTorchCameraId?.let { torchId ->
                try {
                    cameraManager.setTorchMode(torchId, false)
                } catch (_: Exception) {}
            }
            aeLockJob?.cancel()
            exposureCountdownJob?.cancel()
            captureSession?.close()
            captureSession = null
            cameraDevice?.close()
            cameraDevice = null
            rawImageReader?.close()
            rawImageReader = null
            // A photo being exposed won't arrive any more: a series must not wait for it
            stillCaptureDeferred?.let { capture ->
                if (capture.complete(Unit)) _uiState.update { it.copy(isCapturing = false, exposureCountdownText = null) }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error closing camera", e)
        }
    }

    fun release() {
        cameraRecoveryJob?.cancel()
        frameWatchdogJob?.cancel()
        try {
            orientationEventListener.disable()
            toneGenerator?.release()
            toneGenerator = null
        } catch (_: Exception) {}
        closeCamera()
        stopBackgroundThread()
    }

    fun setZslEnabled(enabled: Boolean) {
        preferences.setZslEnabled(enabled)
        _uiState.update { it.copy(isZslEnabled = enabled) }
        CameraDiagnostics.log("SETTINGS", "ZSL: $enabled")
    }

    fun setShadingModeOff(enabled: Boolean) {
        preferences.setShadingModeOff(enabled)
        _uiState.update { it.copy(isShadingModeOff = enabled) }
        updatePreviewExposure()
        CameraDiagnostics.log("SETTINGS", "Shading Mode OFF: $enabled")
    }

    fun setViewfinderBrightnessLocked(locked: Boolean) {
        preferences.setViewfinderBrightnessLocked(locked)
        _uiState.update { it.copy(isViewfinderBrightnessLocked = locked) }
    }

    fun setUnderExposureAutoIso(iso: Int) {
        preferences.setUnderExposureAutoIso(iso)
        _uiState.update { it.copy(underExposureAutoIso = iso) }
    }

    fun selectLensByKey(key: String) {
        val lens = _uiState.value.availableLenses.find { it.uniqueKey == key } ?: return
        if (_uiState.value.selectedLens?.uniqueKey != key) selectLens(lens)
    }

    fun setExposureDisplay(settings: ExposureDisplaySettings) {
        val clamped = settings.copy(warningThresholdEv = settings.warningThresholdEv.coerceIn(0.5f, 3.0f))
        preferences.setExposureDisplay(clamped)
        _uiState.update { it.copy(exposureDisplay = clamped) }
        CameraDiagnostics.log("SETTINGS", "Exposure display: $clamped")
    }

    fun setShakeWarning(settings: ShakeWarningSettings) {
        val clamped = settings.copy(toleranceHalfStops = settings.toleranceHalfStops.coerceIn(-2, 2))
        preferences.setShakeWarning(clamped)
        _uiState.update { it.copy(shakeWarning = clamped) }
        CameraDiagnostics.log("SETTINGS", "Shake warning: $clamped")
    }

    /**
     * Tap on the shake icon: the nearest preset (by order) that keeps the time within the safe limit for this lens;
     * if there is none, the nearest preset without limits (Full Auto), otherwise the limits are cleared.
     * A manual or locked time is released only when the warning applies to it (option in the settings).
     */
    fun applyShakeFix() {
        val state = _uiState.value
        val lens = state.selectedLens ?: return
        val safeNs = CameraUtils.safeHandheldNs(lens.equivalentMm, lens.hasOis, state.shakeWarning.toleranceHalfStops)
        if (safeNs <= 0L) return
        if (state.shakeWarning.includeManual) {
            if (state.manualExposureTimeNs != null) unlockExposureTime()
            if (state.isAeLocked) unlockAeAf()
        }
        val active = state.activeQuickPresetSlot ?: 0
        val nearest = compareBy<QuickPreset>({ abs(it.slot - active) }, { it.slot })
        // Empty slots (nothing saved) are not presets: without limits they would pass as "auto"
        val others = state.quickPresets.filter { it.slot != state.activeQuickPresetSlot && it.limits.isNotEmpty() }
        val safePreset = others.filter { p ->
            val antiBlur = p.limits[lens.uniqueKey]?.antiBlurMinShutterNs ?: 0L
            antiBlur in 1L..(safeNs * 105 / 100)
        }.minWithOrNull(nearest)
        val autoPreset = others.filter { p ->
            val item = p.limits[lens.uniqueKey]
            (item?.antiBlurMinShutterNs ?: 0L) == 0L && (item?.maxAutoIso ?: 0) == 0
        }.minWithOrNull(nearest)
        val target = safePreset ?: autoPreset
        if (target != null) {
            loadQuickPreset(target.slot)
        } else {
            // Clearing the limits is not an edit of the active preset or profile: leave them first
            context.getSharedPreferences(PREFS_SETTINGS, Context.MODE_PRIVATE).edit().putInt("active_slot", -1).apply()
            preferences.setActiveProfileName(null)
            _uiState.update { it.copy(activeQuickPresetSlot = null, activeProfileName = null) }
            setAntiBlurMinShutterSpeed(0L)
            setMaxAutoIsoLimit(0)
        }
        CameraDiagnostics.log(
            "SHAKE",
            "Lens ${lens.label}: safe ${CameraUtils.formatExposureSeconds(safeNs)}, time ${state.exposureTimeNs?.let { CameraUtils.formatExposureSeconds(it) } ?: "-"} -> " +
                (target?.let { "preset ${it.slot} '${it.name}'" + if (it == safePreset) "" else " (no safe preset)" } ?: "limits cleared")
        )
    }

    fun setScreenRotation(mode: Int) {
        val clamped = mode.coerceIn(0, 2)
        preferences.setScreenRotation(clamped)
        _uiState.update { it.copy(screenRotation = clamped) }
        CameraDiagnostics.log("SETTINGS", "Screen rotation: ${listOf("auto", "portrait", "landscape")[clamped]}")
    }

    fun setFontSizeStep(step: Int) {
        val clamped = step.coerceIn(0, FONT_SIZE_SCALES.lastIndex)
        preferences.setFontSizeStep(clamped)
        _uiState.update { it.copy(fontSizeStep = clamped) }
        CameraDiagnostics.log("SETTINGS", "Font size step: $clamped (x${FONT_SIZE_SCALES[clamped]})")
    }

    fun setIdleSleepSeconds(seconds: Int) {
        val clamped = seconds.coerceIn(60, 300)
        preferences.setIdleSleepSeconds(clamped)
        _uiState.update { it.copy(idleSleepSeconds = clamped) }
        onUserActivity()
        CameraDiagnostics.log("SETTINGS", "Dim and sleep after: $clamped s")
    }

    /** Timelapse, self-timer and a running capture are not interrupted by idleness. */
    private fun isIdleExempt(state: CameraUiState): Boolean =
        state.isTimelapseRunning || state.isTimerRunning || state.isCapturing ||
            state.isBurstRunning || state.exposureCountdownText != null

    /** Touch, volume key or return to the app: wakes the screen and restarts the idle countdown. */
    fun onUserActivity() {
        // Finger movement sends dozens of events per second, refreshing the countdown once a second is enough
        val now = System.currentTimeMillis()
        if (_uiState.value.idleStage == IdleStage.ACTIVE && idleJob?.isActive == true && now - lastUserActivityMs < 1_000L) return
        lastUserActivityMs = now
        if (_uiState.value.idleStage != IdleStage.ACTIVE) {
            CameraDiagnostics.log("IDLE", "Woken up from ${_uiState.value.idleStage}")
            _uiState.update { it.copy(idleStage = IdleStage.ACTIVE) }
        }
        idleJob?.cancel()
        idleJob = coroutineScope.launch {
            val limitMs = _uiState.value.idleSleepSeconds * 1000L
            delay(limitMs)
            while (isIdleExempt(_uiState.value)) delay(IDLE_EXEMPT_RECHECK_MS)
            _uiState.update { it.copy(idleStage = IdleStage.DIMMED) }
            CameraDiagnostics.log("IDLE", "Screen dimmed after ${limitMs / 1000} s without touch")
            delay(IDLE_DIM_TO_SLEEP_MS)
            if (isIdleExempt(_uiState.value)) {
                onUserActivity()
                return@launch
            }
            _uiState.update { it.copy(idleStage = IdleStage.ASLEEP) }
            CameraDiagnostics.log("IDLE", "Camera asleep")
        }
    }

    fun stopIdleTimer() {
        idleJob?.cancel()
        idleJob = null
    }

    fun setViewfinderMinBrightness(value: Float) {
        preferences.setViewfinderMinBrightness(value)
        _uiState.update { it.copy(viewfinderMinBrightness = value) }
        CameraDiagnostics.log("SETTINGS", "Min Brightness: $value")
    }

    fun setExposureCalibrationEv(ev: Float) {
        preferences.setExposureCalibrationEv(ev)
        _uiState.update { it.copy(exposureCalibrationEv = ev) }
        updatePreviewExposure()
        CameraDiagnostics.log("SETTINGS", "Exposure calibration (EV Bias): $ev EV")
    }

    fun setDmfSensitivity(value: Float) {
        preferences.setDmfSensitivity(value)
        _uiState.update { it.copy(dmfSensitivity = value) }
        CameraDiagnostics.log("SETTINGS", "DMF Loupe sensitivity: $value x")
    }
}