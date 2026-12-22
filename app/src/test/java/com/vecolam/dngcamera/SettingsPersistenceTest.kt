package com.vecolam.dngcamera

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.vecolam.dngcamera.camera.Camera2RawController
import com.vecolam.dngcamera.camera.CameraUiState
import com.vecolam.dngcamera.camera.CameraUtils
import com.vecolam.dngcamera.camera.ExposureDisplaySettings
import com.vecolam.dngcamera.camera.ShakeWarningSettings
import com.vecolam.dngcamera.data.CameraPreferences
import com.vecolam.dngcamera.data.DngStorageService
import com.vecolam.dngcamera.data.FocusCalPoint
import com.vecolam.dngcamera.data.LensEntry
import com.vecolam.dngcamera.data.LensLimitItem
import com.vecolam.dngcamera.data.LimitsProfile
import com.vecolam.dngcamera.data.SettingsBackup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Every setting changed in the app must still be there after a restart: each case changes one setting
 * on one controller and reads it back from a new controller created over the same stored preferences.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SettingsPersistenceTest {

    private lateinit var context: Context

    private class Case<T>(
        val name: String,
        val value: T,
        val change: (Camera2RawController, T) -> Unit,
        val read: (CameraUiState) -> T
    )

    private val cases: List<Case<*>> = listOf(
        Case("burst count", 3, { c, v -> c.setBurstCount(v) }, { it.burstCount }),
        Case("self-timer duration", 10, { c, v -> c.setTimerDurationSeconds(v) }, { it.timerDurationSeconds }),
        Case("self-timer beep", false, { c, v -> c.setTimerBeepEnabled(v) }, { it.isTimerBeepEnabled }),
        Case("self-timer flash blink", false, { c, v -> c.setTimerFlashBlinkEnabled(v) }, { it.isTimerFlashBlinkEnabled }),
        Case("bracketing step", 2.0f, { c, v -> c.setBracketingEvStep(v) }, { it.bracketingEvStep }),
        Case("mode name overlay", false, { c, v -> c.setModeNameOverlayEnabled(v) }, { it.isModeNameOverlayEnabled }),
        Case("shutter sound", false, { c, v -> c.setShutterSoundEnabled(v) }, { it.isShutterSoundEnabled }),
        Case("control haptics", false, { c, v -> c.setControlHapticsEnabled(v) }, { it.isControlHapticsEnabled }),
        Case("focus ring haptics", false, { c, v -> c.setFocusRingHapticsEnabled(v) }, { it.isFocusRingHapticsEnabled }),
        Case("shutter flash screen", true, { c, v -> c.setShutterFlashScreenEnabled(v) }, { it.isShutterFlashScreenEnabled }),
        Case("focus bracket step", 2.0f, { c, v -> c.setFocusBracketStepMultiplier(v) }, { it.focusBracketStepMultiplier }),
        Case("DNG profile name", "My Camera", { c, v -> c.setDngProfileName(v) }, { it.dngProfileName }),
        Case("timelapse interval", 30, { c, v -> c.setTimelapseInterval(v) }, { it.timelapseIntervalSeconds }),
        Case("timelapse duration", 45, { c, v -> c.setTimelapseDuration(v) }, { it.timelapseDurationMinutes }),
        Case("underexposure shortcut", false, { c, v -> c.setUnderExposureShortcutEnabled(v) }, { it.isUnderExposureShortcutEnabled }),
        Case("underexposure threshold", -3.5f, { c, v -> c.setUnderExposureEvThreshold(v) }, { it.underExposureEvThreshold }),
        Case("underexposure delay", 4, { c, v -> c.setUnderExposureDelaySeconds(v) }, { it.underExposureDelaySeconds }),
        Case("underexposure auto ISO", 1600, { c, v -> c.setUnderExposureAutoIso(v) }, { it.underExposureAutoIso }),
        Case("ZSL", true, { c, v -> c.setZslEnabled(v) }, { it.isZslEnabled }),
        Case("shading mode off", false, { c, v -> c.setShadingModeOff(v) }, { it.isShadingModeOff }),
        Case("viewfinder brightness lock", false, { c, v -> c.setViewfinderBrightnessLocked(v) }, { it.isViewfinderBrightnessLocked }),
        Case("viewfinder min brightness", 0.4f, { c, v -> c.setViewfinderMinBrightness(v) }, { it.viewfinderMinBrightness }),
        Case("exposure offset", -0.7f, { c, v -> c.setExposureCalibrationEv(v) }, { it.exposureCalibrationEv }),
        Case("loupe sensitivity", 1.5f, { c, v -> c.setDmfSensitivity(v) }, { it.dmfSensitivity }),
        Case("dim and sleep", 180, { c, v -> c.setIdleSleepSeconds(v) }, { it.idleSleepSeconds }),
        Case("font size", 1, { c, v -> c.setFontSizeStep(v) }, { it.fontSizeStep }),
        Case("screen rotation", 2, { c, v -> c.setScreenRotation(v) }, { it.screenRotation }),
        Case(
            "exposure display", ExposureDisplaySettings(warningThresholdEv = 2.0f, simulateInViewfinder = true),
            { c, v -> c.setExposureDisplay(v) }, { it.exposureDisplay }
        ),
        Case(
            "shake warning", ShakeWarningSettings(enabled = false, toleranceHalfStops = -1, includeManual = true),
            { c, v -> c.setShakeWarning(v) }, { it.shakeWarning }
        )
    )

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        for (file in listOf(SettingsBackup.PREFS_SETTINGS, SettingsBackup.PREFS_LIMITS)) {
            context.getSharedPreferences(file, Context.MODE_PRIVATE).edit().clear().commit()
        }
    }

    private fun newController() = Camera2RawController(context, CameraPreferences(context), DngStorageService(context))

    @Test
    fun everySettingSurvivesARestart() {
        val defaults = newController().uiState.value
        val failures = mutableListOf<String>()
        for (case in cases) {
            @Suppress("UNCHECKED_CAST")
            val c = case as Case<Any?>
            // A value equal to the default would pass without being stored at all
            assertNotEquals("${c.name}: the test value must differ from the default", c.read(defaults), c.value)
            c.change(newController(), c.value)
            val reloaded = c.read(newController().uiState.value)
            if (reloaded != c.value) failures += "${c.name}: set ${c.value}, after restart $reloaded"
        }
        assertEquals("Settings lost after a restart", emptyList<String>(), failures)
    }

    @Test
    fun limitSliderChangeIsKeptInTheActiveProfile() {
        // Without a camera in the test the limits belong to the "default" lens key
        val prefs = CameraPreferences(context)
        prefs.saveProfile(LimitsProfile("Night", 1_000L, mapOf("default" to LensLimitItem("default", 400, 0L))))

        val controller = newController()
        controller.loadLimitsProfile("Night")
        controller.setMaxAutoIsoLimit(800)
        controller.setAntiBlurMinShutterSpeed(16_666_666L)

        val saved = CameraPreferences(context).getProfiles().single { it.name == "Night" }.limits["default"]
        assertEquals(800, saved?.maxAutoIso)
        assertEquals(16_666_666L, saved?.antiBlurMinShutterNs)
        assertEquals(800, CameraPreferences(context).getMaxAutoIso("default"))
    }

    private fun storePreset(slot: Int, maxIso: Int) {
        context.getSharedPreferences(SettingsBackup.PREFS_SETTINGS, Context.MODE_PRIVATE).edit()
            .putString("slot_$slot", """{"slot":$slot,"name":"P$slot","limits":{"default":{"maxIso":$maxIso,"antiBlur":0}}}""")
            .putInt("active_slot", slot)
            .commit()
    }

    private fun CameraUiState.presetIso(slot: Int) = quickPresets.first { it.slot == slot }.limits["default"]?.maxAutoIso

    @Test
    fun loadingAProfileLeavesTheActivePresetUntouched() {
        storePreset(1, 400)
        val prefs = CameraPreferences(context)
        prefs.setMaxAutoIso("default", 400)
        val controller = newController()
        assertEquals(1, controller.uiState.value.activeQuickPresetSlot)
        prefs.saveProfile(LimitsProfile("Night", 1_000L, mapOf("default" to LensLimitItem("default", 1600, 0L))))

        controller.loadLimitsProfile("Night")
        controller.setMaxAutoIsoLimit(3200)

        assertEquals(null, controller.uiState.value.activeQuickPresetSlot)
        assertEquals(400, newController().uiState.value.presetIso(1))
        assertEquals("Night", newController().uiState.value.activeProfileName)
    }

    @Test
    fun resettingLimitsLeavesTheActivePresetUntouched() {
        storePreset(1, 400)
        CameraPreferences(context).setMaxAutoIso("default", 400)
        val controller = newController()

        controller.resetAllLimitsToDefault()
        controller.setMaxAutoIsoLimit(3200)

        val reloaded = newController().uiState.value
        assertEquals(null, reloaded.activeQuickPresetSlot)
        assertEquals(400, reloaded.presetIso(1))
    }

    @Test
    fun presetWhoseLimitsAreNoLongerSetIsNotActiveAfterAStart() {
        storePreset(1, 400)
        CameraPreferences(context).setMaxAutoIso("default", 1600)

        assertEquals(null, newController().uiState.value.activeQuickPresetSlot)
    }

    @Test
    fun timelapseWithFullStorageShowsTheNotice() {
        // Robolectric reports no free space; the text with a plain "95 %" used to throw here
        val controller = newController()
        controller.startTimelapse {}
        assertEquals(context.getString(R.string.error_storage_full), controller.uiState.value.errorMessage)
    }

    @Test
    fun waitingForAPhotoCoversLongExposures() {
        for (seconds in listOf(0L, 3L, 10L, 30L)) {
            assertTrue(CameraUtils.stillCaptureTimeoutMs(seconds * 1_000_000_000L) >= seconds * 1000 + 5000)
        }
    }

    @Test
    fun lensSetupSurvivesARestart() {
        val entries = listOf(
            LensEntry(key = "cam_0_wide_1x", cameraId = "0", label = "1x", closeFocusCm = 4),
            LensEntry(
                key = "cam_2_tele_3x", cameraId = "2", parentId = "0", label = "3x", enabled = false, closeFocusCm = 14,
                distanceCalibration = listOf(FocusCalPoint(reportedDpt = 2.5f, realDpt = 7.1f, slot = 0)),
                exposureSimScale = 0.8f
            )
        )
        CameraPreferences(context).setLensEntries(entries)
        assertEquals(entries, CameraPreferences(context).getLensEntries())
    }
}
