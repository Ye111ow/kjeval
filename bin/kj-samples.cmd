@echo off
rem KJEval sample data (Windows): makes typical events on the running system so that every page has content.
rem First run also loads the sample results in samples\ and runs the full interlock test.
rem Usage: bin\kj-samples.cmd [--first true] [--user diaodu]
cd /d "%~dp0.."
set "JAVA=java"
if defined JAVA_HOME set "JAVA=%JAVA_HOME%\bin\java"
if exist "jre\bin\java.exe" set "JAVA=jre\bin\java.exe"
"%JAVA%" -Dfile.encoding=UTF-8 -cp "eval\target\lib\*;eval\target\classes" cn.edu.cumt.kjeval.eval.samples.SampleCli %*
