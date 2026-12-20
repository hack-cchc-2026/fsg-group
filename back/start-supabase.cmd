@echo off
powershell.exe -NoProfile -ExecutionPolicy RemoteSigned -File "%~dp0start-supabase.ps1" %*
exit /b %ERRORLEVEL%
