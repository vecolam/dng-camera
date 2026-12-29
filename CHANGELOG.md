# Changelog

All notable changes to DNG Camera are listed here. Versions follow [semantic versioning](https://semver.org): the third number is a bug fix, the second a new feature, the first a big change.

## [0.14.1] - 2026-12-29

- The daily check for a new version runs when you first open the app on a given day, instead of a full 24 hours after the last check.
- Tele lens (S23 3x and other lenses that are a part of a multi-camera): tapping, holding and the loupe now focus and meter exactly where you tap. The phone used a different spot before, so a tap could defocus a picture that full auto had sharp.
- A focus locked by a tap, by holding or in the loupe is now held by autofocus during the photo too (also in bursts, brackets and timelapses). Switching to manual focus at the shutter blurred photos on some lenses, most on the S23 3x up close.
- Loupe: after a successful autofocus it no longer refocuses, so it is faster; if autofocus misses (e.g. on a fine grid), the search starts where the image was the sharpest and looks on both sides of it.
- The 1:1 loupe is smaller and takes the same share of the viewfinder on every phone. It can now look at and focus on anything up to the edge of the picture; before, the loupe's size kept it away from about two thirds of the frame.
- Loupe at the edge of a dark area (e.g. a black TV): the exposure change after a tap is no longer mistaken for a blurred picture, which made the loupe search again and end out of focus.
- The focus ring no longer turns red on a sharp distant picture when only a small movement (branches, a shaking hand) changed it.
- After returning to the app a locked autofocus focuses on the same spot again instead of guessing the lens position.

## [0.14.0] - 2026-12-22

- The app checks GitHub once a day for a new version: a green dot on the settings icon, then what is new and a download link in Settings. It needs the internet permission and can be turned off in General > Updates.

## [0.13.1] - 2026-12-22

- The app no longer crashes when a timelapse meets nearly full storage; it shows the notice instead.
- Bracketing, burst, focus series and timelapse wait for long exposures (over about 2.5 s) to finish, so photos are no longer lost or misnamed. A timelapse ends after the set duration even when the exposure is longer than the interval.
- Holding a volume key takes one photo instead of repeating, and pressing the shutter during a series or an exposure no longer starts another one.
- Either a preset or a limit profile is active, never both, and resetting all limits leaves them both, so a later limit change no longer rewrites a saved preset.
- A timelapse stops with a notice when you leave the app, instead of counting photos that were never taken.
- The torch stays on after the self-timer blinks.
- The shutter sound plays once per photo, not twice over itself.
- A photo that could not be saved leaves no empty entry in the gallery.
- Error notices say what to do; the technical details are in Logs. The notice about an unexpected close last time is really shown now.
- Burst reset returns to the default 5 shots. Free storage and shot counts are properly translated, and the guide matches the current lens measuring, saving and viewer.

## [0.13.0] - 2026-12-07

- The camera-shake badge no longer switches to an empty preset slot, and no preset name is shown while only empty slots exist.
- Error notices show over the top of the viewfinder instead of pushing the whole screen down.
- A lens is no longer hidden as "gives no image" when the app starts or recovers with the screen off or locked; the camera stays closed until the phone is unlocked.
- When the idle camera falls asleep, the black screen stays on one more minute (a touch wakes the camera without unlocking), then the system may turn it off.
- Photo names start with the phone model, e.g. SM-S911B-dngcam-20261207_143012.dng; the start can be changed in Settings > General > Saving, which now holds the photo folder too.
- Updated the libraries the app is built on (Compose, AndroidX, Kotlin, coroutines) to current versions.
- Swiping through photos in the viewer no longer flashes: the next photos are prepared in advance.
- Viewer zoom: a tap steps fitted, 100% and 200% into the tapped spot; a magnifier at the bottom right shows the zoom.
- Tapping the zoom readout at the bottom right of the viewer (or right next to it) steps the zoom into the center of the photo instead of the empty corner.
- Touching the focus ring of the 1:1 loupe no longer starts a new autofocus search that threw the focus off; only a tap inside the loupe refocuses.
- Loupe focus up close: after a tap the app quickly checks the focus by the loupe image (it searches only when manual focus would be blurred there), so turning the ring or taking the shot no longer jumps to a blurred image; when autofocus stops at its declared closest focus, the app keeps searching closer up to the lens limit. The app remembers per lens where manual focus matches autofocus, so the check is usually quick.
- The low-light and camera-shake badges stay visible while the 1:1 loupe is open, drawn above the loupe.
- Distance calibration fits small screens: the buttons are always visible, and the measured distance is typed in a small window above the keyboard; the viewfinder no longer moves down after the keyboard closes (Android 10).
- The full-resolution preview of a photo is ready in about half a second instead of four: the app now develops its DNG files itself (Android's decoder remains as a fallback).

## [0.12.0] - 2026-12-04

- A focus set by a tap, in the 1:1 loupe or by a long press stays exactly where it is when the photo is taken; some phones used to refocus at the shot.
- Long-pressing the flash button switches the torch on directly (or off when it is lit).
- Clearer texts throughout the app; all texts are now ready for translation.
- Settings > General > Language: English (default) or Slovak; the app is translated to Slovak.
- The guide (Settings > General > Guide) opens in its own window with a search field that stays on top; results stay visible above the keyboard and matching words are highlighted.
- Settings > General > Photo folder: save new photos to DCIM/DNG Camera (default) or Pictures/DNG Camera; the guide names the chosen folder.
- The settings footer links to the project on GitHub instead of showing an e-mail address.

## [0.11.0] - 2026-12-02

- A limit profile can be overwritten with the current limits from its ⋮ menu ("Save current limits here"); it keeps its place in the list.
- The burst count and the exposure offset are kept after restarting the app.
- Settings > Lenses shows the calibrated closest focus exactly (e.g. 4 cm or 14 cm) and the slider now starts at 2 cm.
- Changing a limit with the sliders is saved into the active preset and the active limit profile, so switching presets no longer brings the old values back.
- Focus colors, in the viewfinder and the loupe alike: white while focusing or unsure, green only when the tapped spot is really sharp (the app checks the image itself), orange for a lock or manual focus, red when focus fails or the lens hits its closest focus limit.
- Turning the loupe ring by finger moves the ring and the focus scale exactly with the finger; smooth movement only when autofocus moves the lens.
- The loupe focus scale gives near distances more room (one smooth curve, no jump): the flower is the lens's calibrated closest focus, the mountains infinity.

## [0.10.0] - 2026-12-02

- Tap the active preset name to switch to another saved preset without opening Settings.
- After switching the shutter mode, its name briefly shows at the bottom of the viewfinder (can be turned off in Settings > Modes).
- Settings > Lenses: lenses are collapsed and only one opens at a time; the scan buttons and reset stay visible while the list scrolls.
- The low-light shortcut opens the chosen camera app as from the home screen (last lens and mode) and no longer lists DNG Camera.
- The 1:1 loupe shows a focus scale between a flower (close) and mountains (far) instead of a distance in cm, and its ring turns smoothly with the lens, also during autofocus.
- Lens calibration now measures only the closest focus (one point instead of up to four).

## [0.9.0]

First public beta. DNG Camera has been tested on only a few phones so far; please report how it works on yours.

### Capture
- Single-frame RAW photos saved as DNG to `DCIM/DNG Camera`, with the phone's color calibration and lens metadata.
- Manual ISO (up to 3200) and shutter speed, or auto exposure with per-lens limits for the highest ISO and the slowest shutter.
- Six quick presets and named limit profiles. The active preset is shown above the exposure line.
- Auto exposure offset for phones that meter too dark or too bright.
- The EV value turns red when the photo will be darker or brighter than the meter by more than a set amount (0.5 to 3 EV). Optionally the viewfinder and the loupe show the photo as dark or as bright as it will come out. Its strength can be raised per lens; blacks and colours stay true.
- Self-timer, burst, exposure bracketing (AEB), focus bracketing and timelapse.

### Focus
- Tap to focus, long-press to lock focus, exposure and white balance.
- 1:1 loupe with a manual focus ring and a distance readout.
- The loupe takes the same share of the viewfinder on every phone, so it is larger on finer screens.
- In the loupe, a tap also meters exposure there, and holding still locks focus, exposure and white balance like outside it. Hold and drag moves the loupe.
- Closest focus limit and distance calibration for each lens.

### Lenses
- Lens setup from every camera the phone lets apps open, including some hidden ones and physical cameras inside a logical one.
- Notice instead of the viewfinder on phones that give apps no RAW images.
- Restored settings from another build or phone: a lens whose sensor is missing moves to the matching sensor, and the app asks whether to keep its calibration.
- A backup remembers the phone model. Restored on another model, lens calibrations are left out even when the sensor IDs match.

### Helpers
- Shake warning when the shutter is too slow to hold by hand. Tap it to switch to a safer preset.
- Low-light shortcut to another camera app.
- Screen dimming and camera sleep when idle. Timelapse and running captures are never interrupted.

### Viewer and settings
- Photo viewer: tap to zoom to 100 %, drag to pan, swipe through recent shots, open in an editor.
- Normal and large text size.
- Full backup and restore of all settings, lenses, presets and profiles.
- Diagnostic log that can be shared from the settings.
- Short settings: explanations sit behind "?" icons and in the guide.
- A lens that gives no image is hidden and the app returns to a working one instead of freezing. Adding a sensor without RAW asks first.
- When only the ultra-wide lens provides RAW, it is still called UW, not 1x.
- Correct colors on phones that report wrong RAW levels (e.g. Huawei P30: photos came out dark and green).
- Screen rotation setting: Auto, Portrait or Landscape. Photos keep the right orientation either way.
- The version in Settings shows "beta"; bug and phone report forms on GitHub.
- Distance calibration points are numbered; a single point can be measured again, also at a different distance.
- Lens calibrations are protected: resetting or replacing one asks first, and a stray tap cannot move the preview strength or the closest focus.
