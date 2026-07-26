@echo off
setlocal

powershell.exe -NoProfile -ExecutionPolicy Bypass -File "%~dp0scripts\start-windows-client.ps1" %*
set "INFINITY_START_EXIT_CODE=%ERRORLEVEL%"

if not "%INFINITY_START_EXIT_CODE%"=="0" (
    echo.
    echo Infinity Agent failed to start. See the error above.
    pause
)

exit /b %INFINITY_START_EXIT_CODE%
