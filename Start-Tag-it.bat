@echo off
setlocal
cd /d "%~dp0"
title Tag-it
chcp 65001 >nul
if exist "Tag-it.local.bat" call "Tag-it.local.bat"
if not defined TAG_IT_PYTHON if exist ".venv\Scripts\python.exe" set "TAG_IT_PYTHON=.venv\Scripts\python.exe"
if not defined TAG_IT_PYTHON set "TAG_IT_PYTHON=python"
"%TAG_IT_PYTHON%" -B -s -X utf8 server\launch.py %*
if errorlevel 1 pause
