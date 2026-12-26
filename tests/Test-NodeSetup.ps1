$ErrorActionPreference='Stop'
$tokens=$null;$errors=$null
$ast=[System.Management.Automation.Language.Parser]::ParseFile((Join-Path $PSScriptRoot '../Setup.ps1'),[ref]$tokens,[ref]$errors)
if($errors.Count){throw ($errors | Out-String)}
foreach($name in @('InstallNode22','FindOne','Fetch')) {
 $fn=$ast.FindAll({param($n) $n -is [System.Management.Automation.Language.FunctionDefinitionAst]},$false) | Where-Object Name -eq $name
 . ([scriptblock]::Create($fn.Extent.Text))
}
$stage=Join-Path ([IO.Path]::GetTempPath()) ('lowtube-node-test-'+[guid]::NewGuid().ToString('N'))
$toolStage=Join-Path $stage 'tools';$cache=Join-Path $stage 'cache';$versions=@();$windir=$env:WINDIR
try {
 $fixture=Join-Path $stage 'fixture/node-v22.23.3-win-x64';New-Item -ItemType Directory -Force $fixture | Out-Null
 [IO.File]::WriteAllText((Join-Path $fixture 'node.exe'),'fake test executable - not run')
 [IO.File]::WriteAllText((Join-Path $fixture 'LICENSE'),'fixture license')
 $zip=Join-Path $stage 'fixture.zip';Compress-Archive -Path $fixture -DestinationPath $zip
 # The official ZIP carries npm paths of up to 130 characters that must never reach the disk.
 Add-Type -AssemblyName System.IO.Compression,System.IO.Compression.FileSystem
 $edit=[IO.Compression.ZipFile]::Open($zip,[IO.Compression.ZipArchiveMode]::Update)
 try {
  $npm=('node-v22.23.3-win-x64/node_modules/npm/node_modules/').PadRight(120,'x')
  foreach($extra in @("$npm/index.js","$npm/LICENSE",'node-v22.23.3-win-x64/CHANGELOG.md')) {[void]$edit.CreateEntry($extra)}
 } finally {$edit.Dispose()}
 New-Item -ItemType Directory -Force (Join-Path $toolStage 'js/node22') | Out-Null
 [IO.File]::WriteAllText((Join-Path $toolStage 'js/node22/node.exe'),'previous version')
 # Setup copies the installed runtime here with its attributes, e.g. from a restored backup.
 Set-ItemProperty -LiteralPath (Join-Path $toolStage 'js/node22/node.exe') -Name IsReadOnly -Value $true
 $checksum=(Get-FileHash $zip -Algorithm SHA256).Hash.ToLowerInvariant()
 function Invoke-RestMethod {param($Uri,$TimeoutSec) return @(@{version='v24.0.0'},@{version='v22.23.3'})}
 function Invoke-WebRequest {
  param([switch]$UseBasicParsing,$Uri,$OutFile,$TimeoutSec)
  if($Uri -like '*SHASUMS256.txt'){return @{Content=($checksum+'  node-v22.23.3-win-x64.zip'+"`n")}}
  if($Uri -ne 'https://nodejs.org/dist/v22.23.3/node-v22.23.3-win-x64.zip'){throw 'Wrong release URL'}
  Copy-Item $zip $OutFile
 }
 # Fetch retries through curl.exe when a mocked request throws; hide it so this test stays offline.
 $env:WINDIR=$stage
 InstallNode22
 if(-not (Test-Path (Join-Path $toolStage 'js/node22/node.exe'))){throw 'node.exe missing'}
 if(-not (Test-Path (Join-Path $toolStage 'js/node22/LICENSE'))){throw 'license missing'}
 if([IO.File]::ReadAllText((Join-Path $toolStage 'js/node22/node.exe')) -ne 'fake test executable - not run'){throw 'previous node.exe was not replaced'}
 Write-Host 'PASS: Node22 setup replaces a read-only node.exe'
 $unpacked=@(Get-ChildItem -LiteralPath $stage -Recurse -File | Where-Object {$_.FullName -notlike "$stage\fixture*" -and $_.FullName -notlike "$cache\*" -and $_.Name -ne 'node22.zip'} | ForEach-Object {$_.FullName.Substring($stage.Length+1)} | Sort-Object)
 if(($unpacked -join '|') -ne 'tools\js\node22\LICENSE|tools\js\node22\node.exe'){throw ('Unexpected files unpacked: '+($unpacked -join ', '))}
 Write-Host 'PASS: Node22 setup unpacks only node.exe and LICENSE, never the deep npm tree'
 if($versions.Count -ne 1){throw 'download provenance missing'}
 Write-Host 'PASS: Node22 branch, official checksum, package layout and license (offline fixture)'
}finally {$env:WINDIR=$windir;if(Test-Path $stage){Remove-Item $stage -Recurse -Force}}
