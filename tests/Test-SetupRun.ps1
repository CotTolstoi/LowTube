$ErrorActionPreference = 'Stop'
# Runs the main block of Setup.ps1 offline: only functions that download or start components are replaced.
$root = Split-Path -Parent $PSScriptRoot
$sandbox = Join-Path ([IO.Path]::GetTempPath()) ('LowTube setup run ' + [Guid]::NewGuid().ToString('N'))
$shell = Join-Path $env:WINDIR 'System32\WindowsPowerShell\v1.0\powershell.exe'
$tokens = $errors = $null
$ast = [System.Management.Automation.Language.Parser]::ParseFile((Join-Path $root 'Setup.ps1'),[ref]$tokens,[ref]$errors)
if ($errors.Count) { throw ($errors -join '; ') }
$functions = @($ast.FindAll({param($node) $node -is [System.Management.Automation.Language.FunctionDefinitionAst]},$false))
$stubs = @{
    Latest = 'function Latest([string]$repo) { }'
    Asset = 'function Asset($release,[string]$pattern) { return $pattern }'
    Fetch = 'function Fetch($asset,[string]$destination) {
        Add-Content -LiteralPath (Join-Path $root "work.log") -Value "fetch $asset"
        [IO.File]::WriteAllText($destination,"fixture")
        $script:versions += [pscustomobject]@{ asset="$asset"; url="https://example.invalid/new"; sha256="new" }
    }'
    InstallExtractor = 'function InstallExtractor([string]$destination) {
        Add-Content -LiteralPath (Join-Path $root "work.log") -Value "extractor"
        [void][IO.Directory]::CreateDirectory($destination)
        [IO.File]::WriteAllText((Join-Path $destination "marker.txt"),"new yt-dlp")
    }'
    InstallNode22 = 'function InstallNode22 { }'
    Extract7z = 'function Extract7z([string]$archive,[string]$destination) {
        [void][IO.Directory]::CreateDirectory($destination)
        [IO.File]::WriteAllText((Join-Path $destination "mpv.exe"),"new mpv")
    }'
    CheckComponent = 'function CheckComponent([string]$exe,[string]$argument) { }'
}
$offline = '
function Get-Process { }
function Invoke-WebRequest { throw "The offline test reached the network." }
function Invoke-RestMethod { throw "The offline test reached the network." }
function Expand-Archive([string]$LiteralPath,[string]$DestinationPath) {
    [void][IO.Directory]::CreateDirectory("$DestinationPath\bin")
    foreach ($name in @("ffmpeg.exe","ffprobe.exe")) { [IO.File]::WriteAllText("$DestinationPath\bin\$name","new ffmpeg") }
}
'

