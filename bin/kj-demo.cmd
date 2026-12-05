@echo off
setlocal
rem Classroom demo (Windows): start the full system (simulated I/O station, users, history DB),
rem generate sample data, then open the desktop UI as the dispatcher. Usage: bin\kj-demo.cmd [user] [password]
cd /d "%~dp0.."
set "U=%~1"
if "%U%"=="" set "U=diaodu"
if not "%~2"=="" set "KJ_PASSWORD=%~2"
call bin\kj-system.cmd start dev none config\hw-dev.json
if errorlevel 1 exit /b 1
echo Waiting 20 seconds for data ...
timeout /t 20 /nobreak >nul
echo Generating sample data (about 30 seconds; about 1 minute on the first run) ...
call bin\kj-samples.cmd --config config\mine-dev.json --user "%U%"
call bin\kj-ui.cmd --config config\mine-dev.json --hardware config\hw-dev.json --user "%U%"
