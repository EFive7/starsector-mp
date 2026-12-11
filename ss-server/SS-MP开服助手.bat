@echo off
setlocal
start "" powershell.exe -NoProfile -STA -WindowStyle Hidden -ExecutionPolicy Bypass -File "%~dp0server-gui.ps1"
exit /b 0
