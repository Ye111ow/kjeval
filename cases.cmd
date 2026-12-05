@echo off
rem Double-click to run the acceptance cases. A menu lists 4 cases; each case starts the
rem simulated system, runs the related test items, compares the result with the expected one
rem and opens an HTML record in the browser. Records are kept in runtime\cases.
cd /d "%~dp0"
title KJEval acceptance cases
set "JAVA=java"
if defined JAVA_HOME set "JAVA=%JAVA_HOME%\bin\java"
if exist "jre\bin\java.exe" set "JAVA=jre\bin\java.exe"
"%JAVA%" -version 2>&1 | findstr /r /c:"version .2[1-9]" >nul
if errorlevel 1 goto nojava
if exist "eval\target\classes\cn" goto run
echo First run: building with Maven Wrapper (needs Internet, about 3-5 minutes) ...
call mvnw.cmd -q package -DskipTests
if errorlevel 1 goto buildfail
:run
call bin\kj-cases.cmd %*
if errorlevel 1 pause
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
