/** 全站文案盘点：从前端源码提取所有用户可见文案，输出结构化清单 */
const fs = require('fs');
const path = require('path');

const SRC = path.join(__dirname, '..', 'frontend', 'src');

function walk(dir, out = []) {
  for (const f of fs.readdirSync(dir)) {
    const p = path.join(dir, f);
    const st = fs.statSync(p);
    if (st.isDirectory()) walk(p, out);
    else if (/\.vue$|\.js$/.test(f)) out.push(p);
  }
  return out;
}

/** 提取模式：类型 + 正则（global，捕获文案主体） */
const PATTERNS = [
  ['消息提示', /ElMessage\.(success|warning|error|info)\(\s*[`'"]([^`'"]+)[`'"]/g],
  ['消息模板', /ElMessage\.(success|warning|error|info)\(\s*`([^`]+)`/g],
  ['确认框', /ElMessageBox\.confirm\(\s*[`'"]([^`'"]+)[`'"]/g],
  ['输入占位', /placeholder=["'`]([^"'`]+)["'`]/g],
  ['表单标签', /label=["']([^"']{2,20})["']/g],
  ['空态文案', /empty-text=["']([^"']+)["']/g],
  ['空描述', /<el-empty[^>]*description=["']([^"']+)["']/g],
  ['按钮文字', /<el-button[^>]*>\s*([^<{\n]{2,16})\s*</g],
  ['页面标题', /title=["']([^"']{2,20})["']/g],
];

const results = [];
for (const file of walk(SRC)) {
  const rel = path.relative(SRC, file).replace(/\\/g, '/');
  // 跳过纯样式
  const lines = fs.readFileSync(file, 'utf8').split('\n');
  lines.forEach((line, i) => {
    for (const [type, re] of PATTERNS) {
      re.lastIndex = 0;
      let m;
      while ((m = re.exec(line)) !== null) {
        const text = (m[2] !== undefined ? m[2] : m[1]).trim();
        if (!text || text.length < 2) continue;
        // 过滤代码性内容
        if (/^[a-z-]+$/.test(text) && !/[\u4e00-\u9fa5]/.test(text)) continue; // 纯英文短词多为类名/prop
        if (/^(v-|:|\{|\/)/.test(text)) continue;
        results.push({ type, text, at: rel + ':' + (i + 1) });
      }
    }
  });
}

// 汇总统计
const byText = {};
for (const r of results) {
  const key = r.type + '|' + r.text;
  if (!byText[key]) byText[key] = { type: r.type, text: r.text, count: 0, where: [] };
  byText[key].count++;
  if (byText[key].where.length < 3) byText[key].where.push(r.at);
}
const list = Object.values(byText).sort((a, b) => a.type.localeCompare(b.type) || b.count - a.count);

let out = '# 全站文案清单（自动提取）\n\n';
let cur = '';
for (const item of list) {
  if (item.type !== cur) { cur = item.type; out += '\n## ' + cur + '\n\n'; }
  out += `- ${item.text}` + (item.count > 1 ? `（×${item.count}）` : '') + `　<sub>${item.where.join('、')}</sub>\n`;
}
fs.writeFileSync(path.join(__dirname, 'copy_inventory_raw.md'), out);
console.log('提取文案条目（去重后）:', list.length);
const typeCount = {};
for (const i of list) typeCount[i.type] = (typeCount[i.type] || 0) + 1;
console.log(JSON.stringify(typeCount));
