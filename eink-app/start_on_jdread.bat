@echo off
REM Launch one-todo on JDRead e-reader via adb.
REM Device serial: 2e0f81d4ea9e70e8 (JDRead)
setlocal enabledelayedexpansion
set SERIAL=2e0f81d4ea9e70e8
set PKG=com.onyx.jdreadnotes
set ACT=.MainActivity

adb devices | findstr "%SERIAL%" >nul
if errorlevel 1 (
    echo [X] JDRead not found. Connect USB cable and check "adb devices".
    pause
    exit /b 1
)

for /f "tokens=2 delims== " %%a in ('adb -s %SERIAL% shell dumpsys power ^| findstr /c:"mWakefulness="') do set WAKE=%%a
echo device state: %WAKE%

if /i "%WAKE%"=="Asleep" (
    echo waking up...
    adb -s %SERIAL% shell input keyevent 26
    ping -n 3 127.0.0.1 >nul
)

adb -s %SERIAL% shell am start -n %PKG%/%ACT%
if errorlevel 1 (
    echo [X] Failed to start %PKG%. Is it installed?
    pause
    exit /b 1
)

echo [OK] one-todo started on JDRead.
ping -n 4 127.0.0.1 >nul
