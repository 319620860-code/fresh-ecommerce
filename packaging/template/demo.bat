@echo off
chcp 65001 >nul
REM .vbs
if "%~1"=="__hidden__" goto :main
start "" wscript.exe "%~dp0启动鲜达.vbs"
exit /b
:main
setlocal enabledelayedexpansion
cd /d "%~dp0"

title Fresh E-commerce One-Click Demo

echo ============================================================
echo   Fresh E-commerce Platform - One-Click Demo (Portable Green Package)
echo   Auto: create DB - load demo data - start backend - open browser
echo ============================================================
echo.

REM ============ 1) Read config.txt ============
set "DB_HOST=localhost"
set "DB_PORT=3306"
set "DB_USER=root"
set "DB_PASS=123456"
set "DB_NAME=fresh_ecommerce"
set "SRV_PORT=8081"

if exist config.txt (
    REM tokens=1,*  1,2base64  =  1,2
    for /f "usebackq tokens=1,* delims==" %%a in ("config.txt") do (
        set "key=%%a"
        set "val=%%b"
        if /i "!key!"=="DB_HOST" set "DB_HOST=!val!"
        if /i "!key!"=="DB_PORT" set "DB_PORT=!val!"
        if /i "!key!"=="DB_USER" set "DB_USER=!val!"
        if /i "!key!"=="DB_PASS" set "DB_PASS=!val!"
        if /i "!key!"=="DB_NAME" set "DB_NAME=!val!"
        if /i "!key!"=="SRV_PORT" set "SRV_PORT=!val!"
        if /i "!key!"=="SMS_PROVIDER" set "SMS_PROVIDER=!val!"
        if /i "!key!"=="SMS_CLOUD_ENDPOINT" set "SMS_CLOUD_ENDPOINT=!val!"
        if /i "!key!"=="SMS_CLOUD_PUBLISHABLE_KEY" set "SMS_CLOUD_PUBLISHABLE_KEY=!val!"
        if /i "!key!"=="EMAIL_PROVIDER" set "EMAIL_PROVIDER=!val!"
        if /i "!key!"=="EMAIL_SMTP_HOST" set "EMAIL_SMTP_HOST=!val!"
        if /i "!key!"=="EMAIL_SMTP_PORT" set "EMAIL_SMTP_PORT=!val!"
        if /i "!key!"=="EMAIL_SMTP_STARTTLS" set "EMAIL_SMTP_STARTTLS=!val!"
        if /i "!key!"=="EMAIL_SMTP_USERNAME" set "EMAIL_SMTP_USERNAME=!val!"
        if /i "!key!"=="EMAIL_SMTP_PASSWORD" set "EMAIL_SMTP_PASSWORD=!val!"
        if /i "!key!"=="EMAIL_FROM" set "EMAIL_FROM=!val!"
        if /i "!key!"=="ALIPAY_APP_ID" set "ALIPAY_APP_ID=!val!"
        if /i "!key!"=="ALIPAY_GATEWAY" set "ALIPAY_GATEWAY=!val!"
        if /i "!key!"=="ALIPAY_PRIVATE_KEY" set "ALIPAY_PRIVATE_KEY=!val!"
        if /i "!key!"=="ALIPAY_ALIPAY_PUBLIC_KEY" set "ALIPAY_ALIPAY_PUBLIC_KEY=!val!"
        if /i "!key!"=="ALIPAY_APP_CERT_PATH" set "ALIPAY_APP_CERT_PATH=!val!"
        if /i "!key!"=="ALIPAY_ROOT_CERT_PATH" set "ALIPAY_ROOT_CERT_PATH=!val!"
        if /i "!key!"=="ALIPAY_ALIPAY_PUBLIC_CERT_PATH" set "ALIPAY_ALIPAY_PUBLIC_CERT_PATH=!val!"
        if /i "!key!"=="ALIPAY_TRANSFER_ONLINE" set "ALIPAY_TRANSFER_ONLINE=!val!"
        if /i "!key!"=="ALIPAY_RETURN_URL" set "ALIPAY_RETURN_URL=!val!"
        if /i "!key!"=="ALIPAY_NOTIFY_URL" set "ALIPAY_NOTIFY_URL=!val!"
        if /i "!key!"=="SITE_PUBLIC_BASE" set "SITE_PUBLIC_BASE=!val!"
        if /i "!key!"=="AI_API_KEY" set "AI_API_KEY=!val!"
        if /i "!key!"=="AI_MODEL" set "AI_MODEL=!val!"
        if /i "!key!"=="AI_ENABLED" set "AI_ENABLED=!val!"
        if /i "!key!"=="AMAP_WEB_KEY" set "AMAP_WEB_KEY=!val!"
        if /i "!key!"=="AMAP_JS_KEY" set "AMAP_JS_KEY=!val!"
        if /i "!key!"=="AMAP_JS_SECURITY" set "AMAP_JS_SECURITY=!val!"
    )
)

echo   Database : %DB_USER%@%DB_HOST%:%DB_PORT%/%DB_NAME%
echo   Port     : %SRV_PORT%
echo.

