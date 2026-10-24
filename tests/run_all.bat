@echo off
chcp 65001 >nul
setlocal
cd /d "%~dp0.."

REM tests\run_all.bat L0|L1|L2 [ run_all.py]
REM 02:00  L1
REM   schtasks /create /tn "FreshRegression-L1" /tr "D:\biyesheji\fresh-ecommerce\tests\run_all.bat L1 --notify --save-baseline" /sc daily /st 02:00

set "TIER=%~1"
if "%TIER%"=="" set "TIER=L0"
shift

where python >nul 2>&1
if errorlevel 1 (
    echo [错误] 未找到 python，请先安装并加入 PATH
    exit /b 2
)

echo ============================================================
echo   Fresh Regression - tier %TIER%  %DATE% %TIME%
echo ============================================================

python "tests\run_all.py" --tier %TIER% %*
exit /b %ERRORLEVEL%
