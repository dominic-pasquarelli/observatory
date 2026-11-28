@echo off
setlocal
powershell.exe -NoLogo -NoProfile -ExecutionPolicy RemoteSigned -File "%~dp0Install-Observatory-Bundle.ps1" -Confirm
set "installStatus=%errorlevel%"
if not "%installStatus%"=="0" echo Observatory setup failed. See the message above.
pause
exit /b %installStatus%