REM ============ 2) Environment check ============
where java >nul 2>&1
if errorlevel 1 (
    echo [ERROR] Java not found. Please install JDK 21+ and add it to PATH.
    goto :end
)
for /f "tokens=3" %%v in ('java -version 2^>^&1 ^| findstr /i "version"') do set "JAVAVER=%%~v"
echo   Java     : !JAVAVER!

set "MYSQL=mysql"
where mysql >nul 2>&1
if errorlevel 1 (
    set "MYSQL="
    for %%P in (
        "C:\Program Files\MySQL\MySQL Server 8.0\bin\mysql.exe"
        "C:\Program Files\MySQL\MySQL Server 5.7\bin\mysql.exe"
        "C:\Program Files\MySQL\MySQL Shell 8.0\bin\mysql.exe"
        "C:\Program Files (x86)\MySQL\MySQL Server 8.0\bin\mysql.exe"
    ) do if not defined MYSQL if exist %%P set "MYSQL=%%~P"
    if not defined MYSQL (
        echo [ERROR] mysql client not found. Please install MySQL 8.0 and add it to PATH.
        goto :end
    )
)
echo   MySQL    : !MYSQL!

REM ============ 3) Prepare database and demo data ============
echo.
echo [1/4] Preparing database ...

REM sql\*.sql hard-code "USE fresh_ecommerce" and drop all 51 tables. Importing them while
REM DB_NAME points elsewhere would wipe that other database, so rewrite the scripts first.
set "SQLDIR=sql"
if /i not "%DB_NAME%"=="fresh_ecommerce" (
    set "SQLDIR=sql_runtime"
    echo   Rewriting sql scripts for database %DB_NAME% ...
    powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0rewrite_sql_db.ps1" -Target %DB_NAME% >nul 2>&1
)

"%MYSQL%" -h%DB_HOST% -P%DB_PORT% -u%DB_USER% -p%DB_PASS% --default-character-set=utf8mb4 -e "USE %DB_NAME%;" >nul 2>&1
if errorlevel 1 (
    echo   Database %DB_NAME% not found, creating from %SQLDIR%\schema.sql ...
    REM 用 mysql 客户端的 source 代替 "<" 输入重定向：隐藏启动时 stdin 不是控制台，
    REM cmd 会直接报「不支持输入重定向」，导致建库/灌数整段被跳过。
    "%MYSQL%" -h%DB_HOST% -P%DB_PORT% -u%DB_USER% -p%DB_PASS% --default-character-set=utf8mb4 -e "source !SQLDIR:/=/!/schema.sql"
    if errorlevel 1 (
        echo [ERROR] Create database failed. Check DB_USER / DB_PASS in config.txt.
        goto :end
    )
    echo   Database created.
)

echo   Syncing schema migrations ...
for %%F in (%SQLDIR%\migration_*.sql) do if exist "%%~F" call :runsql "%%~F"
for %%F in (%SQLDIR%\migrate_*.sql) do if exist "%%~F" call :runsql "%%~F"
echo   Schema ready.

echo   Loading demo data from %SQLDIR%\seed_demo_data.sql ...
"%MYSQL%" -h%DB_HOST% -P%DB_PORT% -u%DB_USER% -p%DB_PASS% --default-character-set=utf8mb4 %DB_NAME% -e "source !SQLDIR:/=/!/seed_demo_data.sql"
if errorlevel 1 echo   [WARN] Seed script reported an error, it will be retried after startup.
echo   Seed script executed (first run may be a no-op on a brand new database).

REM ============ 4) Start backend (frontend embedded) ============
echo.
echo [2/4] Starting backend service on port %SRV_PORT% ...

netstat -ano | findstr ":%SRV_PORT% " | findstr "LISTENING" >nul 2>&1
if not errorlevel 1 (
    echo [INFO] Port %SRV_PORT% is already in use, service seems running.
    echo   Just open http://localhost:%SRV_PORT%
    goto :open
)

if not exist "app\fresh-ecommerce.jar" (
    echo [ERROR] app\fresh-ecommerce.jar not found. Package may be incomplete.
    goto :end
)

REM Clear conflicting relaxed-binding env vars such as SERVER__PORT, which would
REM otherwise override application.yml server.port and make startup fail.
set "SERVER__PORT="
set "SPRING_DATASOURCE__URL="
set "SPRING_DATASOURCE__USERNAME="
set "SPRING_DATASOURCE__PASSWORD="

set "SERVER_PORT=%SRV_PORT%"
set "DB_URL=jdbc:mysql://%DB_HOST%:%DB_PORT%/%DB_NAME%?useUnicode=true&characterEncoding=utf8&serverTimezone=Asia/Shanghai&useSSL=false&allowPublicKeyRetrieval=true"
set "DB_USERNAME=%DB_USER%"
set "DB_PASSWORD=%DB_PASS%"

