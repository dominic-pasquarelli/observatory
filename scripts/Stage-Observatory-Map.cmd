@echo off
setlocal
powershell.exe -NoLogo -NoProfile -ExecutionPolicy RemoteSigned -File "%~dp0Stage-Observatory-Map.ps1" -RequireCurseForge -Confirm
set "stageStatus=%errorlevel%"
if not "%stageStatus%"=="0" echo Observatory map staging failed. See the message above.
pause
exit /b %stageStatus%
