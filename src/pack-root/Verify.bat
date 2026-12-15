@echo off
setlocal
rem Estudely Ark: check the pack signature and files (Windows). See Verify.ps1 for details.
set "LANG_OPTION="
if /i "%~1"=="--hi" set "LANG_OPTION=-Hindi"
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0Verify.ps1" %LANG_OPTION%
set "VERIFY_EXIT=%ERRORLEVEL%"
echo.
pause
exit /b %VERIFY_EXIT%