function Assert([bool]$ok,[string]$message) {
    if (-not $ok) { throw "FAIL: $message`n$($script:last)" }
    Write-Host "PASS: $message"
}
function Write-Fixture([string]$path,[string]$text) {
    [void][IO.Directory]::CreateDirectory((Split-Path -Parent $path))
    [IO.File]::WriteAllText($path,$text)
}
function Read-Fixture([string]$path) { if ([IO.File]::Exists($path)) { return [IO.File]::ReadAllText($path) } }
# $changes replaces further functions; $null keeps the original one.
function New-Install([string]$name,[hashtable]$changes=@{},[string]$extra='') {
    $folder = Join-Path $sandbox $name
    $text = $ast.Extent.Text
    foreach ($function in @($functions | Sort-Object { $_.Extent.StartOffset } -Descending)) {
        $new = if ($changes.ContainsKey($function.Name)) { $changes[$function.Name] } else { $stubs[$function.Name] }
        if ($new) { $text = $text.Remove($function.Extent.StartOffset,$function.Extent.Text.Length).Insert($function.Extent.StartOffset,$new) }
    }
    # The loader check must not depend on the PC that runs this test.
    $system = '[Environment]::GetFolderPath([Environment+SpecialFolder]::System)'
    if (-not $text.Contains($system)) { throw 'Setup no longer looks for the system Vulkan loader as expected.' }
    $text = $text.Replace($system,'(Join-Path $root "system")')
    $first = $text.IndexOf('function ')
    $text = $text.Insert($first,$offline + $extra + "`r`n")
    [void][IO.Directory]::CreateDirectory((Join-Path $folder 'system'))
    [IO.File]::WriteAllText((Join-Path $folder 'Setup.ps1'),$text,(New-Object Text.UTF8Encoding $true))
    Copy-Item -LiteralPath $x64 -Destination (Join-Path $folder 'system\vulkan-1.dll')
    Write-Fixture (Join-Path $folder 'LowTube.exe') 'packaged client'
    return $folder
}
function Run-Setup([string]$folder,[string]$arguments='') {
    $info = New-Object Diagnostics.ProcessStartInfo $shell,('-NoProfile -NonInteractive -ExecutionPolicy Bypass -File "' + (Join-Path $folder 'Setup.ps1') + '" ' + $arguments)
    $info.WorkingDirectory = $folder
    $info.UseShellExecute = $false
    $info.CreateNoWindow = $true
    $info.RedirectStandardOutput = $true
    $info.RedirectStandardError = $true
    $info.RedirectStandardInput = $true
    $proc = [Diagnostics.Process]::Start($info)
    try {
        $proc.StandardInput.Close()
        $out = $proc.StandardOutput.ReadToEndAsync()
        $err = $proc.StandardError.ReadToEndAsync()
        if (-not $proc.WaitForExit(60000)) { $proc.Kill(); throw 'Setup run fixture timed out.' }
        if (-not [Threading.Tasks.Task]::WaitAll(@($out,$err),3000)) { throw 'Setup run streams stayed open.' }
        $script:last = 'Exit ' + $proc.ExitCode + ': ' + $out.Result + $err.Result
        return @{ code=$proc.ExitCode; text=$out.Result+$err.Result; work=(Read-Fixture (Join-Path $folder 'work.log')) }
    } finally { $proc.Dispose() }
}

try {
    [void][IO.Directory]::CreateDirectory($sandbox)
    $x64 = Join-Path $env:WINDIR 'System32\PING.EXE'

    $app = New-Install 'success'
    $run = Run-Setup $app
    Assert ($run.code -eq 0 -and $run.text -match 'Ready\. Start LowTube\.exe' -and (Read-Fixture "$app\tools\mpv\mpv.exe") -eq 'new mpv' -and
        (Read-Fixture "$app\tools\yt-dlp\marker.txt") -eq 'new yt-dlp') 'setup run installs all components and exits with 0'
    $run = Run-Setup $app '-YtDlpOnly'
    Assert ($run.code -eq 0 -and (Read-Fixture "$app\tools\mpv\mpv.exe") -eq 'new mpv') 'setup run updates only yt-dlp and exits with 0'

    $app = New-Install 'success [1.3.2]'
    foreach ($pass in 'first','second') {
        $run = Run-Setup $app
        Assert ($run.code -eq 0 -and (Read-Fixture "$app\tools\mpv\mpv.exe") -eq 'new mpv' -and (Read-Fixture "$app\tools\yt-dlp\marker.txt") -eq 'new yt-dlp') "setup run works in a folder with square brackets, $pass run"
    }

    $app = New-Install 'running' @{} 'function Get-Process {
        [pscustomobject]@{ Id=4242; Path="D:\Another copy\LowTube.exe" }
        [pscustomobject]@{ Id=4343; Path=$null }
    }'
    Write-Fixture "$app\tools\yt-dlp\marker.txt" 'current yt-dlp'
    Write-Fixture "$app\tools\yt-dlp.new\marker.txt" 'abandoned yt-dlp'
    $run = Run-Setup $app '-StageYtDlp'
    Assert ($run.code -eq 0 -and (Read-Fixture "$app\tools\yt-dlp\marker.txt") -eq 'current yt-dlp' -and (Read-Fixture "$app\tools\yt-dlp.new\marker.txt") -eq 'new yt-dlp' -and
        -not (Test-Path "$app\tools\mpv") -and @(Get-ChildItem $app -Force -Filter '.setup-*').Count -eq 0) 'setup run prepares a new yt-dlp beside the current one while LowTube runs'
    [IO.File]::Delete("$app\work.log")
    $run = Run-Setup $app
    Assert ($run.code -eq 1 -and -not $run.work -and $run.text -match 'Close LowTube before' -and $run.text.Contains('D:\Another copy\LowTube.exe') -and
        $run.text -match 'process 4343') 'setup run names every LowTube copy that blocks it'

    $app = New-Install 'no source'
    $run = Run-Setup $app '-Rebuild'
    Assert ($run.code -eq 1 -and -not $run.work -and $run.text -match '-Rebuild needs' -and $run.text -notmatch 'LowTube\.exe is missing') 'setup run rejects -Rebuild without Build.ps1 before any download'
    $run = Run-Setup $app
    Assert ($run.code -eq 0 -and $run.text -match 'Keeping the packaged LowTube\.exe' -and $run.text -notmatch '-Rebuild') 'setup run hides the -Rebuild hint without Build.ps1'
    [IO.File]::Delete("$app\LowTube.exe")
    [IO.File]::Delete("$app\work.log")
    $run = Run-Setup $app
    Assert ($run.code -eq 1 -and -not $run.work -and $run.text -match 'LowTube\.exe is missing and Build\.ps1 is not present') 'setup run reports a missing LowTube.exe before any download'
    $run = Run-Setup $app '-YtDlpOnly -Rebuild'
    Assert ($run.code -eq 0) 'setup run updates yt-dlp without LowTube.exe and Build.ps1'
    Write-Fixture "$app\LowTube.exe" 'packaged client'
    Write-Fixture "$app\Build.ps1" '[IO.File]::WriteAllText("$PSScriptRoot\LowTube.exe","built client")'
    $run = Run-Setup $app
    Assert ($run.code -eq 0 -and $run.text -match 'Pass -Rebuild' -and (Read-Fixture "$app\LowTube.exe") -eq 'packaged client') 'setup run shows the -Rebuild hint in a source copy'
    $run = Run-Setup $app '-Rebuild'
    Assert ($run.code -eq 0 -and (Read-Fixture "$app\LowTube.exe") -eq 'built client') 'setup run rebuilds LowTube.exe in a source copy'

    $app = New-Install 'cancelled' @{ InstallExtractor='function InstallExtractor([string]$destination) {
        [IO.File]::WriteAllText((Join-Path $root "waiting.txt"),"")
        Start-Sleep -Seconds 60
    }' }
    # Ctrl+C reaches every process of a console, so Setup and its sender get a hidden console of their own.
    Write-Fixture "$sandbox\cancel.ps1" @'
