package com.vecolam.dngcamera.camera

import android.app.Application
import android.media.MediaActionSound
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.Size
import android.view.Surface
import androidx.lifecycle.AndroidViewModel
import com.vecolam.dngcamera.data.CameraPreferences
import com.vecolam.dngcamera.data.DngPreviewCache
import com.vecolam.dngcamera.data.DngStorageService
import com.vecolam.dngcamera.data.UpdateChecker
import com.vecolam.dngcamera.model.CameraSensorInfo
import kotlinx.coroutines.flow.StateFlow

class CameraViewModel(application: Application) : AndroidViewModel(application) {

    private val preferences = CameraPreferences(application)
    private val dngStorageService = DngStorageService(application)
    val controller = Camera2RawController(application, preferences, dngStorageService)

    val uiState: StateFlow<CameraUiState> = controller.uiState

    private val vibrator: Vibrator? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        val vibratorManager = application.getSystemService(VibratorManager::class.java)
        vibratorManager?.defaultVibrator
    } else {
        @Suppress("DEPRECATION")
        application.getSystemService(android.content.Context.VIBRATOR_SERVICE) as? Vibrator
    }

    fun onSurfaceAvailable(surface: Surface, surfaceTexture: android.graphics.SurfaceTexture? = null) {
        controller.onSurfaceAvailable(surface, surfaceTexture)
    }

    fun onSurfaceDestroyed() {
        controller.onSurfaceDestroyed()
    }

    fun onAppPaused() {
        controller.stopIdleTimer()
        controller.onAppPaused()
    }

    fun onAppResumed() {
        controller.onAppResumed()
        controller.onUserActivity()
        UpdateChecker.checkIfDue(getApplication())
    }

    /** Returns true if the camera was asleep: the event only woke it and must not be carried out. */
    fun wakeIfAsleep(): Boolean {
        val wasAsleep = uiState.value.idleStage == IdleStage.ASLEEP
        controller.onUserActivity()
        return wasAsleep
    }

    fun getOptimalPreviewSize(isLandscape: Boolean = false): Size? {
        return controller.getOptimalPreviewSize(isLandscape)
    }

    fun onLensSelected(lens: CameraSensorInfo) {
        performHapticClick()
        controller.selectLens(lens)
    }

    fun toggleCameraVisibility(cameraId: String, visible: Boolean) {
        controller.toggleCameraVisibility(cameraId, visible)
    }

    fun updateCameraLabel(cameraId: String, label: String) {
        controller.updateCameraLabel(cameraId, label)
    }

    fun refreshCameras() {
        controller.discoverCameras()
    }

    fun checkLastSavedResultExists() {
        controller.checkLastSavedResultExists()
    }

    fun clearLastSavedResult() {
        controller.clearLastSavedResult()
    }

    fun onTapToFocus(touchX: Float, touchY: Float, viewWidth: Int, viewHeight: Int) {
        performHapticClick()
        controller.onTapToFocus(touchX, touchY, viewWidth, viewHeight)
    }

    fun onRefocusAtLoupe(touchX: Float, touchY: Float, viewWidth: Int, viewHeight: Int) {
        performHapticClick()
        controller.refocusAtLoupe(touchX, touchY, viewWidth, viewHeight)
    }

    fun onLongPressLock(touchX: Float, touchY: Float, viewWidth: Int, viewHeight: Int) {
        performHapticHeavyClick()
        controller.onLongPressLock(touchX, touchY, viewWidth, viewHeight)
    }

    fun unlockAeAf() {
        performHapticClick()
        controller.unlockAeAf()
    }

    fun setManualIso(iso: Int) {
        if (controller.uiState.value.manualIso != iso) performHapticTick()
        controller.setManualIso(iso)
    }

    fun unlockIso() {
        performHapticHeavyClick()
        controller.unlockIso()
    }

    fun setManualExposureTime(nanoseconds: Long) {
        if (controller.uiState.value.manualExposureTimeNs != nanoseconds) performHapticTick()
        controller.setManualExposureTime(nanoseconds)
    }

    fun unlockExposureTime() {
        performHapticHeavyClick()
        controller.unlockExposureTime()
    }

    fun toggleSlider(mode: SliderMode) {
        performHapticClick()
        controller.toggleSlider(mode)
    }

    fun resetAllToAuto() {
        performHapticHeavyClick()
        controller.resetAllToAuto()
    }

    fun setMaxAutoIsoLimit(iso: Int) {
        if (controller.uiState.value.maxAutoIsoLimit != iso) performHapticTick()
        controller.setMaxAutoIsoLimit(iso)
    }

    fun setAntiBlurMinShutterSpeed(timeNs: Long) {
        if (controller.uiState.value.antiBlurMinShutterSpeedNs != timeNs) performHapticTick()
        controller.setAntiBlurMinShutterSpeed(timeNs)
    }

    fun saveLimitsProfile(name: String) {
        performHapticClick()
        controller.saveLimitsProfile(name)
    }

    fun loadLimitsProfile(name: String) {
        performHapticClick()
        controller.loadLimitsProfile(name)
    }

    fun updateLimitsProfile(oldName: String, newName: String, limits: Map<String, com.vecolam.dngcamera.data.LensLimitItem>): Boolean {
        performHapticClick()
        return controller.updateLimitsProfile(oldName, newName, limits)
    }

    fun deleteLimitsProfile(name: String) {
        performHapticHeavyClick()
        controller.deleteLimitsProfile(name)
    }

    fun resetAllLimitsToDefault() {
        performHapticHeavyClick()
        controller.resetAllLimitsToDefault()
    }

    // Quick presets (slots 1, 2, 3) for all lenses
    fun loadQuickPreset(slot: Int) {
        performHapticClick()
        controller.loadQuickPreset(slot)
    }

    fun renameQuickPreset(slot: Int, name: String) {
        performHapticClick()
        controller.renameQuickPreset(slot, name)
    }

    fun saveQuickPreset(slot: Int, name: String) {
        performHapticClick()
        controller.saveQuickPreset(slot, name)
    }

    fun swapQuickPresets(slotA: Int, slotB: Int) {
        performHapticHeavyClick()
        controller.swapQuickPresets(slotA, slotB)
    }

    // Switches for vibration and the white screen flash
    fun setModeNameOverlayEnabled(enabled: Boolean) {
        controller.setModeNameOverlayEnabled(enabled)
    }

    fun setShutterSoundEnabled(enabled: Boolean) {
        controller.setShutterSoundEnabled(enabled)
    }

    fun setShutterFlashScreenEnabled(enabled: Boolean) {
        controller.setShutterFlashScreenEnabled(enabled)
    }

    fun setUnderExposureShortcutEnabled(enabled: Boolean) {
        controller.setUnderExposureShortcutEnabled(enabled)
    }

    fun setUnderExposureEvThreshold(threshold: Float) {
        controller.setUnderExposureEvThreshold(threshold)
    }

    fun setUnderExposureDelaySeconds(seconds: Int) {
        controller.setUnderExposureDelaySeconds(seconds)
    }

    fun setControlHapticsEnabled(enabled: Boolean) {
        controller.setControlHapticsEnabled(enabled)
        if (enabled) performHapticClick()
    }

    fun setFocusRingHapticsEnabled(enabled: Boolean) {
        controller.setFocusRingHapticsEnabled(enabled)
        if (enabled) performFocusLimitTick()
    }

    fun setShutterMode(mode: ShutterMode) {
        // Switching the shutter mode: stronger feedback than ordinary buttons
        performHapticHeavyClick()
        controller.setShutterMode(mode)
    }

    fun cycleSelfTimer() {
        performHapticClick()
        controller.cycleSelfTimer()
    }

    fun turnOffSelfTimer() {
        performHapticHeavyClick()
        controller.turnOffSelfTimer()
    }

    fun takePicture() {
        // Shutter feedback: shutter sound (Shutter sound switch). Vibration could shake the shot.
        controller.takeRawPicture {
            playShutterSound()
        }
    }

    private val shutterSound = MediaActionSound().apply { load(MediaActionSound.SHUTTER_CLICK) }

    private fun playShutterSound() {
        try {
            shutterSound.play(MediaActionSound.SHUTTER_CLICK)
        } catch (_: Exception) {}
    }

    fun dismissLastSaved() {
        controller.dismissLastSavedResult()
    }

    fun dismissError() {
        controller.dismissErrorMessage()
    }
	
    fun toggleAeLock() {
        performHapticClick()
        controller.toggleAeLock()
    }

    fun cycleFlashMode() {
        performHapticClick()
        controller.cycleFlashMode()
    }

    fun toggleTorch() {
        performHapticHeavyClick()
        controller.toggleTorch()
    }

    private fun performHapticClick() {
        if (!controller.uiState.value.isControlHapticsEnabled) return
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                vibrator?.vibrate(VibrationEffect.createPredefined(VibrationEffect.EFFECT_CLICK))
            } else {
                @Suppress("DEPRECATION")
                vibrator?.vibrate(30)
            }
        } catch (_: Exception) {}
    }

    /** Light tick for sliders (value step), weaker than a button click. */
    private fun performHapticTick() {
        if (!controller.uiState.value.isControlHapticsEnabled) return
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                vibrator?.vibrate(VibrationEffect.createPredefined(VibrationEffect.EFFECT_TICK))
            } else {
                @Suppress("DEPRECATION")
                vibrator?.vibrate(8)
            }
        } catch (_: Exception) {}
    }

    private fun performHapticHeavyClick() {
        if (!controller.uiState.value.isControlHapticsEnabled) return
        vibrateHeavy()
    }

    /** Light tick when the focus ring in the loupe hits the end of its range. */
    fun performFocusLimitTick() {
        if (!controller.uiState.value.isFocusRingHapticsEnabled) return
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                vibrator?.vibrate(VibrationEffect.createPredefined(VibrationEffect.EFFECT_TICK))
            } else {
                @Suppress("DEPRECATION")
                vibrator?.vibrate(10)
            }
        } catch (_: Exception) {}
    }

    private fun vibrateHeavy() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                vibrator?.vibrate(VibrationEffect.createPredefined(VibrationEffect.EFFECT_HEAVY_CLICK))
            } else {
                @Suppress("DEPRECATION")
                vibrator?.vibrate(70)
            }
        } catch (_: Exception) {}
    }

    init {
        // Previews are valid only while the app runs (old ones may be left after a crash)
        DngPreviewCache.clear(application)
    }

    override fun onCleared() {
        super.onCleared()
        DngPreviewCache.clear(getApplication())
        shutterSound.release()
        controller.release()
    }
}