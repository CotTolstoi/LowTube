@echo off
cd /d "%~dp0.." || exit /b 1
powershell.exe -NoLogo -NoProfile -ExecutionPolicy Bypass -File ".\Setup.ps1" -YtDlpOnly
if errorlevel 1 (
  echo Update failed. Existing components are kept. Read the error above.
) else (
  echo Ready. Start LowTube.exe.
)
pause