param([string]$app)
Add-Type -Namespace LowTubeTest -Name Ctrl -MemberDefinition '[DllImport("kernel32.dll")] public static extern bool SetConsoleCtrlHandler(IntPtr handler,bool add);
[DllImport("kernel32.dll")] public static extern bool GenerateConsoleCtrlEvent(uint type,uint group);'
[void][LowTubeTest.Ctrl]::SetConsoleCtrlHandler([IntPtr]::Zero,$false)
$info = New-Object Diagnostics.ProcessStartInfo "$PSHOME\powershell.exe",('-NoProfile -ExecutionPolicy Bypass -File "' + $app + '\Setup.ps1" -YtDlpOnly')
$info.UseShellExecute = $false
$setup = [Diagnostics.Process]::Start($info)
try {
    for ($i = 0; $i -lt 300 -and -not $setup.HasExited -and -not [IO.File]::Exists("$app\waiting.txt"); $i++) { Start-Sleep -Milliseconds 100 }
    Start-Sleep -Milliseconds 300
    [void][LowTubeTest.Ctrl]::SetConsoleCtrlHandler([IntPtr]::Zero,$true)
    [void][LowTubeTest.Ctrl]::GenerateConsoleCtrlEvent(0,0)
    $code = if ($setup.WaitForExit(20000)) { $setup.ExitCode } else { 'timeout' }
    [IO.File]::WriteAllText("$app\exit.txt","$code")
} finally { if (-not $setup.HasExited) { $setup.Kill() } }
'@
    $info = New-Object Diagnostics.ProcessStartInfo $shell,"-NoProfile -ExecutionPolicy Bypass -File `"$sandbox\cancel.ps1`" `"$app`""
    $info.UseShellExecute = $true
    $info.WindowStyle = 'Hidden'
    $sender = [Diagnostics.Process]::Start($info)
    try { if (-not $sender.WaitForExit(90000)) { $sender.Kill(); throw 'Ctrl+C fixture timed out.' } } finally { $sender.Dispose() }
    $last = 'Exit ' + (Read-Fixture "$app\exit.txt")
    Assert ([IO.File]::Exists("$app\waiting.txt") -and (Read-Fixture "$app\exit.txt") -eq '1') 'setup run stopped by Ctrl+C does not report success'
    Assert (-not @(Get-ChildItem -LiteralPath $app -Force | Where-Object { $_.Name -like '.setup*' -or $_.Name -eq 'tools' })) 'setup run stopped by Ctrl+C removes its stage and lock'

    $id = @('0','1','2','3','4' | ForEach-Object { $_ * 32 })
    $failing = 'function CheckComponent([string]$exe,[string]$argument) { throw "component fixture failed" }'
    $app = New-Install 'leftovers'
    Write-Fixture "$app\tools\mpv\mpv.exe" 'old mpv'
    Write-Fixture "$app\.setup-$($id[0])\mpv.7z" 'killed stage'
    Write-Fixture "$app\.setup-notes\mine.txt" 'user file'
    Write-Fixture "$app\download-cache\$($id[0])$($id[1])-mpv.7z.part" 'killed download'
    Write-Fixture "$app\download-cache\$($id[0])$($id[1])-mpv.7z" 'cached download'
    Write-Fixture "$app\download-cache\mpv.7z.part" 'user download'
    Write-Fixture "$app\tools.previous-$($id[2])\mpv\mpv.exe" 'older mpv'
    Write-Fixture "$app\tools.previous-mine\mpv.exe" 'user copy'
    Write-Fixture "$app\tools\yt-dlp.previous-$($id[3])\marker.txt" 'older yt-dlp'
    $run = Run-Setup $app '-YtDlpOnly'
    Assert ($run.code -eq 0 -and -not (Test-Path "$app\.setup-$($id[0])") -and -not (Test-Path "$app\download-cache\$($id[0])$($id[1])-mpv.7z.part")) 'setup run removes the stage and partial download of a killed run'
    Assert (-not (Test-Path "$app\tools\yt-dlp.previous-$($id[3])")) 'setup run removes an old yt-dlp backup after a yt-dlp update'
    Assert ((Read-Fixture "$app\tools.previous-$($id[2])\mpv\mpv.exe") -eq 'older mpv' -and (Read-Fixture "$app\tools\mpv\mpv.exe") -eq 'old mpv') 'setup run keeps an old tools backup after a yt-dlp update'
    $app2 = New-Install 'failed update' @{ CheckComponent=$failing }
    Write-Fixture "$app2\tools\mpv\mpv.exe" 'old mpv'
    Write-Fixture "$app2\tools.previous-$($id[2])\mpv\mpv.exe" 'older mpv'
    $run = Run-Setup $app2
    Assert ($run.code -eq 1 -and (Read-Fixture "$app2\tools.previous-$($id[2])\mpv\mpv.exe") -eq 'older mpv' -and (Read-Fixture "$app2\tools\mpv\mpv.exe") -eq 'old mpv') 'setup run keeps an old tools backup when the update fails'
    $run = Run-Setup $app
    Assert ($run.code -eq 0 -and -not (Test-Path "$app\tools.previous-$($id[2])") -and (Read-Fixture "$app\tools\mpv\mpv.exe") -eq 'new mpv') 'setup run removes an old tools backup after a full update'
    Assert ((Read-Fixture "$app\.setup-notes\mine.txt") -and (Read-Fixture "$app\tools.previous-mine\mpv.exe") -and (Read-Fixture "$app\download-cache\mpv.7z.part") -and
        (Read-Fixture "$app\download-cache\$($id[0])$($id[1])-mpv.7z")) 'setup run never removes files that it did not name itself'

    $app = New-Install 'killed swap'
    Write-Fixture "$app\tools.previous-$($id[2])\mpv\mpv.exe" 'only mpv'
    $run = Run-Setup $app '-YtDlpOnly'
    Assert ($run.code -eq 0 -and (Read-Fixture "$app\tools\mpv\mpv.exe") -eq 'only mpv' -and (Read-Fixture "$app\tools\yt-dlp\marker.txt") -eq 'new yt-dlp' -and
        -not (Test-Path "$app\tools.previous-$($id[2])")) 'setup run restores the only copy of the tools after a killed swap'
    $app = New-Install 'two backups'
    foreach ($n in 2,3) { Write-Fixture "$app\tools.previous-$($id[$n])\mpv\mpv.exe" "mpv $n" }
    $run = Run-Setup $app '-YtDlpOnly'
    Assert ($run.code -eq 0 -and (Read-Fixture "$app\tools.previous-$($id[2])\mpv\mpv.exe") -eq 'mpv 2' -and (Read-Fixture "$app\tools.previous-$($id[3])\mpv\mpv.exe") -eq 'mpv 3' -and
        -not (Test-Path "$app\tools\mpv")) 'setup run does not guess between two tools backups and keeps both'

    $app = New-Install 'locked leftovers'
    Write-Fixture "$app\tools\mpv\mpv.exe" 'old mpv'
    $locked = @("$app\.setup-$($id[0])","$app\tools.previous-$($id[2])")
    $holds = @()
    try {
        foreach ($folder in $locked) {
            Write-Fixture "$folder\busy.dll" 'busy'
            $holds += [IO.File]::Open("$folder\busy.dll",'Open','Read','Read')
        }
        $run = Run-Setup $app
        Assert ($run.code -eq 0 -and (Read-Fixture "$app\tools\mpv\mpv.exe") -eq 'new mpv' -and $run.text.Contains("Could not delete $($locked[0])") -and $run.text.Contains("Could not delete $($locked[1])")) 'setup run only warns about leftovers that are in use'
    } finally { $holds | ForEach-Object { $_.Dispose() } }

    $app = New-Install 'portable' @{ PrepareVulkan=$null }
    [void][IO.Directory]::CreateDirectory("$app\tools\mpv\vulkan-runtime-docs")
    # Trailing bytes tell the bundled loader from the system one.
    [IO.File]::WriteAllBytes("$app\tools\mpv\vulkan-1.dll",[byte[]]([IO.File]::ReadAllBytes($x64) + 1,2,3))
    $loader = (Get-FileHash -LiteralPath "$app\tools\mpv\vulkan-1.dll").Hash
    Write-Fixture "$app\tools\mpv\vulkan-runtime-docs\LICENSE.txt" 'loader license'
    Write-Fixture "$app\tools\versions.json" '[{"asset":"old mpv","url":"https://example.invalid/old","sha256":"old"},{"asset":"VulkanRT-X64-1.4.363.0-Components.zip","url":"https://example.invalid/vulkan","sha256":"pinned"}]'
    foreach ($pass in 'first','second') {
        $run = Run-Setup $app
        $mpv = "$app\tools\mpv"
        Assert ($run.code -eq 0 -and (Read-Fixture "$mpv\mpv.exe") -eq 'new mpv' -and (Test-Path "$mpv\vulkan-1.dll") -and (Get-FileHash -LiteralPath "$mpv\vulkan-1.dll").Hash -eq $loader -and
            (Read-Fixture "$mpv\vulkan-runtime-docs\LICENSE.txt") -eq 'loader license') "setup run keeps the bundled Vulkan loader and its license, $pass update"
        $recorded = Read-Fixture "$app\tools\versions.json" | ConvertFrom-Json
        $vulkan = @($recorded | Where-Object { $_.asset -eq 'VulkanRT-X64-1.4.363.0-Components.zip' })
        Assert ($vulkan.Count -eq 1 -and $vulkan[0].sha256 -eq 'pinned' -and -not @($recorded | Where-Object { $_.asset -eq 'old mpv' })) "setup run keeps only the Vulkan entry of versions.json, $pass update"
    }
    Assert ($run.work -notmatch 'vulkan|Hashtable') 'setup run downloads no Vulkan runtime when Windows has one'
    foreach ($bad in 'x86','damaged') {
        $bytes = [IO.File]::ReadAllBytes($x64)
        $offset = [BitConverter]::ToUInt32($bytes,0x3C)
        if ($bad -eq 'x86') { $bytes[$offset+4] = 0x4C; $bytes[$offset+5] = 0x01 } else { $bytes = [byte[]](1,2,3) }
        [IO.File]::WriteAllBytes("$app\tools\mpv\vulkan-1.dll",$bytes)
        $run = Run-Setup $app
        Assert ($run.code -eq 0 -and -not (Test-Path "$app\tools\mpv\vulkan-1.dll") -and (Read-Fixture "$app\tools\versions.json") -notmatch 'VulkanRT') "setup run does not carry over a loader that is $bad"
        Write-Fixture "$app\tools\versions.json" '[{"asset":"VulkanRT-X64-1.4.363.0-Components.zip"}]'
    }

    # A real HttpWebResponse cannot be built offline; this stand-in offers the members that Setup reads.
    $response = '
