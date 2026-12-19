@echo off
chcp 65001 >nul
title one-todo drop strip
set "PS1=%~dp0drop_bar.ps1"
powershell -STA -NoProfile -ExecutionPolicy Bypass -WindowStyle Hidden -File "%PS1%"
