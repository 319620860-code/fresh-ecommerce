#!/usr/bin/env bash
# ============================================================================
# 本机（Windows Git Bash）侧：把 jar + sql 传到腾讯云 CVM，并远程执行 deploy_cvm.sh
#
# 前置（在你自己电脑的 Git Bash 里跑本脚本）：
#   1. 你已在腾讯云控制台创建 CVM（建议 Ubuntu 22.04/24.04），拿到 公网IP + SSH登录方式
#   2. 已配置 SSH 密钥（推荐）或密码登录
#
# 用法：
#   bash deploy_to_cvm.sh --host 1.2.3.4 --user root \
#       --key ~/.ssh/id_rsa --db-pass '你的Mysql密码'
#   # 若用密码登录（需本机装 sshpass）：加 --use-password 并按提示输入
#
# 脚本会：建远程目录 → scp jar/sql/deploy_cvm.sh → 远程 sudo 执行部署 → 打印访问地址
# ============================================================================
set -euo pipefail

HOST=""; USER="root"; KEY=""; DB_PASS=""; PORT=22; USE_PASSWORD=0
LOCAL_JAR="/d/fresh-demo/app/fresh-ecommerce.jar"
LOCAL_SQL="/d/biyesheji/fresh-ecommerce/sql"
LOCAL_SCRIPT="/d/biyesheji/fresh-ecommerce/packaging/deploy_cvm.sh"
REMOTE_DIR="/opt/fresh"

while [[ $# -gt 0 ]]; do
  case "$1" in
    --host) HOST="$2"; shift 2;;
    --user) USER="$2"; shift 2;;
    --key)  KEY="$2"; shift 2;;
    --db-pass) DB_PASS="$2"; shift 2;;
    --port) PORT="$2"; shift 2;;
    --use-password) USE_PASSWORD=1; shift;;
    *) echo "未知参数: $1"; exit 1;;
  esac
done

[[ -z "$HOST" ]] && { echo "缺少 --host（CVM 公网 IP）"; exit 1; }
[[ -z "$DB_PASS" ]] && { echo "缺少 --db-pass（MySQL root 密码）"; exit 1; }
[[ -f "$LOCAL_JAR" ]] || { echo "jar 不存在: $LOCAL_JAR（请先跑 packaging/rebuild.py）"; exit 1; }
[[ -f "$LOCAL_SCRIPT" ]] || { echo "deploy_cvm.sh 不存在"; exit 1; }

SSH_OPTS="-p $PORT -o StrictHostKeyChecking=no -o UserKnownHostsFile=/dev/null"
SCP_OPTS="$SSH_OPTS"
if [[ "$USE_PASSWORD" -eq 0 && -n "$KEY" ]]; then
  SSH_OPTS="$SSH_OPTS -i $KEY"
  SCP_OPTS="$SCP_OPTS -i $KEY"
fi
if [[ "$USE_PASSWORD" -eq 1 ]]; then
  command -v sshpass >/dev/null || { echo "密码模式需 sshpass：pacman -S sshpass / apt install sshpass"; exit 1; }
  SSH_OPTS="sshpass -e $SSH_OPTS"; SCP_OPTS="sshpass -e $SCP_OPTS"
fi

# root 直接跑，非 root 加 sudo
RUN="bash"
[[ "$USER" != "root" ]] && RUN="sudo bash"

echo "==> [1/5] 建远程目录 $REMOTE_DIR"
ssh $SSH_OPTS "$USER@$HOST" "mkdir -p $REMOTE_DIR/sql"

echo "==> [2/5] 传 jar"
scp $SCP_OPTS "$LOCAL_JAR" "$USER@$HOST:$REMOTE_DIR/fresh-ecommerce.jar"

echo "==> [3/5] 传 sql（schema + seed + 全部 migration）"
scp $SCP_OPTS "$LOCAL_SQL"/schema.sql "$LOCAL_SQL"/seed_demo_data.sql "$LOCAL_SQL"/migration_*.sql "$USER@$HOST:$REMOTE_DIR/sql/"

echo "==> [4/5] 传部署脚本"
scp $SCP_OPTS "$LOCAL_SCRIPT" "$USER@$HOST:$REMOTE_DIR/deploy_cvm.sh"

echo "==> [5/5] 远程执行部署（装 JDK21+MySQL、建库灌种、起服务）"
ssh $SSH_OPTS "$USER@$HOST" "$RUN $REMOTE_DIR/deploy_cvm.sh --db-pass '$DB_PASS' --jar $REMOTE_DIR/fresh-ecommerce.jar --sql-dir $REMOTE_DIR/sql"

echo
echo "==> 部署完成。浏览器访问： http://$HOST:8081"
echo "    别忘了在腾讯云控制台「安全组」放行入站 TCP 8081"
