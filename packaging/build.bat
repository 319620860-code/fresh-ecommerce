@echo off
chcp 65001 >nul
setlocal
cd /d "%~dp0"

title Fresh E-commerce One-Click Rebuild

echo ============================================================
echo   Fresh E-commerce Platform - One-Click Rebuild
echo   lint -> frontend build -> sync static -> jar -> green pkg -> deploy
echo ============================================================
echo.
echo   NOTE: demo.bat runs app\fresh-ecommerce.jar, so after any code
echo         change you must run this script to make it latest.
echo.

where node >nul 2>&1
if errorlevel 1 (
    echo [ERROR] node not found. Please install Node.js 18+ and add it to PATH.
    goto :end
)
where mvn >nul 2>&1
if errorlevel 1 (
    echo [ERROR] mvn not found. Please install Maven and add it to PATH.
    goto :end
)

set "PY=python"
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
    if not defined PY (
        echo [ERROR] python not found. Please install Python 3 and add it to PATH.
        goto :end
    )
)

"%PY%" packaging\rebuild.py
if errorlevel 1 (
    echo.
    echo [FAILED] Rebuild pipeline failed. See the error above.
    goto :end
)

:end
echo.
pause