@echo off
setlocal
cd /d "%~dp0"
set "JAVA=java.exe"
if exist "%JAVA_HOME%\bin\java.exe" set "JAVA=%JAVA_HOME%\bin\java.exe"
if exist "%USERPROFILE%\.jdks\jdk21.0.6_7\bin\java.exe" set "JAVA=%USERPROFILE%\.jdks\jdk21.0.6_7\bin\java.exe"
"%JAVA%" -jar "target\job-watcher-1.0.0.jar" %*
exit /b %errorlevel%
