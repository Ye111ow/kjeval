@echo off
rem KJEval acceptance cases (Windows). Usage: bin\kj-cases.cmd [case number or all] [--mode lab] [--browser false]
cd /d "%~dp0.."
set "JAVA=java"
if defined JAVA_HOME set "JAVA=%JAVA_HOME%\bin\java"
if exist "jre\bin\java.exe" set "JAVA=jre\bin\java.exe"
"%JAVA%" -Dfile.encoding=UTF-8 -cp "eval\target\lib\*;eval\target\classes" cn.edu.cumt.kjeval.eval.cases.CaseCli %*
