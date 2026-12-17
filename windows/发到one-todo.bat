@echo off
chcp 65001 >nul
title 发到 one-todo · 桌面版
set "APP=%~dp0index.html"
set "EDGE=C:\Program Files (x86)\Microsoft\Edge\Application\msedge.exe"
if not exist "%EDGE%" set "EDGE=C:\Program Files\Microsoft\Edge\Application\msedge.exe"
if exist "%EDGE%" (
  start "" "%EDGE%" --app=file:///"%APP%" --window-size=980,760 --disable-features=Translate
) else (
  start "" chrome --app=file:///"%APP%" --window-size=980,760
)
