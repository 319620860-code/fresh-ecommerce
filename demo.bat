@echo off
chcp 65001 >nul
setlocal
cd /d "%~dp0"

echo ============================================================
echo   鲜达生鲜 - 一键演示准备（demo.bat）
echo   1) 探测后端服务  2) 刷新演示数据  3) 打开浏览器
echo ============================================================
echo.

REM ---------- 1) Probe backend first: base data is created by backend on first start ----------
echo [1/3] 探测后端服务 :8081 ...
curl -s -o nul http://localhost:8081/ >nul 2>&1
if not errorlevel 1 goto :svc_ok

echo   后端未运行。首次使用需先启动后端（它会自动灌入商品/商家/活动等基础数据）。
set /p RUN="是否现在打开 start.bat 启动？(Y/N，默认 Y): "
if /i "%RUN%"=="N" goto :seed

start "" start.bat
echo   已启动 start.bat，等待服务就绪（最长 4 分钟）...
set /a T=0
:waitbe
curl -s -o nul http://localhost:8081/ >nul 2>&1
if not errorlevel 1 goto :svc_ok
timeout /t 3 >nul
set /a T+=3
if %T% LSS 240 goto :waitbe
echo   [提示] 服务仍未就绪，先刷新数据库演示数据，稍后请重试 demo.bat。
goto :seed

:svc_ok
echo   后端服务运行中 ✓

REM ---------- 2) Refresh demo data ----------
:seed
echo.
echo [2/3] 刷新演示数据 ...
call "%~dp0seed.bat" auto
if errorlevel 1 echo   [提示] 演示数据刷新失败，请查看上方错误信息，或单独运行 seed.bat 排查。

REM ---------- 3) Open browser ----------
echo.
echo [3/3] 打开浏览器 ...
start http://localhost:8081
echo   已打开 http://localhost:8081 （默认消费者首页）
echo.
echo   演示账号: 消费者 user / 商家 shop / 管理员 admin （密码 123456）
echo.

pause
