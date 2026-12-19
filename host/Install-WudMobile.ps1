#requires -Version 7
$ErrorActionPreference = 'Stop'
$dir = Join-Path $env:LOCALAPPDATA 'WUD\Mobile'
$name = 'Custom - WUD - Mobile Host'
$user = [Security.Principal.WindowsIdentity]::GetCurrent().Name
$exe = Join-Path $dir 'wud-mobile-host.exe'
if (!(Test-Path "$dir\access-key.txt")) { throw 'Provision the private mobile key first' }
$prior = Get-ScheduledTask -TaskName $name -ErrorAction SilentlyContinue
if ($prior) {
    if ($prior.Actions.Execute -ine $exe) { throw 'Task name in use' }
    Stop-ScheduledTask -InputObject $prior
    Start-Sleep 2
}
Copy-Item "$PSScriptRoot\target\release\wud-mobile-host.exe","$PSScriptRoot\dashboard.html" -Destination $dir
$action = New-ScheduledTaskAction -Execute $exe -WorkingDirectory $dir
$trigger = New-ScheduledTaskTrigger -AtLogOn -User $user
$principal = New-ScheduledTaskPrincipal -UserId $user -LogonType Interactive -RunLevel Limited
$settings = New-ScheduledTaskSettingsSet -RestartCount 3 -RestartInterval (New-TimeSpan -Minutes 1) -ExecutionTimeLimit ([timespan]::Zero) -MultipleInstances IgnoreNew
Register-ScheduledTask -TaskName $name -Principal $principal -Settings $settings -Action $action -Trigger $trigger -Force | Out-Null
Start-ScheduledTask -TaskName $name
Start-Sleep 4
if ((Invoke-WebRequest http://127.0.0.1:28897/api/status -SkipHttpErrorCheck).StatusCode -ne 403) { throw 'Host identity gate failed' }
$routes = tailscale serve status
if ($LASTEXITCODE -or (($routes -match ':9445') -and ($routes -join ' ') -notmatch ':9445 \(tailnet only\)\s+\|-- / proxy http://127.0.0.1:28897')) { throw 'Check Serve routes' }
tailscale serve --bg --https=9445 http://127.0.0.1:28897
if ($LASTEXITCODE) { throw 'Serve failed' }
