@echo off
chcp 65001 >nul
title one-todo desktop
set "APP=%~dp0index.html"
set "URL=file:///%APP:\=/%"
set "EDGE=C:\Program Files (x86)\Microsoft\Edge\Application\msedge.exe"
if not exist "%EDGE%" set "EDGE=C:\Program Files\Microsoft\Edge\Application\msedge.exe"
if exist "%EDGE%" (
  start "" "%EDGE%" --app="%URL%" --window-size=980,760 --disable-features=Translate
) else (
  start "" chrome --app="%URL%" --window-size=980,760
)
