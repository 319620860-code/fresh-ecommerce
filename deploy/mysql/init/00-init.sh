#!/bin/sh
# MySQL 首次初始化：schema → migration_* → seed
# 与 packaging/deploy_cvm.sh 的导入顺序一致；仅在数据目录为空（首次启动）时执行一次。
#
# 说明：本脚本以「被 entrypoint source」的方式运行（Windows 挂载的文件通常没有执行位），
# 所以这里不要用 exit，也不要把 set -e 之外的退出语义写死。
set -eu

DB="${MYSQL_DATABASE:-fresh_ecommerce}"
MYSQL="mysql --protocol=socket -uroot -p${MYSQL_ROOT_PASSWORD} --default-character-set=utf8mb4 ${DB}"

echo "[xianda-init] 导入 schema"
$MYSQL < /sql/schema.sql

echo "[xianda-init] 导入 migration_*"
for f in /sql/migration_*.sql; do
  [ -f "$f" ] || continue
  echo "[xianda-init]   $f"
  $MYSQL < "$f"
done

echo "[xianda-init] 导入 seed_demo_data"
$MYSQL < /sql/seed_demo_data.sql

echo "[xianda-init] 完成"
