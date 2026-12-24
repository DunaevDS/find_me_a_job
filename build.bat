@echo off
setlocal
cd /d "%~dp0"
if exist "%USERPROFILE%\.jdks\jdk21.0.6_7\bin\javac.exe" set "JAVA_HOME=%USERPROFILE%\.jdks\jdk21.0.6_7"
if not exist "%JAVA_HOME%\bin\javac.exe" (
    echo Set JAVA_HOME to JDK 21 or newer.
    exit /b 1
)
set "PATH=%JAVA_HOME%\bin;%PATH%"
call mvn clean package %*
exit /b %errorlevel%
