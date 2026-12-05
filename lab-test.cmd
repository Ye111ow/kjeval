@echo off
rem Double-click to run the lab-mode test (assigned addresses 172.22.17-36).
rem Needs administrator rights. If this window is not elevated, it asks for them and reopens itself.
rem The window always stays open at the end so that any error message can be read.
cd /d "%~dp0"
net session >nul 2>&1
if errorlevel 1 goto elevate
echo Running the lab test as administrator in: %cd%
echo.
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0bin\lab-test.ps1"
echo.
echo lab-test ended (exit code %errorlevel%).
echo If something went wrong, take a screenshot of this window.
pause
goto :eof
:elevate
echo This test needs administrator rights.
echo A Windows prompt will appear: click "Yes". A new window will continue the test.
powershell -NoProfile -Command "Start-Process -FilePath $env:ComSpec -ArgumentList '/c','\"%~f0\"' -Verb RunAs"
if errorlevel 1 (
  echo.
  echo Could not get administrator rights.
  echo Right-click lab-test.cmd and choose "Run as administrator" instead.
)
echo.
pause
