@echo off
chcp 65001 >nul
title Redis Multi-Instance Demo (memory vs redis)
cd /d %~dp0
python packaging\demo_multi_instance.py
echo.
echo Exit code: %ERRORLEVEL%
pause