Add-Type -TypeDefinition "public class FakeResponse : System.Net.WebResponse {
    public System.Net.WebHeaderCollection List = new System.Net.WebHeaderCollection();
    public override System.Net.WebHeaderCollection Headers { get { return List; } }
    public System.Net.HttpStatusCode StatusCode { get; set; }
}"
function Fail([int]$status,[hashtable]$list,[string]$message) {
    $answer = $null
    if ($status) { $answer = New-Object FakeResponse; $answer.StatusCode = [Enum]::ToObject([Net.HttpStatusCode],$status); foreach ($key in $list.Keys) { $answer.List[$key] = $list[$key] } }
    $record = New-Object Management.Automation.ErrorRecord ([Net.WebException]::new($message,$null,"ProtocolError",$answer)),"Web","InvalidOperation",$null
    $record.ErrorDetails = "API rate limit exceeded for 203.0.113.77."
    throw $record
}
'
    $reset = [DateTimeOffset]::UtcNow.AddMinutes(37)
    $limited = 'Fail {0} @{{ "X-RateLimit-Remaining"="0"; "X-RateLimit-Reset"="' + $reset.ToUnixTimeSeconds() + '" }} "The remote server returned an error: ({0})."'
    $pypi = 'function InstallExtractor([string]$destination) { WheelMetadata "yt-dlp" "" }'
    $cases = @(
        @{ name='GitHub 403'; change=@{Latest=$null}; service='GitHub'; fail=($limited -f 403); expect=('limit.*' + $reset.LocalDateTime.ToString('HH:mm',[Globalization.CultureInfo]::InvariantCulture)) },
        @{ name='GitHub 429'; change=@{Latest=$null}; service='GitHub'; fail=($limited -f 429); expect=('limit.*' + $reset.LocalDateTime.ToString('HH:mm',[Globalization.CultureInfo]::InvariantCulture)) },
        @{ name='GitHub limit without reset time'; change=@{Latest=$null}; service='GitHub'; fail='Fail 403 @{ "X-RateLimit-Remaining"="0" } "Forbidden"'; expect='limit.*hour' },
        @{ name='GitHub offline'; change=@{Latest=$null}; service='GitHub'; fail='Fail 0 @{} "Unable to connect to the remote server"'; expect='Unable to connect.*proxy' },
        @{ name='GitHub 403 from a proxy'; change=@{Latest=$null}; service='GitHub'; fail='Fail 403 @{ "X-RateLimit-Remaining"="12" } "Forbidden by filter"'; expect='Forbidden by filter.*proxy' },
        @{ name='PyPI offline'; change=@{InstallExtractor=$pypi}; service='PyPI'; fail='Fail 0 @{} "Unable to connect to the remote server"'; expect='Unable to connect.*proxy' }
    )
    foreach ($case in $cases) {
        $app = New-Install $case.name $case.change ($response + 'function Invoke-RestMethod { ' + $case.fail + ' }')
        Write-Fixture "$app\tools\mpv\mpv.exe" 'old mpv'
        $run = Run-Setup $app
        $shown = $run.text -replace '\s+',' '
        Assert ($run.code -eq 1 -and $shown.Contains($case.service) -and $shown -match $case.expect -and ($case.expect -like 'limit*') -eq ($shown -match 'limit') -and
            $shown -match 'components are unchanged' -and (Read-Fixture "$app\tools\mpv\mpv.exe") -eq 'old mpv') "setup run explains a metadata failure: $($case.name)"
        Assert (($run.text + (Read-Fixture "$app\setup-diagnostics.txt")) -notmatch '203\.0\.113\.77') "setup run hides the public IP address: $($case.name)"
    }
} finally {
    $tempParent = [IO.Path]::GetTempPath().TrimEnd('\')
    if ((Split-Path -Parent ([IO.Path]::GetFullPath($sandbox))) -eq $tempParent -and [IO.Directory]::Exists($sandbox)) {
        [IO.Directory]::Delete($sandbox,$true)
    }
}
