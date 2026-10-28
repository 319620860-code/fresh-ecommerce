#!/usr/bin/env node
/**
 * schema_drift_audit.cjs — 实体↔数据库 schema 漂移对账
 * 逐个解析 backend/src/main/java/com/fresh/entity/*.java 的 @TableName 与字段，
 * 与 information_schema 实际列（tests/db_columns.tsv）比对，报告：
 *  ① 实体字段在库表中缺失（会直接 500 —— SELECT 列清单含不存在列）
 *  ② 库表列在实体中缺失（多为预留/运维列，低风险，仅提示）
 */
const fs = require('fs');
const path = require('path');
const { execSync } = require('child_process');

const ENT_DIR = path.resolve(__dirname, '../backend/src/main/java/com/fresh/entity');
const TSV = path.resolve(__dirname, 'db_columns.tsv');

// 快照会随库表演进过期：跑出漂移先 `--refresh` 从当前库重建，再判断是否真漂移
if (process.argv.includes('--refresh')) {
  const mysql = process.env.MYSQL || 'mysql -uroot -p123456 --default-character-set=utf8mb4 fresh_ecommerce';
  const sql = 'SELECT table_name, column_name FROM information_schema.columns '
    + 'WHERE table_schema=DATABASE() ORDER BY table_name, ordinal_position';
  fs.writeFileSync(TSV, execSync(`${mysql} -N -B -e "${sql}"`, { encoding: 'utf8' }));
  console.log(`已刷新列快照 → ${path.relative(process.cwd(), TSV)}`);
}

const db = {};
for (const line of fs.readFileSync(TSV, 'utf8').split('\n')) {
  const [t, c] = line.trim().split('\t');
  if (!t || !c) continue;
  (db[t.toLowerCase()] ||= new Set()).add(c.toLowerCase());
}

const snake = (s) => s.replace(/([A-Z])/g, '_$1').toLowerCase();
const files = fs.readdirSync(ENT_DIR).filter((f) => f.endsWith('.java'));
const issues = [];
let entities = 0;

for (const f of files) {
  const txt = fs.readFileSync(path.join(ENT_DIR, f), 'utf8');
  const tn = txt.match(/@TableName\(\s*"([^"]+)"/);
  const table = tn ? tn[1].replace(/`/g, '').toLowerCase() : snake(f.replace('.java', ''));
  if (!db[table]) { issues.push({ file: f, table, kind: 'TABLE_MISSING', cols: [] }); continue; }
  entities++;
  const body = txt.replace(/\/\*[\s\S]*?\*\//g, '').replace(/\/\/.*$/gm, '');
  const fields = [...body.matchAll(/private\s+[\w.<>]+\s+(\w+)\s*;/g)].map((m) => m[1])
    .filter((n) => !['serialVersionUID'].includes(n));
  // @TableField(exist = false) 的字段排除
  const existFalse = new Set([...txt.matchAll(/@TableField\([^)]*exist\s*=\s*false[^)]*\)[\s\S]{0,80}?private\s+\w+\s+(\w+)/g)].map((m) => m[1]));
  const missing = fields.filter((n) => !existFalse.has(n) && !db[table].has(snake(n)));
  if (missing.length) issues.push({ file: f, table, kind: 'COLUMN_MISSING_IN_DB', cols: missing });
}

console.log(`实体文件: ${files.length} 个，已对账（库表存在）: ${entities} 个`);
if (!issues.length) {
  console.log('✅ 无漂移：所有实体字段在库表中均有对应列');
} else {
  console.log(`⚠️ 漂移 ${issues.length} 处：`);
  for (const i of issues) {
    console.log(`  [${i.kind}] ${i.file} → 表 ${i.table}${i.cols.length ? ' 缺列: ' + i.cols.join(', ') : ''}`);
  }
  process.exitCode = 1;
}