REM 4.5)  IP  / OG
REM 127.0.0.1  http://<IP>:8081
REM config.txt
set "LAN_IP="
REM 原写法把管道写成 ^| 塞进双引号里：cmd 不处理双引号内的 ^ 转义，PowerShell 收到的是
REM 字面量 ^|（非法运算符），整条命令解析失败、LAN_IP 恒为空。这里不用管道，
REM 用 foreach + break 取第一个非回环、非 169.254 的网卡地址。
for /f "usebackq delims=" %%I in (`powershell -NoProfile -Command "$ip=''; foreach($a in (Get-NetIPAddress -AddressFamily IPv4)){ if(-not $ip -and $a.IPAddress -notmatch '^127\.' -and $a.IPAddress -notmatch '^169\.254\.'){ $ip=$a.IPAddress } }; $ip"`) do set "LAN_IP=%%I"
if defined LAN_IP (
    if "%ALIPAY_RETURN_URL%"=="http://127.0.0.1:8081/api/payments/alipay/return" set "ALIPAY_RETURN_URL=http://%LAN_IP%:8081/api/payments/alipay/return"
    if "%ALIPAY_NOTIFY_URL%"=="http://127.0.0.1:8081/api/payments/alipay/notify" set "ALIPAY_NOTIFY_URL=http://%LAN_IP%:8081/api/payments/alipay/notify"
    if "%SITE_PUBLIC_BASE%"=="http://127.0.0.1:8081" set "SITE_PUBLIC_BASE=http://%LAN_IP%:8081"
    echo   LAN IP   : %LAN_IP%  (跨设备访问 / 支付回跳已指向此地址)
)

REM P0-2: inject a strong random JWT signing key so the app no longer ships a
REM source-code default key (prevents token forgery if source is published).
REM If JWT_SECRET is already set in the environment, that value is respected.
REM 64 hex chars drawn from the OS CSPRNG at every launch, so no key literal ships in
REM source; side effect: tokens minted by a previous run stop verifying after restart.
if not defined JWT_SECRET for /f "usebackq delims=" %%I in (`powershell -NoProfile -Command "$b=new-object byte[] 32; [Security.Cryptography.RandomNumberGenerator]::Create().GetBytes($b); [BitConverter]::ToString($b).Replace('-','').ToLower()"`) do set "JWT_SECRET=%%I"

echo   Starting backend (hidden) ...
if not exist "logs" mkdir "logs"
wscript.exe //B //NoLogo "%~dp0启动后端.vbs"
echo   (backend log: logs\backend.log)

REM ============ 5) Wait until ready and open browser ============
echo.
echo [3/4] Waiting for service ...
set /a T=0
:waitloop
curl -s -o nul http://localhost:%SRV_PORT%/ >nul 2>&1
if not errorlevel 1 goto :ready
REM timeout 在 stdin 非控制台（wscript 隐藏启动）时会直接报
REM 「ERROR: Input redirection is not supported」并立即返回，导致等待循环空转；
REM 改用 ping 做 2 秒延时，不依赖 stdin。
ping -n 3 127.0.0.1 >nul 2>&1
set /a T+=2
if %T% LSS 90 goto :waitloop
echo [WARN] Startup timeout. You can retry opening the page manually.
if exist "logs\backend.log" (
    echo.
    echo ---- last 20 lines of logs\backend.log ----
    powershell -NoProfile -Command "Get-Content -Tail 20 'logs\backend.log'"
    echo -------------------------------------------
)
if exist "logs\backend.err" (
    echo ---- last 10 lines of logs\backend.err ----
    powershell -NoProfile -Command "Get-Content -Tail 10 'logs\backend.err'"
    echo -------------------------------------------
)

:ready
echo.
echo [4/4] Refreshing demo data (orders / coupons / notifications) ...
REM Backend seeds base data (merchant, products, activities) on first startup,
REM so the demo layer must be (re)applied now that the base rows exist.
"%MYSQL%" -h%DB_HOST% -P%DB_PORT% -u%DB_USER% -p%DB_PASS% --default-character-set=utf8mb4 %DB_NAME% -e "source sql/seed_demo_data.sql"
if errorlevel 1 echo   [WARN] Demo data refresh failed, the site is still usable.
echo   Demo data ready.

:open
echo.
if defined DEMO_NO_BROWSER goto :summary
echo   Opening browser ...
start "" http://localhost:%SRV_PORT%
:summary
echo ============================================================
echo   Started. Open: http://localhost:%SRV_PORT%
echo   Demo accounts （password: see 使用说明.txt）:
echo     consumer=user      merchant=shop      admin=admin
echo.
echo   Stop service: run the stop script (停止演示.bat).
echo ============================================================
exit /b 0

:runsql
REM 同上：用 -e "source ..." 代替 "< 文件"，隐藏启动（无控制台 stdin）时不会报
REM 「不支持输入重定向」。路径统一转成 /，避免 mysql 客户端把 \ 当转义。
set "SQLFILE=%~1"
"%MYSQL%" -h%DB_HOST% -P%DB_PORT% -u%DB_USER% -p%DB_PASS% --default-character-set=utf8mb4 %DB_NAME% -e "source !SQLFILE:\=/!" >nul 2>"%TEMP%\fresh_demo_sql_err.txt"
if errorlevel 1 (
    echo   [WARN] %~nx1 failed:
    type "%TEMP%\fresh_demo_sql_err.txt"
) else (
    echo   OK  %~nx1
)
exit /b 0

:end
echo.
pause