@echo off
chcp 65001 >nul
setlocal
cd /d "%~dp0"

echo ============================================================
echo   鲜达生鲜 B2C 生鲜电商平台  -  一键启动
echo   后端 Spring Boot :8081    前端 Vite :5173
echo ============================================================

REM ---
where java >nul 2>&1
if errorlevel 1 ( echo [错误] 未检测到 Java，请先安装 JDK 21+ 并加入 PATH。 & goto :end )
where node >nul 2>&1
if errorlevel 1 ( echo [错误] 未检测到 Node.js，请先安装 Node 18+ 并加入 PATH。 & goto :end )
where mvn >nul 2>&1
if errorlevel 1 ( echo [警告] 未检测到 Maven；将尝试用已构建的 jar 启动后端。 )

REM 1)  MySQL
echo.
echo [1/3] 准备数据库 MySQL ...
set "MYSQL_SVC="
sc query MySQL80 >nul 2>&1 && set "MYSQL_SVC=MySQL80"
if not defined MYSQL_SVC ( sc query MySQL >nul 2>&1 && set "MYSQL_SVC=MySQL" )
if defined MYSQL_SVC (
    net start %MYSQL_SVC% >nul 2>&1 && echo   MySQL 服务已启动。 || echo   MySQL 服务已在运行。
) else (
    echo   未找到 MySQL Windows 服务，请确认本机 MySQL 已启动（建议用管理员身份运行本脚本）。
)
echo   首次建库提示: mysql -uroot -p123456 ^< sql/schema.sql

REM 2)
echo.
echo [2/3] 启动后端（端口 8081）...
REM F-3 2026-10-30application.yml  DB_PASSWORD
REM ---
if not defined DB_PASSWORD set "DB_PASSWORD=123456"
REM JWT_SECRETyml  CSPRNG  64
if not defined JWT_SECRET for /f "usebackq delims=" %%I in (`powershell -NoProfile -Command "$b=new-object byte[] 32; [Security.Cryptography.RandomNumberGenerator]::Create().GetBytes($b); [BitConverter]::ToString($b).Replace('-','').ToLower()"`) do set "JWT_SECRET=%%I"
REM --- opt-in real integrations (OFF by default: everything falls back to mock) ---
REM set REAL_INTEGRATIONS=1 to inject credentials from .secrets before launching
REM inspect without launching: python packaging/run_with_secrets.py --check
if defined REAL_INTEGRATIONS (
  for /f "usebackq delims=" %%L in (`python "%~dp0packaging/run_with_secrets.py" --emit-cmd`) do %%L
  echo   [secrets] env injected from .secrets
)
echo   [hint] default launch keeps sms/email/alipay/amap/ai in mock; use REAL_INTEGRATIONS=1 for real channels
REM 本地演示：mock 短信通道把验证码回显到发码接口，前端"获取验证码"才能直接看到；
REM 生产部署必须不设此变量（application.yml 默认 sms.echo-code=false）。
if not defined SMS_ECHO_CODE set "SMS_ECHO_CODE=true"
REM 本地演示：给首启种子账号一个固定口令，便于直接用 README 里的账号登录；
REM 生产部署必须不设此变量（DataInitializer 会改为逐账号随机生成并只在首启日志打印一次）。
if not defined SEED_DEFAULT_PASSWORD set "SEED_DEFAULT_PASSWORD=123456"

set "BACKEND_DIR=%~dp0backend"
if exist "%BACKEND_DIR%\target\fresh-ecommerce-backend-0.0.1-SNAPSHOT.jar" (
    echo   检测到已构建 jar，使用 java -jar 启动（快速）。
    start "鲜达-后端" /D "%BACKEND_DIR%" cmd /k "java -jar target\fresh-ecommerce-backend-0.0.1-SNAPSHOT.jar"
) else (
    if not defined MYSQL_SVC ( echo   警告: 缺少 jar 且未检测到 Maven，后端无法启动。 & goto :end )
    echo   未检测到 jar，使用 mvn spring-boot:run 构建并启动（首次较慢，需联网下载依赖）。
    start "鲜达-后端" /D "%BACKEND_DIR%" cmd /k "mvn spring-boot:run"
)

REM 3)
echo.
echo [3/3] 启动前端（端口 5173）...
set "FRONTEND_DIR=%~dp0frontend"
start "鲜达-前端" /D "%FRONTEND_DIR%" cmd /k "npm install && npm run dev"

REM Open browser
echo.
echo 正在等待服务启动（自动探测 8081 / 5173 端口）...
set /a T=0
:waitbe
curl -s -o nul http://localhost:8081/ >nul 2>&1
if not errorlevel 1 goto :waitfe
timeout /t 3 >nul
set /a T+=3
if %T% LSS 240 goto :waitbe
echo   [超时] 后端 8081 未在 4 分钟内就绪，请查看「鲜达-后端」窗口日志。
goto :end
:waitfe
echo   后端已就绪 :8081
:waitfe2
curl -s -o nul http://localhost:5173/ >nul 2>&1
if not errorlevel 1 goto :open
timeout /t 3 >nul
set /a T+=3
if %T% LSS 300 goto :waitfe2
:open
echo   前端已就绪，正在打开浏览器...
start "" "http://localhost:5173"

echo.
echo ============================================================
echo   启动完成！
echo   前端: http://localhost:5173
echo   后端: http://localhost:8081
echo   演示账号: user / shop / admin  （初始口令见启动日志或 SEED_DEFAULT_PASSWORD）
echo   关闭「鲜达-后端 / 鲜达-前端」窗口即可停止对应服务。
echo ============================================================
goto :eof

:end
echo.
echo 启动中止，请按上方提示修正后重试（如 MySQL 未启动，可用管理员身份重跑本脚本）。
pause
