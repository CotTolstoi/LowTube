@echo off
cd /d "%~dp0.." || exit /b 1
if not exist "LowTube.exe" (
  echo Missing LowTube.exe. Run BUILD.cmd in the repository root.
  pause
  exit /b 1
)
if not exist "LowTube.Benchmark.exe" (
  echo Missing LowTube.Benchmark.exe. Run Build-All.ps1 in the repository root.
  pause
  exit /b 1
)
".\LowTube.Benchmark.exe" %*
