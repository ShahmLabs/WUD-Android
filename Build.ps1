$ErrorActionPreference = 'Stop'
$env:ANDROID_HOME = "$env:LOCALAPPDATA\AWAC-Android-Dev\sdk"
$dir = "$env:LOCALAPPDATA\WUD\Mobile"
$secret = Get-Content "$dir\signing.dpapi" | ConvertTo-SecureString
$env:WUD_SIGN_PASSWORD = [Net.NetworkCredential]::new('', $secret).Password
Push-Location $PSScriptRoot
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
