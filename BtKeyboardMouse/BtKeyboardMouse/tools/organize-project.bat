@echo off
setlocal
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0organize-project.ps1" %*
echo.
pause
