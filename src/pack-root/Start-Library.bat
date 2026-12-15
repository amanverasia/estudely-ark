@echo off
setlocal DisableDelayedExpansion
rem Double-click for local use, or run Start-Library.bat --share on a trusted network.
cd /d "%~dp0" || exit /b 1
set "SHARE_LIBRARY="
if /i "%~1"=="--share" set "SHARE_LIBRARY=1"
powershell -NoProfile -ExecutionPolicy Bypass -File ".\Start-Library.ps1"
if errorlevel 1 (
  if not defined NO_BROWSER pause
  exit /b 1
)
