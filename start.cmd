@echo off
rem Double-click to run the demo: check Java 21, build on first run if needed,
rem start the simulated system and open the desktop UI as the dispatcher (diaodu).
cd /d "%~dp0"
title KJEval demo
set "JAVA=java"
if defined JAVA_HOME set "JAVA=%JAVA_HOME%\bin\java"
if exist "jre\bin\java.exe" set "JAVA=jre\bin\java.exe"
"%JAVA%" -version 2>&1 | findstr /r /c:"version .2[1-9]" >nul
if errorlevel 1 goto nojava
if exist "ui\target\classes\cn" goto run
echo First run: building with Maven Wrapper (needs Internet, about 3-5 minutes) ...
call mvnw.cmd -q package -DskipTests
if errorlevel 1 goto buildfail
:run
rem Check that the ports used by the demo are not reserved by Windows (Hyper-V, WSL, Docker).
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0bin\port-check.ps1"
call bin\kj-demo.cmd
goto :eof
:nojava
echo Java 21 or later was not found.
echo Install JDK 21 (https://adoptium.net) or use the Windows package that contains the jre folder.
pause
exit /b 1
:buildfail
echo Build failed, see the messages above.
pause
exit /b 1
