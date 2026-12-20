@echo off
"%~dp0agent\.venv\Scripts\python.exe" -X utf8 "%~dp0respaldar.py" %*
exit /b %ERRORLEVEL%
