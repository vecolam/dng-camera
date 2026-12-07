# Publishes a new version of DNG Camera on GitHub.
# Before running: raise versionName in app/build.gradle.kts and add a "## [version]" section to CHANGELOG.md.
# The script builds the signed release with the neutral ID, saves it to dist\, and after confirmation
# creates the git tag vX.Y.Z and a GitHub Release with the APK and the text from CHANGELOG.md.
# -BuildOnly: only builds the APK, publishes nothing.
param([switch]$BuildOnly)

$ErrorActionPreference = 'Stop'
$root = Split-Path $PSScriptRoot -Parent
Set-Location $root

function Stop-WithMessage($text) {
    Write-Host ""
    Write-Host $text -ForegroundColor Red
    exit 1
}

# 1. Version from app/build.gradle.kts
$gradle = Get-Content 'app/build.gradle.kts' -Raw
if ($gradle -notmatch 'versionName\s*=\s*"(\d+\.\d+\.\d+)"') { Stop-WithMessage 'app/build.gradle.kts has no versionName in the form 1.2.3.' }
$version = $Matches[1]
$tag = "v$version"
# Versions 0.x.y are betas: on GitHub they are marked as pre-release and have (beta) in the title
$isBeta = $version.StartsWith('0.')
$title = if ($isBeta) { "DNG Camera $version (beta)" } else { "DNG Camera $version" }
Write-Host "Version: $version$(if ($isBeta) { ' (beta, pre-release)' })" -ForegroundColor Cyan

# 2. Release notes from CHANGELOG.md (section "## [version]" up to the next "## ")
$changelog = Get-Content 'CHANGELOG.md' -Raw
$pattern = "(?ms)^## \[$([regex]::Escape($version))\][^\n]*\n(.*?)(?=^## |\z)"
$match = [regex]::Match($changelog, $pattern)
if (-not $match.Success -or [string]::IsNullOrWhiteSpace($match.Groups[1].Value)) {
    Stop-WithMessage "CHANGELOG.md has no '## [$version]' section with a list of changes."
}
$notes = $match.Groups[1].Value.Trim()

# 3. Checks before building
if (-not (Test-Path 'keystore.env')) { Stop-WithMessage 'Missing keystore.env: the release must be signed with its own key (my-upload-key.jks).' }
if (-not $BuildOnly) {
    if (git status --porcelain) { Stop-WithMessage 'There are uncommitted changes in git. Commit them first.' }
    if (git tag --list $tag) { Stop-WithMessage "Tag $tag already exists. Raise versionName." }
}

# 4. Build the signed release with the neutral ID
& .\gradlew.bat assembleRelease
if ($LASTEXITCODE -ne 0) { Stop-WithMessage 'Build failed.' }
New-Item -ItemType Directory -Force 'dist' | Out-Null
$apk = "dist\dngcamera-$version.apk"
Copy-Item 'app\build\outputs\apk\release\app-release.apk' $apk -Force
$notesFile = "dist\notes-$version.md"
[IO.File]::WriteAllText((Join-Path $root $notesFile), $notes, (New-Object Text.UTF8Encoding $false))

# Signature check: the certificate fingerprint must be the same for every version
$apksigner = Get-ChildItem "$env:LOCALAPPDATA\Android\Sdk\build-tools\*\apksigner.bat" -ErrorAction SilentlyContinue | Sort-Object FullName | Select-Object -Last 1
if ($apksigner) {
    # Java prints warnings to stderr, which would stop the script under ErrorActionPreference Stop
    $ErrorActionPreference = 'Continue'
    & $apksigner.FullName verify --print-certs $apk 2>$null | Select-String 'SHA-256'
    $ErrorActionPreference = 'Stop'
}
Write-Host ""
Write-Host "Done: $apk" -ForegroundColor Green
if ($BuildOnly) { exit 0 }

# 5. Publishing
if (-not (git remote)) { Stop-WithMessage 'The repository has no GitHub remote (git remote add origin ...). The APK is ready in dist\.' }
if (-not (Get-Command gh -ErrorAction SilentlyContinue)) { Stop-WithMessage 'GitHub CLI is missing (winget install GitHub.cli, then gh auth login). The APK is ready in dist\.' }
Write-Host ""
Write-Host "Release notes:" -ForegroundColor Cyan
Write-Host $notes
Write-Host ""
$answer = Read-Host "Publish $tag on GitHub? (y/n)"
if ($answer -ne 'y') { Write-Host 'Nothing was published.'; exit 0 }

git tag -a $tag -m "DNG Camera $version"
git push origin HEAD $tag
if ($LASTEXITCODE -ne 0) { Stop-WithMessage 'Push failed.' }
$releaseArgs = @($tag, $apk, '--title', $title, '--notes-file', $notesFile)
if ($isBeta) { $releaseArgs += '--prerelease' }
gh release create @releaseArgs
if ($LASTEXITCODE -ne 0) { Stop-WithMessage 'Creating the Release failed. The tag is already on GitHub; the Release can be finished on the website.' }
Write-Host "Published: $tag" -ForegroundColor Green
