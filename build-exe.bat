@echo off
setlocal
cd /d "%~dp0"
if exist "%USERPROFILE%\.jdks\jdk21.0.6_7\bin\jpackage.exe" set "JAVA_HOME=%USERPROFILE%\.jdks\jdk21.0.6_7"
if not exist "%JAVA_HOME%\bin\jpackage.exe" (
    echo Set JAVA_HOME to a JDK with jpackage.
    exit /b 1
)
if not exist "target\job-watcher-1.0.0.jar" (
    echo Run build.bat first.
    exit /b 1
)
if exist "dist\JobWatcher" (
    echo dist\JobWatcher already exists. Move it away before rebuilding.
    exit /b 1
)
if not exist "target\jpackage-input" mkdir "target\jpackage-input"
copy /y "target\job-watcher-1.0.0.jar" "target\jpackage-input\" >nul || exit /b 1
"%JAVA_HOME%\bin\jpackage.exe" --type app-image --input "target\jpackage-input" --dest "dist" --name JobWatcher --app-version 1.0.0 --main-jar job-watcher-1.0.0.jar --main-class com.jobwatcher.Main --add-modules java.se,jdk.crypto.ec,jdk.unsupported || exit /b 1
copy /y "config.yaml" "dist\JobWatcher\app\config.yaml" >nul || exit /b 1
copy /y "companies.yaml" "dist\JobWatcher\app\companies.yaml" >nul || exit /b 1
if exist "config.local.yaml" (
    copy /y "config.local.yaml" "dist\JobWatcher\app\config.local.yaml" >nul || exit /b 1
    echo Personal config copied. Do not distribute this image with secrets.
) else (
    echo No config.local.yaml in project root. Add it under dist\JobWatcher\app to enable categories.
)
echo Built dist\JobWatcher\JobWatcher.exe
