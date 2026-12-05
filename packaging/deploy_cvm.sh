#!/usr/bin/env bash
# ============================================================================
# 鲜达生鲜 - 腾讯云 CVM 一键部署脚本（Ubuntu / Debian / TencentOS / CentOS）
#
# 前置（在本地 Windows 完成）：
#   1. 本地已执行 packaging/rebuild.py，产出 backend/target/fresh-ecommerce.jar
#      （jar 已内嵌前端 static，勿单独传前端）
#   2. 将下列文件 scp 到 CVM 的 /opt/fresh：
#        - fresh-ecommerce.jar
#        - sql/schema.sql  sql/migration_*.sql  sql/seed_demo_data.sql
#   3. 本脚本在 CVM 上以 root 执行：
#        sudo bash deploy_cvm.sh --db-pass '你的Mysql密码' \
#            --jar /opt/fresh/fresh-ecommerce.jar --sql-dir /opt/fresh/sql --port 8081
#
# 完成后：浏览器访问 http://<CVM公网IP>:8081
# 安全组：在腾讯云控制台「安全组」放行入站 8081（TCP）。
# ============================================================================
set -euo pipefail

DB_PASS=""
JAR=""
SQL_DIR=""
PORT=8081

# ---- 解析参数 ----
while [[ $# -gt 0 ]]; do
  case "$1" in
    --db-pass) DB_PASS="$2"; shift 2;;
    --jar)     JAR="$2"; shift 2;;
    --sql-dir) SQL_DIR="$2"; shift 2;;
    --port)    PORT="$2"; shift 2;;
    *) echo "未知参数: $1"; exit 1;;
  esac
done

[[ -z "$DB_PASS" ]] && { echo "缺少 --db-pass"; exit 1; }
[[ -z "$JAR" ]] && { echo "缺少 --jar"; exit 1; }
[[ -z "$SQL_DIR" ]] && SQL_DIR="$(dirname "$JAR")/sql"
[[ -f "$JAR" ]] || { echo "jar 不存在: $JAR"; exit 1; }
[[ -f "$SQL_DIR/schema.sql" ]] || { echo "schema 不存在: $SQL_DIR/schema.sql"; exit 1; }

echo "==> 检测包管理器"
if command -v apt-get >/dev/null; then PM="apt"; export DEBIAN_FRONTEND=noninteractive
elif command -v dnf >/dev/null; then PM="dnf"
elif command -v yum >/dev/null; then PM="yum"
else echo "不支持的系统"; exit 1; fi
echo "    包管理器 = $PM"

echo "==> 安装 JDK 21 与 MySQL 8.0（已安装则跳过）"
if ! command -v java >/dev/null || ! java -version 2>&1 | grep -q '"21'; then
  if [ "$PM" = "apt" ]; then
    apt-get update
    apt-get install -y openjdk-21-jdk
  else
    "$PM" install -y java-21-openjdk
  fi
else
  echo "    JDK 21 已存在，跳过"
fi

if ! command -v mysqld >/dev/null && ! command -v mariadbd >/dev/null; then
  if [ "$PM" = "apt" ]; then
    apt-get install -y mysql-server
  else
    # TencentOS/CentOS：优先 mysql-server；若仓库为 MariaDB 则回退
    "$PM" install -y mysql-server || "$PM" install -y mariadb-server
  fi
else
  echo "    MySQL/MariaDB 已存在，跳过"
fi

echo "==> 启动数据库"
if command -v systemctl >/dev/null; then
  systemctl enable --now mysqld 2>/dev/null || systemctl enable --now mysql 2>/dev/null || systemctl enable --now mariadb 2>/dev/null
else
  service mysql start 2>/dev/null || service mariadb start 2>/dev/null || mysqld_safe --user=mysql &
  sleep 5
fi
sleep 3

echo "==> 配置 root 密码 + 建库"
# 尽量用 socket 免密改密；失败再尝试空密码
mysql -e "ALTER USER 'root'@'localhost' IDENTIFIED WITH mysql_native_password BY '$DB_PASS'; FLUSH PRIVILEGES;" 2>/dev/null \
  || mysql -uroot -e "ALTER USER 'root'@'localhost' IDENTIFIED BY '$DB_PASS';" 2>/dev/null \
  || mysql -uroot -p"$DB_PASS" -e "SELECT 1;" >/dev/null 2>&1 && echo "    密码已就绪"
mysql -uroot -p"$DB_PASS" -e "CREATE DATABASE IF NOT EXISTS fresh_ecommerce DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci;" 2>/dev/null \
  || mysql -uroot -p"$DB_PASS" -e "CREATE SCHEMA IF NOT EXISTS fresh_ecommerce;"

echo "==> 导入 schema / migration / seed"
mysql -uroot -p"$DB_PASS" fresh_ecommerce < "$SQL_DIR/schema.sql"
for f in "$SQL_DIR"/migration_*.sql; do [ -f "$f" ] && { echo "    导入 $f"; mysql -uroot -p"$DB_PASS" fresh_ecommerce < "$f"; }; done
mysql -uroot -p"$DB_PASS" fresh_ecommerce < "$SQL_DIR/seed_demo_data.sql"

echo "==> 写 systemd 服务单元"
SERVICE_NAME="fresh-ecommerce"
cat > /etc/systemd/system/$SERVICE_NAME.service <<EOF
[Unit]
Description=Fresh E-commerce Demo
After=network.target

[Service]
User=root
WorkingDirectory=$(dirname "$JAR")
# 清空可能误带入的 SERVER__PORT 环境变量，避免覆盖 server.port
Environment=SERVER__PORT=
Environment=SERVER__HOST=
Environment=AI_ENABLED=${AI_ENABLED:-true}
Environment=AI_API_KEY=${AI_API_KEY:-}
Environment=AI_API_BASE=${AI_API_BASE:-https://open.bigmodel.cn/api/paas/v4}
Environment=AI_MODEL=${AI_MODEL:-glm-4-flash}
Environment=AI_TIMEOUT_MS=${AI_TIMEOUT_MS:-8000}
ExecStart=/usr/bin/java -jar $JAR --server.port=$PORT
SuccessExitStatus=143
Restart=on-failure
RestartSec=5

[Install]
WantedBy=multi-user.target
EOF

if command -v systemctl >/dev/null; then
  systemctl daemon-reload
  systemctl enable --now $SERVICE_NAME
else
  nohup java -jar "$JAR" --server.port=$PORT > /opt/fresh/app.log 2>&1 &
fi

sleep 8
echo "==> 自检"
curl -s -o /dev/null -w "HTTP %{http_code}\n" "http://localhost:$PORT/" || echo "自检失败，请查 /opt/fresh/app.log"
echo "==> 部署完成。公网访问： http://<CVM公网IP>:$PORT"
echo "    记得在腾讯云控制台安全组放行入站 TCP $PORT"
