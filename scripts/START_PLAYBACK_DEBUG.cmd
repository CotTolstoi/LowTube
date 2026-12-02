@echo off
setlocal
cd /d "%~dp0.." || exit /b 1
set "LOWTUBE_PLAYBACK_DEBUG=1"
if not exist ".\tools\js\node22\node.exe" (
 echo Run SETUP.cmd to install Node.js 22.
 pause
 exit /b 1
)
set "LOWTUBE_LAUNCH_TIME=%TIME%"
start "" /wait ".\LowTube.exe"
explorer "%LOCALAPPDATA%\LowTube"
