#!/usr/bin/env bash
set -e
cd "$(dirname "$0")"

echo "============================================================"
echo "  鲜达生鲜 B2C 生鲜电商平台 —— 一键启动 (Linux/macOS)"
echo "  后端 :8081    前端 :5173"
echo "============================================================"

command -v java >/dev/null 2>&1 || { echo "[错误] 未检测到 Java，请安装 JDK 21+"; exit 1; }
command -v node >/dev/null 2>&1 || { echo "[错误] 未检测到 Node.js，请安装 Node 18+"; exit 1; }

echo "[1/3] 准备数据库 MySQL ..."
if command -v systemctl >/dev/null 2>&1; then
  sudo systemctl start mysqld 2>/dev/null || sudo systemctl start mysql 2>/dev/null || true
fi
echo "  提示：首次请导入建库脚本：mysql -uroot -p < sql/schema.sql"

echo "[2/3] 启动后端（端口 8081）..."
# F-3 安全整改（2026-10-30）：application.yml 已移除 DB_PASSWORD 默认值（缺失即启动失败），
# 本地开发在此注入默认口令；生产环境必须用强口令环境变量覆盖。
[ -n "$DB_PASSWORD" ] || export DB_PASSWORD=123456
# 同步注入 JWT_SECRET（yml 无默认值，缺失即启动失败）：本地随机生成，重启即轮换；生产必须用强随机密钥。
[ -n "$JWT_SECRET" ] || export JWT_SECRET="$(head -c 32 /dev/urandom | od -An -tx1 | tr -d ' \n')"
# 本地演示：mock 短信通道回显验证码（生产部署必须不设，保持 application.yml 默认 false）
[ -n "$SMS_ECHO_CODE" ] || export SMS_ECHO_CODE=true
# 本地演示：种子账号固定口令，便于直接登录；生产部署必须不设（首启随机生成并打印一次）
[ -n "$SEED_DEFAULT_PASSWORD" ] || export SEED_DEFAULT_PASSWORD=123456
BACKEND_DIR="$(pwd)/backend"
if [ -f "$BACKEND_DIR/target/fresh-ecommerce-backend-0.0.1-SNAPSHOT.jar" ]; then
  ( cd "$BACKEND_DIR" && java -jar target/fresh-ecommerce-backend-0.0.1-SNAPSHOT.jar ) &
else
  ( cd "$BACKEND_DIR" && mvn spring-boot:run ) &
fi
BACKEND_PID=$!

echo "[3/3] 启动前端（端口 5173）..."
FRONTEND_DIR="$(pwd)/frontend"
( cd "$FRONTEND_DIR" && npm install && npm run dev ) &
FRONTEND_PID=$!

echo "等待服务启动..."
for i in $(seq 1 80); do
  if curl -s -o /dev/null http://localhost:8081/; then break; fi
  sleep 3
done
for i in $(seq 1 40); do
  if curl -s -o /dev/null http://localhost:5173/; then break; fi
  sleep 3
done

echo "打开前端页面..."
if command -v xdg-open >/dev/null 2>&1; then xdg-open "http://localhost:5173"
elif command -v open >/dev/null 2>&1; then open "http://localhost:5173"; fi

echo "启动完成！前端 http://localhost:5173   后端 http://localhost:8081"
echo "演示账号: user / shop / admin （初始口令见启动日志或 SEED_DEFAULT_PASSWORD）"
echo "按 Ctrl+C 结束；后端 PID=$BACKEND_PID 前端 PID=$FRONTEND_PID"
wait
