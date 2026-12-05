@echo off
rem KJEval desktop UI (Windows). Build on Windows first: mvn package (JavaFX jars are platform-specific)
cd /d "%~dp0.."
set "JAVA=java"
if defined JAVA_HOME set "JAVA=%JAVA_HOME%\bin\java"
if exist "jre\bin\java.exe" set "JAVA=jre\bin\java.exe"
"%JAVA%" -Dfile.encoding=UTF-8 -cp "ui\target\lib\*;ui\target\classes" cn.edu.cumt.kjeval.ui.Main %*
