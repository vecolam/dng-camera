@echo off
rem Builds DNG Camera (com.vecolam.dngcamera), installs it on every connected phone
rem (USB or wireless debugging) and launches it. Settings on the phone are kept.
rem Installs with "adb -s <phone> install -r"; the adb server is never restarted (other projects share it).
cd /d "%~dp0.."
set ADB=%LOCALAPPDATA%\Android\Sdk\platform-tools\adb.exe
set APK=app\build\outputs\apk\debug\app-debug.apk

if not exist "%ADB%" (
  echo adb was not found: "%ADB%"
  echo Install Android SDK Platform-Tools in Android Studio, SDK Manager.
  pause
  exit /b 1
)

call gradlew.bat assembleDebug
if errorlevel 1 (
  echo.
  echo Build failed.
  pause
  exit /b 1
)

set FOUND=0
set FAILED=0
for /f "skip=1 tokens=1,2" %%a in ('"%ADB%" devices') do (
  if "%%b"=="device" (
    set FOUND=1
    echo.
    echo Installing on %%a ...
    "%ADB%" -s %%a install -r "%APK%"
    if errorlevel 1 (
      set FAILED=1
      echo Install on %%a failed. If it says INSTALL_FAILED_UPDATE_INCOMPATIBLE, the phone has a build with another signature:
      echo make a Full backup in the app, uninstall it and run this file again.
    ) else (
      "%ADB%" -s %%a shell am start -n com.vecolam.dngcamera/.MainActivity >nul
    )
  )
)
if "%FOUND%"=="0" (
  echo.
  echo No phone connected. Check the cable and allow USB debugging.
  pause
  exit /b 1
)
if "%FAILED%"=="1" (
  echo.
  echo Not installed on every phone, see the message above.
  pause
  exit /b 1
)
echo.
echo Done.
timeout /t 3 >nul
