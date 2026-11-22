[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)]
    [ValidatePattern('^[A-Za-z0-9._:-]{1,128}$')]
    [string]$Serial,

    [string]$LowTubeExecutable = [IO.Path]::GetFullPath(
        (Join-Path $PSScriptRoot '..\..\..\LowTube\LowTube.exe')
    ),

    [switch]$TransferConfirmed
)

$ErrorActionPreference = 'Stop'
$remoteTemporaryPath = $null
$privateRelativePath = 'files/LowTube-session-import.cookies.txt'

if (-not $TransferConfirmed) {
    throw 'Session transfer not started. Rerun with -TransferConfirmed after reviewing that a temporary sign-in file will be placed in LowTube internal private storage on Android.'
}
if (-not (Test-Path -LiteralPath $LowTubeExecutable -PathType Leaf)) {
    throw 'The Windows LowTube executable was not found. Pass its path with -LowTubeExecutable.'
}

$adb = (Get-Command adb.exe -ErrorAction Stop).Source
$deviceState = (& $adb -s $Serial get-state 2>$null | Out-String).Trim()
if ($LASTEXITCODE -ne 0 -or $deviceState -ne 'device') {
    throw 'The requested Android device is not connected and authorized for ADB.'
}
$packagePath = (& $adb -s $Serial shell pm path com.lowtube.android 2>$null | Out-String).Trim()
if ($LASTEXITCODE -ne 0 -or -not $packagePath.StartsWith('package:')) {
    throw 'Install and open LowTube on the selected device before transferring its session.'
}
$runAsCheck = (& $adb -s $Serial shell run-as com.lowtube.android id 2>&1 | Out-String).Trim()
if ($LASTEXITCODE -ne 0 -or -not $runAsCheck.StartsWith('uid=')) {
    throw 'The installed LowTube build does not allow private app transfer. Install the debuggable LowTube APK and try again.'
}

$cookies = $null
$bytes = $null
$tempPath = $null
try {
    $assembly = [Reflection.Assembly]::LoadFrom([IO.Path]::GetFullPath($LowTubeExecutable))
    $sessionType = $assembly.GetType('LowTube.SavedSession', $false)
    if ($null -eq $sessionType) { throw 'Saved YouTube session support was not found in Windows LowTube.' }
    $reader = $sessionType.GetMethod('ReadCookies', [Reflection.BindingFlags]'Static,NonPublic')
    $validator = $sessionType.GetMethod('HasSignInCookies', [Reflection.BindingFlags]'Static,Public')
    if ($null -eq $reader -or $null -eq $validator) { throw 'Saved YouTube session support was incomplete.' }

    try { $cookies = [string]$reader.Invoke($null, @()) }
    catch { throw 'Windows LowTube could not open its saved session for the current Windows user.' }
    if (-not [bool]$validator.Invoke($null, [object[]]@($cookies))) {
        throw 'Windows LowTube has no unexpired YouTube sign-in cookies to transfer.'
    }

    # Keep the temporary host file private and remove it immediately after adb push.
    $bytes = [Text.Encoding]::UTF8.GetBytes($cookies)
    $cookies = $null
    $tempPath = Join-Path $env:TEMP ("LowTube-session-" + [Guid]::NewGuid().ToString('N') + '.cookies.txt')
    $emptyFile = [IO.File]::Open($tempPath, [IO.FileMode]::CreateNew, [IO.FileAccess]::Write, [IO.FileShare]::None)
    $emptyFile.Dispose()
    $acl = New-Object Security.AccessControl.FileSecurity
    $acl.SetAccessRuleProtection($true, $false)
    $userSid = [Security.Principal.WindowsIdentity]::GetCurrent().User
    $acl.AddAccessRule((New-Object Security.AccessControl.FileSystemAccessRule(
        $userSid,
        [Security.AccessControl.FileSystemRights]::FullControl,
        [Security.AccessControl.AccessControlType]::Allow
    )))
    Set-Acl -LiteralPath $tempPath -AclObject $acl
    [IO.File]::WriteAllBytes($tempPath, $bytes)
    $remoteTemporaryPath = '/data/local/tmp/LowTube-session-' + [Guid]::NewGuid().ToString('N') + '.cookies.txt'
    & $adb -s $Serial push $tempPath $remoteTemporaryPath
    if ($LASTEXITCODE -ne 0) {
        throw 'ADB could not stage the temporary session file on Android.'
    }
    $copyResult = (& $adb -s $Serial shell run-as com.lowtube.android sh -c "umask 077; cat $remoteTemporaryPath > $privateRelativePath" 2>&1 | Out-String).Trim()
    if ($LASTEXITCODE -ne 0) { throw 'LowTube could not move the session into its private app storage.' }

    Write-Output 'Session transferred into LowTube private app storage. In LowTube, open Profile > Import YouTube session; after verification the app deletes the transfer file.'
}
finally {
    if ($remoteTemporaryPath) {
        & $adb -s $Serial shell rm -f $remoteTemporaryPath 2>$null | Out-Null
    }
    if ($null -ne $bytes) { [Array]::Clear($bytes, 0, $bytes.Length) }
    if ($tempPath -and (Test-Path -LiteralPath $tempPath)) {
        try {
            $remainingBytes = (Get-Item -LiteralPath $tempPath).Length
            if ($remainingBytes -gt 0 -and $remainingBytes -le 8MB) {
                [IO.File]::WriteAllBytes($tempPath, (New-Object byte[] $remainingBytes))
            }
        } catch { }
        Remove-Item -LiteralPath $tempPath -Force -ErrorAction SilentlyContinue
    }
    $cookies = $null
    $assembly = $null
    [GC]::Collect()
}
