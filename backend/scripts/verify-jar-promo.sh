#!/usr/bin/env bash
# 打包断言：jar 内必须包含宣传页（promo）完整文件，防止再次漏拷。
# 用法：bash backend/scripts/verify-jar-promo.sh [jar路径]
set -euo pipefail

JAR="${1:-}"
if [ -z "$JAR" ]; then
  JAR=$(ls -1 target/*.jar 2>/dev/null | grep -v original | head -n 1 || true)
fi
if [ -z "$JAR" ] || [ ! -f "$JAR" ]; then
  echo "[verify-jar-promo] 找不到 jar：${JAR:-未提供}"
  exit 1
fi

if command -v unzip >/dev/null 2>&1; then
  LIST=$(unzip -Z1 "$JAR")
elif command -v jar >/dev/null 2>&1; then
  LIST=$(jar tf "$JAR")
elif command -v python3 >/dev/null 2>&1; then
  LIST=$(python3 -c 'import sys, zipfile; print("\n".join(zipfile.ZipFile(sys.argv[1]).namelist()))' "$JAR")
else
  echo "[verify-jar-promo] 缺少 unzip / jar / python3，无法校验"
  exit 1
fi
REQUIRED=(
  "BOOT-INF/classes/static/promo/index.html"
  "BOOT-INF/classes/static/promo/kit/shop.js"
  "BOOT-INF/classes/static/promo/kit/daoliu.js"
)

FAIL=0
for f in "${REQUIRED[@]}"; do
  if grep -qx "$f" <<<"$LIST"; then
    echo "[verify-jar-promo] OK   $f"
  else
    echo "[verify-jar-promo] MISS $f"
    FAIL=1
  fi
done

if [ "$FAIL" -ne 0 ]; then
  echo "[verify-jar-promo] 断言失败，禁止发布该 jar"
  exit 1
fi
echo "[verify-jar-promo] PASS $(basename "$JAR")"
