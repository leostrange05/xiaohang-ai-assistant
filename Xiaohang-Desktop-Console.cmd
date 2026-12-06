@echo off
powershell.exe -NoProfile -ExecutionPolicy Bypass -File "%~dp0model-service\start-console.ps1"
if errorlevel 1 pause
