@echo off
chcp 65001 >nul
setlocal
cd /d "%~dp0"

echo ============================================================
echo   鲜达生鲜 - 创建桌面快捷方式
echo ============================================================
echo.
echo   正在创建桌面快捷方式...
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0创建桌面快捷方式.ps1"
if errorlevel 1 (
    echo.
    echo [错误] 创建失败。请右键本文件，选择「以管理员身份运行」后重试。
) else (
    echo   桌面已生成「鲜达生鲜」快捷方式，双击即可一键启动系统。
)
echo.
pause
