<#
.SYNOPSIS
Install the WUD mobile host for the current Windows user.
.DESCRIPTION
Replace the host, register its logon task and check the local identity gate before configuring Tailscale Serve.
.EXAMPLE
.\InstallWudMobile.ps1
.NOTES
Name: InstallWudMobile.ps1
Component: WUD Mobile
Maintainer: HomeLab
Execution: Interactive PowerShell 7
Trigger: Manual deployment
Parameters: None
Dependencies: ScheduledTasks, Tailscale and the release host binary
Permissions: Write access to the WUD task folder and local profile, Tailscale Serve access
Inputs: Release executable and pre-provisioned mobile access key
Outputs: \HomeLab\Docker\WUD\StartMobileHost and tailnet HTTPS port 9445
Logging: PowerShell errors and Tailscale output
ExitCodes: Unhandled errors terminate the script
SideEffects: Restarts the host and configures a tailnet route
Recovery: Restore the previous binary and task, then verify the Serve route.
#>
#requires -Version 7
$ErrorActionPreference = 'Stop'
$dir = Join-Path $env:LOCALAPPDATA 'WUD\Mobile'
$taskPath = '\HomeLab\Docker\WUD\'
$name = 'StartMobileHost'
$user = [Security.Principal.WindowsIdentity]::GetCurrent().Name
$exe = Join-Path $dir 'wud-mobile-host.exe'
if (!(Test-Path "$dir\access-key.txt")) { throw 'Provision the private mobile key first' }
$prior = Get-ScheduledTask -TaskPath $taskPath -TaskName $name -ErrorAction SilentlyContinue
if ($prior) {
    if ($prior.Actions.Execute -ine $exe) { throw 'Task name in use' }
    Stop-ScheduledTask -InputObject $prior
    Start-Sleep 2
}
Copy-Item "$PSScriptRoot\target\release\wud-mobile-host.exe" -Destination $dir
$action = New-ScheduledTaskAction -Execute $exe -WorkingDirectory $dir
$trigger = New-ScheduledTaskTrigger -AtLogOn -User $user
$principal = New-ScheduledTaskPrincipal -UserId $user -LogonType Interactive -RunLevel Limited
$settings = New-ScheduledTaskSettingsSet -RestartCount 3 -RestartInterval (New-TimeSpan -Minutes 1) -ExecutionTimeLimit ([timespan]::Zero) -MultipleInstances IgnoreNew
Register-ScheduledTask -TaskPath $taskPath -TaskName $name -Principal $principal -Settings $settings -Action $action -Trigger $trigger -Force | Out-Null
Start-ScheduledTask -TaskPath $taskPath -TaskName $name
Start-Sleep 4
if ((Invoke-WebRequest http://127.0.0.1:28897/api/status -SkipHttpErrorCheck).StatusCode -ne 403) { throw 'Host identity gate failed' }
$routes = tailscale serve status
if ($LASTEXITCODE -or (($routes -match ':9445') -and ($routes -join ' ') -notmatch ':9445 \(tailnet only\)\s+\|-- / proxy http://127.0.0.1:28897')) { throw 'Check Serve routes' }
tailscale serve --bg --https=9445 http://127.0.0.1:28897
if ($LASTEXITCODE) { throw 'Serve failed' }
