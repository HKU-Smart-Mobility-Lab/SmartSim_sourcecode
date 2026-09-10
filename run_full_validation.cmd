@echo off
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0run_full_validation.ps1" %*
exit /b %errorlevel%
