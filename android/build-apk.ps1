[CmdletBinding()]
param(
    [ValidateSet('debug', 'release', 'all')]
    [string]$BuildType = 'all'
)

$ErrorActionPreference = 'Stop'
$scriptDir = Split-Path -Parent $MyInvocation.MyCommand.Path

# 1. Resolve Android SDK
$sdkCandidates = @(
    $env:ANDROID_HOME,
    $env:ANDROID_SDK_ROOT,
    (Join-Path $env:LOCALAPPDATA 'Android\Sdk'),
    (Join-Path $env:LOCALAPPDATA 'Android\sdk')
)
$resolvedSdk = $null
foreach ($candidate in $sdkCandidates) {
    if ($candidate -and (Test-Path $candidate)) {
        $resolvedSdk = $candidate
        break
    }
}
if (-not $resolvedSdk) {
    throw "Android SDK directory could not be located. Set ANDROID_HOME or install Android SDK."
}
$localProperties = Join-Path $scriptDir 'local.properties'
Set-Content -Path $localProperties -Value "sdk.dir=$($resolvedSdk -replace '\\','/')" -Encoding ascii
Write-Host "Configured Android SDK: $resolvedSdk"

# 2. Resolve Java Runtime
$javaCandidates = @(
    $env:JAVA_HOME,
    (Join-Path $env:ProgramFiles 'Java\jdk-21.0.11'),
    (Join-Path $env:ProgramFiles 'Android\Android Studio\jbr')
)
$resolvedJava = $null
foreach ($candidate in $javaCandidates) {
    if ($candidate -and (Test-Path (Join-Path $candidate 'bin\java.exe'))) {
        $resolvedJava = $candidate
        break
    }
}
if ($resolvedJava) {
    $env:JAVA_HOME = $resolvedJava
    $env:Path = "$resolvedJava\bin;$env:Path"
    Write-Host "Configured Java Runtime: $resolvedJava"
}

# 3. Build requested APK(s) and bundle
Push-Location $scriptDir
try {
    if ($BuildType -eq 'debug' -or $BuildType -eq 'all') {
        Write-Host "Building Debug APK..."
        .\gradlew.bat --no-daemon :app:assembleDebug
        if ($LASTEXITCODE -ne 0) { throw "Debug APK build failed with code $LASTEXITCODE" }
    }
    if ($BuildType -eq 'release' -or $BuildType -eq 'all') {
        Write-Host "Building Release APK and App Bundle..."
        .\gradlew.bat --no-daemon :app:assembleRelease :app:bundleRelease
        if ($LASTEXITCODE -ne 0) { throw "Release build failed with code $LASTEXITCODE" }
    }
} finally {
    Pop-Location
}

# 4. Display generated outputs
$debugApk = Join-Path $scriptDir 'app\build\outputs\apk\debug\app-debug.apk'
$releaseApk = Join-Path $scriptDir 'app\build\outputs\apk\release\app-release.apk'
$releaseAab = Join-Path $scriptDir 'app\build\outputs\bundle\release\app-release.aab'

Write-Host "========================================"
Write-Host "Build Completed Successfully!"
if (Test-Path $debugApk) {
    Write-Host "Debug APK:   $debugApk ($([math]::Round((Get-Item $debugApk).Length / 1MB, 2)) MB)"
}
if (Test-Path $releaseApk) {
    Write-Host "Release APK: $releaseApk ($([math]::Round((Get-Item $releaseApk).Length / 1MB, 2)) MB)"
}
if (Test-Path $releaseAab) {
    Write-Host "Release AAB: $releaseAab ($([math]::Round((Get-Item $releaseAab).Length / 1MB, 2)) MB)"
}
Write-Host "========================================"
