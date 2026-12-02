@echo off
setlocal
cd /d "%~dp0.." || exit /b 1
if not exist "%~dp0JS_RUNTIME_SMOKE.js" goto missing
if not exist ".\LowTube.exe" goto missing
if not exist ".\tools\js\node22\node.exe" goto missing
echo Checking Node22...
".\tools\js\node22\node.exe" "%~dp0JS_RUNTIME_SMOKE.js"
if errorlevel 1 goto failed
set "LOWTUBE_LAUNCH_TIME=%TIME%"
start "" /wait ".\LowTube.exe"
if exist "%LOCALAPPDATA%\LowTube\startup.txt" copy /y "%LOCALAPPDATA%\LowTube\startup.txt" "%LOCALAPPDATA%\LowTube\startup-node22.txt" >nul
exit /b
:missing
echo Extract the complete LowTube archive into a folder before starting.
pause
exit /b 1
:failed
echo Runtime preflight failed. LowTube has not been started.
echo Run SETUP.cmd to reinstall Node.js 22.
pause
exit /b 1
