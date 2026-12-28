<#
.SYNOPSIS
Build and verify the WUD Android release.
.DESCRIPTION
Run Gradle offline, lint the release and verify its signature before copying the APK.
.EXAMPLE
.\scripts\Build.ps1
.NOTES
Name: Build.ps1
Component: WUD Mobile
Maintainer: HomeLab
Execution: Windows PowerShell session
Trigger: Manual release build
Parameters: None
Dependencies: Android SDK, Gradle wrapper, cached dependencies and apksigner
Permissions: Signing user with access to the protected signing file
Inputs: Android source and signing.dpapi
Outputs: WUD.apk on the desktop
Logging: Gradle and signature verification output
ExitCodes: Build or verification failure terminates the script
SideEffects: Replaces the desktop APK after verification
Recovery: Correct the build error and rerun. Retain the previous signed APK for rollback.
#>
$ErrorActionPreference = 'Stop'
$env:ANDROID_HOME = "$env:LOCALAPPDATA\AWAC-Android-Dev\sdk"
$dir = "$env:LOCALAPPDATA\WUD\Mobile"
$secret = Get-Content "$dir\signing.dpapi" | ConvertTo-SecureString
$env:WUD_SIGN_PASSWORD = [Net.NetworkCredential]::new('', $secret).Password
Push-Location (Split-Path -Parent $PSScriptRoot)
try {
    & .\gradlew.bat --offline :app:assembleRelease :app:lintRelease
    if ($LASTEXITCODE) { throw 'Android verification failed' }
    $apk = 'app\build\outputs\apk\release\app-release.apk'
    & "$env:ANDROID_HOME\build-tools\35.0.0\apksigner.bat" verify --verbose $apk
    if ($LASTEXITCODE) { throw 'Invalid APK signature' }
    Copy-Item $apk (Join-Path ([Environment]::GetFolderPath('Desktop')) 'WUD.apk')
} finally {
    Remove-Item Env:WUD_SIGN_PASSWORD
    Pop-Location
}
