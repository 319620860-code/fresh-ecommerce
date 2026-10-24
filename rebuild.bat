@echo off
chcp 65001 >nul
setlocal
cd /d "%~dp0"

title Fresh E-commerce Rebuild

echo ============================================================
echo   Fresh E-commerce Platform - One-Click Rebuild
echo   Same pipeline as packaging\build.bat
echo ============================================================
echo.

where python >nul 2>&1
if errorlevel 1 (
    set "PY="
    for %%P in (
        "C:\Users\asus\.workbuddy\binaries\python\envs\default\Scripts\python.exe"
        "C:\Users\asus\.workbuddy\binaries\python\versions\3.13.12\python.exe"
        "C:\Python313\python.exe"
        "C:\Python312\python.exe"
        "C:\Python311\python.exe"
    ) do if not defined PY if exist %%P set "PY=%%~P"
) else (
    set "PY=python"
)
if not defined PY (
    echo [ERROR] python not found. Please install Python 3 and add it to PATH.
    goto :end
)

"%PY%" packaging\rebuild.py
if errorlevel 1 (
    echo.
    echo [FAILED] Rebuild failed. See the error above.
    goto :end
)

:end
echo.
pause