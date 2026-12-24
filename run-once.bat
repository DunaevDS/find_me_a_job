@echo off
setlocal
chcp 65001 >nul
call "%~dp0run.bat" --once %*
exit /b %errorlevel%
