@echo off
rem Builds the NEMESIS package with build.py:
rem   build.bat         dist\garage.field.zip and dist\usb\ (copy its contents to a USB stick)
rem   build.bat test    the same, then the host tests
setlocal
cd /d "%~dp0"
python build.py %*
set "RC=%ERRORLEVEL%"
echo.
if "%RC%"=="0" (echo Build finished.) else (echo BUILD FAILED, see above.)
rem Double-clicked from Explorer: keep the window open.
echo %CMDCMDLINE% | find /i "/c" >nul && pause
exit /b %RC%
