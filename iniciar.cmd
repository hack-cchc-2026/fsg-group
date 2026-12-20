@echo off
rem Inicia portal, core y agente con los datos, las cuentas y los PDF en Supabase.
powershell.exe -NoProfile -ExecutionPolicy RemoteSigned -File "%~dp0probar-local.ps1" -Supabase %*
exit /b %ERRORLEVEL%
