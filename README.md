# DNG Camera

An Android camera app that saves every photo as a single-frame RAW image (DNG) straight from the sensor. There's no HDR stacking, no AI processing and no JPEG, just the data you can develop yourself in Lightroom, Snapseed, RawTherapee or darktable.

Photos are saved to `DCIM/DNG Camera`.

**[⬇ Download the APK](../../releases)** — the newest version is at the top of Releases (open *Assets* and tap the `.apk` file). See [Install](#install).

> **Beta.** DNG Camera works well on the phones it was tested on (see [Tested phones](#tested-phones)), but Android phones differ a lot in what their cameras allow. If something doesn't work on yours, please [tell us which phone it is](../../issues/new/choose). Reports that it works are welcome too.

## Features

- **RAW only.** Each shot is one DNG frame with the phone's color calibration and lens metadata.
- **Exposure control.** Manual ISO and shutter speed, or auto with per-lens limits (highest auto ISO, slowest shutter). Six quick presets and named limit profiles switch the limits in one tap.
- **Focus.** Tap to focus, long-press to lock focus, exposure and white balance. A 1:1 loupe with a manual focus ring and a distance readout helps you check focus.
- **Lenses.** Every camera the phone lets apps open, including some hidden ones. You can set or measure the closest focus distance of each lens.
- **Capture modes.** Self-timer, burst, exposure bracketing (AEB), focus bracketing and timelapse.
- **Helpers.**
  - A shake warning when the shutter is too slow to hold by hand.
  - A shortcut to another camera app in very low light.
  - Screen dimming and camera sleep when idle.
- **Viewer.** Zoom to 100 % and 200 % with a tap, swipe through recent shots and open a photo in your editor.
- **Settings.** English and Slovak, your own start of file names, full backup and restore of all settings, and a larger text option.
- **Privacy.** No ads and no tracking. The app uses the internet only to ask GitHub once a day whether a newer version exists; you can turn this off in Settings > General > Updates.

## What it doesn't do

DNG Camera does one thing: RAW photos. Compared with the camera app on your phone, it has none of these:

- Video, panorama, portrait (background blur), night mode or HDR. They all merge or process several frames.
- JPEG or HEIF photos, filters, beauty mode or editing inside the app. Photos open in your RAW editor.
- Location in photos. The app doesn't ask for location access.
- QR code scanning, lens search or other AI features.

## Requirements

- Android 7.0 or newer.
- A phone that gives apps RAW images through the Camera2 API.

Not every phone does. Some allow RAW only in their own camera app. To check your phone, install a Camera2 info app such as *Camera2 API Probe* and look for `RAW` in the capabilities of a back camera. If no camera on the phone provides RAW, DNG Camera shows a notice instead of the viewfinder.

## Tested phones

| Phone | Android | Notes |
|---|---|---|
| Samsung Galaxy S23 | 17 | Ultra-wide, main camera and telephoto. |
| HONOR 400 Lite | 16 | Ultra-wide and main camera. |
| Motorola edge 50 neo | 15 | Ultra-wide, main camera and telephoto. |
| Huawei P30 | 10 | Ultra-wide and telephoto. The main camera doesn't provide RAW to other apps. |

Your phone isn't listed? Try it and [send a phone report](../../issues/new/choose).

## Known limitations

- Some phones give RAW images only to their own camera app. DNG Camera then shows a notice instead of the viewfinder.
- RAW files are large and need a RAW editor. Some gallery apps show only a small preview of a DNG.
- The viewfinder can show how dark or bright the photo will come out, but only approximately. In the 1:1 loupe this works on Android 13 and newer.
- Focus distances are only as accurate as the data the phone reports. Measuring the closest focus of each lens in *Settings > Lenses* makes them more precise.
- Not tested on tablets and foldable phones.

## Install

Download the APK from [Releases](../../releases) and open it on your phone. Android asks you to allow installing apps from that source. The app installs as `com.vecolam.dngcamera`.

Beta versions are marked as *pre-release* on GitHub. Updates install over the previous version and keep your settings.

### Verify the APK

Every release is signed with the same key. To check that an APK really comes from this project, compare its signing certificate with this SHA-256 fingerprint:

```
F6:D8:68:52:2D:97:95:06:58:A3:EE:B3:FF:35:2E:5E:CF:67:B7:ED:40:77:5F:7C:E5:8D:EE:0D:83:AE:96:57
```

Package name: `com.vecolam.dngcamera`. On a phone you can use [AppVerifier](https://github.com/soupslurpr/AppVerifier); on a computer with the Android SDK, run `apksigner verify --print-certs dngcamera-X.Y.Z.apk`.

## Build from source

You need Android Studio or the Android SDK with JDK 17 or newer.

```bash
./gradlew assembleDebug        # debug APK in app/build/outputs/apk/debug
./gradlew testDebugUnitTest    # unit tests (Robolectric)
```

Debug builds are signed with the standard Android debug key. The `scripts` folder holds the maintainer's Windows scripts for installing on connected phones, running the tests and publishing a release.

## How it was made

DNG Camera was designed and tested by Vecolam and written with the help of AI coding tools (Google AI Studio, Claude Code).

## License

© 2026 Vecolam. DNG Camera is free software under the [GNU General Public License v3.0](LICENSE). You can use, change and share it. Anyone who distributes a changed version must keep the author notice and publish their source code under the same license.

## Feedback

- **Bugs and phone reports:** [Issues](../../issues/new/choose). Please include your phone model and Android version. A diagnostic log from *Settings > General > Logs* helps a lot.
- **Questions and ideas:** [Discussions](../../discussions).
