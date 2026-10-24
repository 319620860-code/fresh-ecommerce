@echo off
chcp 65001 >nul
setlocal
cd /d "%~dp0"

title 鲜达生鲜 · 停止服务

echo ============================================================
echo   鲜达生鲜 - 停止后端服务
echo ============================================================
echo.

set "SRV_PORT=8081"
if exist config.txt (
    for /f "usebackq tokens=1,2 delims==" %%a in ("config.txt") do (
        if /i "%%a"=="SRV_PORT" set "SRV_PORT=%%b"
    )
)

echo   正在查找占用端口 %SRV_PORT% 的进程...

set "FOUND="
for /f "tokens=5" %%p in ('netstat -ano ^| findstr ":%SRV_PORT% " ^| findstr "LISTENING"') do (
    set "FOUND=%%p"
)

if not defined FOUND (
    echo   未发现运行中的后端服务（端口 %SRV_PORT%）。
    goto :end
)

echo   发现后端进程 PID=%FOUND%，正在停止...
taskkill /PID %FOUND% /T /F >nul 2>&1
if errorlevel 1 (
    echo [错误] 停止失败，请手动在任务管理器结束该进程。
) else (
    echo   后端服务已停止 ✓
)

:end
echo.
pause
