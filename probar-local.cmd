@echo off
powershell.exe -NoProfile -ExecutionPolicy RemoteSigned -File "%~dp0probar-local.ps1" %*
exit /b %ERRORLEVEL%
