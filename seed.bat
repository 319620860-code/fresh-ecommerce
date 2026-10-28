@echo off
chcp 65001 >nul
setlocal
cd /d "%~dp0"

REM AUTO=1 means called by demo.bat: no prompts, no pause
set "AUTO=0"
if /i "%~1"=="auto" set "AUTO=1"

echo ============================================================
echo   Fresh Demo - seed data (seed.bat)
echo   1) schema  2) migrations  3) demo data
echo ============================================================
echo.

REM Locate mysql client
set "MYSQL=mysql"
where mysql >nul 2>&1
if errorlevel 1 (
    echo [提示] 未在 PATH 找到 mysql, 尝试常见安装路径 ...
    set "MYSQL="
    for %%P in (
        "C:\Program Files\MySQL\MySQL Server 8.0\bin\mysql.exe"
        "C:\Program Files\MySQL\MySQL Server 5.7\bin\mysql.exe"
        "C:\Program Files\MySQL\MySQL Shell 8.0\bin\mysql.exe"
    ) do if not defined MYSQL if exist %%P set "MYSQL=%%~P"
    if not defined MYSQL (
        echo [错误] 未找到 mysql 客户端, 请确认已安装 MySQL 并将 bin 目录加入 PATH
        goto :fail
    )
)

REM Database connection settings
set "DB_HOST=localhost"
set "DB_PORT=3306"
set "DB_USER=root"
set "DB_PASS=123456"
set "DB_NAME=fresh_ecommerce"

REM ---------- Step 1: schema (only when db or core table missing) ----------
echo [1/3] 检查数据库 %DB_NAME% ...
"%MYSQL%" -h%DB_HOST% -P%DB_PORT% -u%DB_USER% -p%DB_PASS% -e "SELECT COUNT(*) FROM %DB_NAME%.user;" >nul 2>&1
if errorlevel 1 (
    echo   数据库或核心表不存在, 执行 sql\schema.sql 建库建表 ...
    "%MYSQL%" -h%DB_HOST% -P%DB_PORT% -u%DB_USER% -p%DB_PASS% --default-character-set=utf8mb4 < sql\schema.sql
    if errorlevel 1 (
        echo [错误] 建库失败, 请检查数据库连接参数 DB_USER / DB_PASS
        goto :fail
    )
    echo   建库建表完成
) else (
    echo   数据库已存在, 跳过建表
)

REM ---------- Step 2: migrations (all idempotent, safe to re-run) ----------
echo.
echo [2/3] 同步数据库结构 sql\migration_*.sql ...
call :runsql "sql\migration_promotion.sql"
call :runsql "sql\migration_promotion_coupon_ids.sql"
call :runsql "sql\migration_presale_stock_logistics.sql"
call :runsql "sql\migration_seckill_presale_limit.sql"
call :runsql "sql\migration_delivery_slot.sql"
call :runsql "sql\migration_dispatch_map.sql"
call :runsql "sql\migration_sales_daily.sql"
call :runsql "sql\migration_behavior.sql"
call :runsql "sql\migration_notification.sql"
call :runsql "sql\migration_alert_channel.sql"
call :runsql "sql\migration_sla_alert.sql"
call :runsql "sql\migration_forecast_coldchain_fulfillment.sql"
call :runsql "sql\migration_order_composite_indexes.sql"
call :runsql "sql\migration_fulltext.sql"
call :runsql "sql\migration_refund.sql"
call :runsql "sql\migration_member_points_lifecycle.sql"
call :runsql "sql\migration_p3_capability.sql"
call :runsql "sql\migration_batch_stock.sql"
call :runsql "sql\migration_supplier_qualification.sql"
call :runsql "sql\migration_coldchain_order_binding.sql"
call :runsql "sql\migrate_product_images.sql"
call :runsql "sql\migration_p0p1_ops.sql"

REM ---------- Step 3: demo data ----------
echo.
echo [3/3] 写入演示数据 sql\seed_demo_data.sql ...
"%MYSQL%" -h%DB_HOST% -P%DB_PORT% -u%DB_USER% -p%DB_PASS% --default-character-set=utf8mb4 %DB_NAME% < sql\seed_demo_data.sql
if errorlevel 1 (
    echo [错误] 种子脚本执行失败, 请检查上方错误信息
    goto :fail
)

echo.
echo 数据概览:
"%MYSQL%" -h%DB_HOST% -P%DB_PORT% -u%DB_USER% -p%DB_PASS% --default-character-set=utf8mb4 -t %DB_NAME% -e "SELECT (SELECT COUNT(*) FROM product) AS products, (SELECT COUNT(*) FROM user WHERE role='USER') AS consumers, (SELECT COUNT(*) FROM member_level) AS member_levels, (SELECT COUNT(*) FROM coupon_template) AS coupon_templates, (SELECT COUNT(*) FROM user_coupon WHERE status='UNUSED') AS unused_coupons, (SELECT COUNT(*) FROM points_ledger) AS points_records, (SELECT COUNT(*) FROM notification) AS notifications, (SELECT COUNT(*) FROM sales_daily WHERE stat_date >= DATE_SUB(CURDATE(), INTERVAL 29 DAY)) AS sales_days;"

echo.
echo ============================================================
echo   Demo data is ready.
echo   Accounts: user / shop / admin  (password 123456)
echo   Server: http://localhost:8081
echo   提示: 首次建库后请先启动后端 start.bat ,
echo         后端首次启动会自动灌入商品/商家/活动等基础数据
echo ============================================================
echo.
if "%AUTO%"=="1" exit /b 0

set /p OPEN="是否立即打开浏览器? (Y/N, 默认 N): "
if /i "%OPEN%"=="Y" (
    start http://localhost:8081
)
echo.
pause
exit /b 0

:runsql
"%MYSQL%" -h%DB_HOST% -P%DB_PORT% -u%DB_USER% -p%DB_PASS% --default-character-set=utf8mb4 %DB_NAME% < "%~1" >nul 2>"%TEMP%\fresh_seed_err.txt"
if errorlevel 1 (
    echo   [警告] %~nx1 执行失败:
    type "%TEMP%\fresh_seed_err.txt"
) else (
    echo   OK  %~nx1
)
exit /b 0

:fail
echo.
echo [失败] 演示数据初始化未完成, 请按上方提示修复后重试
if "%AUTO%"=="1" exit /b 1
pause
exit /b 1
