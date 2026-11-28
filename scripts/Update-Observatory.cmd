@echo off
setlocal
powershell.exe -NoLogo -NoProfile -ExecutionPolicy RemoteSigned -File "%~dp0Update-Observatory-Profile.ps1"
set "updateStatus=%errorlevel%"
if not "%updateStatus%"=="0" echo Observatory update failed. See the message above.
pause
exit /b %updateStatus%
