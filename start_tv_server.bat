@echo off
setlocal

:: Add local bin\ to PATH so ffmpeg.exe / qjs.exe are found first
set "PATH=%~dp0bin;%PATH%"

:: Optional: set a custom port (default 8080)
:: set PORT=8080

echo Starting LowTube TV server...
echo Startup URLs will be printed below.
echo.

python "%~dp0server.py" %PORT%

:: ──────────────────────────────────────────────────────────────────────────
:: Firewall rule (run once as Administrator if the TV cannot reach this PC):
:: netsh advfirewall firewall add rule name="LowTube TV" dir=in action=allow protocol=TCP localport=8080
:: ──────────────────────────────────────────────────────────────────────────

endlocal
pause
