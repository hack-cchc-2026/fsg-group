@echo off
powershell.exe -NoProfile -ExecutionPolicy RemoteSigned -File "%~dp0compilar.ps1" %*
exit /b %ERRORLEVEL%
